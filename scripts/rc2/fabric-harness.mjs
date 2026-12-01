#!/usr/bin/env node
/**
 * Isolated real-runtime verification harness for all 14 configured Fabric nodes.
 *
 * Security & isolation invariants:
 * - Ports strictly in 25800..25899 (never 25600).
 * - Isolated user.home, java.io.tmpdir, working directory, config, logs, and tokens under --work-dir.
 * - Uses official Fabric server launcher + cached official Mojang server.jar + official Fabric API + built product JAR.
 * - Never prints or persists bearer tokens or worldIdKey in summary/report files.
 */
import assert from "node:assert/strict";
import { execFileSync, spawn, spawnSync } from "node:child_process";
import { createHash, randomUUID } from "node:crypto";
import {
  copyFileSync,
  existsSync,
  mkdirSync,
  readdirSync,
  readFileSync,
  rmSync,
  statSync,
  writeFileSync,
  createWriteStream,
} from "node:fs";
import net from "node:net";
import { homedir } from "node:os";
import { basename, join, resolve } from "node:path";
import { Client } from "../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/index.js";
import { StdioClientTransport } from "../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/stdio.js";

const FABRIC_NODES = [
  "1.21.1",
  "1.21.2",
  "1.21.3",
  "1.21.4",
  "1.21.5",
  "1.21.6",
  "1.21.7",
  "1.21.8",
  "1.21.9",
  "1.21.10",
  "1.21.11",
  "26.1.2",
  "26.2",
  "26.3",
];

const FABRIC_INSTALLER_VERSION = "1.1.2";
const PORT_MIN = 25800;
const PORT_MAX = 25899;

function parseArgs(argv) {
  const opts = {
    nodes: [...FABRIC_NODES],
    workDir: resolve(".test-tmp/rc2-fabric"),
    prepareOnly: false,
    acceptEula: false,
    timeoutMs: 180_000,
    shutdownTimeoutMs: 30_000,
    jarsDir: null,
    jarOverrides: new Map(),
    sha256File: null,
    modVersionOverride: null,
    onlyHashDiffers: false,
    baselineSummaryPath: null,
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--prepare-only") {
      opts.prepareOnly = true;
    } else if (arg === "--accept-eula") {
      opts.acceptEula = true;
    } else if (arg === "--all") {
      opts.nodes = [...FABRIC_NODES];
    } else if (arg === "--nodes") {
      const val = argv[++i];
      assert.ok(val, "Expected comma-separated node list after --nodes");
      opts.nodes = val.split(",").map((s) => s.trim()).filter(Boolean);
      for (const n of opts.nodes) {
        assert.ok(FABRIC_NODES.includes(n), `Unknown Fabric node: ${n}`);
      }
    } else if (arg === "--work-dir") {
      const val = argv[++i];
      assert.ok(val, "Expected path after --work-dir");
      opts.workDir = resolve(val);
    } else if (arg === "--jars-dir") {
      const val = argv[++i];
      assert.ok(val, "Expected directory path after --jars-dir");
      opts.jarsDir = resolve(val);
    } else if (arg === "--jar") {
      const val = argv[++i];
      assert.ok(val && val.includes("="), "Expected <node>=<jarPath> after --jar");
      const eq = val.indexOf("=");
      const node = val.slice(0, eq).trim();
      const jarPath = resolve(val.slice(eq + 1).trim());
      assert.ok(FABRIC_NODES.includes(node), `Unknown Fabric node in --jar: ${node}`);
      opts.jarOverrides.set(node, { path: jarPath });
    } else if (arg === "--jar-map") {
      const val = argv[++i];
      assert.ok(val, "Expected JSON path after --jar-map");
      const mapObj = JSON.parse(readFileSync(resolve(val), "utf8"));
      for (const [node, entry] of Object.entries(mapObj)) {
        assert.ok(FABRIC_NODES.includes(node), `Unknown Fabric node in --jar-map: ${node}`);
        if (typeof entry === "string") {
          opts.jarOverrides.set(node, { path: resolve(entry) });
        } else if (entry && typeof entry.path === "string") {
          opts.jarOverrides.set(node, {
            path: resolve(entry.path),
            expectedSha256: typeof entry.sha256 === "string" ? entry.sha256.toLowerCase() : undefined,
          });
        } else {
          throw new Error(`Invalid --jar-map entry for ${node}`);
        }
      }
    } else if (arg === "--sha256sums") {
      const val = argv[++i];
      assert.ok(val, "Expected path after --sha256sums");
      opts.sha256File = resolve(val);
    } else if (arg === "--mod-version") {
      const val = argv[++i];
      assert.ok(val, "Expected version string after --mod-version");
      opts.modVersionOverride = val;
    } else if (arg === "--only-hash-differs") {
      opts.onlyHashDiffers = true;
    } else if (arg === "--baseline-summary") {
      const val = argv[++i];
      assert.ok(val, "Expected path after --baseline-summary");
      opts.baselineSummaryPath = resolve(val);
    } else if (arg === "--timeout-ms") {
      opts.timeoutMs = Number(argv[++i]);
      assert.ok(Number.isFinite(opts.timeoutMs) && opts.timeoutMs >= 10_000, "Invalid --timeout-ms");
    } else if (arg === "--help" || arg === "-h") {
      console.log(
        "Usage: node scripts/rc2/fabric-harness.mjs [--all | --nodes 1.21.1,26.3] [--work-dir <dir>] [--jars-dir <dir>] [--jar <node>=<path>] [--jar-map <json>] [--sha256sums <file>] [--mod-version <ver>] [--only-hash-differs] [--baseline-summary <json>] [--prepare-only] [--accept-eula] [--timeout-ms <ms>]"
      );
      process.exit(0);
    } else {
      throw new Error(`Unknown argument: ${arg}`);
    }
  }
  return opts;
}

