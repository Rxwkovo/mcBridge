import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { randomBytes } from "node:crypto";
import { existsSync } from "node:fs";
import { copyFile, mkdir, readdir, readFile, rm, writeFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { promisify } from "node:util";
import {
  NEOFORGE_NODES,
  REPO_ROOT,
  RUNS_DIR,
  callMcpTool,
  ensurePortFree,
  ensureServerInstalled,
  extractJarInputArgs,
  loadNodeMeta,
  prepareIsolatedModsAndConfig,
  resolveJavaExecutable,
  runTimestampId,
  sha256File,
  startNeoForgeServer,
  stopNeoForgeServer,
  withMcpClient,
} from "./neoforge-common.mjs";

const execFileAsync = promisify(execFile);

const DEFAULT_BOUNDARY_NODES = [
  "1.21.1-neoforge",
  "1.21.8-neoforge",
  "1.21.9-neoforge",
  "1.21.10-neoforge",
  "1.21.11-neoforge",
  "26.1.2-neoforge",
  "26.2-neoforge",
  "26.3-neoforge",
];

function usesTransferApi(minecraftVersion) {
  const parts = minecraftVersion.split(".").map(Number);
  if (parts[0] >= 26) return true;
  if (parts[0] === 1 && parts[1] === 21) return (parts[2] ?? 0) >= 9;
  return parts[0] > 1 || (parts[0] === 1 && parts[1] > 21);
}

function parseArgs(argv) {
  const { remaining, jarOpts } = extractJarInputArgs(argv);
  const opts = { nodes: [...DEFAULT_BOUNDARY_NODES], jarOpts };
  for (let i = 0; i < remaining.length; i++) {
    if (remaining[i] === "--all") {
      opts.nodes = [...NEOFORGE_NODES];
    } else if (remaining[i] === "--nodes") {
      const val = remaining[++i];
      if (!val) throw new Error("Expected comma-separated node list after --nodes");
      opts.nodes = val.split(",").map(s => s.trim()).filter(Boolean);
    } else {
      throw new Error(`Unknown argument: ${remaining[i]}`);
    }
  }
  return opts;
}

async function collectJarsRecursive(dir) {
  if (!existsSync(dir)) return [];
  const out = [];
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) out.push(...(await collectJarsRecursive(full)));
    else if (entry.name.endsWith(".jar")) out.push(full);
  }
  return out;
}

async function buildFixtureJar(serverDir, nodeMeta, javaExe, runDir) {
  const isNewTransfer = usesTransferApi(nodeMeta.minecraftVersion);
  const sourceFile = join(
    REPO_ROOT,
    "scripts",
    "rc2",
    "fixture",
    isNewTransfer ? "TransferFixtureNew.java" : "TransferFixtureLegacy.java"
  );
  const tomlFile = join(REPO_ROOT, "scripts", "rc2", "fixture", "neoforge.mods.toml");

  const winArgsPath = join(
    serverDir,
    "libraries",
    "net",
    "neoforged",
    "neoforge",
    nodeMeta.neoforgeVersion,
    "win_args.txt"
  );
  const winArgsLines = (await readFile(winArgsPath, "utf8")).split(/\r?\n/);
  let rawCp = null;
  const cpIdx = winArgsLines.indexOf("-classpath");
  if (cpIdx >= 0 && cpIdx + 1 < winArgsLines.length) {
    rawCp = winArgsLines[cpIdx + 1];
  } else {
    const legacyLine = winArgsLines.find(line => line.startsWith("-DlegacyClassPath="));
    if (legacyLine) rawCp = legacyLine.slice("-DlegacyClassPath=".length);
  }
  assert.ok(rawCp, `Missing -classpath or -DlegacyClassPath= in ${winArgsPath}`);
  const classpathEntries = rawCp
    .split(";")
    .map(p => join(serverDir, p))
    .filter(existsSync);

  for (const extraDir of [
    join(serverDir, "libraries", "net", "neoforged", "neoforge", nodeMeta.neoforgeVersion),
    join(serverDir, "libraries", "net", "neoforged", "minecraft-server-patched", nodeMeta.neoforgeVersion),
    join(serverDir, "libraries", "net", "minecraft", "server"),
  ]) {
    for (const jar of await collectJarsRecursive(extraDir)) {
      if (jar.endsWith("-sources.jar")) continue;
      classpathEntries.push(jar);
    }
  }

  const stageDir = join(runDir, `${nodeMeta.node}-fixture-classes`);
  await rm(stageDir, { recursive: true, force: true });
  await mkdir(join(stageDir, "META-INF"), { recursive: true });
  await copyFile(tomlFile, join(stageDir, "META-INF", "neoforge.mods.toml"));

  const binDir = dirname(javaExe);
  const javacExe = join(binDir, "javac.exe");
  const jarExe = join(binDir, "jar.exe");
  assert.ok(existsSync(javacExe), `Missing javac.exe at ${javacExe}`);
  assert.ok(existsSync(jarExe), `Missing jar.exe at ${jarExe}`);

  await execFileAsync(
    javacExe,
    ["-proc:none", "-encoding", "UTF-8", "-classpath", classpathEntries.join(";"), "-d", stageDir, sourceFile],
    { windowsHide: true, maxBuffer: 8 * 1024 * 1024 }
  );

  const fixtureJar = join(runDir, `${nodeMeta.node}-transfer-fixture.jar`);
  await execFileAsync(jarExe, ["--create", "--file", fixtureJar, "-C", stageDir, "."], {
    windowsHide: true,
    maxBuffer: 8 * 1024 * 1024,
  });

  return {
    fixtureJar,
    fixtureSha256: await sha256File(fixtureJar),
    apiMode: isNewTransfer ? "neoforge_transfer_api_>=1.21.9" : "neoforge_legacy_handlers_<1.21.9",
  };
}

