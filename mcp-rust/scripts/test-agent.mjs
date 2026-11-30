// Build the TypeScript test fixtures with npm test in mcp-server first.
import assert from "node:assert/strict";
import { createServer } from "node:http";
import { mkdtemp, rm } from "node:fs/promises";
import { dirname, join, resolve } from "node:path";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
import { test } from "node:test";

const repo = fileURLToPath(new URL("../../", import.meta.url));
const require = createRequire(new URL("../../mcp-server/package.json", import.meta.url));
const { Client } = require("@modelcontextprotocol/sdk/client/index.js");
const { StdioClientTransport } = require("@modelcontextprotocol/sdk/client/stdio.js");
const { FakeWorld, vanillaRecipes } = await import("../../mcp-server/.test-build/test/fake-world.js");
const bin = resolve(process.argv[2] ?? process.env.MCBRIDGE_PARITY_BIN
  ?? join(repo, "mcp-rust", "target", "debug", process.platform === "win32" ? "mcbridge.exe" : "mcbridge"));
const temp = join(repo, "mcp-server", ".test-build");

async function suite(t) {
  const world = new FakeWorld();
  const dir = await mkdtemp(join(temp, "mcbridge-rust-actions-"));
  const http = createServer(async (req, res) => {
    if (req.url !== "/rpc") return res.writeHead(404).end();
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const { method, params } = JSON.parse(Buffer.concat(chunks).toString());
    let body;
    try {
      const result = await world.call(method, params);
      body = { ok: true, result };
    } catch (error) {
      body = { ok: false, error: { code: error.code, message: error.message } };
    }
    res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(body));
  });
  await new Promise(resolve => http.listen(0, "127.0.0.1", resolve));
  const inherited = Object.fromEntries(Object.entries(process.env).filter(([key]) => key.toLowerCase() !== "path"));
  const env = {
    ...inherited, PATH: process.platform === "win32" ? join(process.env.SystemRoot ?? "C:\\Windows", "System32") : "/nonexistent",
    MCPFABRIC_URL: "http://127.0.0.1:" + http.address().port,
    MCPFABRIC_TOKEN: "mock", MCPFABRIC_DATA_DIR: dir, MCPFABRIC_AGENT: "1", MCPFABRIC_SCRIPTS: "0",
  };
  delete env.MCPFABRIC_TRANSPORT;
  delete env.MCPFABRIC_TOOLSETS;
  delete env.MCPFABRIC_WORLD;
  const transport = new StdioClientTransport({ command: bin, args: ["stdio"], cwd: dir, env, stderr: "inherit" });
  const client = new Client({ name: "rust-actions-parity", version: "1.0.0" });
  t.after(async () => {
    await client.close();
    http.closeAllConnections();
    await new Promise(resolve => http.close(resolve));
    assert.ok(resolve(dirname(dir)) === resolve(temp) && dir.includes("mcbridge-rust-actions-"));
    await rm(dir, { recursive: true, force: true });
  });
  await client.connect(transport);
  const tool = async (name, args = {}) => {
    const result = await client.callTool({ name, arguments: args });
    assert.equal(result.isError ?? false, false, name + ": " + result.content[0]?.text);
    return result.content[0].text;
  };
  return { world, tool };
}

test("collect checks ore tool, selects pickaxe, mines and picks up drops", async t => {
  const {world, tool} = await suite(t);
  world.set({x:6,y:64,z:2},"minecraft:iron_ore").set({x:9,y:64,z:-3},"minecraft:iron_ore");
  assert.match(await tool("collect_blocks",{blocks:["iron_ore"],count:2,waitSeconds:20}), /\[failed\][\s\S]*drops nothing without the right tool/);
  world.give("minecraft:stone_pickaxe",1,3);
  assert.match(await tool("collect_blocks",{blocks:["iron_ore"],count:2,waitSeconds:30}), /\[done\][\s\S]*broke 2\/2 iron_ore; inventory \+raw_iron×2/);
  assert.equal(world.player.selected,3);
});

test("collect tunnels only when allowed", async t => {
  const {world, tool} = await suite(t);
  world.give("minecraft:stone_pickaxe",1,0);
  const ore = {x:5,y:62,z:3};
  world.set(ore,"minecraft:iron_ore");
  for (const [x,y,z] of [[1,0,0],[-1,0,0],[0,-1,0],[0,0,1],[0,0,-1]]) {
    world.set({x:ore.x+x,y:ore.y+y,z:ore.z+z},"minecraft:stone");
  }
  assert.match(await tool("collect_blocks",{blocks:["iron_ore"],count:1,dig:false,waitSeconds:20}), /\[failed\][\s\S]*only buried iron_ore left[\s\S]*digging is off/);
  assert.match(await tool("collect_blocks",{blocks:["iron_ore"],count:1,waitSeconds:30}), /\[done\][\s\S]*broke 1\/1 iron_ore/);
});

