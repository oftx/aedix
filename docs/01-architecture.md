# Aedix 架构设计文档

> **项目定位**：面向 **Minecraft 26.3（Fabric / Java 25）** 的纯客户端净室建筑协作模组，通过内嵌 **MCP Server** 让外部 AI Agent 感知地形、程序化设计体素建筑、预览评审并落盘建造。

## 1. 核心设计原则

1. **净室实现**：全部代码、协议、数据结构与脚本引擎从零独立设计实现，不复用外部项目代码。
2. **内核与入口解耦**：所有建筑业务通过统一的 `AedixService` 用例层暴露。当前仅接入 **MCP Server** 作为驱动；未来如需增加游戏内 AI 对话界面，只需新增前端驱动层调用同一套 `AedixService`，无需改动内核。
3. **客户端优先、服务端可插拔**：通过 `WorldReader` 与 `WorldBuilder` 抽象隔离世界读写。当前纯客户端阶段直读 `ClientLevel`，并通过 `.litematic` 导出或客户端指令队列落盘；未来扩展服务端时，仅需补充 `ServerLevel` 实现与网络同步层。
4. **可测性优先**：核心算法与协议层（`core`、`mcp`）尽量保持纯 Java、无 Minecraft 渲染依赖，确保脱离游戏即可运行 JUnit 5 单元测试。

## 2. 分层架构与依赖方向

```mermaid
graph TD
    subgraph Drivers["驱动与交互层"]
        MCP["aedix-mcp (内嵌 Streamable HTTP MCP Server)"]
        UI["aedix-client (选区 / 3D 预览 / 配置 / HUD)"]
        FUTURE_CHAT["(未来扩展) 游戏内 AI 对话前端"]
    end

    subgraph Core["领域内核层 (纯 Java，可无头单测)"]
        FACADE["AedixService (统一业务用例门面)"]
        SCENE["VoxelScene & LayerStack (体素场景 / Undo-Redo / Diff)"]
        PROC["ProceduralEngine (几何原语 / 沙箱脚本 / 方块连接)"]
        PALETTE["PaletteResolver (色卡与材质匹配)"]
        EXPORT["LitematicWriter (.litematic 编码器)"]
    end

    subgraph World["世界抽象层 (SPI)"]
        READER["WorldReader 接口"]
        BUILDER["WorldBuilder 接口"]
        CLIENT_IMPL["ClientWorldBridge (ClientLevel + 指令队列)"]
        SERVER_IMPL["(未来扩展) ServerWorldBridge (ServerLevel + 网络包)"]
    end

    MCP --> FACADE
    UI --> FACADE
    FUTURE_CHAT -.-> FACADE

    FACADE --> SCENE
    FACADE --> PROC
    FACADE --> PALETTE
    FACADE --> EXPORT
    FACADE --> READER
    FACADE --> BUILDER

    CLIENT_IMPL -.实现.-> READER
    CLIENT_IMPL -.实现.-> BUILDER
    SERVER_IMPL -.未来实现.-> READER
    SERVER_IMPL -.未来实现.-> BUILDER
```

### 依赖铁律
- `core` **禁止**依赖 `net.minecraft.client.*` 或任何 HTTP/MCP 框架类。
- `mcp` **禁止**直接操作 `ClientLevel` 或渲染管线，只能通过 `AedixService` 和主线程调度器交互。
- `client` 负责生命周期、渲染、按键、配置存储与 `ClientWorldBridge` 装配。

## 3. 七大功能模块划分

| 模块 | 所属层 | 核心职责 |
| :--- | :--- | :--- |
| **Site & Terrain** | `client` + `world` + `core` | 场地框选（选区工具/指令）、世界内 3D 线框高亮、地形高度图/水面/周边方块采样（自动过滤植被） |
| **Voxel Scene** | `core` | 分层体素存储、Undo/Redo 历史栈、与真实世界的 Diff 计算、方块邻接状态修正（墙/栅栏/玻璃板/楼梯） |
| **Procedural Engine** | `core` | 结构化几何图元（批量填充、空心箱体、柱体、屋顶等）与轻量沙箱脚本，避免 Agent 逐格调用 |
| **Palette & Matcher** | `core` + `client` | 语义/颜色/质感映射到本地真实方块，客户端资源包贴图采样，支持生存/全原版/整合包范围切换 |
| **MCP Gateway** | `mcp` | 本机 `127.0.0.1` Streamable HTTP MCP Server，提供 Tools/Resources、端口/Token 鉴权、请求日志 |
| **Execution & Export** | `core` + `world` | 标准 `.litematic` 投影导出；纯客户端限速指令建造队列（`/setblock` / `/fill`）与一键回滚 |
| **3D Preview & Capture** | `client` | 游戏内 3D 交互预览舞台（旋转/缩放/Y 切片/差异视图）与 MCP 触发的离屏多视角截图 |

## 4. 线程安全模型

MCP Server 运行在独立的异步线程池（Java 25 Virtual Threads），而 Minecraft 客户端世界与 OpenGL 渲染状态**只能在渲染主线程访问**：

1. **纯内存计算**（脚本执行、Diff 计算、`.litematic` 序列化）：在 MCP 工作线程完成，不阻塞游戏帧率。
2. **世界读取 / 离屏截图 / 指令下发**：通过 `MainThreadDispatcher` 封装 `CompletableFuture` 投递到 `Minecraft.getInstance().execute(...)`，强制附带超时时间（默认 10s）与取消检查。
3. **场景状态并发**：`AedixService` 对当前编辑会话采用串行写锁（同一时间仅允许一个写操作修改 `VoxelScene`），防止并发 Tool Call 破坏撤销栈。

## 5. 工作区目录规划

```text
aedix/                      # Minecraft 26.3 Fabric 模组工程
├── docs/                   # 架构、路线图、MCP 契约、ADR
├── scripts/
│   └── aedix_mcp_bridge.py # stdio <-> Streamable HTTP MCP 桥接脚本
├── gradle/
├── build.gradle
├── gradle.properties
└── src/
    ├── main/java/io/github/oftx/aedix/
    │   ├── core/           # 纯 Java 领域内核
    │   ├── world/          # WorldReader / WorldBuilder SPI
    │   ├── mcp/            # 内嵌 MCP Server 与工具映射
    │   └── client/         # Fabric 客户端入口、渲染、桥接实现
    ├── main/resources/
    └── test/java/io/github/oftx/aedix/
```