function parseProps(filePath) {
  const out = {};
  for (const rawLine of readFileSync(filePath, "utf8").split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#")) continue;
    const eq = line.indexOf("=");
    if (eq > 0) {
      out[line.slice(0, eq).trim()] = line.slice(eq + 1).trim();
    }
  }
  return out;
}

function sha256File(filePath) {
  const hash = createHash("sha256");
  hash.update(readFileSync(filePath));
  return hash.digest("hex");
}

function findJavaExecutable(requiredMajor) {
  const candidates = [];
  if (requiredMajor === 21) {
    const jdksRoot = join(homedir(), ".gradle", "jdks");
    if (existsSync(jdksRoot)) {
      for (const entry of readdirSync(jdksRoot)) {
        const full = join(jdksRoot, entry);
        if (statSync(full).isDirectory() && entry.includes("21")) {
          const exe = join(full, "bin", process.platform === "win32" ? "java.exe" : "java");
          if (existsSync(exe)) candidates.push(exe);
        }
      }
    }
  } else if (requiredMajor === 25) {
    candidates.push("java");
    const jdksRoot = join(homedir(), ".gradle", "jdks");
    if (existsSync(jdksRoot)) {
      for (const entry of readdirSync(jdksRoot)) {
        const full = join(jdksRoot, entry);
        if (statSync(full).isDirectory() && entry.includes("25")) {
          const exe = join(full, "bin", process.platform === "win32" ? "java.exe" : "java");
          if (existsSync(exe)) candidates.push(exe);
        }
      }
    }
  }

  for (const exe of candidates) {
    if (exe !== "java" && !existsSync(exe)) continue;
    try {
      const verLine = getJavaVersionLine(exe);
      if (new RegExp(`"${requiredMajor}(?:\\.|")`).test(verLine)) {
        return exe;
      }
    } catch {
      // try next
    }
  }
  throw new Error(`No Java ${requiredMajor} executable found.`);
}

function getJavaVersionLine(javaExe) {
  const res = spawnSync(javaExe, ["-version"], { encoding: "utf8" });
  if (res.error) throw res.error;
  if (res.status !== 0) throw new Error(`${javaExe} -version exited with ${res.status}`);
  const combined = `${res.stdout ?? ""}\n${res.stderr ?? ""}`;
  return combined.split(/\r?\n/).find((l) => l.includes("version"))?.trim() ?? combined.trim();
}

function findCachedFabricApiJar(fabricApiVersion) {
  const base = join(
    homedir(),
    ".gradle",
    "caches",
    "modules-2",
    "files-2.1",
    "net.fabricmc.fabric-api",
    "fabric-api",
    fabricApiVersion
  );
  if (!existsSync(base)) {
    throw new Error(`Cached Fabric API directory missing: ${base}`);
  }
  const targetName = `fabric-api-${fabricApiVersion}.jar`;
  for (const hashDir of readdirSync(base)) {
    const candidate = join(base, hashDir, targetName);
    if (existsSync(candidate)) return candidate;
  }
  throw new Error(`Cached Fabric API JAR ${targetName} not found under ${base}`);
}

function findCachedServerJar(mcVersion) {
  const p = join(homedir(), ".gradle", "caches", "fabric-loom", mcVersion, "minecraft-server.jar");
  if (!existsSync(p)) {
    throw new Error(`Cached Minecraft server JAR missing: ${p}`);
  }
  return p;
}

