#!/usr/bin/env node
/**
 * Isolated graphical client smoke verification for Fabric client API boundary nodes.
 *
 * Isolation guarantees:
 * - Ports strictly in 25880..25899 (never 25600).
 * - writeDiscoveryFile=false so ~/.mcpfabric/bridge.json is never touched.
 * - READ_ONLY mode with fresh per-run tokens; tokens are never logged to reports.
 * - Runs inside gitignored versions/<node>/run/ and saves logs/reports under .test-tmp/rc2-fabric-client/.
 */
import assert from "node:assert/strict";
import { spawn, spawnSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import { createWriteStream, existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import net from "node:net";
import { join, resolve } from "node:path";

const CLIENT_BOUNDARY_NODES = [
  "1.21.1",  // baseline (<1.21.5)
  "1.21.5",  // >=1.21.5: async Screenshot, Inventory.getSelectedSlot
  "1.21.9",  // >=1.21.9: KeyMapping.Category, MouseButtonEvent, GameProfile.name(), ReceivingLevelScreen removed
  "1.21.11", // >=1.21.11: Identifier, isWithinBlockInteractionRange
  "26.1.2",  // >=26.1: KeyMappingHelper, addClientSystemMessage, gm.interact
  "26.2",    // >=26.2: mc.gui.screen(), mc.gui.hud, mainRenderTarget
  "26.3",    // >=26.3: InputConstants.Type.KEYBOARD, gm.dropItem, swing animation
];

const PORT_BASE = 25880;
const PORT_MAX = 25899;

function parseArgs(argv) {
  const opts = {
    nodes: [...CLIENT_BOUNDARY_NODES],
    workDir: resolve(".test-tmp/rc2-fabric-client"),
    timeoutMs: 180_000,
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--nodes") {
      const val = argv[++i];
      assert.ok(val);
      opts.nodes = val.split(",").map((s) => s.trim()).filter(Boolean);
    } else if (arg === "--work-dir") {
      opts.workDir = resolve(argv[++i]);
    } else if (arg === "--timeout-ms") {
      opts.timeoutMs = Number(argv[++i]);
    } else {
      throw new Error(`Unknown arg: ${arg}`);
    }
  }
  return opts;
}

async function assertPortFree(port) {
  assert.ok(port >= 25800 && port <= PORT_MAX && port !== 25600);
  await new Promise((resolvePromise, reject) => {
    const srv = net.createServer();
    srv.once("error", (err) => reject(new Error(`Port ${port} already in use: ${err.message}`)));
    srv.listen(port, "127.0.0.1", () => srv.close(() => resolvePromise()));
  });
}

async function rpcCall(bridgeUrl, token, method, params = {}) {
  const res = await fetch(`${bridgeUrl}/rpc`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${token}`,
    },
    body: JSON.stringify({ method, params }),
  });
  return { status: res.status, json: await res.json() };
}

function findListeningPid(port) {
  if (process.platform !== "win32") return null;
  const r = spawnSync("powershell", [
    "-NoProfile",
    "-Command",
    `(Get-NetTCPConnection -LocalPort ${port} -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1).OwningProcess`,
  ], { encoding: "utf8" });
  const pid = Number((r.stdout || "").trim());
  return Number.isInteger(pid) && pid > 0 ? pid : null;
}

async function waitForBridge(proc, bridgeUrl, logLines, timeoutMs) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (proc.exitCode !== null) {
      throw new Error(`runClient exited prematurely with code ${proc.exitCode}`);
    }
    const initialized = logLines.some(
      (l) => l.includes("[mcpfabric] client handlers registered") || l.includes("[mcpfabric] HTTP bridge listening")
    );
    if (initialized) {
      try {
        const res = await fetch(`${bridgeUrl}/health`);
        if (res.ok) {
          const j = await res.json();
          if (j?.ok === true) return;
        }
      } catch {
        // retry
      }
    }
    await new Promise((r) => setTimeout(r, 750));
  }
  throw new Error(`Timed out after ${timeoutMs}ms waiting for client bridge`);
}

async function testClientNode(node, idx, opts) {
  const port = PORT_BASE + idx;
  assert.ok(port <= PORT_MAX);
  await assertPortFree(port);

  const runDir = resolve("versions", node, "run");
  const cfgDir = join(runDir, "config");
  const outDir = join(opts.workDir, node);
  mkdirSync(cfgDir, { recursive: true });
  mkdirSync(outDir, { recursive: true });

  const fullToken = randomUUID().replaceAll("-", "");
  const readToken = randomUUID().replaceAll("-", "");
  const worldIdKey = randomUUID().replaceAll("-", "");

  const cfg = {
    host: "127.0.0.1",
    port,
    token: fullToken,
    requireAuth: true,
    readToken,
    callTimeoutMs: 8000,
    worldIdKey,
    writeDiscoveryFile: false,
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
  writeFileSync(join(cfgDir, "mcpfabric.config.json"), JSON.stringify(cfg, null, 2) + "\n", "utf8");

  const logPath = join(outDir, "client-smoke.log");
  const logStream = createWriteStream(logPath, { flags: "w" });
  const logLines = [];

  const gradlew = process.platform === "win32" ? "cmd.exe" : "./gradlew";
  const gradlewArgs =
    process.platform === "win32"
      ? ["/c", "gradlew.bat", `:${node}:runClient`, "--console=plain"]
      : [`:${node}:runClient`, "--console=plain"];

  const proc = spawn(gradlew, gradlewArgs, {
    cwd: process.cwd(),
    stdio: ["ignore", "pipe", "pipe"],
  });

  const onData = (chunk) => {
    const s = chunk.toString("utf8");
    logStream.write(s);
    for (const line of s.split(/\r?\n/)) {
      if (line.trim()) logLines.push(line);
    }
  };
  proc.stdout.on("data", onData);
  proc.stderr.on("data", onData);

  const exitPromise = new Promise((resolveExit) => {
    proc.once("exit", (code, signal) => resolveExit({ code, signal }));
  });

  const report = {
    node,
    port,
    logPath,
    passed: false,
    checks: {},
    error: null,
  };

  let clientPid = null;
  const bridgeUrl = `http://127.0.0.1:${port}`;
  try {
    await waitForBridge(proc, bridgeUrl, logLines, opts.timeoutMs);
    // Give render thread a moment to enter TitleScreen / finish client tick initialization
    await new Promise((r) => setTimeout(r, 2500));
    clientPid = findListeningPid(port);

    const statusRes = await rpcCall(bridgeUrl, readToken, "info.status");
    assert.equal(statusRes.status, 200);
    assert.equal(statusRes.json?.ok, true);
    const st = statusRes.json.result;
    assert.equal(st.loader, "fabric");
    assert.equal(st.minecraftVersion, node);
    assert.equal(st.side, "client");
    assert.equal(st.serverPresent, false);
    assert.equal(st.accessMode, "READ_ONLY");

    const envRes = await rpcCall(bridgeUrl, readToken, "info.environmentCapabilities");
    assert.equal(envRes.status, 200);
    assert.equal(envRes.json?.ok, true);
    assert.equal(envRes.json.result.loader, "fabric");
    assert.equal(envRes.json.result.modInventoryStatus, "detected");
    assert.equal(envRes.json.result.create.status, "create_not_loaded");

    // Verify client-only methods are registered and gated properly on TitleScreen
    const methods = st.methods;
    assert.ok(methods.includes("screen.get"));
    assert.ok(methods.includes("vision.screenshot"));
    assert.ok(methods.includes("ui.widgets"));
    assert.ok(methods.includes("player.getState"));

    // On TitleScreen: vision.screenshot cleanly returns no_client_player (proves client thread + handler wired)
    const shotRes = await rpcCall(bridgeUrl, readToken, "vision.screenshot", {});
    assert.equal(shotRes.status, 200);
    assert.equal(shotRes.json?.ok, false);
    assert.equal(shotRes.json?.error?.code, "no_client_player");

    // screen.get & ui.widgets are gated when enablePlayerControl=false / enableUiControl=false
    const screenRes = await rpcCall(bridgeUrl, readToken, "screen.get", {});
    assert.equal(screenRes.json?.ok, false);
    assert.equal(screenRes.json?.error?.code, "unavailable");

    const uiRes = await rpcCall(bridgeUrl, readToken, "ui.widgets", {});
    assert.equal(uiRes.json?.ok, false);
    assert.equal(uiRes.json?.error?.code, "unavailable");

    report.checks = {
      side: st.side,
      minecraftVersion: st.minecraftVersion,
      loaderVersion: envRes.json.result.loaderVersion,
      modInventoryStatus: envRes.json.result.modInventoryStatus,
      clientMethodCount: methods.length,
      screenshotTitleScreenCode: shotRes.json.error.code,
      screenGetGatedCode: screenRes.json.error.code,
      uiWidgetsGatedCode: uiRes.json.error.code,
    };

    // Graceful close of the Minecraft client window (triggers ClientLifecycleEvents.CLIENT_STOPPING)
    if (clientPid && process.platform === "win32") {
      spawnSync("taskkill", ["/PID", String(clientPid)], { stdio: "ignore" });
    } else {
      proc.kill("SIGTERM");
    }

    const exitRes = await Promise.race([
      exitPromise,
      new Promise((r) => setTimeout(() => r(null), 20_000)),
    ]);
    if (!exitRes && clientPid && process.platform === "win32") {
      spawnSync("taskkill", ["/F", "/PID", String(clientPid), "/T"], { stdio: "ignore" });
      await exitPromise;
    }
    await assertPortFree(port);
    report.checks.gracefulExitCode = exitRes ? exitRes.code : "forced";
    report.passed = true;
  } catch (err) {
    report.error = err?.stack || String(err);
    report.passed = false;
  } finally {
    if (proc.exitCode === null) {
      if (clientPid && process.platform === "win32") {
        spawnSync("taskkill", ["/F", "/PID", String(clientPid), "/T"], { stdio: "ignore" });
      } else {
        proc.kill("SIGKILL");
      }
      await Promise.race([exitPromise, new Promise((r) => setTimeout(r, 5000))]);
    }
    logStream.end();
    writeFileSync(join(outDir, "report.json"), JSON.stringify(report, null, 2) + "\n", "utf8");
  }
  return report;
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  mkdirSync(opts.workDir, { recursive: true });
  const results = [];
  for (let i = 0; i < opts.nodes.length; i++) {
    const node = opts.nodes[i];
    console.log(`[rc2-fabric-client] starting ${node}`);
    const r = await testClientNode(node, i, opts);
    results.push(r);
    console.log(`[rc2-fabric-client] ${node}: ${r.passed ? "PASS" : "FAIL"}${r.error ? " — " + r.error.split("\n")[0] : ""}`);
  }
  writeFileSync(join(opts.workDir, "summary.json"), JSON.stringify({ generatedAt: new Date().toISOString(), results }, null, 2) + "\n", "utf8");
  if (results.some((r) => !r.passed)) process.exitCode = 1;
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
