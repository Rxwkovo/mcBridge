import { createRequire } from "node:module";
import { readFile, writeFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { TOOLS, recipeTools } from "../../mcp-server/dist/tools.js";
import { groupOfMethod, TOOL_GROUPS, TOOL_PROFILES } from "../../mcp-server/dist/toolsets.js";
import { UNTRUSTED_NOTICE, UNTRUSTED_INSTRUCTIONS } from "../../mcp-server/dist/untrusted.js";
import { AGENT_TOOLS } from "../../mcp-server/dist/agent/tools.js";
import { SCRIPT_TOOLS } from "../../mcp-server/dist/script/tools.js";
import { DASHBOARD_TOOLS } from "../../mcp-server/dist/dashboard/register.js";

const legacy = new URL("../../mcp-server/", import.meta.url);
const require = createRequire(new URL("package.json", legacy));
const { z } = require("zod");
const sdk = new URL("node_modules/@modelcontextprotocol/sdk/dist/esm/server/zod-json-schema-compat.js", legacy);
const { toJsonSchemaCompat } = await import(sdk.href);
const serialize = ({ name, method, title, description, inputSchema, annotations, kind, untrusted, supervised }) => ({
  method, group: groupOfMethod(method), kind, untrusted, supervised,
  tool: { name, title, description, inputSchema: toJsonSchemaCompat(z.object(inputSchema), {
    strictUnions: true, target: "draft-7", pipeStrategy: "input",
  }), annotations },
});
const experiments = {};
for (let mask = 0; mask < 32; mask++) {
  const flags = Array.from({ length: 5 }, (_, bit) => Boolean(mask & (1 << bit)));
  experiments[mask] = recipeTools(...flags).map(serialize);
}
// Split features shared by several profiles into one checked-in row per distinct definition.
const variants = [];
const ids = new Map();
for (const [mask, list] of Object.entries(experiments)) {
  experiments[mask] = list.map(definition => {
    const key = JSON.stringify(definition);
    if (!ids.has(key)) {
      ids.set(key, variants.length);
      variants.push(definition);
    }
    return ids.get(key);
  });
}
const source = await readFile(new URL("src/index.ts", legacy), "utf8");
const start = source.indexOf("const BASE_INSTRUCTIONS =");
const finish = source.indexOf("const AGENT_INSTRUCTIONS =", start);
const instructions = [...source.slice(start, finish).matchAll(/"(?:[^"\\]|\\.)*"/g)]
  .map(([literal]) => JSON.parse(literal)).join("") + UNTRUSTED_INSTRUCTIONS;
const output = JSON.stringify({
  groups: TOOL_GROUPS, profiles: TOOL_PROFILES, instructions, untrustedNotice: UNTRUSTED_NOTICE,
  tools: TOOLS.map(serialize), experiments, variants,
  legacyTools: [...AGENT_TOOLS.map(def => def.name), ...SCRIPT_TOOLS.map(def => def.name), ...DASHBOARD_TOOLS],
}, null, 2) + "\n";
const destination = fileURLToPath(new URL("../src/catalogue.json", import.meta.url));
if (process.argv.includes("--check")) {
  if (await readFile(destination, "utf8") !== output) throw Error("Rust catalogue differs from the TypeScript source");
} else {
  await writeFile(destination, output);
}
