import fs from 'node:fs';
const root='../..', dest='project/';
for(const dir of ['src/main/java/dev/mcpfabric/compatibility','src/test/java/dev/mcpfabric/compatibility'])fs.cpSync(`${root}/${dir}`,dest+dir,{recursive:true});
for(const f of ['src/main/java/dev/mcpfabric/McpFabric.java','src/main/java/dev/mcpfabric/config/McpConfig.java','src/main/java/dev/mcpfabric/bridge/HttpBridgeServer.java','src/main/java/dev/mcpfabric/bridge/RpcContext.java','src/main/java/dev/mcpfabric/bridge/RpcRouter.java','src/main/java/dev/mcpfabric/bridge/ReadAccess.java','src/main/java/dev/mcpfabric/bridge/RequestPrincipal.java','src/test/java/dev/mcpfabric/bridge/RequestPrincipalTest.java'])fs.copyFileSync(`${root}/${f}`,dest+f);
for(const f of ['ProbeGate.java','ProbeHandlers.java','ProbeJob.java','ProbeService.java','ProbeSnapshot.java','UniversalCapabilityProbe.java'])fs.copyFileSync(`${root}/src/main/java/dev/mcpfabric/neoforge/${f}`,`${dest}src/main/java/dev/mcpfabric/neoforge/${f}`);
let s=fs.readFileSync(`${root}/src/main/java/dev/mcpfabric/neoforge/NeoForgeEntrypoint.java`,'utf8').replace('McpFabric.init(new NeoForgePlatform(container, dist));','McpFabric.init(new NeoForgePlatform(container, dist));\n        dev.mcpfabric.experiment.ProbeFixture.register(modBus);');
fs.writeFileSync(`${dest}src/main/java/dev/mcpfabric/neoforge/NeoForgeEntrypoint.java`,s);
console.log('Copied working source into isolated fixture project; no worlds copied.');
