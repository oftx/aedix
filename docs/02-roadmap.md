# Aedix 分阶段路线图与验收看板

> 本路线图是**动态活文档**。开发过程中如发现更合理的顺序或更优流程，可随时调整并在 `04-decisions.md` 记录原因。

## 协作与质量门禁

每个 Phase 严格遵循 **「先确认设计 → 编码 + 单测 → 实机验收 → 全绿再推进」**：

1. **开工前**：确认本 Phase 的范围与非目标项。
2. **提交前（自动化门禁）**：所有 `core` / `mcp` 单元测试通过；Phase 2 起同步更新 `scratch/` 下的 MCP 冒烟脚本。
3. **收尾时（实机验收）**：按本文件的验收清单在 Minecraft 26.3 实机跑通；若出现问题，修复后补齐回归测试再进入下一阶段。

---

## Phase 0：工程骨架与测试基线
- **状态**：`[x] 已完成`
- **目标**：搭建可编译、可进游戏的 Minecraft 26.3 Fabric（Java 25）最小工程，并建立 JUnit 5 无头测试环境。
- **范围**：
  - 初始化 `aedix/` Gradle + Fabric Loom（26.3 非混淆）工程与 `fabric.mod.json`。
  - 建立 `core`、`world`、`mcp`、`client` 基础包结构与最小客户端入口 `AedixClientMod`。
  - 配置 JUnit 5 并编写 1 个 `core` 基础单测验证脱离 MC 可秒跑。
  - 提供本地配置读写基类（JSON 配置，存放在 `.minecraft/config/aedix.json`）。
- **非目标**：不实现选区、渲染、MCP 服务或建筑逻辑。
- **验收清单**：
  - [x] `./gradlew test` 在本地全部通过。
  - [x] `./gradlew build` 产出可加载的模组 JAR。
  - [x] 启动 Minecraft 26.3（Fabric）进入主菜单与单人世界，日志正常输出 Aedix 初始化信息且无异常报错。

---

## Phase 1：选区系统、局部锁区、世界线框与地形感知
- **状态**：`[x] 已完成`
- **目标**：玩家能在游戏内便捷框选施工区域与局部写入锁区，实时看到 3D 高亮框，并能提取去植被后的地形快照。
- **范围**：
  - 客户端选区指令：`/aedix pos1`、`/aedix pos2`、`/aedix lock`（以当前选区或指定两点锁定写入范围）、`/aedix unlock`、`/aedix clear`、`/aedix info`。
  - 世界内 3D 线框高亮渲染（绿色主选区 + 琥珀色局部写入锁区 + 单点角标）。
  - `WorldReader` 接口与 `ClientWorldReader` 实现，提取高度图、坡度、水面标记、生物群系与周边方块统计（过滤树叶、草丛、花等植被），配 `/aedix terrain` 调试查看。
  - 选区体积上限校验与提示。
- **非目标**：暂不引入自定义物品（纯客户端无需服务端注册新物品，避免进原版服务器被拒）。
- **验收清单**：
  - [x] 单元测试覆盖选区/锁区边界校验、植被过滤规则与高度图统计摘要。
  - [x] 游戏内框选两个角点后，3D 线框位置准确、无闪烁或视角错位；锁定写入区后能区分颜色显示。
  - [x] 执行 `/aedix terrain` 能输出准确的尺寸、地表高度范围、水面数量与主要方块统计。

---

