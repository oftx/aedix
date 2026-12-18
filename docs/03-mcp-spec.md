# Aedix MCP 协议契约规范（v0.3 — Progressive Disclosure）

> 本文档定义 Aedix 内嵌 MCP Server 对外暴露的传输方式、安全约束、事务流、顶层 Tools、渐进式 Domains 与 Resources，作为编码与测试的唯一契约依据。

## 1. 传输层、能力协商与安全约束

- **协议标准**：MCP（Model Context Protocol）JSON-RPC 2.0 over **Streamable HTTP**。
- **监听地址**：默认仅绑定本机回环 `127.0.0.1`，默认端口 `25575`，路径 `/mcp`（可在 `config/aedix.json` 修改）。
- **能力协商**：在 MCP `initialize` 阶段返回 `capabilities.experimental.aedixWorkflow = { version: 1 }`，并通过 `instructions` 给出 7 个顶层工具 + 7 个按需能力域的工作流指引。
- **开关与临时配对**：
  - 提供客户端指令 `/aedix mcp start`、`/aedix mcp stop`、`/aedix mcp status`、`/aedix mcp token`（一键签发临时 Bearer Token 并复制到剪贴板，游戏退出或手动停止时自动失效）。
- **鉴权**：若配置中 `authToken` 或当前会话临时 Token 非空，则强制校验 `Authorization: Bearer <token>`。
- **线程与超时**：
  - 涉及读取 Minecraft 世界、触发离屏截图或下发指令的 Tool 必须经 `MainThreadDispatcher` 在客户端主线程执行，默认超时 `10s`。
  - 所有写场景操作串行执行，并支持 `expected_revision` 乐观锁与唯一 `op_id`（支持幂等回执查询）。

## 2. 统一错误约定

当业务逻辑失败时，返回规范的 MCP Tool 错误结果（`isError: true`）并附带结构化 `code` 与可读 `message`（调用未知工具或未知 domain/action 时会附带指向 `domain_describe` 的自修复提示）：

| 错误码 | 含义 |
| :--- | :--- |
| `NO_WORLD` | 玩家当前未进入任何 Minecraft 世界 |
| `NO_SELECTION` | 尚未框选施工选区（需先设定 `pos1` / `pos2`） |
| `OUT_OF_BOUNDS` | 坐标超出当前选区范围或区域体积超限 |
| `WRITE_LOCKED` | 写入坐标落在玩家当前锁定的写入范围之外 |
| `STALE_REVISION` | 传入的 `expected_revision` 与当前场景版本号不一致，需重新读取状态 |
| `INVALID_BLOCK` | 方块 ID 或 BlockState 属性不合法 |
| `SCRIPT_ERROR` | 脚本语法错误、运行异常或触发步数/时间限制 |
| `EXECUTION_DENIED` | 客户端无权执行世界落盘（例如未开启允许指令落盘或正在执行中） |
| `MAIN_THREAD_TIMEOUT` | 主线程调度超时 |
| `INVALID_ARGUMENT` | 缺少必填参数或调用了不存在的工具 / domain / action |

## 3. 顶层 MCP Tools（固定 7 个）

为避免上下文膨胀，Aedix 采用 **混合渐进式披露 + 脚本编排（Progressive Disclosure + Script Orchestration）** 架构：顶层 `tools/list` 仅固定暴露 7 个高频/核心工具，其余 27 个细分操作统一收口至 7 个按需能力域，经 `domain_describe` 按需探索、`domain_call` 统一调度。

| 顶层 Tool | 定位 | 核心作用 |
| :--- | :--- | :--- |
| `get_session_status` | 零参数会话入口 | 读取当前世界、玩家坐标/朝向/准星目标、场景原点、选区/锁区、场景版本与图层摘要 |
| `capture_preview` | 多模态视觉评审 | 离屏渲染当前场景（单视角/多视角拼图、纹理/坡度热力图/差异模式、三轴剖切），返回标准 MCP `image/png` 内容块 |
| `apply_to_world` | 世界落盘 | 将已提交场景自下而上限速落盘到实时世界，自动记录回滚快照（支持 `dry_run`、`auto_connect` 兜底） |
| `fill_world_box` | 大区域直接填充/清空 | 对大体积 3D 区域自动按 32,768 格上限切块执行 `/fill`（支持 `dry_run`、`top_down`/`bottom_up` 顺序，不经 diff 与回滚快照） |
| `rollback_world_build` | 世界回滚 | 根据最近一次或指定 `snapshot_id` 恢复落盘前的实时世界方块（支持 `skip_modified`） |
| `domain_describe` | 渐进式能力发现 | 无参返回 7 个域概览；传 `domain` 返回该域完整 action 与参数 Schema；传 `query` 按关键词跨 7 个域检索匹配的 action |
| `domain_call` | 统一域调度入口 | 调用指定 `domain` 下的 `action`，透传 `arguments` |

