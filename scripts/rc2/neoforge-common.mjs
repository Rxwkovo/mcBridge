import assert from "node:assert/strict";
import { execFile, spawn } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import { existsSync } from "node:fs";
import { copyFile, mkdir, readdir, readFile, rm, stat, writeFile } from "node:fs/promises";
import net from "node:net";
import { basename, dirname, join, resolve } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { promisify } from "node:util";
import { Client } from "../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/index.js";
import { StdioClientTransport } from "../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/stdio.js";

const execFileAsync = promisify(execFile);

export const REPO_ROOT = resolve(import.meta.dirname, "../..");
export const ISOLATED_ROOT = join(REPO_ROOT, "integration-test", "rc2-neoforge");
export const INSTALLERS_DIR = join(ISOLATED_ROOT, "installers");
export const SERVERS_DIR = join(ISOLATED_ROOT, "servers");
export const RUNS_DIR = join(ISOLATED_ROOT, "runs");

export const NEOFORGE_NODES = [
  "1.21.1-neoforge",
  "1.21.3-neoforge",
  "1.21.4-neoforge",
  "1.21.5-neoforge",
  "1.21.6-neoforge",
  "1.21.7-neoforge",
  "1.21.8-neoforge",
  "1.21.9-neoforge",
  "1.21.10-neoforge",
  "1.21.11-neoforge",
  "26.1.2-neoforge",
  "26.2-neoforge",
  "26.3-neoforge",
];

export function parseProperties(text) {
  const map = {};
  for (const rawLine of text.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#")) continue;
    const idx = line.indexOf("=");
    if (idx < 0) continue;
    map[line.slice(0, idx).trim()] = line.slice(idx + 1).trim();
  }
  return map;
}

export async function readModVersion() {
  const props = parseProperties(await readFile(join(REPO_ROOT, "gradle.properties"), "utf8"));
  assert.ok(props.mod_version, "gradle.properties missing mod_version");
  return props.mod_version;
}

export async function loadNodeMeta(node, jarOpts = {}) {
  const modVersion = await readModVersion();
  const props = parseProperties(await readFile(join(REPO_ROOT, "versions", node, "gradle.properties"), "utf8"));
  const javaMajor = Number(props.java_version || "21");
  const defaultJarPath = join(REPO_ROOT, "versions", node, "build", "libs", `mechagent-bridge-neoforge-${modVersion}.jar`);
  const meta = {
    node,
    minecraftVersion: props.minecraft_version,
    neoforgeVersion: props.neoforge_version,
    javaMajor,
    modVersion,
    jarPath: defaultJarPath,
  };
  meta.jarPath = await resolveNodeJarPath(meta, jarOpts);
  return meta;
}

export function extractJarInputArgs(argv) {
  const remaining = [];
  const jarMap = new Map();
  let jarDir = process.env.RC2_JAR_DIR || null;
  let jarMapFile = process.env.RC2_JAR_MAP || null;
  let singleJar = process.env.RC2_JAR || null;

  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--jar-dir") {
      const val = argv[++i];
      if (!val) throw new Error("Expected directory after --jar-dir");
      jarDir = resolve(val);
    } else if (arg === "--jar-map") {
      const val = argv[++i];
      if (!val) throw new Error("Expected JSON file after --jar-map");
      jarMapFile = resolve(val);
    } else if (arg === "--jar") {
      const val = argv[++i];
      if (!val) throw new Error("Expected <path> or <node>=<path> after --jar");
      const eq = val.indexOf("=");
      if (eq > 0 && NEOFORGE_NODES.includes(val.slice(0, eq))) {
        jarMap.set(val.slice(0, eq), resolve(val.slice(eq + 1)));
      } else {
        singleJar = resolve(val);
      }
    } else {
      remaining.push(arg);
    }
  }
  return { remaining, jarOpts: { jarDir, jarMapFile, jarMap, singleJar } };
}