async function verifyTransferNode(node, index, runDir, jarOpts) {
  const nodeMeta = await loadNodeMeta(node, jarOpts);
  const javaExe = await resolveJavaExecutable(nodeMeta.javaMajor);
  const gamePort = 25940 + index * 2;
  const bridgePort = 25941 + index * 2;
  await ensurePortFree(gamePort);
  await ensurePortFree(bridgePort);

  const installInfo = await ensureServerInstalled(nodeMeta, javaExe);
  const fixtureBuild = await buildFixtureJar(installInfo.serverDir, nodeMeta, javaExe, runDir);

  const levelName = `rc2-xfer-${node}-${runTimestampId()}`;
  const token = randomBytes(24).toString("hex");
  const readToken = randomBytes(24).toString("hex");
  const modPrep = await prepareIsolatedModsAndConfig(installInfo.serverDir, nodeMeta, {
    gamePort,
    bridgePort,
    levelName,
    token,
    readToken,
    extraJars: [fixtureBuild.fixtureJar],
  });

  const bridgeUrl = `http://127.0.0.1:${bridgePort}`;
  const report = {
    node,
    category: "transfer_api_capability_fixture",
    apiMode: fixtureBuild.apiMode,
    minecraftVersion: nodeMeta.minecraftVersion,
    neoforgeVersion: nodeMeta.neoforgeVersion,
    javaMajor: nodeMeta.javaMajor,
    jarSha256: modPrep.bridgeJarSha256,
    fixtureJarSha256: fixtureBuild.fixtureSha256,
    passed: false,
  };

  let handle;
  try {
    handle = await startNeoForgeServer(installInfo.serverDir, nodeMeta, javaExe);
    handle.child.stdin.write("forceload add 0 0\n");
    await new Promise(r => setTimeout(r, 600));

    report.observations = await withMcpClient(bridgeUrl, readToken, async client => {
      const env = await callMcpTool(client, "get_environment_capabilities");
      assert.equal(env.loadedMods?.mechagent_rc2_transfer_fixture, "1.0.0");

      const chest = await callMcpTool(client, "inspect_block_entity", { x: 4, y: -60, z: 4 });
      assert.equal(chest.status, "available");
      assert.equal(chest.id, "minecraft:chest");
      assert.equal(chest.capabilities?.items?.status, "available");
      assert.equal(chest.capabilities?.items?.slots, 27);
      const chestItems = chest.capabilities.items.contents;
      assert.deepEqual(chestItems, [
        { slot: 0, id: "minecraft:iron_ingot", count: 5 },
        { slot: 2, id: "minecraft:diamond", count: 3 },
      ]);
      assert.equal(chest.capabilities?.fluids?.status, "unavailable");
      assert.equal(chest.capabilities?.energy?.status, "unavailable");

      const barrel = await callMcpTool(client, "inspect_block_entity", { x: 6, y: -60, z: 4 });
      assert.equal(barrel.status, "available");
      assert.equal(barrel.id, "minecraft:barrel");
      assert.equal(barrel.capabilities?.items?.status, "available");
      assert.equal(barrel.capabilities?.items?.slots, 27);
      assert.deepEqual(barrel.capabilities.items.contents, [
        { slot: 0, id: "minecraft:oak_planks", count: 12 },
      ]);
      assert.equal(barrel.capabilities?.fluids?.status, "available");
      assert.equal(barrel.capabilities?.fluids?.tanks, 2);
      assert.deepEqual(barrel.capabilities.fluids.contents, [
        { tank: 0, fluid: "minecraft:water", amount: 1250, capacity: 4000 },
        { tank: 1, fluid: "minecraft:empty", amount: 0, capacity: 4000 },
      ]);
      assert.equal(barrel.capabilities?.energy?.status, "available");
      assert.equal(barrel.capabilities?.energy?.stored, 1500);
      assert.equal(barrel.capabilities?.energy?.capacity, 10000);
      assert.equal(barrel.capabilities?.energy?.unit, "FE");

      return { chest, barrel };
    });

    report.stop = await stopNeoForgeServer(handle);
    report.passed = true;
  } catch (err) {
    report.error = err instanceof Error ? err.stack || err.message : String(err);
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
    await writeFile(join(runDir, `${node}.transfer.json`), JSON.stringify(report, null, 2) + "\n", "utf8");
  }
  return report;
}

const opts = parseArgs(process.argv.slice(2));
const runId = runTimestampId();
const runDir = join(RUNS_DIR, `transfer-${runId}`);
await mkdir(runDir, { recursive: true });

const results = [];
for (let i = 0; i < opts.nodes.length; i++) {
  const node = opts.nodes[i];
  console.log(`[rc2-transfer] (${i + 1}/${opts.nodes.length}) Testing ${node}...`);
  const r = await verifyTransferNode(node, i, runDir, opts.jarOpts);
  results.push(r);
  console.log(`[rc2-transfer] ${node}: ${r.passed ? "PASS" : "FAIL"} (${r.apiMode})`);
}

const summary = {
  runId,
  runDir,
  total: results.length,
  passed: results.filter(r => r.passed).length,
  failed: results.filter(r => !r.passed).length,
  results: results.map(r => ({
    node: r.node,
    apiMode: r.apiMode,
    passed: r.passed,
    jarSha256: r.jarSha256,
    fixtureJarSha256: r.fixtureJarSha256,
    error: r.error ?? null,
  })),
};
await writeFile(join(runDir, "summary.json"), JSON.stringify(summary, null, 2) + "\n", "utf8");
console.log(JSON.stringify(summary, null, 2));
if (summary.failed > 0) process.exitCode = 1;
