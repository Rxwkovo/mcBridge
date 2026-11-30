import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { mkdtemp, rm } from "node:fs/promises";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { basename, dirname, join, resolve } from "node:path";
import { setTimeout as wait } from "node:timers/promises";

import { Client } from "../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/index.js";
import { StreamableHTTPClientTransport } from "../../mcp-server/node_modules/@modelcontextprotocol/sdk/dist/esm/client/streamableHttp.js";

const binary = resolve(process.argv[2] ?? join(import.meta.dirname, "../target/debug",
  process.platform === "win32" ? "mcbridge.exe" : "mcbridge"));
const prefix = "mcbridge-test-session-";
const data = await mkdtemp(join(tmpdir(), prefix));
const portFor = async (server) => {
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  return server.address().port;
};
const close = async (server) => await new Promise((settled) => server.close(settled));
const reserve = createServer();
const daemonPort = await portFor(reserve);
await close(reserve);
const methods = [];
const player = { x: 0, y: 64, z: 0, health: 20, maxHealth: 20, selectedSlot: 0, dimension: "minecraft:overworld" };
const bridge = createServer(async (request, response) => {
  if (request.url !== "/rpc") {
    response.writeHead(404).end();
    return;
  }
  try {
    const chunks = [];
    for await (const chunk of request) chunks.push(chunk);
    const { method } = JSON.parse(Buffer.concat(chunks).toString());
    if (request.headers.authorization !== "Bearer isolated-test") {
      response.writeHead(401).end("{}");
      return;
    }
    methods.push(method);
    const fixture = {
      "player.getState": player,
      "nav.status": { active: true, state: "moving" },
      "perception.entities": { entities: [] },
      "telemetry.list": { monitors: [] },
    };
    response
      .writeHead(200, { "Content-Type": "application/json" })
      .end(JSON.stringify({ ok: true, result: fixture[method] ?? {} }));
  } catch {
    response.writeHead(400).end("{}");
  }
});
const bridgePort = await portFor(bridge);
const base = "http://127.0.0.1:" + daemonPort;
let child;
const clients = [];
let childError = "";

async function start() {
  const env = { ...process.env };
  for (const key of Object.keys(env)) {
    if (key.toUpperCase() === "PATH") delete env[key];
  }
  delete env.MCBRIDGE_MONITOR_CONFIG;
  // Only the test driver depends on Node. Give the daemon no Node command, script or PATH.
  Object.assign(env, {
    PATH: data,
    MCBRIDGE_LEGACY_ENTRY: join(data, "missing.js"),
    MCBRIDGE_LEGACY_NODE: join(data, "missing-node.exe"),
    MCPFABRIC_TOOLSETS: "agent,script",
    MCPFABRIC_AGENT: "1",
    MCPFABRIC_SCRIPTS: "1",
    MCPFABRIC_URL: "http://127.0.0.1:" + bridgePort,
    MCPFABRIC_TOKEN: "isolated-test",
    MCPFABRIC_HTTP_PORT: String(daemonPort),
    MCPFABRIC_DATA_DIR: data,
    MCPFABRIC_WORLD: "sp:rust-skills-e2e",
  });
  child = spawn(binary, ["serve"], {
    cwd: data,
    env,
    stdio: ["ignore", "ignore", "pipe"],
    windowsHide: true,
  });
  child.once("error", (error) => { childError += error.message; });
  child.stderr.setEncoding("utf8").on("data", (chunk) => { childError += chunk; });
  await eventually(async () => (await fetch(base + "/", { signal: AbortSignal.timeout(500) })).ok, "daemon startup");
}

async function stop() {
  if (child?.pid && child.exitCode === null && child.signalCode === null) {
    const exited = once(child, "exit");
    child.kill();
    await exited;
  }
}

async function eventually(predicate, label) {
  const until = Date.now() + 8000;
  do {
    if (await Promise.resolve().then(predicate).catch(() => false)) return;
    await wait(20);
  } while (Date.now() < until);
  throw new Error(label + " did not occur\n" + childError);
}

async function connect() {
  const transport = new StreamableHTTPClientTransport(new URL(base + "/mcp"));
  const client = new Client({ name: "script-skills-native-test", version: "0.1.0" });
  await client.connect(transport);
  const session = { client, transport };
  clients.push(session);
  return session;
}

async function call({ client }, name, args = {}) {
  const result = await client.callTool({ name, arguments: args });
  return { failed: !!result.isError, text: result.content[0].text };
}