## 4. 渐进式能力域（7 Domains，经 `domain_describe` / `domain_call` 访问）

### `world`（世界感知与原点锚定）
- `get_site_terrain`：采样地形高度图（自动过滤植被）、语义场地分析（自然/人造、平地、悬崖、洞穴悬挑、ASCII 地图）与水面掩码。
- `scan_world_blocks`：读取实时世界 3D 方块（支持 `surface_only` 与无损 `cuboids` 压缩、方块黑白名单与 BlockState 保留）。
- `set_scene_origin`：移动局部坐标 `(0, 0, 0)` 对应的世界原点，不依赖选区。

### `scene`（体素场景事务与历史栈）
- `preview_voxel_ops`：批量暂存几何原语（`fill_box` / `hollow_box` / `set_block` / `clear_box`），默认 `auto_connect: true` + `preserve_explicit_states: true`，支持 `include_world_neighbors` 跨世界双向拼接。
- `commit_preview`：原子提交暂存预览并压入撤销栈。
- `discard_preview`：丢弃暂存预览。
- `undo_scene` / `redo_scene` / `clear_scene`：撤销、重做与清空场景。
- `get_scene_summary`：读取当前已提交场景版本、图层、体素总数、调色板与待提交预览列表。
- `get_op_receipt`：按 `op_id` 查询近期写操作幂等回执。

### `io`（导入与导出）
- `import_litematic`：导入 `<gameDir>/schematics/` 中的标准 `.litematic` 文件至指定图层。
- `export_litematic`：将当前场景导出为标准 `.litematic` 文件。
- `import_world_region`：扫描实时世界 3D 区域（含完整 BlockState）并导入体素图层，用于局部改造、室内装修或整栋旋转。

### `script`（沙箱脚本编排引擎）
- `capabilities`：返回脚本 DSL 内置原语与运行上限。
- `run_script`：在有界沙箱中执行建房脚本，内置 `groundY` / `isWater` / `worldBlock` / `foundation` / `gradePad` / `roof` / `groundPath` / `weather` / `palettePick` / `paletteGradient` / `paletteFamily` 等原语；支持：
  - `auto_connect`（默认 `true`）、`preserve_explicit_states`（默认 `true`）、`include_world_neighbors`（默认 `false`）、`update_world_neighbors`（默认与 `include_world_neighbors` 一致）
  - `auto_commit`（默认 `false`，为 `true` 时执行后直接原子提交并递增场景版本号）
  - `include_lint`（默认 `true`，自动附带快速预览告警 `quick_lint_warnings` 与 `lint_warning_count`）

### `geometry`（几何变换与自动状态衔接）
- `transform_layer`：单图层旋转（90/180/270°）、镜像（x/z）与平移，自动重算方向性 BlockState。
- `transform_scene`：全场景多图层原子变换。
- `auto_connect`：重算楼梯拐角、栅栏/石砖墙/玻璃板连接、双箱子 `left/right` 配对及门上下半补全（支持跨世界 2-hop 双向拼接）。

### `palette`（方块检索、渐变与材料清单）
- `search` / `gradient` / `family` / `resolve_palette` / `set_scope` / `bill`

### `lint`（建筑结构与地形贴合体检）
- `check_scene`：检查悬空支撑、地形贴合、门洞与净高、步行可达性、双开门铰链对称、半砖/窗格缝隙与非法方块 ID。

## 5. MCP Resources（只读上下文）

- `aedix://session/status` — 当前会话、选区、锁区与版本号 JSON
- `aedix://site/terrain` — 当前选区地形摘要 JSON
- `aedix://scene/summary` — 当前体素场景统计与图层列表 JSON
- `aedix://scene/diff` — 差异方块材料与潜影盒清单 JSON
