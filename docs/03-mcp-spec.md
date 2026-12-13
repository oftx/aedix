# Aedix MCP 协议契约规范（Draft v0.2）

> 本文档定义 Aedix 内嵌 MCP Server 对外暴露的传输方式、安全约束、事务流、Tools 与 Resources，作为编码与 `scratch/` 冒烟测试脚本的唯一契约依据。

## 1. 传输层、能力协商与安全约束

- **协议标准**：MCP（Model Context Protocol）JSON-RPC 2.0 over **Streamable HTTP**。
- **监听地址**：默认仅绑定本机回环 `127.0.0.1`，默认端口 `25575`，路径 `/mcp`（可在 `config/aedix.json` 修改）。
- **能力协商**：在 MCP `initialize` 阶段支持通过 `capabilities.experimental.aedixWorkflow = { version: 1 }` 声明工作流能力。
- **开关与临时配对**：
  - 提供客户端指令 `/aedix mcp start`、`/aedix mcp stop`、`/aedix mcp status`、`/aedix mcp token`（一键签发临时 Bearer Token 并复制到剪贴板，游戏退出或手动停止时自动失效）。
- **鉴权**：若配置中 `authToken` 或当前会话临时 Token 非空，则强制校验 `Authorization: Bearer <token>`。
- **线程与超时**：
  - 涉及读取 Minecraft 世界、触发离屏截图或下发指令的 Tool 必须经 `MainThreadDispatcher` 在客户端主线程执行，默认超时 `10s`。
  - 所有写场景 Tool 串行执行，并要求携带 `revision` 乐观锁与唯一 `opId`（支持幂等回执查询）。

## 2. 统一错误约定

当业务逻辑失败时，返回规范的 MCP Tool 错误结果（`isError: true`）并附带结构化 `code` 与可读 `message`：

| 错误码 | 含义 |
| :--- | :--- |
| `NO_WORLD` | 玩家当前未进入任何 Minecraft 世界 |
| `NO_SELECTION` | 尚未框选施工选区（需先设定 `pos1` / `pos2`） |
| `OUT_OF_BOUNDS` | 坐标超出当前选区范围或选区体积超限 |
| `WRITE_LOCKED` | 写入坐标落在玩家当前锁定的写入范围之外 |
| `STALE_REVISION` | 传入的 `expected_revision` 与当前场景版本号不一致，需重新读取状态 |
| `INVALID_BLOCK` | 方块 ID 或 BlockState 属性不合法 |
| `SCRIPT_ERROR` | 脚本语法错误、运行异常或触发步数/时间限制 |
| `EXECUTION_DENIED` | 客户端无权执行世界落盘（例如未开启允许指令落盘或正在执行中） |
| `MAIN_THREAD_TIMEOUT` | 主线程调度超时 |

## 3. MCP Tools 清单（按 Phase 渐进上线）

### Phase 2：核心感知与事务型体素场景（精简顶层入口）

#### `get_session_status`
返回当前客户端连接状态、所在维度、主选区与局部写入锁区（Write-Lock）、当前体素场景 `revision`、待提交预览列表、图层列表与 Undo/Redo 深度。

#### `get_site_terrain`
查询当前选区（或子区域）的地表地形摘要（自动过滤树叶、草丛、花等植被）。
- **输入**：`{ min_x?, max_x?, min_z?, max_z?, include_block_stats? }`（选区局部坐标 `0..size-1`）
- **输出**：高度图网格、最低/最高地表 Y、坡度范围、水面掩码、周边材质频次统计。

#### `preview_voxel_ops`
在指定图层上暂存一批结构化几何原语（不直接污染已提交场景，受局部写入锁区约束），返回 `preview_id` 与影响格数。
- **输入**：
  ```json
  {
    "op_id": "op-20261211-001",
    "expected_revision": 3,
    "layer_id": "main_house",
    "replace_layer": false,
    "ops": [
      { "type": "fill_box", "from": [2, 0, 2], "to": [10, 5, 10], "block": "minecraft:stone_bricks" },
      { "type": "hollow_box", "from": [2, 1, 2], "to": [10, 4, 10], "block": "minecraft:oak_planks" },
      { "type": "set_block", "pos": [6, 1, 2], "block": "minecraft:oak_door[facing=south,half=lower]" },
      { "type": "clear_box", "from": [5, 1, 2], "to": [7, 3, 2] }
    ]
  }
  ```
- **输出**：`{ preview_id, base_revision, layer_id, blocks_changed, diff_block_count, warnings }`

#### `commit_preview` / `discard_preview` / `get_op_receipt`
- `commit_preview`：携带 `op_id`、`preview_id`、`expected_revision`，将暂存预览原子提交进历史栈并递增 `revision`。
- `discard_preview`：丢弃指定暂存预览。
- `get_op_receipt`：按 `op_id` 回查近期写操作结果，保证重试幂等。

#### `get_scene_summary` / `undo_scene` / `redo_scene` / `clear_scene`
查看场景图层与方块统计，或执行受锁区保护的撤销、重做与清空。

---

### Phase 3：导出与世界落盘

#### `export_litematic`
将当前场景的差异方块导出为标准 `.litematic` 文件至 `<gameDir>/schematics/`。

#### `apply_to_world`
将差异方块通过客户端指令队列按自下而上顺序、限速落盘到世界，自动保存受影响坐标的回滚快照（支持 `dry_run: true` 预检）。

#### `rollback_world_build`
根据最近一次落盘快照恢复原方块（支持 `skip_modified: true` 跳过玩家后来手动改动的坐标）。

---

### Phase 4：按能力域展开（`domain_describe` / `domain_call`）

Phase 4 起不再无限膨胀顶层 Tool 列表，通过 `domain_describe` 与 `domain_call` 按需展开高级能力域：

- **`program` 域**：`capabilities`（API 自描述）、`preview_script`（沙箱运行带 `groundY` / `isWater` 的建房脚本并生成暂存预览）。
- **`materials` 域**：`search`（检索原版/整合包方块）、`gradient`（OKLab 平滑色彩渐变）、`family`（方块家族 stair/slab/wall 查询）、`resolve_palette`（语义/RGB 涂装映射）、`set_scope`（切换生存/全原版/整合包范围）、`bill`（生存材料与潜影盒清单）。
- **`inspect` 域**：`check_support`（悬空支撑校验）、`check_walkability`（门洞/楼梯净高与步行可达性校验）、`check_symmetry`（立面对称性检查）。

---

### Phase 5：3D 视觉评审截图

#### `capture_preview`
触发客户端 3D 预览离屏渲染，返回 Base64 PNG 图片（MCP `image` content block），支持预设机位、局部焦点、`x/y/z` 三轴剖切、按命名图层隔离及差异视图。

## 4. MCP Resources（只读上下文）

- `aedix://session/status` — 当前会话、选区、锁区与版本号 JSON
- `aedix://site/terrain` — 当前选区地形摘要 JSON
- `aedix://scene/summary` — 当前体素场景统计与图层列表 JSON
- `aedix://scene/diff` — 差异方块材料与潜影盒清单 JSON