test("collect defends from hostile mobs and leaves creepers alone", async t => {
  const {world, tool} = await suite(t);
  world.set({x:6,y:64,z:2},"minecraft:oak_log").set({x:-5,y:64,z:7},"minecraft:oak_log");
  world.mobs.push({uuid:"zombie-1",type:"minecraft:zombie",x:2,y:64,z:1,health:20},{uuid:"creeper-1",type:"minecraft:creeper",x:1,y:64,z:0,health:20});
  assert.match(await tool("collect_blocks",{blocks:["oak_log"],count:2,waitSeconds:30}), /\[done\][\s\S]*broke 2\/2 oak_log; inventory \+oak_log×2/);
  assert.equal(world.drops.length,0);
  assert.ok(world.calls.includes("attack:zombie-1"));
  assert.ok(!world.calls.includes("attack:creeper-1"));
});

test("craft plans a table, reserves materials, places it, crafts and closes", async t => {
  const {world, tool} = await suite(t);
  world.recipes = vanillaRecipes();
  world.give("minecraft:oak_log",2,0);
  assert.match(await tool("craft_item",{item:"wooden_pickaxe",waitSeconds:30}), /\[failed\][\s\S]*missing materials \(a crafting table is needed too\)/);
  world.give("minecraft:oak_log",1,0);
  assert.match(await tool("craft_item",{item:"wooden_pickaxe",waitSeconds:30}), /\[done\]/);
  assert.equal(world.count("minecraft:wooden_pickaxe"),1);
  assert.equal(world.count("minecraft:oak_log"),0);
  assert.ok([...world.blocks.values()].includes("minecraft:crafting_table"));
  assert.equal(world.open,null);
  assert.match(await tool("craft_item",{item:"stick",count:4,waitSeconds:30}), /\[done\]/);
});