async function ensureFabricServerLauncher(launchersDir, mcVersion, loaderVersion) {
  mkdirSync(launchersDir, { recursive: true });
  const fileName = `fabric-server-${mcVersion}-${loaderVersion}-${FABRIC_INSTALLER_VERSION}.jar`;
  const target = join(launchersDir, fileName);
  if (existsSync(target) && statSync(target).size > 10_000) {
    return target;
  }
  const url = `https://meta.fabricmc.net/v2/versions/loader/${encodeURIComponent(mcVersion)}/${encodeURIComponent(
    loaderVersion
  )}/${FABRIC_INSTALLER_VERSION}/server/jar`;
  const res = await fetch(url);
  if (!res.ok) {
    throw new Error(`Failed to fetch Fabric server launcher from ${url}: HTTP ${res.status}`);
  }
  const buf = Buffer.from(await res.arrayBuffer());
  writeFileSync(target, buf);
  return target;
}

function loadSha256Expectations(filePath) {
  if (!filePath) return null;
  const raw = readFileSync(filePath, "utf8").trim();
  if (raw.startsWith("{")) {
    const parsed = JSON.parse(raw);
    const map = new Map();
    for (const [k, v] of Object.entries(parsed)) {
      if (typeof v === "string") map.set(k, v.toLowerCase());
    }
    return map;
  }
  const map = new Map();
  for (const line of raw.split(/\r?\n/)) {
    const m = /^([a-fA-F0-9]{64})\s+\*?(.+)$/.exec(line.trim());
    if (m) map.set(basename(m[2].trim()), m[1].toLowerCase());
  }
  return map;
}

function resolveNodeProductJar(node, mcVersion, rootProps, opts, shaMap) {
  const baseName = rootProps.archives_base_name;
  const defaultModVer = opts.modVersionOverride || rootProps.mod_version;
  const localJarPath = resolve("versions", node, "build", "libs", `${baseName}-${rootProps.mod_version}+${mcVersion}.jar`);
  const localJarSha256 = existsSync(localJarPath) ? sha256File(localJarPath) : null;

  let jarPath = localJarPath;
  let source = "local_build";
  let expectedSha256 = null;

  const override = opts.jarOverrides.get(node);
  if (override) {
    jarPath = override.path;
    source = "ci_override_jar";
    expectedSha256 = override.expectedSha256 ?? null;
  } else if (opts.jarsDir) {
    const candidateDirs = [join(opts.jarsDir, node), opts.jarsDir];
    const matches = [];
    for (const dir of candidateDirs) {
      if (!existsSync(dir)) continue;
      for (const entry of readdirSync(dir)) {
        if (
          entry.endsWith(`+${mcVersion}.jar`) &&
          entry.startsWith(`${baseName}-`) &&
          !entry.endsWith("-sources.jar") &&
          !entry.endsWith("-dev.jar")
        ) {
          matches.push(join(dir, entry));
        }
      }
      if (matches.length > 0) break;
    }
    assert.equal(
      matches.length,
      1,
      `Expected exactly 1 CI JAR for ${node} (+${mcVersion}.jar) under ${opts.jarsDir}, found ${matches.length}: ${matches.join(", ")}`
    );
    jarPath = matches[0];
    source = "ci_jars_dir";
  }

  assert.ok(existsSync(jarPath), `Missing product JAR for ${node}: ${jarPath}`);
  const jarSha256 = sha256File(jarPath);
  if (!expectedSha256 && shaMap) {
    expectedSha256 = shaMap.get(node) ?? shaMap.get(basename(jarPath)) ?? null;
  }
  if (expectedSha256) {
    assert.equal(
      jarSha256,
      expectedSha256,
      `SHA-256 mismatch for ${node} (${basename(jarPath)}): got ${jarSha256}, expected ${expectedSha256}`
    );
  }

  return {
    jarPath,
    jarSha256,
    source,
    expectedSha256,
    localJarSha256,
    strictVersion: source === "local_build" || opts.modVersionOverride !== null,
    expectedModVersion: defaultModVer,
  };
}

function loadBaselineSummary(opts) {
  const path = opts.baselineSummaryPath || join(opts.workDir, "summary.json");
  if (!existsSync(path)) return new Map();
  try {
    const parsed = JSON.parse(readFileSync(path, "utf8"));
    const byNode = new Map();
    for (const r of parsed.results ?? []) {
      if (r && typeof r.node === "string") byNode.set(r.node, r);
    }
    return byNode;
  } catch {
    return new Map();
  }
}

