# mcBridge 使用指南

[English](https://github.com/Rxwkovo/mcBridge/blob/main/README.md) · 简体中文

mcBridge 把 Minecraft 接到本机的 MCP 客户端。你可以用它查看游戏和工厂状态，监控 Create 动力网络、设备库存与生产记录。它由 **Rust Core** 和 **Java Mod** 两部分组成。

## 下载 `1.2.0`

| 文件 | 适用环境 |
| --- | --- |
| `mcbridge-1.2.0-windows-x86_64.zip` | Windows x64 的 Rust Core，解压后运行 `mcbridge.exe` |
| `mechagent-bridge-fabric-1.2.0+mc1.21.1.jar` | Minecraft Java 版 1.21.1、Fabric Loader、Fabric API、Java 21 |
| `mechagent-bridge-neoforge-1.2.0+mc1.21.1.jar` | Minecraft Java 版 1.21.1、NeoForge、Java 21 |

上表以 1.21.1 为例。基础桥接提供 14 个 Fabric 和 13 个 NeoForge 构建。请在 `RELEASE-INFO.json` 中核对游戏、加载器和 Java 版本，再到 GitHub 发布页下载一个 Core ZIP 和与你的加载器匹配的一个 JAR。用随包的 `SHA256SUMS.txt` 核对所下载文件的校验值。 [下载页](https://github.com/Rxwkovo/mcBridge/releases/tag/v1.2.0)

## 安装与连接

1. 关闭 Minecraft，备份存档，把对应的 JAR 放进该游戏实例的 `mods` 文件夹。如果已装旧版 mcBridge 或 MCP Fabric，先把旧 JAR 移出该实例。它们使用相同的 `mcpfabric` Mod ID。
2. 启动 Minecraft 并进入世界。只读观察时，在该实例的 `config/mcpfabric.config.json` 中保持 `host` 为 `127.0.0.1`、`requireAuth` 为 `true`、`accessMode` 为 `READ_ONLY`。
3. 解压 Core ZIP，在解压目录中打开 PowerShell，启动本机监控服务。运行 Core 无需安装 Node.js。

   ```powershell
   .\mcbridge.exe serve
   ```

4. 打开浏览器查看工厂监控。MCP 客户端可使用同一服务的 HTTP 地址 `http://127.0.0.1:25600/mcp`。 [打开本机监控台](http://127.0.0.1:25600/)
5. 如使用 stdio，在 MCP 客户端中把启动程序设置为 `mcbridge.exe` 的绝对路径，参数填 `stdio`。连接后先调用 `get_status`。需要查询后台工厂缓存时，同时保持 `serve` 运行。

如果 Core 没自动找到游戏，给启动 Core 的进程设置 `MCPFABRIC_URL` 和 `MCPFABRIC_TOKEN`。前者是 Java Mod 的地址，默认 `http://127.0.0.1:25599`，后者填该实例的 `readToken`。令牌留在本机环境变量中。 [Core 配置说明](https://github.com/Rxwkovo/mcBridge/blob/main/mcp-rust/README.md)

## 适配范围

- **已实机验证**：Minecraft 1.21.1 的 Fabric 和 NeoForge，覆盖隔离服务端、图形客户端切换世界与正常退出。
- **Create**：NeoForge 1.21.1 下，配方解码分别实机验证了 Create 6.0.5、6.0.6、6.0.7 和 6.0.10。原生加工与物流观测的实机范围是 NeoForge 21.1.248 + Create 6.0.10。相关实验功能默认关闭。
- **工厂观测**：可查询监控区域、设备、动力网络和历史样本。只有配置计量器并取得有效连续采样后，才显示该计量边界的件数/分钟。
- **Factory Planner v0**：按配方生成候选用料和工序。机器数量、布置和持续产能需要单独验证。
- **Sable / Create: Aeronautics（v1.2 实验功能）**：仅支持 NeoForge 1.21.1（已实机验证 `NeoForge 21.1.248 + Sable 2.0.5 + Create 6.0.10 + Aeronautics/Simulated 1.3.2`，并与 `Sable 2.0.4 + Aeronautics/Simulated 1.3.3` 完成握手校验），默认关闭。开启 `-Dmechagent.experimentalAeroTelemetry=true` 与 `MECHAGENT_EXPERIMENTAL_AERO=true` 后可进行只读气动/刚体遥测（含热气球与力组采样），并在 Rust Core 中使用净室 6-DoF 仿真、配平与布局优化工具；额外开启 `-Dmechagent.experimentalAeroTestPrimitives=true`、`MECHAGENT_EXPERIMENTAL_AERO_TEST=true` 与 `ADMIN` 授权工作区后，方可在隔离试飞区执行子世界组装、归零、冲量及燃烧器/蒸汽口/创意马达/拉杆驱动测试。

## 排障

- **Mod 加载失败**：检查 Minecraft 版本、加载器、Java 版本和 `mods` 里是否有重复的 Mod。
- **网页打开但显示离线**：确认已进入游戏或隔离服务端已启动，再核对 Java Mod 的端口和令牌。网页端口 `25600` 与 Mod 默认端口 `25599` 分别用于两个服务。
- **有设备但没有流量**：检查监控区域、计量器是否配置，以及是否已经连续采样。

[项目源码](https://github.com/Rxwkovo/mcBridge) · [工作区权限设置](https://github.com/Rxwkovo/mcBridge/blob/main/docs/MECHAGENT-SETUP.md) · [MIT 许可证](https://github.com/Rxwkovo/mcBridge/blob/main/LICENSE)
