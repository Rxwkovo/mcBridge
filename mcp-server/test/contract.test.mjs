import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

// Runs against the compiled server: npm run build first (npm test does).
import { AGENT_TOOLS } from "../dist/agent/tools.js";
import { SCRIPT_TOOLS } from "../dist/script/tools.js";
import { TOOLS, EXPERIMENTAL_AERO_TOOLS, EXPERIMENTAL_AERO_SOLVER_TOOLS, EXPERIMENTAL_AERO_TEST_TOOLS, recipeTools, EXPERIMENTAL_PRODUCTION_TOOLS, EXECUTION_EVIDENCE_TOOL, MATERIAL_PROVENANCE_TOOL } from "../dist/tools.js";

const repoRoot = join(dirname(fileURLToPath(import.meta.url)), "..", "..");

function filesEndingWith(dir, suffix) {
  return readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) return filesEndingWith(path, suffix);
    return entry.name.endsWith(suffix) ? [path] : [];
  });
}

/** Bridge methods the mod registers (router.register("method", ...)) in src/. */
function registeredMethods() {
  const methods = new Set();
  for (const file of filesEndingWith(join(repoRoot, "src"), ".java")) {
    for (const match of readFileSync(file, "utf8").matchAll(/router\.register\("([^"]+)"/g)) methods.add(match[1]);
  }
  return methods;
}

/** Bridge methods the MCP server calls itself (bridge.call("method", ...)) in mcp-server/src/: the agent runtime, the supervisor session. */
function agentMethods() {
  const methods = new Set();
  for (const file of filesEndingWith(join(repoRoot, "mcp-server", "src"), ".ts")) {
    for (const match of readFileSync(file, "utf8").matchAll(/bridge\.call(?:<[^>]*>)?\(\s*"([^"]+)"/g)) methods.add(match[1]);
  }
  return methods;
}

test("every tool calls a bridge method the mod registers, and every method is used", () => {
  // Explicitly opt-in RPCs are not part of the default MCP catalogue.
  const registered = new Set([...registeredMethods()].filter((m) => !m.startsWith("experimental.")));
  const agent = agentMethods();
  assert.ok(agent.size > 0, "no bridge.call calls found under mcp-server/src/");
  const used = new Set([...TOOLS.map((tool) => tool.method), ...agent]);
  assert.ok(registered.size > 0, "no router.register calls found under src/");
  assert.deepEqual([...used].filter((m) => !registered.has(m)).sort(), [], "tools calling a method the mod does not register");
  assert.deepEqual([...registered].filter((m) => !used.has(m)).sort(), [], "registered methods no tool or agent skill uses");
});

test("experimental probe RPCs stay opt-in and are absent from the MCP catalogue", () => {
  const experimental = [...registeredMethods()].filter((m) => m.startsWith("experimental.probe")).sort();
  assert.deepEqual(experimental, ["experimental.probeCancel", "experimental.probeClose", "experimental.probeCreate", "experimental.probeLeaseCheck", "experimental.probeNext", "experimental.probeOpen", "experimental.probeSnapshot"]);
  const entry = readFileSync(join(repoRoot, "src", "main", "java", "dev", "mcpfabric", "neoforge", "NeoForgeEntrypoint.java"), "utf8");
  assert.match(entry, /if\s*\(Boolean\.getBoolean\("mechagent\.experimentalCapabilityProbe"\)\)\s*ProbeHandlers\.register/);
  assert.deepEqual(TOOLS.filter((tool) => experimental.includes(tool.method)).map((tool) => tool.method), []);
});

test("experimental recipe RPCs stay opt-in and preserve the default catalogue", () => {
  const experimental = [...registeredMethods()].filter((m) => m.startsWith("experimental.recipe")).sort();
  assert.deepEqual(experimental, ["experimental.recipeCapabilities", "experimental.recipeFind", "experimental.recipeGraph", "experimental.recipeInspect"]);
  const entry = readFileSync(join(repoRoot, "src", "main", "java", "dev", "mcpfabric", "neoforge", "NeoForgeEntrypoint.java"), "utf8");
  assert.match(entry, /if\s*\(Boolean\.getBoolean\("mechagent\.experimentalRecipeIntelligence"\)\)\s*RecipeHandlers\.register/);
  assert.deepEqual(TOOLS.filter((tool) => experimental.includes(tool.method)), []);
});

test("experimental production tools require a separate opt-in and use read-only RPCs", () => {
  const methods = registeredMethods();
  const entry = readFileSync(join(repoRoot, "src", "main", "java", "dev", "mcpfabric", "neoforge", "NeoForgeEntrypoint.java"), "utf8");
  const readAccess = readFileSync(join(repoRoot, "src", "main", "java", "dev", "mcpfabric", "bridge", "ReadAccess.java"), "utf8");
  assert.match(entry, /experimentalRecipeIntelligence"\) && Boolean.getBoolean\("mechagent.experimentalProductionFeasibility"\)\)\s*FeasibilityHandlers\.register/);
  for (const tool of EXPERIMENTAL_PRODUCTION_TOOLS) {
    assert.ok(methods.has(tool.method));
    assert.ok(readAccess.includes('"' + tool.method + '"'));
    assert.equal(tool.annotations.readOnlyHint, true);
    assert.ok(recipeTools(true).includes(tool));
    assert.ok(!recipeTools(false).includes(tool));
    assert.ok(!TOOLS.includes(tool));
  }
  assert.ok(recipeTools(true).find(t => t.name === "query_recipe_graph").inputSchema.captureRoutes);
  assert.ok(!recipeTools(false).find(t => t.name === "query_recipe_graph").inputSchema.captureRoutes);
});

test("every tool states all four MCP hints, consistently", () => {
  const hints = ["readOnlyHint", "destructiveHint", "idempotentHint", "openWorldHint"];
  for (const tool of [...TOOLS, ...AGENT_TOOLS, ...SCRIPT_TOOLS]) {
    for (const hint of hints) assert.equal(typeof tool.annotations?.[hint], "boolean", `${tool.name} lacks ${hint}`);
    if (tool.annotations.readOnlyHint) assert.equal(tool.annotations.destructiveHint, false, `${tool.name} is read-only but destructive`);
  }
  const run = TOOLS.find((tool) => tool.name === "run_command");
  assert.deepEqual(run.annotations, { readOnlyHint: false, destructiveHint: true, idempotentHint: false, openWorldHint: true });
  // A script can do what run_command and send_chat do.
  for (const name of ["run_script", "run_skill"]) {
    assert.deepEqual(SCRIPT_TOOLS.find((tool) => tool.name === name).annotations, run.annotations, `${name} hints`);
  }
});

test("execution evidence is an independently gated read-only world tool", () => {
  const evidence = EXECUTION_EVIDENCE_TOOL;
  assert.ok(registeredMethods().has(evidence.method));
  assert.ok(recipeTools(true, true).includes(evidence));
  assert.ok(!recipeTools(true).includes(evidence));
  assert.ok(!recipeTools(false, true).includes(evidence));
  assert.ok(!TOOLS.includes(evidence));
  assert.equal(evidence.annotations.readOnlyHint, true);
});

test("material provenance requires every experimental layer and uses read-only RPC", () => {
  const tool = MATERIAL_PROVENANCE_TOOL;
  assert.ok(registeredMethods().has(tool.method));
  assert.ok(recipeTools(true, true, true).includes(tool));
  assert.ok(!recipeTools(true, true).includes(tool));
  assert.ok(!recipeTools(true, false, true).includes(tool));
  assert.ok(!TOOLS.includes(tool));
  assert.equal(tool.annotations.readOnlyHint, true);
});

test("factory plans and fluid closure have independent experimental gates", () => {
  assert.ok(!recipeTools(true, true, true).some(t => t.name === "create_factory_plan"));
  const planner = recipeTools(true, false, false, false, true).find(t => t.name === "create_factory_plan");
  assert.ok(registeredMethods().has(planner.method));
  assert.equal(planner.annotations.readOnlyHint, true);
  assert.ok(!recipeTools(false, true, true, true, true).includes(planner));
  assert.ok(!recipeTools(true, true, true).find(t => t.name === "trace_material_provenance").inputSchema.fluidId);
  assert.ok(recipeTools(true, true, true, true).find(t => t.name === "trace_material_provenance").inputSchema.fluidId);
});

test("experimental aero telemetry RPCs stay opt-in, gated, read-only, and preserve the default catalogue", () => {
  const aeroMethods = [...registeredMethods()].filter((m) => m.startsWith("experimental.aero") && !m.startsWith("experimental.aeroTest")).sort();
  assert.deepEqual(aeroMethods, [
    "experimental.aeroCatalog",
    "experimental.aeroSublevelState",
    "experimental.aeroSublevels",
    "experimental.aeroTrace",
  ]);
  const entry = readFileSync(join(repoRoot, "src", "main", "java", "dev", "mcpfabric", "neoforge", "NeoForgeEntrypoint.java"), "utf8");
  assert.match(entry, /AeroTelemetryHandlers\.enabled\(\)/);
  assert.match(entry, /AeroTestHandlers\.enabled\(\)/);
  const handlers = readFileSync(join(repoRoot, "src", "main", "java", "dev", "mcpfabric", "neoforge", "AeroTelemetryHandlers.java"), "utf8");
  assert.match(handlers, /Boolean\.getBoolean\("mechagent\.experimentalAeroTelemetry"\)/);
  const testHandlers = readFileSync(join(repoRoot, "src", "main", "java", "dev", "mcpfabric", "neoforge", "AeroTestHandlers.java"), "utf8");
  assert.match(testHandlers, /Boolean\.getBoolean\("mechagent\.experimentalAeroTestPrimitives"\)/);
  const readAccess = readFileSync(join(repoRoot, "src", "main", "java", "dev", "mcpfabric", "bridge", "ReadAccess.java"), "utf8");
  assert.deepEqual(EXPERIMENTAL_AERO_TOOLS.map((t) => t.method).sort(), aeroMethods);
  for (const tool of EXPERIMENTAL_AERO_TOOLS) {
    assert.ok(!TOOLS.includes(tool), `${tool.name} must stay out of default TOOLS`);
    assert.ok(readAccess.includes('"' + tool.method + '"'), `${tool.method} must be in ReadAccess`);
    assert.equal(tool.annotations.readOnlyHint, true);
    assert.equal(tool.annotations.destructiveHint, false);
    assert.equal(tool.annotations.idempotentHint, true);
    assert.equal(tool.annotations.openWorldHint, false);
    assert.equal(tool.untrusted, true);
  }
  const aeroTestMethods = [...registeredMethods()].filter((m) => m.startsWith("experimental.aeroTest")).sort();
  assert.deepEqual(EXPERIMENTAL_AERO_TEST_TOOLS.map((t) => t.method).sort(), aeroTestMethods);
  for (const tool of EXPERIMENTAL_AERO_TEST_TOOLS) {
    assert.ok(!TOOLS.includes(tool), `${tool.name} must stay out of default TOOLS`);
    assert.ok(!readAccess.includes('"' + tool.method + '"'), `${tool.method} must NEVER be in ReadAccess`);
    assert.equal(tool.annotations.readOnlyHint, false);
  }
});

test("tool names are unique across the bridge, agent and script tools", () => {
  const names = [...TOOLS, ...AGENT_TOOLS, ...SCRIPT_TOOLS, ...EXPERIMENTAL_AERO_TOOLS, ...EXPERIMENTAL_AERO_SOLVER_TOOLS, ...EXPERIMENTAL_AERO_TEST_TOOLS].map((tool) => tool.name);
  assert.equal(new Set(names).size, names.length);
  for (const tool of EXPERIMENTAL_AERO_SOLVER_TOOLS) {
    assert.ok(!TOOLS.some((t) => t.name === tool.name), `${tool.name} must stay out of default TOOLS`);
    assert.equal(tool.annotations.readOnlyHint, true);
    assert.equal(tool.annotations.destructiveHint, false);
  }
});

test("the read-only token allows exactly the methods of the read-only bridge tools", () => {
  const java = readFileSync(join(repoRoot, "src", "main", "java", "dev", "mcpfabric", "bridge", "ReadAccess.java"), "utf8");
  const block = /Set\.of\(([\s\S]*?)\);/.exec(java)[1];
  const allowed = new Set([...block.matchAll(/"([^"]+)"/g)].map((m) => m[1]));
  const registered = registeredMethods();
  assert.deepEqual([...allowed].filter((m) => !registered.has(m)).sort(), [], "ReadAccess lists methods the mod does not register");
  // Supervised reads run under a grant of a supervisor session, which only the full token can open.
  const readTools = TOOLS.filter((t) => t.annotations.readOnlyHint && !t.supervised);
  assert.deepEqual(readTools.filter((t) => !allowed.has(t.method)).map((t) => `${t.name} (${t.method})`).sort(), [], "read-only tools the read token cannot call");
  const writing = TOOLS.filter((t) => !t.annotations.readOnlyHint && allowed.has(t.method));
  assert.deepEqual(writing.map((t) => t.name).sort(), [], "ReadAccess allows a method of a tool that is not read-only");
});