## Phase 2：内嵌 MCP Server 与事务型体素场景内核
- **状态**：`[x] 已完成`
- **目标**：外部 MCP 客户端（Claude / Cursor / Gemini 等）可直连游戏内 MCP Server，读取地形并在内存中通过「预览 → 提交/丢弃」事务流构建与修改体素建筑。
- **范围**：
  - 内嵌本地 `127.0.0.1` Streamable HTTP MCP Server（支持端口配置、开关指令 `/aedix mcp start|stop|status|token|revoke`、临时 Bearer Token 一键签发与吊销）。
  - `MainThreadDispatcher` 安全桥接 MCP 线程与 MC 客户端主线程。
  - `VoxelScene` 分层体素存储、`Undo/Redo` 历史栈、乐观锁 `revision` 守卫、写锁保护（Write-Lock）与 `opId` 幂等回执缓存。
  - 精简顶层 MCP Tools：`get_session_status`、`get_site_terrain`、`preview_voxel_ops`、`commit_preview`、`discard_preview`、`get_op_receipt`、`get_scene_summary`、`undo_scene`、`redo_scene`、`clear_scene`（预留 `domain_describe` / `domain_call` 扩展口）。
  - 端到端 HTTP 冒烟验证（内置 `EmbeddedMcpServerTest` + 实机 13 步全链路冒烟通过）。
- **非目标**：暂不落盘到真实世界，暂不做 3D 独立预览窗。
- **验收清单**：
  - [x] 单元测试覆盖 JSON-RPC 解析、错误码、乐观锁冲突、`opId` 幂等、锁区拦截、图层叠加与 Undo/Redo。
  - [x] 实机冒烟请求连接运行中的游戏，所有 Tool 调用成功且无主线程卡顿或崩溃。
  - [x] 外部客户端直连 Aedix，读取游戏内当前选区地形并完成预览、提交、幂等回执与撤销重做。

---

## Phase 2.5：世界内全息投影（Litematica 风格实时预览）
- **状态**：`[x] 已完成`
- **目标**：在真正落盘放方块之前，将 `VoxelScene`（已提交图层与未提交 `preview` 暂存改动）以半透明真实方块模型实时投影到 Minecraft 世界的选区位置，让玩家在实景中走动验收并随时让 AI 迭代修改。
- **范围**：
  - 全息投影状态与配置管理（`HologramSettings` / `HologramSnapshot`）：支持开关、透明度（`alpha`）、Y 轴切片（`slice`）、与真实世界差异高亮（`diff`）、是否叠加未提交 `preview` 暂存预览。
  - 基于 Minecraft 26.3 渲染管线的真实方块模型半透明投影渲染器，支持带属性 `BlockState` 解析、相邻面剔除（face culling）与按 `revision` 缓存，保障大选区帧率流畅且无状态泄漏。
  - 客户端控制指令：`/aedix holo on|off|toggle|alpha <v>|slice <y|below <y>|here|off>|diff <on|off>|preview <on|off>|status`。
  - 暂存预览高亮区分：未提交的 `preview_voxel_ops` 候选方块以青绿色线框/半透明轮廓区分显示。
- **非目标**：暂不写入真实世界方块，暂不导出 `.litematic` 文件（留待 Phase 3）。
- **验收清单**：
  - [x] 单元测试覆盖全息快照合并（已提交 + 暂存）、相邻面剔除、Y 轴切片过滤与真实世界差异判定。
  - [x] 游戏内通过 MCP 生成建筑后，选区内实时出现半透明真实方块投影，视角移动流畅无闪烁，楼梯/朝向等方块属性显示正确。
  - [x] `/aedix holo alpha`、`slice`、`diff` 与 `off` 均即时生效；AI 发起 `preview_voxel_ops` 或 `undo/redo` 时投影同步刷新；基于地形感知成功避水迁移至平地。

---

## Phase 3：MVP 闭环（`.litematic` 导出 + 客户端指令建造与回滚）
- **状态**：`[x] 已完成`
- **目标**：打通“Agent 设计 → 真正落盘到 Minecraft 世界”的完整可用闭环。
- **范围**：
  - 零依赖 `LitematicWriter`：将 `VoxelScene` 差异方块导出为标准 `.litematic` 文件至 `<gameDir>/schematics/`。
  - `ClientCommandBuilder`：在单人作弊或有 OP 权限的服务器，将差异方块按自下而上顺序、限速批量下发 `/setblock` / `/fill`，支持暂停/取消。
  - 建造前自动记录受影响坐标的原方块快照，支持一键回滚（`rollback_world_build` / `/aedix rollback`）。
  - 新增 MCP Tools：`export_litematic`、`apply_to_world`、`rollback_world_build`。
