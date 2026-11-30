import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import http from "node:http";
import { tmpdir } from "node:os";
import { basename, dirname, join, resolve } from "node:path";
import { setTimeout as wait } from "node:timers/promises";
import { Client } from "../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/index.js";
import { StreamableHTTPClientTransport } from "../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/streamableHttp.js";

const bin = resolve(process.argv[2] ?? join(import.meta.dirname, "../target/debug", process.platform === "win32" ? "mcbridge.exe" : "mcbridge"));
const root = await mkdtemp(join(tmpdir(), "mcbridge-test-"));
const source = { x: 0, y: 72, z: 0 };
const sink = { x: 1, y: 72, z: 0 };
const calls = [];
let authorized = true;
let count = 10;
let region = true;
const fixture = http.createServer(async (request, response) => {
  try {
    let raw = "";
    for await (const chunk of request) raw += chunk;
    const { method, params } = JSON.parse(raw);
    calls.push(method);
    response.setHeader("Content-Type", "application/json");
    if (!authorized || request.headers.authorization !== "Bearer fixture-read") {
      response.writeHead(401).end("{}");
      return;
    }
    const kinetic = {
      status: "ok", rpm: -64, theoreticalRpm: -64, networkId: "12",
      networkStressCapacity: 512, networkStressConsumption: 256, networkSize: 2,
    };
    let result;
    switch (method) {
      case "info.status":
        result = { minecraftVersion: "fixture", loader: "fixture", serverPresent: true };
        break;
      case "session.info":
        result = { worldId: "fixture-test-world" };
        break;
      case "telemetry.list":
        result = { status: "ok", monitors: region ? [{ monitorId: "fixture-zone", name: "Fixture work area",
          dimension: "minecraft:overworld", includeCapabilities: true, min: source, max: sink }] : [] };
        break;
      case "telemetry.history":
        result = { status: "ok", earliestRetainedSequence: 1, entries: params.sinceSequence ? [] : [{
          sequence: 1, type: "sample", gameTime: 20, blockId: "create:kinetic", position: sink,
          kinetic: { ...kinetic, sourcePosition: source },
          capabilities: { items: { status: "available", truncated: false, contents: [{ id: "create:brass_ingot", count: 7 }] } },
        }] };
        break;
      case "world.inspectBlockEntity":
        result = { id: "create:flywheel", gameTime: 20 };
        break;
      case "world.inspectCreateKinetic":
        result = kinetic;
        break;
      case "telemetry.queryMeter":
        result = { status: "ok", count: count++, coverage: "partial_boundary_only", stopped: false, itemId: "create:brass_ingot" };
        break;
      default:
        response.writeHead(400).end(JSON.stringify({ ok: false, error: { code: "unsupported", message: method } }));
        return;
    }
    response.end(JSON.stringify({ ok: true, result }));
  } catch {
    response.writeHead(400).end("{}");
  }
});
fixture.listen(0, "127.0.0.1");
await once(fixture, "listening");
const reserve = http.createServer().listen(0, "127.0.0.1");
await once(reserve, "listening");
const port = reserve.address().port;
await new Promise(resolve => reserve.close(resolve));
const url = "http://127.0.0.1:" + port;
const config = join(root, "config.json");
const discovery = join(root, "bridge.json");
await writeFile(config, JSON.stringify({ interval_seconds: 2, points: [{ label: "Flywheel", ...source }], meters: ["fixture-meter"] }));
await writeFile(discovery, JSON.stringify({ url: "http://127.0.0.1:" + fixture.address().port, token: "fixture-read", pid: process.pid }));
const inherited = Object.fromEntries(Object.entries(process.env).filter(([key]) => key.toLowerCase() !== "path"));
const env = { ...inherited, PATH: process.platform === "win32" ? join(process.env.SystemRoot ?? "C:\\Windows", "System32") : "/nonexistent",
  MCPFABRIC_DISCOVERY: discovery,
  MCPFABRIC_URL: "http://127.0.0.1:9", MCPFABRIC_HTTP_PORT: String(port), MCPFABRIC_TOOLSETS: "world,readonly",
  MCPFABRIC_DATA_DIR: root, MCBRIDGE_MONITOR_CONFIG: config };
delete env.MCPFABRIC_TOKEN;

function start() {
  return spawn(bin, ["serve"], { env, windowsHide: true, stdio: ["ignore", "ignore", "inherit"] });
}