async function resolveNodeJarPath(meta, jarOpts = {}) {
  if (jarOpts.jarMap instanceof Map && jarOpts.jarMap.has(meta.node)) {
    const p = jarOpts.jarMap.get(meta.node);
    await assertExternalJarMatchesNode(p, meta);
    return p;
  }
  if (jarOpts.jarMapFile) {
    const raw = JSON.parse(await readFile(jarOpts.jarMapFile, "utf8"));
    const mapped = raw[meta.node] ?? raw[meta.minecraftVersion];
    if (!mapped) throw new Error(`No entry for ${meta.node} in jar map ${jarOpts.jarMapFile}`);
    const p = resolve(dirname(jarOpts.jarMapFile), mapped);
    await assertExternalJarMatchesNode(p, meta);
    return p;
  }
  if (jarOpts.singleJar) {
    await assertExternalJarMatchesNode(jarOpts.singleJar, meta);
    return jarOpts.singleJar;
  }
  if (jarOpts.jarDir) {
    const mc = meta.minecraftVersion;
    const ver = meta.modVersion;
    const candidates = [
      join(jarOpts.jarDir, `mechagent-bridge-neoforge-${ver}+${mc}.jar`),
      join(jarOpts.jarDir, `mechagent-bridge-neoforge-${ver}+mc${mc}.jar`),
      join(jarOpts.jarDir, `mechagent-bridge-neoforge-${mc}-${ver}.jar`),
      join(jarOpts.jarDir, `mechagent-bridge-neoforge-${mc}.jar`),
      join(jarOpts.jarDir, meta.node, `mechagent-bridge-neoforge-${ver}.jar`),
      join(jarOpts.jarDir, meta.node, `mechagent-bridge-neoforge-${ver}+${mc}.jar`),
    ];
    for (const c of candidates) {
      if (existsSync(c)) {
        await assertExternalJarMatchesNode(c, meta);
        return c;
      }
    }
    const entries = await readdir(jarOpts.jarDir);
    const dynamicMatches = entries.filter(
      name =>
        name.endsWith(".jar") &&
        !name.endsWith("-sources.jar") &&
        name.includes("neoforge") &&
        (name.includes(`+${mc}.`) || name.includes(`-${mc}-`) || name.includes(`mc${mc}`))
    );
    if (dynamicMatches.length === 1) {
      const p = join(jarOpts.jarDir, dynamicMatches[0]);
      await assertExternalJarMatchesNode(p, meta);
      return p;
    }
    throw new Error(`Could not resolve CI JAR for ${meta.node} in ${jarOpts.jarDir}`);
  }
  return meta.jarPath;
}

async function assertExternalJarMatchesNode(jarPath, meta) {
  assert.ok(existsSync(jarPath), `Missing specified JAR: ${jarPath}`);
  const { stdout } = await execFileAsync(
    "powershell.exe",
    [
      "-NoProfile",
      "-Command",
      `Add-Type -AssemblyName System.IO.Compression.FileSystem; $z=[IO.Compression.ZipFile]::OpenRead('${jarPath.replace(/'/g, "''")}'); $e=$z.GetEntry('META-INF/neoforge.mods.toml'); if($e){$sr=New-Object IO.StreamReader($e.Open()); $sr.ReadToEnd(); $sr.Close()}; $z.Dispose()`,
    ],
    { windowsHide: true, maxBuffer: 1024 * 1024 }
  );
  assert.ok(
    stdout.includes(`versionRange = "[${meta.minecraftVersion}]"`),
    `JAR ${jarPath} does not target Minecraft [${meta.minecraftVersion}]`
  );
  assert.ok(
    stdout.includes(`versionRange = "[${meta.neoforgeVersion}]"`),
    `JAR ${jarPath} does not target NeoForge [${meta.neoforgeVersion}]`
  );
}

export async function sha256File(filePath) {
  const data = await readFile(filePath);
  return createHash("sha256").update(data).digest("hex");
}

async function probeJavaMajor(javaExe) {
  if (!existsSync(javaExe)) return null;
  try {
    const { stderr, stdout } = await execFileAsync(javaExe, ["-version"], { windowsHide: true });
    const text = `${stdout}\n${stderr}`;
    const m = /version "(\d+)(?:\.\d+)?/.exec(text);
    return m ? Number(m[1]) : null;
  } catch {
    return null;
  }
}