test("plan reports material cycles, missing items, and remembered storage", async t => {
  const {world, tool} = await suite(t);
  world.recipes = vanillaRecipes();
  world.set({x:2,y:64,z:1},"minecraft:chest");
  world.containers.set("2,64,1",new Map([[0,{id:"minecraft:raw_iron",count:5}]]));
  assert.match(await tool("open_container",{x:2,y:64,z:1}), /contents: raw_iron×5/);
  assert.equal(await tool("close_container"),"closed");
  const plan = await tool("plan_craft",{item:"iron_pickaxe"});
  assert.match(plan, /gather: raw_iron×3/);
  assert.match(plan, /in remembered storage:\n  #1 chest @ 2 64 1: raw_iron×5/);
  assert.match(await tool("get_recipes",{item:"stick"}), /^crafting 1×2: stick×4 ← oak_planks\|birch_planks\|spruce_planks/);
  assert.match(await tool("plan_craft",{item:"iron_block"}), /gather: raw_iron×9/);
  assert.match(await tool("plan_craft",{item:"iron_pickaxe",knownOnly:true}), /gather: iron_pickaxe×1/);
});

test("travel reaches an observed place and explore visits and maps a frontier", async t => {
  const {world, tool} = await suite(t);
  await tool("remember",{kind:"place",title:"Far camp",x:120,y:64,z:-30});
  assert.match(await tool("travel_to",{place:1,waitSeconds:30}), /\[done\]/);
  assert.ok(Math.abs(world.player.x-120)<4);
  assert.match(await tool("explore",{legs:1,waitSeconds:30}), /\[done\][\s\S]*done: 1 leg, \+\d+ chunks mapped/);
  assert.ok(world.calls.includes("nav.pathTo"));
  assert.match(await tool("travel_to",{x:-200,z:500,waitSeconds:0}), /\[running\]/);
  assert.match(await tool("job_cancel"), /cancelled job/);
});

test("map reports explored chunks, containers, and frontiers", async t => {
  const { world, tool } = await suite(t);
  world.set({ x: 20, y: 64, z: 4 }, "minecraft:chest");
  world.set({ x: 8, y: 60, z: 8 }, "minecraft:coal_ore");
  assert.equal(await tool("explore_next"), "the map is empty here — run observe first");
  const report = await tool("observe", { radius: 1, find: ["coal_ore"] });
  assert.match(report, /9 chunks \(9 new\)/);
  assert.match(report, /new places: #1 chest/);
  assert.match(report, /found: coal_ore @ 8 60 8/);
  const rows = (await tool("map_view", { radius: 2 })).split("\n");
  assert.match(rows[0], /^north ↑ · 1 char = 1 chunk/);
  assert.deepEqual(rows.slice(1, 6), ["?????", "?...?", "?.@C?", "?...?", "?????"]);
  assert.match(rows[6], /C storage/);
  const next = (await tool("explore_next", { count: 2 })).split("\n");
  assert.equal(next.length, 2);
  for (const line of next) assert.match(line, /^chunk -?\d+,-?\d+ → walk to/);
});

test("memory recalls by text, verifies the world and follows container transfers", async t => {
  const { world, tool } = await suite(t);
  const chest = { x: 2, y: 64, z: 1 };
  world.set(chest, "minecraft:chest");
  world.containers.set("2,64,1", new Map([[0, { id: "minecraft:raw_iron", count: 5 }]]));
  const opened = await tool("open_container", chest);
  assert.match(opened, /^opened chest @ 2 64 1 \(generic_9x3, 27 slots\) · memory #1\ncontents: raw_iron×5$/);
  assert.match(await tool("container_transfer", { direction: "take", item: "raw_iron" }),
    /^took raw_iron×5 · memory #1 updated\ncontainer now: empty$/);
  assert.equal(world.count("minecraft:raw_iron"), 5);
  assert.equal(await tool("close_container"), "closed");
  assert.equal(world.open, null);
  assert.match(await tool("memory_verify"), /1 checked · 0 invalid\n#1 chest @ 2 64 1: valid/);
  world.blocks.delete("2,64,1");
  assert.match(await tool("memory_verify"), /1 invalid\n#1 chest @ 2 64 1: gone \(now air\)/);
  assert.match(await tool("remember", { title: "Village to the east", body: "has a blacksmith" }), /remembered #2 note/);
  await tool("remember", { title: "Mineshaft entrance" });
  const hits = await tool("recall", { query: "village", fresh: true });
  assert.match(hits, /# recall "village" · 1 hit[\s\S]*#2 note "Village to the east"/);
  assert.doesNotMatch(hits, /Mineshaft/);
  assert.match(await tool("memory_update", { id: 2, title: "East Village", tags: ["base"] }), /^updated #2 note "East Village"/);
  assert.match(await tool("recall", { ids: [2] }), /#2 note "East Village"/);
  assert.equal(await tool("memory_update", { id: 2, delete: true }), "deleted #2");
});

test("goals maintain subgoal state and the brief summarizes the next task", async t => {
  const { world, tool } = await suite(t);
  world.give("minecraft:oak_log", 3);
  assert.equal(await tool("goal_list"), "no goals yet — add one with goal_add");
  assert.match(await tool("goal_add", { title: "Iron kit", doneWhen: "iron pickaxe" }),
    /^added #1 \[pending\] Iron kit\nnext: #1 Iron kit/);
  assert.match(await tool("goal_add", { title: "Mine iron", parent: 1, activate: true }),
    /^added #2 \[active\] Mine iron under #1/);
  const brief = await tool("agent_brief");
  assert.match(brief, /^# brief · world sp:test · memory 0 entries · map 0 chunks/);
  assert.match(brief, /inventory: oak_log×3/);
  assert.match(brief, /goal: #1 Iron kit › #2 Mine iron/);
  assert.match(await tool("goal_update", { id: 2, status: "done", outcome: "12 raw iron" }),
    /^#2 \[done\] Mine iron\nall subgoals of #1 are closed/);
  assert.match(await tool("goal_update", { id: 1, status: "done" }), /no open goals left/);
  assert.equal(await tool("goal_update", { id: 1, delete: true }), "deleted #1 and its subgoals");
});

test("cancelling a craft closes its table and releases navigation and mining", { timeout: 15_000 }, async t => {
  const { world, tool } = await suite(t);
  world.recipes = vanillaRecipes();
  world.give("minecraft:oak_planks", 3, 0);
  world.give("minecraft:stick", 2, 1);
  world.set({ x: 2, y: 64, z: 1 }, "minecraft:crafting_table");
  const original = world.call.bind(world);
  let placed;
  const waitingForRecipe = new Promise(resolve => { placed = resolve; });
  world.call = (method, params) => {
    if (method === "craft.place") {
      assert.equal(world.open?.type, "minecraft:crafting");
      placed();
      return Promise.resolve({ placed: false });
    }
    return original(method, params);
  };
  assert.match(await tool("craft_item", { item: "wooden_pickaxe", waitSeconds: 0 }), /\[running\]/);
  await waitingForRecipe;
  assert.match(await tool("job_cancel"), /^cancelled job #1 \(craft\)$/);
  assert.match(await tool("job_status"), /\[cancelled\]/);
  assert.equal(world.open, null);
  assert.ok(world.calls.includes("nav.stop"));
  assert.ok(world.calls.includes("interact.stopBreaking"));
});
