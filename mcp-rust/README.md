# mcBridge Rust

从仓库根目录构建。本地应用和 MCP 转发服务使用同一个可执行文件，HTML、CSS 和 JavaScript 已嵌入其中。

```powershell
cargo build --locked --release --manifest-path mcp-rust/Cargo.toml
.\mcp-rust\target\release\mcbridge.exe serve
```

浏览器打开 `http://127.0.0.1:25600/`，MCP 客户端使用 `http://127.0.0.1:25600/mcp`。原有 stdio 配置可把启动命令换为 `mcbridge.exe stdio`。若需要让 stdio 会话也读取工厂缓存，先独立启动 `serve`。两种入口沿用 `MCPFABRIC_URL`、`MCPFABRIC_TOKEN`、`MCPFABRIC_DISCOVERY`、`MCPFABRIC_HTTP_PORT`、`MCPFABRIC_TOOLSETS` 和配方实验开关。

## 本地采集

守护进程会读取 Java Mod 当前授权的区域监控。也可以用 `MCBRIDGE_MONITOR_CONFIG` 指向本地 JSON，添加明确要采样的设备位置和已有计量器 ID。默认配置路径为 `~/.mcpfabric/mcbridge-monitor.json`，指定 `MCPFABRIC_DATA_DIR` 时以该目录为准。

```json
{
  "interval_seconds": 5,
  "points": [{ "label": "黄铜 Mixer", "dimension": "minecraft:overworld", "x": 50, "y": 99, "z": 0 }],
  "meters": []
}
```

Web API 与 MCP 的 `factory_overview`、`factory_history` 共用守护进程数据。历史只保存有限的本地数值样本，读取受当前游戏连接和采集范围约束。应力和容量来自 Create 缓存的网络数据，库存来自 Java Mod 的库存视图。流量仅在配置计量器且连续采样有效后显示，含义是该计量器观测边界的件数/分钟。拓扑边来自 Java 读数中的动力源坐标或已观测的 Depot → 漏斗计量边界。

## Agent 运行时

运行只需 `mcbridge.exe` 和已安装的 Java Mod。Agent 记忆、目标、地图、任务、脚本、技能和 MCP App 都由同一个可执行文件提供。Agent 沿用 `~/.mcpfabric/agent.db` 和其中的每世界记录，可通过 `MCPFABRIC_DATA_DIR` 更换位置、通过 `MCPFABRIC_WORLD` 指定世界 ID。HTTP 会话共享数据库和游戏控制权，每个任务归发起它的会话管理。Agent MCP App 和独立工厂监控网页各自保留原有入口。

开发构建需要 Rust >= 1.85（`Cargo.toml` 使用 `edition = "2024"`）和目标平台的 C 编译工具链（CI 使用 `x86_64-pc-windows-msvc`；Windows GNU 目标使用 MinGW-w64 GCC 和 binutils 为可执行文件静态构建 SQLite 和 QuickJS，且产物需在仅保留 `System32` 的 `PATH` 下独立运行而不依赖外部 MinGW DLL）。Node.js 只用于从保留的 TypeScript 源码检查工具定义、运行兼容性测试以及执行 RC 打包脚本。

```powershell
npm --prefix mcp-server run typecheck
npm --prefix mcp-server test
node mcp-rust/scripts/export-catalogue.mjs --check
cargo test --locked --manifest-path mcp-rust/Cargo.toml
cargo build --locked --release --manifest-path mcp-rust/Cargo.toml
node mcp-rust/scripts/test-parity.mjs mcp-rust/target/release/mcbridge.exe
node mcp-rust/scripts/test-agent.mjs mcp-rust/target/release/mcbridge.exe
node mcp-rust/scripts/test-session.mjs mcp-rust/target/release/mcbridge.exe
node mcp-rust/scripts/test-daemon.mjs mcp-rust/target/release/mcbridge.exe
node --check scripts/package-rust-rc.mjs
node scripts/package-rust-rc.mjs --require-clean
node scripts/package-rust-rc.mjs --verify release-assets-rust --require-clean
```