export async function resolveJavaExecutable(requiredMajor) {
  const envOverride = process.env[`RC2_JAVA${requiredMajor}`];
  if (envOverride && (await probeJavaMajor(envOverride)) === requiredMajor) return envOverride;

  const candidates = [];
  if (process.env.JAVA_HOME) candidates.push(join(process.env.JAVA_HOME, "bin", "java.exe"));
  const userGradleJdks = join(process.env.USERPROFILE || "", ".gradle", "jdks");
  if (existsSync(userGradleJdks)) {
    for (const entry of await readdir(userGradleJdks, { withFileTypes: true })) {
      if (entry.isDirectory()) candidates.push(join(userGradleJdks, entry.name, "bin", "java.exe"));
    }
  }
  if (requiredMajor === 25) {
    candidates.push("C:\\Program Files\\Android\\Android Studio\\jbr\\bin\\java.exe");
  }
  try {
    const { stdout } = await execFileAsync("where.exe", ["java"], { windowsHide: true });
    for (const line of stdout.split(/\r?\n/)) {
      const p = line.trim();
      if (p) candidates.push(p);
    }
  } catch {
    // ignore
  }
  for (const candidate of candidates) {
    if ((await probeJavaMajor(candidate)) === requiredMajor) return candidate;
  }
  throw new Error(`Could not find Java ${requiredMajor} executable (override with RC2_JAVA${requiredMajor})`);
}

export async function ensurePortFree(port) {
  assert.ok(port >= 25900 && port <= 25999, `Port ${port} is outside RC2 range 25900-25999`);
  await new Promise((resolvePromise, reject) => {
    const srv = net.createServer();
    srv.once("error", err => reject(new Error(`Port ${port} in use: ${err.message}`)));
    srv.listen(port, "127.0.0.1", () => srv.close(resolvePromise));
  });
}

export async function ensureServerInstalled(nodeMeta, javaExe) {
  await mkdir(INSTALLERS_DIR, { recursive: true });
  await mkdir(SERVERS_DIR, { recursive: true });

  const serverDir = join(SERVERS_DIR, nodeMeta.node);
  const winArgs = join(serverDir, "libraries", "net", "neoforged", "neoforge", nodeMeta.neoforgeVersion, "win_args.txt");
  if (existsSync(winArgs)) {
    return { serverDir, winArgs, installerSha256: await maybeInstallerSha(nodeMeta) };
  }

  const installerName = `neoforge-${nodeMeta.neoforgeVersion}-installer.jar`;
  const installerPath = join(INSTALLERS_DIR, installerName);
  if (!existsSync(installerPath)) {
    const url = `https://maven.neoforged.net/releases/net/neoforged/neoforge/${nodeMeta.neoforgeVersion}/${installerName}`;
    const res = await fetch(url, { signal: AbortSignal.timeout(120_000) });
    if (!res.ok) throw new Error(`Failed to download ${url}: HTTP ${res.status}`);
    const buf = Buffer.from(await res.arrayBuffer());
    await writeFile(installerPath, buf);
  }
  const installerSha256 = await sha256File(installerPath);

  await mkdir(serverDir, { recursive: true });
  const { stdout, stderr } = await execFileAsync(javaExe, ["-jar", installerPath, "--install-server", serverDir], {
    cwd: INSTALLERS_DIR,
    windowsHide: true,
    maxBuffer: 16 * 1024 * 1024,
  });
  await writeFile(join(serverDir, "rc2-install.log"), `${stdout}\n${stderr}`, "utf8");
  assert.ok(existsSync(winArgs), `NeoForge installer did not produce ${winArgs}`);
  return { serverDir, winArgs, installerSha256 };
}

async function maybeInstallerSha(nodeMeta) {
  const installerPath = join(INSTALLERS_DIR, `neoforge-${nodeMeta.neoforgeVersion}-installer.jar`);
  return existsSync(installerPath) ? sha256File(installerPath) : null;
}