async function stop(child) {
  if (child.exitCode !== null || child.signalCode !== null) return;
  const ended = once(child, "exit");
  child.kill();
  await ended;
}

async function until(check) {
  for (let attempt = 0; attempt < 70; attempt++) {
    let data;
    try { data = await fetch(url + "/api/overview", { signal: AbortSignal.timeout(1000) }).then(r => r.json()); }
    catch { /* the local process is starting */ }
    if (data && check(data)) return data;
    await wait(150);
  }
  throw Error("Timed out waiting for the expected daemon state");
}

let daemon = start();
let client;
try {
  const first = await until(data => data.edges?.length === 1 && data.meters[0]?.perMinute > 0);
  assert.equal(first.networks.length, 1);
  assert.equal(first.networks[0].stressSU, 256);
  assert.equal(first.devices.find(device => device.position.x === 1).items.contents[0].count, 7);
  const html = await fetch(url).then(r => r.text());
  assert.match(html, /工厂总览/);
  const assets = await Promise.all(["/style.css", "/app.js"].map(asset => fetch(url + asset)));
  assert.ok(assets.every(asset => asset.ok));
  assert.equal((await fetch(url + "/api/overview", { headers: { Origin: "https://example.org" } })).status, 403);
  assert.equal(await new Promise((resolve, reject) => {
    http.get(url + "/api/overview", { headers: { Host: "example.org:" + port } }, response => {
      response.resume();
      resolve(response.statusCode);
    }).on("error", reject);
  }), 403);
  for (const headers of [{ Origin: "null" }, { Host: "example.org:" + port }]) {
    const status = await new Promise((resolve, reject) => {
      const request = http.request(url + "/mcp", { method: "POST", headers }, response => {
        response.resume();
        resolve(response.statusCode);
      }).on("error", reject);
      request.end("{}");
    });
    assert.equal(status, 403);
  }
  client = new Client({ name: "mcbridge-parity", version: "1" });
  const transport = new StreamableHTTPClientTransport(new URL(url + "/mcp"));
  await client.connect(transport);
  const names = (await client.listTools()).tools.map(tool => tool.name);
  assert.ok(names.includes("factory_overview") && !names.includes("set_block"));
  const fromMcp = await client.callTool({ name: "factory_overview", arguments: {} });
  assert.deepEqual(fromMcp.structuredContent.edges, first.edges);
  const series = first.series.find(row => row.id.startsWith("stress:")).id;
  const fromHistory = await client.callTool({ name: "factory_history", arguments: { series, limit: 1 } });
  assert.equal(fromHistory.structuredContent.series[0].points[0][1], 256);
  await transport.terminateSession();
  await client.close();
  client = undefined;
  const afterClose = await until(data => data.timestamp > fromMcp.structuredContent.timestamp);
  assert.ok(afterClose.meters[0].count > first.meters[0].count);
  region = false;
  await until(data => data.status === "online" && data.devices.length === 1);
  const revoked = await fetch(url + "/api/history?" + new URLSearchParams({ series: "inventory:minecraft:overworld/1/72/0" })).then(r => r.json());
  assert.deepEqual(revoked.series, []);
  authorized = false;
  await until(data => data.status === "unauthorized" && data.devices.length === 0);
  const hidden = await fetch(url + "/api/history").then(r => r.json());
  assert.deepEqual(hidden.series, []);
  await stop(daemon);
  const journal = await readFile(join(root, "mcbridge/factory.jsonl"), "utf8");
  assert.ok(journal.includes("fixture-test-world") && !journal.includes("fixture-read"));
  authorized = true;
  daemon = start();
  await until(data => data.status === "online");
  const recovered = await fetch(url + "/api/history?" + new URLSearchParams({ series })).then(r => r.json());
  assert.ok(recovered.series[0].points.length >= 3, "history should survive the daemon restart");
  assert.ok(calls.every(method => [
    "info.status", "session.info", "telemetry.list", "telemetry.history", "world.inspectBlockEntity",
    "world.inspectCreateKinetic", "telemetry.queryMeter",
  ].includes(method)), "collector must only call approved observations");
  console.log("Daemon: telemetry, authentication, same data over MCP/Web, client disconnect, revoked scope and persisted trends passed.");
} finally {
  await client?.close().catch(() => {});
  await stop(daemon);
  await new Promise(resolve => fixture.close(resolve));
  assert.ok(resolve(dirname(root)) === resolve(tmpdir()) && basename(root).startsWith("mcbridge-test-"));
  await rm(root, { recursive: true, force: true });
}
