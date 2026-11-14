# 隔离实验夹具

这些 Java 文件只可放入一次性隔离测试工程，不能加入正式 Mod 的源码集或发行 JAR。`ProbeFixture` 会在测试世界放置方块、设置设备储量、强制加载并卸载测试区块；故障注入会仅在测试 JVM 内撤销只读 Token。不要对现有整合包或重要存档运行。

本机可复现环境为 `integration-test/v11a-hardening/`：其 `project/` 是从 v1.0 基线导出的隔离副本，实验源码在该副本注册；`server/` 是独立配置、单独世界、回环绑定的测试服务器。脚本在 `scripts/v11a-hardening/`，放入该隔离目录后运行。`sync-source.mjs` 只复制工作区内指定的正式源码至隔离工程，并在隔离入口注册夹具。运行前须自行准备 Java 21、NeoForge 21.1.248、相应测试模组及独立配置，确认 EULA；不得将实际 Token 写入仓库。

在已准备好的 PoC 隔离工程中，将本目录 `experiment/*.java` 复制到 `project/src/main/java/dev/mcpfabric/experiment/`，将 `neoforge/ProbeHardeningFixture.java` 复制到 `project/src/main/java/dev/mcpfabric/neoforge/`，再运行隔离目录内的 `node sync-source.mjs`。该同步动作只写隔离副本，不修改主源码。保留 PoC 工程的测试运行时类路径设置。测试服务器及其世界必须与生产实例分开。

构建隔离工程后运行 `node run-isolated.mjs --enable-hardening-rpc`，启动期间并行运行 `node verify-rpc-live.mjs`；分别用 `--revoke`、`--delay-unload` 配合相应 `verify-*-live.mjs`，或直接测试连接租约。`--long` 执行 12,000 Tick 四阶段对照。`verify-result.mjs` 对正常夹具结果做断言，`analyse-perf.mjs <结果文件>` 输出统计。每次运行产生单独世界及结果目录，运行脚本拒绝非回环地址与端口冲突。

这些脚本依赖本项目已有的 PoC 隔离启动环境和 Gradle 缓存；它们不是通用的整合包下载或安装程序。