export async function prepareIsolatedModsAndConfig(serverDir, nodeMeta, opts) {
  const { gamePort, bridgePort, levelName, token, readToken, extraJars = [] } = opts;
  assert.ok(gamePort >= 25900 && gamePort <= 25999);
  assert.ok(bridgePort >= 25900 && bridgePort <= 25999);

  const modsDir = join(serverDir, "mods");
  const configDir = join(serverDir, "config");
  const tmpDir = join(serverDir, "tmp");
  await mkdir(modsDir, { recursive: true });
  await mkdir(configDir, { recursive: true });
  await mkdir(tmpDir, { recursive: true });

  for (const name of await readdir(modsDir)) {
    if (name.endsWith(".jar")) await rm(join(modsDir, name), { force: true });
  }

  assert.ok(existsSync(nodeMeta.jarPath), `Missing built NeoForge JAR: ${nodeMeta.jarPath}`);
  const bridgeJarSha256 = await sha256File(nodeMeta.jarPath);
  const destBridgeName = `mechagent-bridge-neoforge-${nodeMeta.minecraftVersion}-${nodeMeta.modVersion}.jar`;
  await copyFile(nodeMeta.jarPath, join(modsDir, destBridgeName));

  const extraMods = [];
  for (const extraJar of extraJars) {
    assert.ok(existsSync(extraJar), `Missing extra mod JAR: ${extraJar}`);
    const name = basename(extraJar);
    await copyFile(extraJar, join(modsDir, name));
    extraMods.push({ name, path: extraJar, sha256: await sha256File(extraJar) });
  }

  await writeFile(join(serverDir, "eula.txt"), "eula=true\n", "utf8");
  await writeFile(
    join(serverDir, "server.properties"),
    [
      "server-ip=127.0.0.1",
      `server-port=${gamePort}`,
      "online-mode=true",
      "enable-rcon=false",
      "enable-query=false",
      "enable-command-block=false",
      `level-name=${levelName}`,
      "level-type=minecraft:flat",
      "view-distance=4",
      "simulation-distance=4",
      "spawn-protection=0",
      "max-players=4",
    ].join("\n") + "\n",
    "utf8"
  );

  await writeFile(
    join(configDir, "mcpfabric.config.json"),
    JSON.stringify(
      {
        host: "127.0.0.1",
        port: bridgePort,
        token,
        readToken,
        requireAuth: true,
        writeDiscoveryFile: false,
        auditLog: true,
        accessMode: "READ_ONLY",
        allowAdmin: false,
        enableWorldWrite: false,
        enableCommands: false,
        enablePlayerControl: false,
        enableSupervisedControl: false,
        enableUiControl: false,
        enableVision: true,
        enableRegistryRead: true,
      },
      null,
      2
    ) + "\n",
    "utf8"
  );

  return { bridgeJarSha256, destBridgeName, extraMods };
}

export async function startNeoForgeServer(serverDir, nodeMeta, javaExe, { jvmArgs = [], readyTimeoutMs = 120_000 } = {}) {
  const argsFile = `libraries/net/neoforged/neoforge/${nodeMeta.neoforgeVersion}/win_args.txt`;
  const args = [
    "-Xmx2G",
    `-Duser.home=${serverDir}`,
    `-Djava.io.tmpdir=${join(serverDir, "tmp")}`,
    ...jvmArgs,
    `@${argsFile}`,
    "nogui",
  ];

  let log = "";
  const child = spawn(javaExe, args, { cwd: serverDir, windowsHide: true, stdio: ["pipe", "pipe", "pipe"] });
  const append = chunk => {
    log += chunk.toString();
    if (log.length > 4_000_000) log = log.slice(-4_000_000);
  };
  child.stdout.on("data", append);
  child.stderr.on("data", append);
  child.stdin.on("error", () => {});

  const exited = new Promise((resolvePromise, reject) => {
    child.once("error", reject);
    child.once("close", (code, signal) => resolvePromise({ code, signal }));
  });

  const deadline = performance.now() + readyTimeoutMs;
  while (performance.now() < deadline) {
    if (child.exitCode !== null) {
      throw new Error(`Server exited prematurely with code ${child.exitCode}\n${log.slice(-4000)}`);
    }
    if (/For help, type "help"/.test(log)) {
      return { child, exited, getLog: () => log };
    }
    await delay(200);
  }
  child.kill("SIGKILL");
  await exited.catch(() => {});
  throw new Error(`Timed out after ${readyTimeoutMs}ms waiting for server readiness\n${log.slice(-4000)}`);
}

export async function stopNeoForgeServer(handle, timeoutMs = 45_000) {
  const { child, exited } = handle;
  if (child.exitCode !== null) return await exited;
  child.stdin.write("stop\n");
  const winner = await Promise.race([
    exited.then(res => ({ clean: true, ...res })),
    delay(timeoutMs).then(() => ({ clean: false })),
  ]);
  if (!winner.clean) {
    child.kill("SIGKILL");
    await exited.catch(() => {});
    throw new Error(`Server did not exit cleanly within ${timeoutMs}ms after 'stop'`);
  }
  assert.equal(winner.code, 0, `Expected clean exit code 0, got ${JSON.stringify(winner)}`);
  return winner;
}