try {
  await start();
  let a = await connect();
  const b = await connect();
  assert.match((await call(a, "list_skills")).text, /^no skills yet/);
  const bad = await call(a, "save_skill", { name: "broken", description: "bad", code: "return };" });
  assert.ok(bad.failed, bad.text);
  assert.match(bad.text, /^not saved: SyntaxError/);
  const code = "return (await mc.get_self()).y + mc.args.offset;";
  assert.match((await call(a, "save_skill", { name: "height", description: "Height plus offset", code })).text, /^saved skill height/);
  assert.equal((await call(b, "list_skills", { name: "height" })).text, "height — Height plus offset · never run\n---\n" + code);
  assert.match((await call(b, "run_skill", { name: "height", args: { offset: 2 } })).text, /result: 66/);
  assert.match((await call(a, "list_skills")).text, /height — Height plus offset · 1 run, last ok/);
  assert.match((await call(a, "save_skill", { name: "height", description: "updated", code })).text, /^replaced skill height/);
  assert.match((await call(b, "list_skills")).text, /height — updated · 1 run, last ok/);

  methods.length = 0;
  const pending = call(a, "run_script", { code: "await mc.get_self(); await mc.sleep(10000); return 1;" }).catch(() => {});
  await eventually(() => methods.includes("player.getState"), "script bridge call");
  const blocked = await call(b, "run_script", { code: "return 2;" });
  assert.ok(blocked.failed, blocked.text);
  assert.match(blocked.text, /another MCP session is running a script/);
  const jobBlocked = await call(b, "explore", {});
  assert.ok(jobBlocked.failed, jobBlocked.text);
  assert.match(jobBlocked.text, /A script is running/);
  const scriptTerminatedAt = performance.now();
  await a.transport.terminateSession();
  await a.client.close();
  await pending;
  await eventually(() => methods.includes("interact.stopBreaking"), "body cleanup");
  const scriptCleanupMs = Math.round(performance.now() - scriptTerminatedAt);
  assert.ok(scriptCleanupMs < 4000, "script cleanup took " + scriptCleanupMs + " ms");
  assert.deepEqual(methods.filter((method) => ["control.stop", "nav.stop", "interact.stopBreaking"].includes(method)),
    ["control.stop", "nav.stop", "interact.stopBreaking"]);
  await eventually(async () => !(await call(b, "run_script", { code: "return 2;" })).failed, "script lock release");
  const job = await call(b, "travel_to", { x: 10, y: 64, z: 0 });
  assert.ok(!job.failed, job.text);
  await eventually(() => methods.includes("nav.pathTo"), "job navigation");
  const jobId = Number(job.text.match(/#(\d+)/)?.[1]);
  assert.ok(Number.isSafeInteger(jobId), job.text);
  const scriptBlocked = await call(b, "run_script", { code: "return 3;" });
  assert.ok(scriptBlocked.failed, scriptBlocked.text);
  assert.match(scriptBlocked.text, /Job #\d+ \(travel\) is running/);
  const c = await connect();
  const invisible = await call(c, "job_status", { id: jobId });
  assert.equal(invisible.text, "no job of this session; another MCP session is running one");
  const blockedByOtherJob = await call(c, "run_script", { code: "return 4;" });
  assert.match(blockedByOtherJob.text, /Another MCP session is running a job/);
  const cleanupStart = methods.length;
  const jobTerminatedAt = performance.now();
  await b.transport.terminateSession();
  await b.client.close();
  await eventually(() => methods.slice(cleanupStart).includes("interact.stopBreaking"), "job cleanup");
  const jobCleanupMs = Math.round(performance.now() - jobTerminatedAt);
  assert.ok(jobCleanupMs < 4000, "job cleanup took " + jobCleanupMs + " ms");
  assert.deepEqual(methods.slice(cleanupStart).filter((method) => ["nav.stop", "interact.stopBreaking"].includes(method)),
    ["nav.stop", "interact.stopBreaking"]);
  await eventually(async () => (await call(c, "job_status", { id: jobId })).text === "no jobs yet", "job lock release");
  assert.match((await call(c, "run_script", { code: "return 4;" })).text, /result: 4/);
  await c.transport.terminateSession();
  await c.client.close();
  await stop();

  await start();
  a = await connect();
  assert.match((await call(a, "list_skills")).text, /height — updated · 1 run, last ok/);
  assert.equal((await call(a, "delete_skill", { name: "height" })).text, "deleted skill height");
  assert.ok((await call(a, "delete_skill", { name: "height" })).failed);
  console.log("Native MCP skill CRUD, persistence, shared session and job locks, cancellation and cleanup passed without Node in the daemon");
  console.log("HTTP DELETE cleanup observed in " + scriptCleanupMs + " ms for script and " + jobCleanupMs + " ms for job");
} finally {
  for (const { client } of clients) await client.close().catch(() => {});
  await stop();
  await close(bridge);
  assert.equal(resolve(dirname(data)), resolve(tmpdir()));
  assert.ok(basename(data).startsWith(prefix));
  await rm(data, { recursive: true, force: true });
}