function verifyBuiltProductJar(jarPath, expectedModVersion, mcVersion, strictVersion) {
  assert.ok(existsSync(jarPath), `Missing built product JAR: ${jarPath}`);
  const entries = execFileSync("jar", ["tf", jarPath], { encoding: "utf8" }).trim().split(/\r?\n/);
  assert.ok(entries.includes("fabric.mod.json"), `${basename(jarPath)} missing fabric.mod.json`);
  assert.ok(entries.includes("LICENSE"), `${basename(jarPath)} missing LICENSE`);
  const tmpStage = resolve(`.test-tmp/_jar_inspect_${mcVersion}`);
  rmSync(tmpStage, { recursive: true, force: true });
  mkdirSync(tmpStage, { recursive: true });
  try {
    execFileSync("jar", ["xf", jarPath, "fabric.mod.json"], { cwd: tmpStage });
    const modJson = JSON.parse(readFileSync(join(tmpStage, "fabric.mod.json"), "utf8"));
    assert.equal(modJson.id, "mcpfabric");
    if (strictVersion) {
      assert.equal(modJson.version, `${expectedModVersion}+${mcVersion}`);
    } else {
      assert.ok(
        typeof modJson.version === "string" && modJson.version.endsWith(`+${mcVersion}`),
        `Expected fabric.mod.json version to end with +${mcVersion}, got ${modJson.version}`
      );
    }
    return { modJson, entryCount: entries.length };
  } finally {
    rmSync(tmpStage, { recursive: true, force: true });
  }
}

async function assertPortFree(port) {
  assert.ok(port >= PORT_MIN && port <= PORT_MAX && port !== 25600, `Port ${port} outside isolated range 25800..25899`);
  await new Promise((resolvePromise, reject) => {
    const srv = net.createServer();
    srv.once("error", (err) => reject(new Error(`Port ${port} is already in use: ${err.message}`)));
    srv.listen(port, "127.0.0.1", () => srv.close(() => resolvePromise()));
  });
}

async function rpcCall(bridgeUrl, token, method, params = {}, headers = {}) {
  const res = await fetch(`${bridgeUrl}/rpc`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...headers,
    },
    body: JSON.stringify({ method, params }),
  });
  const text = await res.text();
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    // non-json
  }
  return { status: res.status, json, text };
}

function extractMcpJson(callResult) {
  if (callResult.structuredContent) return callResult.structuredContent;
  const textBlock = callResult.content?.find((c) => c.type === "text")?.text;
  if (!textBlock) return null;
  try {
    return JSON.parse(textBlock);
  } catch {
    return textBlock;
  }
}

async function waitForServerReady(proc, bridgeUrl, logLines, timeoutMs) {
  const deadline = Date.now() + timeoutMs;
  let serverDone = false;
  let bridgeListening = false;

  const checkLines = () => {
    for (const line of logLines) {
      if (line.includes('For help, type "help"')) serverDone = true;
      if (line.includes("[mcpfabric] HTTP bridge listening")) bridgeListening = true;
    }
  };

  while (Date.now() < deadline) {
    if (proc.exitCode !== null) {
      throw new Error(`Server exited prematurely with code ${proc.exitCode}`);
    }
    checkLines();
    if (serverDone && bridgeListening) {
      try {
        const res = await fetch(`${bridgeUrl}/health`);
        if (res.ok) {
          const body = await res.json();
          if (body?.ok === true) return;
        }
      } catch {
        // retry
      }
    }
    await new Promise((r) => setTimeout(r, 500));
  }
  throw new Error(`Timed out after ${timeoutMs}ms waiting for server + bridge readiness`);
}