export async function verifyBridgeHttpAuth(bridgeUrl, token, readToken) {
  const unauth = await fetch(`${bridgeUrl}/rpc`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ method: "info.status", params: {} }),
  });
  assert.equal(unauth.status, 401, "Unauthenticated request must return 401");

  const badTok = await fetch(`${bridgeUrl}/rpc`, {
    method: "POST",
    headers: { "content-type": "application/json", authorization: "Bearer wrong-token" },
    body: JSON.stringify({ method: "info.status", params: {} }),
  });
  assert.equal(badTok.status, 401, "Invalid bearer token must return 401");

  const browserOrigin = await fetch(`${bridgeUrl}/rpc`, {
    method: "POST",
    headers: {
      "content-type": "application/json",
      authorization: `Bearer ${readToken}`,
      origin: "http://evil.example",
    },
    body: JSON.stringify({ method: "info.status", params: {} }),
  });
  assert.equal(browserOrigin.status, 403, "Browser Origin header must be rejected with 403");

  const readWriteAttempt = await fetch(`${bridgeUrl}/rpc`, {
    method: "POST",
    headers: { "content-type": "application/json", authorization: `Bearer ${readToken}` },
    body: JSON.stringify({ method: "world.setBlock", params: { x: 0, y: 0, z: 0, blockId: "minecraft:stone" } }),
  });
  assert.equal(readWriteAttempt.status, 403, "Read-only token must fail write RPC with 403");

  const readOnlyFullAttempt = await fetch(`${bridgeUrl}/rpc`, {
    method: "POST",
    headers: { "content-type": "application/json", authorization: `Bearer ${token}` },
    body: JSON.stringify({ method: "world.setBlock", params: { x: 0, y: 0, z: 0, blockId: "minecraft:stone" } }),
  });
  assert.equal(readOnlyFullAttempt.status, 200);
  const fullJson = await readOnlyFullAttempt.json();
  assert.equal(fullJson.error?.code, "forbidden", "READ_ONLY mode must forbid world.setBlock");

  return {
    unauthStatus: unauth.status,
    badTokenStatus: badTok.status,
    browserOriginStatus: browserOrigin.status,
    readTokenWriteStatus: readWriteAttempt.status,
    fullTokenReadOnlyError: fullJson.error?.code,
  };
}

export async function withMcpClient(bridgeUrl, token, fn, toolsets = "world,entities,operator,readonly", extraEnv = {}) {
  const mcpEntry = join(REPO_ROOT, "mcp-server", "dist", "index.js");
  assert.ok(existsSync(mcpEntry), `Missing built MCP server at ${mcpEntry}`);
  const client = new Client({ name: "rc2-neoforge-verifier", version: "1.0.0" });
  const transport = new StdioClientTransport({
    command: process.execPath,
    args: [mcpEntry],
    env: {
      ...process.env,
      MCPFABRIC_URL: bridgeUrl,
      MCPFABRIC_TOKEN: token,
      MCPFABRIC_TOOLSETS: toolsets,
      MCPFABRIC_AGENT: "0",
      MCPFABRIC_SCRIPTS: "0",
      ...extraEnv,
    },
    stderr: "ignore",
  });
  await client.connect(transport);
  try {
    return await fn(client);
  } finally {
    await client.close();
  }
}

export async function callMcpTool(client, name, args = {}) {
  const res = await client.callTool({ name, arguments: args });
  assert.ok(!res.isError, `MCP tool ${name} failed: ${JSON.stringify(res)}`);
  return res.structuredContent ?? JSON.parse(res.content?.[0]?.text ?? "{}");
}

export function getMinecraftJavaCompileJar(node) {
  // Useful for compiling isolated test fixtures against the exact Stonecutter node artifacts.
  return join(REPO_ROOT, "versions", node, "build", "tmp", "createMinecraftArtifacts", "nfrt_artifact_manifest.properties");
}

export function runTimestampId() {
  return new Date().toISOString().replace(/[^0-9]/g, "").slice(0, 14) + "-" + randomBytes(3).toString("hex");
}
