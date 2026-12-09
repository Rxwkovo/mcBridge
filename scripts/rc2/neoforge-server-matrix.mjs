import assert from "node:assert/strict";
import { mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import {
  NEOFORGE_NODES,
  RUNS_DIR,
  callMcpTool,
  ensurePortFree,
  ensureServerInstalled,
  extractJarInputArgs,
  loadNodeMeta,
  prepareIsolatedModsAndConfig,
  resolveJavaExecutable,
  runTimestampId,
  startNeoForgeServer,
  stopNeoForgeServer,
  verifyBridgeHttpAuth,
  withMcpClient,
} from "./neoforge-common.mjs";
import { randomBytes } from "node:crypto";

function parseArgs(argv) {
  const { remaining, jarOpts } = extractJarInputArgs(argv);
  const opts = { nodes: [...NEOFORGE_NODES], jarOpts };
  for (let i = 0; i < remaining.length; i++) {
    if (remaining[i] === "--nodes") {
      const val = remaining[++i];
      if (!val) throw new Error("Expected comma-separated node list after --nodes");
      opts.nodes = val.split(",").map(s => s.trim()).filter(Boolean);
    } else {
      throw new Error(`Unknown argument: ${remaining[i]}`);
    }
  }
  return opts;
}

async function verifyNode(node, index, runDir, jarOpts) {
  const nodeMeta = await loadNodeMeta(node, jarOpts);
  const javaExe = await resolveJavaExecutable(nodeMeta.javaMajor);
  const gamePort = 25900 + index * 2;
  const bridgePort = 25901 + index * 2;
  await ensurePortFree(gamePort);
  await ensurePortFree(bridgePort);

  const installInfo = await ensureServerInstalled(nodeMeta, javaExe);
  const levelName = `rc2-${node}-${runTimestampId()}`;
  const token = randomBytes(24).toString("hex");
  const readToken = randomBytes(24).toString("hex");
  const modPrep = await prepareIsolatedModsAndConfig(installInfo.serverDir, nodeMeta, {
    gamePort,
    bridgePort,
    levelName,
    token,
    readToken,
  });

  const bridgeUrl = `http://127.0.0.1:${bridgePort}`;
  const nodeReport = {
    node,
    category: "basic_bridge_no_create",
    minecraftVersion: nodeMeta.minecraftVersion,
    neoforgeVersion: nodeMeta.neoforgeVersion,
    javaMajor: nodeMeta.javaMajor,
    javaExe,
    gamePort,
    bridgePort,
    jarPath: nodeMeta.jarPath,
    jarSha256: modPrep.bridgeJarSha256,
    installerSha256: installInfo.installerSha256,
    levelName,
    passed: false,
  };

  let handle;
  try {
    const t0 = performance.now();
    handle = await startNeoForgeServer(installInfo.serverDir, nodeMeta, javaExe);
    nodeReport.startupMs = Math.round(performance.now() - t0);

    // 1.21.9+ removed persistent spawn chunks when 0 players are online; force-load the spawn chunk
    // via server console so read-only world tools can inspect a genuinely loaded chunk.
    handle.child.stdin.write("forceload add 0 0\n");
    await new Promise(resolveDelay => setTimeout(resolveDelay, 600));

    nodeReport.httpAuth = await verifyBridgeHttpAuth(bridgeUrl, token, readToken);

    nodeReport.mcp = await withMcpClient(bridgeUrl, readToken, async client => {
      const status = await callMcpTool(client, "get_status");
      assert.equal(status.mod, "mcpfabric");
      assert.equal(status.loader, "neoforge");
      assert.equal(status.minecraftVersion, nodeMeta.minecraftVersion);
      assert.equal(status.side, "dedicated_server");
      assert.equal(status.serverPresent, true);
      assert.equal(status.accessMode, "READ_ONLY");
      assert.equal(status.adminEnabled, false);

      const caps = await callMcpTool(client, "list_capabilities");
      assert.equal(caps.groups?.info, true);
      assert.equal(caps.groups?.world_read, true);
      assert.equal(caps.groups?.registry_read, true);
      assert.equal(caps.groups?.world_write, false);
      assert.equal(caps.groups?.command, false);

      const envCaps = await callMcpTool(client, "get_environment_capabilities");
      assert.equal(envCaps.loader, "neoforge");
      assert.equal(envCaps.minecraftVersion, nodeMeta.minecraftVersion);
      assert.equal(envCaps.create?.status, "create_not_loaded");
      assert.equal(envCaps.create?.meterBoundary, "unsupported");
      assert.equal(envCaps.serverPolicy?.worldWriteEnabled, false);

      const dims = await callMcpTool(client, "list_dimensions");
      assert.ok(Array.isArray(dims.dimensions) && dims.dimensions.includes("minecraft:overworld"));

      const timeWeather = await callMcpTool(client, "get_time_and_weather");
      assert.equal(typeof timeWeather.gameTime, "number");

      const entitiesRaw = await callMcpTool(client, "query_entities", { radius: 16 });
      assert.equal(entitiesRaw.untrusted, true);
      const entities = entitiesRaw.data;
      assert.equal(entities.dimension, "minecraft:overworld");
      // Target the force-loaded chunk (0, 0) in the flat world (bedrock -64, dirt -63..-62, grass -61).
      const sx = 0;
      const sy = -61;
      const sz = 0;

      const block = await callMcpTool(client, "get_block", { x: sx, y: sy, z: sz });
      assert.equal(typeof block.id, "string");

      const noEntity = await callMcpTool(client, "inspect_block_entity", { x: sx, y: sy, z: sz });
      assert.equal(noEntity.status, "no_block_entity");

      const region = await callMcpTool(client, "get_blocks_region", {
        from: { x: sx - 2, y: sy - 3, z: sz - 2 },
        to: { x: sx + 2, y: sy + 1, z: sz + 2 },
        includeAir: false,
      });
      assert.ok(region.count > 0);

      const found = await callMcpTool(client, "find_blocks", {
        center: { x: sx, y: sy, z: sz },
        radius: 4,
        blockIds: ["minecraft:bedrock", "minecraft:grass_block"],
      });
      assert.ok(found.totalFound > 0);

      const rayRaw = await callMcpTool(client, "raycast", {
        origin: { x: sx + 0.5, y: sy + 3, z: sz + 0.5 },
        direction: { x: 0, y: -1, z: 0 },
        maxDistance: 10,
      });
      assert.equal(rayRaw.untrusted, true);
      const ray = rayRaw.data;
      assert.equal(ray.hitType, "block");

      const regBlocks = await callMcpTool(client, "list_registered_blocks", {
        modId: "minecraft",
        search: "chest",
        limit: 10,
      });
      assert.ok(regBlocks.blocks?.some(b => b.id === "minecraft:chest"));

      const catalog = await callMcpTool(client, "get_runtime_catalog", {
        kind: "data_packs",
        limit: 20,
      });
      assert.equal(catalog.status, "ok");

      const recipe = await callMcpTool(client, "inspect_active_recipe", {
        recipeId: "minecraft:crafting_table",
        inputItem: "minecraft:oak_planks",
      });
      assert.equal(recipe.recipeId, "minecraft:crafting_table");

      const players = await callMcpTool(client, "list_players");
      assert.equal(players.count, 0);

      const createKinetic = await callMcpTool(client, "inspect_create_kinetic", { x: sx, y: sy, z: sz });
      assert.equal(createKinetic.status, "create_not_loaded");

      const createNetwork = await callMcpTool(client, "get_create_network_summary", { x: sx, y: sy, z: sz });
      assert.equal(createNetwork.status, "create_not_loaded");

      const createMoving = await callMcpTool(client, "list_moving_structures", { x: sx, y: sy, z: sz, radius: 8 });
      assert.equal(createMoving.status, "create_not_loaded");

      return {
        status,
        caps,
        envCapsSummary: {
          loader: envCaps.loader,
          loaderVersion: envCaps.loaderVersion,
          minecraftVersion: envCaps.minecraftVersion,
          bridgeVersion: envCaps.bridgeVersion,
          create: envCaps.create,
          serverPolicy: envCaps.serverPolicy,
        },
        blockIdAt0_m61_0: block.id,
        regionCount: region.count,
        foundTotal: found.totalFound,
        rayHit: ray.block?.id,
        recipeResult: recipe.displayResult,
        createDowngrade: {
          kinetic: createKinetic.status,
          network: createNetwork.status,
          moving: createMoving.status,
        },
      };
    });

    const stopRes = await stopNeoForgeServer(handle);
    nodeReport.stop = stopRes;
    nodeReport.passed = true;
  } catch (err) {
    nodeReport.error = err instanceof Error ? err.stack || err.message : String(err);
    if (handle) {
      try {
        await stopNeoForgeServer(handle, 10_000);
      } catch {
        handle.child.kill("SIGKILL");
      }
    }
  } finally {
    if (handle) {
      await writeFile(join(runDir, `${node}.server.log`), handle.getLog(), "utf8");
    }
    await writeFile(join(runDir, `${node}.report.json`), JSON.stringify(nodeReport, null, 2) + "\n", "utf8");
  }
  return nodeReport;
}

const opts = parseArgs(process.argv.slice(2));
const runId = runTimestampId();
const runDir = join(RUNS_DIR, `matrix-${runId}`);
await mkdir(runDir, { recursive: true });

const results = [];
for (let i = 0; i < opts.nodes.length; i++) {
  const node = opts.nodes[i];
  console.log(`[rc2-matrix] (${i + 1}/${opts.nodes.length}) Testing ${node}...`);
  const r = await verifyNode(node, i, runDir, opts.jarOpts);
  results.push(r);
  console.log(`[rc2-matrix] ${node}: ${r.passed ? "PASS" : "FAIL"} (${r.jarSha256.slice(0, 12)})`);
}

const summary = {
  runId,
  runDir,
  total: results.length,
  passed: results.filter(r => r.passed).length,
  failed: results.filter(r => !r.passed).length,
  results: results.map(r => ({
    node: r.node,
    minecraftVersion: r.minecraftVersion,
    neoforgeVersion: r.neoforgeVersion,
    javaMajor: r.javaMajor,
    passed: r.passed,
    jarSha256: r.jarSha256,
    startupMs: r.startupMs ?? null,
    error: r.error ?? null,
  })),
};
await writeFile(join(runDir, "summary.json"), JSON.stringify(summary, null, 2) + "\n", "utf8");
console.log(JSON.stringify(summary, null, 2));
if (summary.failed > 0) process.exitCode = 1;
