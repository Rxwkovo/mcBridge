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

## 迁移范围

Java RPC 工具、stdio、Streamable HTTP、监督会话、截图以及原生 Claude Code 游戏事件通道由 Rust 提供。启动 Rust 核心、工厂监控和网页无需 Node.js。旧 Agent 内存、目标、地图及运行任务、脚本沙箱、技能和 Agent MCP App 仍通过可选的 TypeScript 兼容进程提供。需要这些工具时，将 `MCBRIDGE_LEGACY_ENTRY` 指向现有 `mcp-server/dist/index.js`，并确保 Node.js 可用。HTTP 模式下同一时刻只允许一个会话使用兼容 Agent 运行时。

通过以下命令复用 TypeScript 现有契约验证代理行为，以及独立验证监控服务。

```powershell
npm --prefix mcp-server run build
node mcp-rust/scripts/export-catalogue.mjs --check
node mcp-rust/scripts/test-parity.mjs mcp-rust/target/release/mcbridge.exe
node mcp-rust/scripts/test-daemon.mjs mcp-rust/target/release/mcbridge.exe
```
