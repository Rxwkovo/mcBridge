import assert from "node:assert/strict";
import { execFile, spawn } from "node:child_process";
import { randomBytes } from "node:crypto";
import { mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { promisify } from "node:util";
import {
  NEOFORGE_NODES,
  REPO_ROOT,
  RUNS_DIR,
  callMcpTool,
  ensurePortFree,
  loadNodeMeta,
  runTimestampId,
  verifyBridgeHttpAuth,
  withMcpClient,
} from "./neoforge-common.mjs";

const execFileAsync = promisify(execFile);

const DEFAULT_CLIENT_NODES = [
  "1.21.1-neoforge",
  "1.21.8-neoforge",
  "1.21.9-neoforge",
  "1.21.11-neoforge",
  "26.1.2-neoforge",
  "26.2-neoforge",
  "26.3-neoforge",
];

function parseArgs(argv) {
  const opts = { nodes: [...DEFAULT_CLIENT_NODES] };
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === "--all") {
      opts.nodes = [...NEOFORGE_NODES];
    } else if (argv[i] === "--nodes") {
      const val = argv[++i];
      if (!val) throw new Error("Expected comma-separated node list after --nodes");
      opts.nodes = val.split(",").map(s => s.trim()).filter(Boolean);
    } else {
      throw new Error(`Unknown argument: ${argv[i]}`);
    }
  }
  return opts;
}

async function killTree(pid) {
  if (!pid) return;
  try {
    await execFileAsync("taskkill.exe", ["/PID", String(pid), "/T", "/F"], { windowsHide: true });
  } catch {
    // ignore if already exited
  }
}

async function verifyClientNode(node, index, runDir) {
  const nodeMeta = await loadNodeMeta(node);
  const bridgePort = 25980 + index;
  await ensurePortFree(bridgePort);

  const runConfigDir = join(REPO_ROOT, "versions", node, "run", "config");
  await mkdir(runConfigDir, { recursive: true });
  const token = randomBytes(24).toString("hex");
  const readToken = randomBytes(24).toString("hex");
  await writeFile(
    join(runConfigDir, "mcpfabric.config.json"),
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

  const bridgeUrl = `http://127.0.0.1:${bridgePort}`;
  const report = {
    node,
    category: "dev_client_smoke",
    minecraftVersion: nodeMeta.minecraftVersion,
    neoforgeVersion: nodeMeta.neoforgeVersion,
    javaMajor: nodeMeta.javaMajor,
    bridgePort,
    passed: false,
    limitations: [
      "Runs ModDevGradle :runClient (dev classpath, not standalone packaged JAR)",
      "Reaches client bootstrap + TitleScreen bridge readiness; no live multiplayer/in-world player control tested",
    ],
  };

  let log = "";
  const child = spawn("cmd.exe", ["/c", "gradlew.bat", `:${node}:runClient`, "--console=plain"], {
    cwd: REPO_ROOT,
    windowsHide: true,
    stdio: ["ignore", "pipe", "pipe"],
  });
  const append = chunk => {
    log += chunk.toString();
    if (log.length > 4_000_000) log = log.slice(-4_000_000);
  };
  child.stdout.on("data", append);
  child.stderr.on("data", append);
  const exited = new Promise(resolvePromise => child.once("close", (code, signal) => resolvePromise({ code, signal })));

  try {
    const deadline = performance.now() + 120_000;
    let ready = false;
    while (performance.now() < deadline) {
      if (child.exitCode !== null) {
        throw new Error(`runClient exited early with code ${child.exitCode}`);
      }
      if (/\[mcpfabric\] ready \(neoforge\)/.test(log)) {
        try {
          const probe = await fetch(`${bridgeUrl}/rpc`, {
            method: "POST",
            headers: { "content-type": "application/json", authorization: `Bearer ${readToken}` },
            body: JSON.stringify({ method: "info.status", params: {} }),
            signal: AbortSignal.timeout(1500),
          });
          if (probe.ok) {
            ready = true;
            break;
          }
        } catch {
          // bridge socket still starting
        }
      }
      await delay(500);
    }
    assert.ok(ready, "Timed out waiting for client HTTP bridge readiness");

    // Wait briefly so TitleScreen/GLFW initialization errors surface before checks.
    await delay(3000);
    assert.equal(child.exitCode, null, "Client exited shortly after bridge startup");

    report.httpAuth = await verifyBridgeHttpAuth(bridgeUrl, token, readToken);
    report.mcp = await withMcpClient(
      bridgeUrl,
      readToken,
      async client => {
        const status = await callMcpTool(client, "get_status");
        assert.equal(status.side, "client");
        assert.equal(status.loader, "neoforge");
        assert.equal(status.minecraftVersion, nodeMeta.minecraftVersion);
        assert.equal(status.aiPaused, false);

        const caps = await callMcpTool(client, "list_capabilities");
        assert.equal(caps.groups?.player_local, true);
        assert.equal(caps.groups?.recipes, true);
        assert.equal(caps.groups?.world_read, false);

        const env = await callMcpTool(client, "get_environment_capabilities");
        assert.equal(env.create?.status, "create_not_loaded");
        return { status, caps, create: env.create };
      },
      "world,player,readonly"
    );

    report.passed = true;
  } catch (err) {
    report.error = err instanceof Error ? err.stack || err.message : String(err);
  } finally {
    await killTree(child.pid);
    await Promise.race([exited, delay(5000)]);
    await writeFile(join(runDir, `${node}.client.log`), log, "utf8");
    await writeFile(join(runDir, `${node}.client.json`), JSON.stringify(report, null, 2) + "\n", "utf8");
  }
  return report;
}

const opts = parseArgs(process.argv.slice(2));
const runId = runTimestampId();
const runDir = join(RUNS_DIR, `client-${runId}`);
await mkdir(runDir, { recursive: true });

const results = [];
for (let i = 0; i < opts.nodes.length; i++) {
  const node = opts.nodes[i];
  console.log(`[rc2-client] (${i + 1}/${opts.nodes.length}) Testing ${node} client...`);
  const r = await verifyClientNode(node, i, runDir);
  results.push(r);
  console.log(`[rc2-client] ${node}: ${r.passed ? "PASS" : "FAIL"}`);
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
    passed: r.passed,
    error: r.error ?? null,
  })),
};
await writeFile(join(runDir, "summary.json"), JSON.stringify(summary, null, 2) + "\n", "utf8");
console.log(JSON.stringify(summary, null, 2));
if (summary.failed > 0) process.exitCode = 1;