async function verifyNode(node, idx, rootProps, opts, shaMap, baselineByNode) {
  const nodeProps = parseProps(join("versions", node, "gradle.properties"));
  const mcVersion = nodeProps.minecraft_version;
  const fapiVersion = nodeProps.fabric_api_version;
  const javaMajor = Number(nodeProps.java_version || "21");
  const loaderVersion = rootProps.loader_version;

  const bridgePort = PORT_MIN + idx * 2;
  const gamePort = PORT_MIN + idx * 2 + 1;
  assert.ok(gamePort <= PORT_MAX, `Port allocation exceeded ${PORT_MAX}`);

  const resolvedJar = resolveNodeProductJar(node, mcVersion, rootProps, opts, shaMap);
  const { jarPath, jarSha256, source: jarSource, expectedSha256, localJarSha256, strictVersion, expectedModVersion } =
    resolvedJar;
  const { modJson } = verifyBuiltProductJar(jarPath, expectedModVersion, mcVersion, strictVersion);

  const baselineEntry = baselineByNode.get(node);
  const baselineSha256 = baselineEntry?.productJarSha256 ?? localJarSha256;
  const hashDiffersFromBaseline = baselineSha256 ? jarSha256 !== baselineSha256 : true;

  if (opts.onlyHashDiffers && baselineEntry?.passed === true && baselineEntry.productJarSha256 === jarSha256) {
    return {
      ...baselineEntry,
      jarSource,
      expectedSha256,
      localBuiltJarSha256: localJarSha256,
      hashDiffersFromBaseline: false,
      reusedBaseline: true,
      skippedReason: "sha256_matches_verified_baseline",
    };
  }

  const javaExe = findJavaExecutable(javaMajor);
  const javaVersionStr = getJavaVersionLine(javaExe);
  const fapiJar = findCachedFabricApiJar(fapiVersion);
  const mcServerJar = findCachedServerJar(mcVersion);
  const launchersDir = join(opts.workDir, "_launchers");
  const launcherJar = await ensureFabricServerLauncher(launchersDir, mcVersion, loaderVersion);

  const nodeDir = join(opts.workDir, node);
  const modsDir = join(nodeDir, "mods");
  const configDir = join(nodeDir, "config");
  const homeDir = join(nodeDir, "home");
  const tmpDir = join(nodeDir, "tmp");

  mkdirSync(modsDir, { recursive: true });
  mkdirSync(configDir, { recursive: true });
  mkdirSync(homeDir, { recursive: true });
  mkdirSync(tmpDir, { recursive: true });

  // Clean old mod JARs in isolated mods/ so only current built JAR + official Fabric API exist.
  for (const existing of readdirSync(modsDir)) {
    if (existing.endsWith(".jar")) rmSync(join(modsDir, existing), { force: true });
  }
  copyFileSync(jarPath, join(modsDir, basename(jarPath)));
  copyFileSync(fapiJar, join(modsDir, basename(fapiJar)));

  const localServerJar = join(nodeDir, "server.jar");
  copyFileSync(mcServerJar, localServerJar);
  const localLauncherJar = join(nodeDir, "fabric-server-launch.jar");
  copyFileSync(launcherJar, localLauncherJar);

  // Clean any stale discovery file in isolated home
  rmSync(join(homeDir, ".mcpfabric"), { recursive: true, force: true });

  writeFileSync(
    join(nodeDir, "server.properties"),
    [
      "server-ip=127.0.0.1",
      `server-port=${gamePort}`,
      "online-mode=true",
      "enable-rcon=false",
      "enable-query=false",
      "enable-command-block=false",
      "level-name=rc2-fabric-smoke",
      "level-type=minecraft\\:flat",
      "spawn-protection=0",
      "max-tick-time=-1",
    ].join("\n") + "\n",
    "ascii"
  );

  const fullToken = randomUUID().replaceAll("-", "");
  const readToken = randomUUID().replaceAll("-", "");
  const worldIdKey = randomUUID().replaceAll("-", "");

  const cfg = {
    host: "127.0.0.1",
    port: bridgePort,
    token: fullToken,
    requireAuth: true,
    readToken,
    callTimeoutMs: 8000,
    worldIdKey,
    writeDiscoveryFile: true,
    auditLog: true,
    enableWorldWrite: false,
    enableCommands: false,
    enablePlayerControl: false,
    enableVision: true,
    enableRegistryRead: true,
    accessMode: "READ_ONLY",
    allowAdmin: false,
    enableUiControl: false,
    enableSupervisedControl: false,
  };
  writeFileSync(join(configDir, "mcpfabric.config.json"), JSON.stringify(cfg, null, 2) + "\n", "utf8");

  if (opts.acceptEula) {
    writeFileSync(join(nodeDir, "eula.txt"), "eula=true\n", "ascii");
  }

  const report = {
    node,
    minecraftVersion: mcVersion,
    loader: "fabric",
    loaderVersion,
    fabricApiVersion: fapiVersion,
    javaMajor,
    javaVersion: javaVersionStr,
    productJar: jarPath,
    productJarSha256: jarSha256,
    jarSource,
    expectedSha256,
    localBuiltJarSha256: localJarSha256,
    hashDiffersFromBaseline,
    reusedBaseline: false,
    fabricModJsonVersion: modJson.version,
    officialCreateFabricMatch: "none (official create-fabric only supports 1.18.2, 1.19.2, 1.20.1)",
    bridgePort,
    gamePort,
    workDir: nodeDir,
    prepared: true,
    executed: false,
    passed: false,
    checks: {},
    error: null,
  };

  if (opts.prepareOnly) {
    writeFileSync(join(nodeDir, "report.json"), JSON.stringify(report, null, 2) + "\n", "utf8");
    return report;
  }

  if (!existsSync(join(nodeDir, "eula.txt")) || !/eula=true/.test(readFileSync(join(nodeDir, "eula.txt"), "utf8"))) {
    throw new Error(`EULA not accepted in ${nodeDir}. Pass --accept-eula for isolated test execution.`);
  }

  await assertPortFree(bridgePort);
  await assertPortFree(gamePort);

  const bridgeUrl = `http://127.0.0.1:${bridgePort}`;
  const serverLogPath = join(nodeDir, "harness-server.log");
  const logStream = createWriteStream(serverLogPath, { flags: "w" });
  const logLines = [];

  const jvmArgs = [
    "-Xmx2G",
    `-Duser.home=${homeDir}`,
    `-Djava.io.tmpdir=${tmpDir}`,
    `-Dfabric.installer.server.gameJar=${localServerJar}`,
    "-jar",
    localLauncherJar,
    "nogui",
  ];

  const proc = spawn(javaExe, jvmArgs, {
    cwd: nodeDir,
    stdio: ["pipe", "pipe", "pipe"],
    env: { ...process.env, JAVA_HOME: undefined },
  });

  const onData = (chunk) => {
    const text = chunk.toString("utf8");
    logStream.write(text);
    for (const line of text.split(/\r?\n/)) {
      if (line.trim()) logLines.push(line);
    }
  };
  proc.stdout.on("data", onData);
  proc.stderr.on("data", onData);

  const exitPromise = new Promise((resolveExit) => {
    proc.once("exit", (code, signal) => resolveExit({ code, signal }));
  });

  let mcpClient = null;
  try {
    report.executed = true;
    await waitForServerReady(proc, bridgeUrl, logLines, opts.timeoutMs);

    // 1. Handshake & HTTP security checks
    const healthRes = await fetch(`${bridgeUrl}/health`);
    assert.equal(healthRes.status, 200);
    const healthJson = await healthRes.json();
    assert.equal(healthJson.ok, true);
    assert.equal(healthJson.name, "mcpfabric");

    const unauthRes = await fetch(`${bridgeUrl}/info`);
    assert.equal(unauthRes.status, 401);

    const originRes = await fetch(`${bridgeUrl}/info`, {
      headers: { Authorization: `Bearer ${readToken}`, Origin: "https://evil.example" },
    });
    assert.equal(originRes.status, 403);

    const badMimeRes = await fetch(`${bridgeUrl}/rpc`, {
      method: "POST",
      headers: { Authorization: `Bearer ${readToken}`, "Content-Type": "text/plain" },
      body: JSON.stringify({ method: "info.status", params: {} }),
    });
    assert.equal(badMimeRes.status, 415);

    const discoveryPath = join(homeDir, ".mcpfabric", "bridge.json");
    assert.ok(existsSync(discoveryPath), "Isolated discovery file was not created");
    const discoveryJson = JSON.parse(readFileSync(discoveryPath, "utf8"));
    assert.equal(discoveryJson.url, bridgeUrl);
    assert.equal(discoveryJson.loader, "fabric");
    assert.equal(discoveryJson.minecraftVersion, mcVersion);
    assert.equal(discoveryJson.side, "dedicated_server");

    report.checks.handshakeAndHttpSecurity = {
      ok: true,
      health: healthJson,
      unauthStatus: unauthRes.status,
      originRefusedStatus: originRes.status,
      nonJsonRefusedStatus: badMimeRes.status,
      discoveryVerified: true,
    };

    // 2. Real MCP Server stdio client with readToken + readonly toolsets
    mcpClient = new Client({ name: `rc2-fabric-${node}`, version: "1.1.0-rc.2" });
    await mcpClient.connect(
      new StdioClientTransport({
        command: process.execPath,
        args: [resolve("mcp-server/dist/index.js")],
        env: {
          ...process.env,
          MCPFABRIC_URL: bridgeUrl,
          MCPFABRIC_TOKEN: readToken,
          MCPFABRIC_TOOLSETS: "world,operator,readonly",
          USERPROFILE: homeDir,
          HOME: homeDir,
        },
        stderr: "pipe",
      })
    );

    const statusRes = await mcpClient.callTool({ name: "get_status", arguments: {} });
    assert.ok(!statusRes.isError, "get_status failed");
    const statusObj = extractMcpJson(statusRes);
    assert.equal(statusObj.loader, "fabric");
    assert.equal(statusObj.modVersion, modJson.version);
    assert.equal(statusObj.minecraftVersion, mcVersion);
    assert.equal(statusObj.side, "dedicated_server");
    assert.equal(statusObj.serverPresent, true);
    assert.equal(statusObj.accessMode, "READ_ONLY");
    assert.equal(statusObj.adminEnabled, false);

    const capsRes = await mcpClient.callTool({ name: "list_capabilities", arguments: {} });
    assert.ok(!capsRes.isError, "list_capabilities failed");
    const capsObj = extractMcpJson(capsRes);
    assert.equal(capsObj.groups.info, true);
    assert.equal(capsObj.groups.world_read, true);
    assert.equal(capsObj.groups.world_write, false);
    assert.equal(capsObj.groups.command, false);
    assert.equal(capsObj.groups.players_admin, false);

    const envCapsRes = await mcpClient.callTool({ name: "get_environment_capabilities", arguments: {} });
    assert.ok(!envCapsRes.isError, "get_environment_capabilities failed");
    const envCapsObj = extractMcpJson(envCapsRes);
    assert.equal(envCapsObj.loader, "fabric");
    assert.equal(envCapsObj.loaderVersion, loaderVersion);
    assert.equal(envCapsObj.modInventoryStatus, "detected");
    assert.equal(envCapsObj.create.status, "create_not_loaded");
    assert.equal(envCapsObj.create.meterBoundary, "unsupported");

    const dimsRes = await mcpClient.callTool({ name: "list_dimensions", arguments: {} });
    assert.ok(!dimsRes.isError, "list_dimensions failed");
    const dimsObj = extractMcpJson(dimsRes);
    assert.ok(Array.isArray(dimsObj.dimensions) && dimsObj.dimensions.includes("minecraft:overworld"));

    const playersRes = await mcpClient.callTool({ name: "list_players", arguments: {} });
    assert.ok(!playersRes.isError, "list_players failed");
    const playersObj = extractMcpJson(playersRes);
    assert.equal(playersObj.count, 0);
    assert.ok(Array.isArray(playersObj.players));

    report.checks.mcpReadOnly = {
      ok: true,
      get_status: {
        modVersion: statusObj.modVersion,
        minecraftVersion: statusObj.minecraftVersion,
        loader: statusObj.loader,
        side: statusObj.side,
        accessMode: statusObj.accessMode,
      },
      get_environment_capabilities: {
        loaderVersion: envCapsObj.loaderVersion,
        modInventoryStatus: envCapsObj.modInventoryStatus,
        loadedModCount: Object.keys(envCapsObj.loadedMods ?? {}).length,
        create: envCapsObj.create,
      },
      list_dimensions: dimsObj.dimensions,
      list_players_count: playersObj.count,
    };

    // 3. Read-only gating checks
    const readTokenGated = [];
    for (const [method, params] of [
      ["world.setBlock", { x: 0, y: 64, z: 0, blockId: "minecraft:stone" }],
      ["command.run", { command: "seed" }],
      ["construction.commit", { previewId: "00000000-0000-0000-0000-000000000000" }],
      ["players.teleport", { player: "nonexistent", x: 0, y: 64, z: 0 }],
    ]) {
      const r = await rpcCall(bridgeUrl, readToken, method, params);
      assert.equal(r.status, 403, `Expected 403 for readToken on ${method}, got ${r.status}`);
      assert.equal(r.json?.error?.code, "forbidden");
      readTokenGated.push({ method, httpStatus: r.status, code: r.json.error.code });
    }

    const fullTokenReadOnlyGated = [];
    for (const [method, params] of [
      ["world.setBlock", { x: 0, y: 64, z: 0, blockId: "minecraft:stone" }],
      ["command.run", { command: "seed" }],
      ["construction.commit", { previewId: "00000000-0000-0000-0000-000000000000" }],
    ]) {
      const r = await rpcCall(bridgeUrl, fullToken, method, params);
      assert.equal(r.status, 200);
      assert.equal(r.json?.ok, false);
      assert.equal(r.json?.error?.code, "forbidden");
      fullTokenReadOnlyGated.push({ method, httpStatus: r.status, code: r.json.error.code });
    }

    report.checks.readOnlyGating = {
      ok: true,
      readTokenGated,
      fullTokenReadOnlyGated,
    };

    // 4. Create-less degradation checks (resolve spawn coords via entities.query)
    const entRes = await rpcCall(bridgeUrl, readToken, "entities.query", { radius: 8 });
    assert.equal(entRes.status, 200);
    assert.equal(entRes.json?.ok, true);
    const spawnCenter = entRes.json?.result?.center ?? { x: 0, y: 64, z: 0 };
    const sx = Math.floor(spawnCenter.x);
    const sy = Math.floor(spawnCenter.y);
    const sz = Math.floor(spawnCenter.z);

    const blockProbe = await rpcCall(bridgeUrl, readToken, "world.getBlock", { x: sx, y: sy, z: sz });
    const spawnChunkLoaded = blockProbe.json?.ok === true;

    const kineticRes = await rpcCall(bridgeUrl, readToken, "world.inspectCreateKinetic", { x: sx, y: sy, z: sz });
    assert.equal(kineticRes.status, 200);
    const networkRes = await rpcCall(bridgeUrl, readToken, "world.inspectCreateNetwork", { x: sx, y: sy, z: sz });
    assert.equal(networkRes.status, 200);
    if (spawnChunkLoaded) {
      assert.equal(kineticRes.json?.ok, true, `inspectCreateKinetic failed: ${JSON.stringify(kineticRes.json)}`);
      assert.equal(kineticRes.json?.result?.status, "create_not_loaded");
      assert.equal(networkRes.json?.ok, true, `inspectCreateNetwork failed: ${JSON.stringify(networkRes.json)}`);
      assert.equal(networkRes.json?.result?.status, "create_not_loaded");
    } else {
      // 1.21.9+ / 26.x removed persistent spawn chunks when 0 players are online.
      assert.equal(kineticRes.json?.ok, false);
      assert.equal(kineticRes.json?.error?.code, "not_found");
      assert.equal(networkRes.json?.ok, false);
      assert.equal(networkRes.json?.error?.code, "not_found");
    }

    const movingRes = await rpcCall(bridgeUrl, readToken, "world.listMovingStructures", { x: sx, y: sy, z: sz, radius: 8 });
    assert.equal(movingRes.status, 200);
    assert.equal(movingRes.json?.ok, true, `listMovingStructures failed: ${JSON.stringify(movingRes.json)}`);
    assert.equal(movingRes.json?.result?.status, "create_not_loaded");

    const inspectMovingRes = await rpcCall(bridgeUrl, readToken, "world.inspectMovingStructure", {
      structureId: "00000000-0000-0000-0000-000000000000",
    });
    assert.equal(inspectMovingRes.status, 200);
    assert.equal(inspectMovingRes.json?.ok, true);
    assert.equal(inspectMovingRes.json?.result?.status, "create_not_loaded");

    report.checks.createDegradation = {
      ok: true,
      spawnCenter: { x: sx, y: sy, z: sz },
      spawnChunkLoaded,
      inspectCreateKinetic: spawnChunkLoaded ? kineticRes.json.result.status : kineticRes.json.error.code,
      inspectCreateNetwork: spawnChunkLoaded ? networkRes.json.result.status : networkRes.json.error.code,
      listMovingStructures: movingRes.json.result.status,
      inspectMovingStructure: inspectMovingRes.json.result.status,
    };

    // 5. Clean exit & cleanup
    if (mcpClient) {
      await mcpClient.close();
      mcpClient = null;
    }
    proc.stdin.write("stop\n");
    proc.stdin.end();

    const exitRes = await Promise.race([
      exitPromise,
      new Promise((_, reject) =>
        setTimeout(() => reject(new Error(`Server did not exit within ${opts.shutdownTimeoutMs}ms`)), opts.shutdownTimeoutMs)
      ),
    ]);
    assert.equal(exitRes.code, 0, `Expected clean exit code 0, got ${exitRes.code} (signal ${exitRes.signal})`);
    assert.ok(!existsSync(discoveryPath), "Discovery file was not removed on clean shutdown");
    await assertPortFree(bridgePort);

    report.checks.cleanShutdown = {
      ok: true,
      exitCode: exitRes.code,
      discoveryRemoved: true,
      portReleased: true,
    };
    report.passed = true;
  } catch (err) {
    report.error = err?.stack || String(err);
    report.passed = false;
  } finally {
    if (mcpClient) {
      try {
        await mcpClient.close();
      } catch {
        // ignore
      }
    }
    if (proc.exitCode === null) {
      try {
        proc.stdin.write("stop\n");
      } catch {
        // ignore
      }
      const killed = await Promise.race([
        exitPromise.then(() => true),
        new Promise((r) => setTimeout(() => r(false), 8000)),
      ]);
      if (!killed && proc.exitCode === null) {
        proc.kill("SIGKILL");
        await exitPromise;
      }
    }
    logStream.end();
    writeFileSync(join(nodeDir, "report.json"), JSON.stringify(report, null, 2) + "\n", "utf8");
  }
  return report;
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  const rootProps = parseProps("gradle.properties");
  const shaMap = loadSha256Expectations(opts.sha256File);
  const baselineByNode = loadBaselineSummary(opts);
  mkdirSync(opts.workDir, { recursive: true });

  const results = [];
  for (const node of opts.nodes) {
    const idx = FABRIC_NODES.indexOf(node);
    console.log(`[rc2-fabric] starting node ${node} (${idx + 1}/${FABRIC_NODES.length})`);
    const res = await verifyNode(node, idx, rootProps, opts, shaMap, baselineByNode);
    results.push(res);
    const label = res.reusedBaseline
      ? "PASS (reused baseline, SHA-256 unchanged)"
      : opts.prepareOnly
      ? "prepared"
      : res.passed
      ? "PASS"
      : "FAIL";
    console.log(
      `[rc2-fabric] ${node}: ${label}` +
        (res.error ? ` — ${res.error.split("\n")[0]}` : "")
    );
  }

  const summary = {
    generatedAt: new Date().toISOString(),
    modVersion: opts.modVersionOverride || rootProps.mod_version,
    loaderVersion: rootProps.loader_version,
    prepareOnly: opts.prepareOnly,
    onlyHashDiffers: opts.onlyHashDiffers,
    total: results.length,
    passed: results.filter((r) => r.passed).length,
    reusedBaseline: results.filter((r) => r.reusedBaseline).length,
    failed: results.filter((r) => r.executed && !r.passed).length,
    results,
  };
  writeFileSync(join(opts.workDir, "summary.json"), JSON.stringify(summary, null, 2) + "\n", "utf8");

  if (!opts.prepareOnly && summary.failed > 0) {
    process.exitCode = 1;
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