- **非目标**：不做生存模式自动消耗背包/箱子建造（留给未来服务端扩展）。
- **验收清单**：
  - [x] 单元测试验证 `.litematic` NBT 结构、位打包与回滚快照逻辑。
  - [x] 导出的 `.litematic` 文件可被 Litematica 正常加载且方块朝向/属性完整。
  - [x] 创造模式下通过 MCP/指令触发 `apply_to_world` / `/aedix build` 能稳定建成建筑，执行 `/aedix rollback` 后世界恢复原貌。

---

## Phase 4：程序化脚本、色卡材质与建筑规则校验（按能力域展开）
- **状态**：`[x] 已完成`
- **目标**：引入 `domain_describe` / `domain_call` 按需展开高级能力域，提供沙箱建房脚本、跨 Mod 色卡/OKLab 渐变、方块家族、生存清单与无头建筑规则校验。
- **范围**：
  - 安全沙箱脚本引擎（支持循环、函数、曲线与实时地形查询 `groundY` / `isWater`），配合步数与时间限额防死循环。
  - 图层变换（平移/旋转/镜像含方向属性同步）与方块自动连接修正（楼梯转角、栅栏、石墙、玻璃板、双格门）。
  - 色卡与材质解析（OKLab 平滑渐变、方块家族 stair/slab/wall 查询、主题色卡预设、生存材料/潜影盒清单 `bill`）。
  - 无头建筑规则校验器（Architectural Linter）：检查悬空支撑、水面落基、门洞/楼梯净高与室内步行可达性，输出结构化错误与警告报告。
- **验收清单**：
  - [x] 单元测试覆盖脚本沙箱限额、方块连接规则、OKLab 渐变、方块家族、生存清单及支撑/动线校验。
  - [x] 外部 Agent 通过脚本与规则校验在斜坡地形上生成贴地建筑，无悬空且动线连通。

---

## Phase 5：3D 预览舞台与 MCP 离屏视觉评审
- **状态**：`[x] 已完成`
- **目标**：提供游戏内交互式 3D 建筑预览，并允许外部多模态 Agent 拉取多角度离屏截图自我评审与迭代。
- **范围**：
  - 纯 Java 离屏 3D 光栅渲染器（透视正确 UV 采样、Z-Buffer、邻面剔除、两遍不透明/半透明光栅化、方向光照、AO 阴影、楼梯/半砖/墙/栅栏/门/玻璃板/吊灯子几何，支持原版/资源包实时贴图采样 `VanillaBlockTextureProvider`、生物群系草/叶染色、涂装/白模/差异模式与低饱和地形上下文）。
  - 游戏内交互式 3D 预览舞台（`/aedix preview`：轨道旋转、右键平移、滚轮缩放、预设机位、Y 轴层切片、涂装/白模/差异切换、地形与未提交预览开关、独立居中状态栏、动态纹理安全释放无 GL 泄漏）。
  - 新增顶层 MCP Tool：`capture_preview`（支持单机位自定义或 2–4 机位带标签拼图，返回标准 MCP `image/png` Base64 内容块与元数据，可选落盘保存 PNG）。
- **非目标**：不实现游戏内 AI 聊天输入框（保留 `AedixService` 扩展口即可）。
- **验收清单**：
  - [x] 游戏内打开 `/aedix preview` 预览页操作流畅，原版材质贴图清晰、Y 切片与差异视图显示准确，退出后无 OpenGL 状态泄漏。
  - [x] 外部多模态 MCP 客户端调用 `capture_preview` 能清晰看到建筑多角度原版材质截图并据此迭代修改。
