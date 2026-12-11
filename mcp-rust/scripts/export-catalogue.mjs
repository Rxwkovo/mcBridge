import { createRequire } from "node:module";
import { readFile, writeFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { EXPERIMENTAL_AERO_SOLVER_TOOLS, EXPERIMENTAL_AERO_TEST_TOOLS, EXPERIMENTAL_AERO_TOOLS, TOOLS, recipeTools } from "../../mcp-server/dist/tools.js";
import { groupOfMethod, TOOL_GROUPS, TOOL_PROFILES } from "../../mcp-server/dist/toolsets.js";
import { UNTRUSTED_NOTICE, UNTRUSTED_INSTRUCTIONS } from "../../mcp-server/dist/untrusted.js";
import { AGENT_TOOLS } from "../../mcp-server/dist/agent/tools.js";
import { SCRIPT_TOOLS } from "../../mcp-server/dist/script/tools.js";
import { registerDashboard } from "../../mcp-server/dist/dashboard/register.js";
import { dashboardHtml } from "../../mcp-server/dist/dashboard/view.js";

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
const local = (type, { name, title, description, inputSchema, annotations, needsRuntime }) => ({
  type, needsRuntime,
  tool: { name, title, description, inputSchema: toJsonSchemaCompat(z.object(inputSchema), {
    strictUnions: true, target: "draft-7", pipeStrategy: "input",
  }), annotations },
});
const fromSdk = async path => import(new URL(`node_modules/@modelcontextprotocol/sdk/dist/esm/${path}.js`, legacy));
const { McpServer } = await fromSdk("server/mcp");
const { Client } = await fromSdk("client/index");
const { InMemoryTransport } = await fromSdk("inMemory");
const app = new McpServer({ name: "catalogue-export", version: "0.0.0" });
registerDashboard(app, {}, {});
const [clientTransport, serverTransport] = InMemoryTransport.createLinkedPair();
const client = new Client({ name: "catalogue-export", version: "0.0.0" });
await app.connect(serverTransport);
await client.connect(clientTransport);
const { tools: appTools } = await client.listTools();
const { resources: [dashboardResource] } = await client.listResources();
await client.close();
await app.close();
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
const instructionText = name => {
  const text = source.split(`const ${name}_INSTRUCTIONS =`)[1].split(/;\r?\n/)[0];
  return [...text.matchAll(/"(?:[^"\\]|\\.)*"/g)].map(([literal]) => JSON.parse(literal)).join("");
};
const extensions = [
  ...AGENT_TOOLS.map(def => local("agent", def)),
  ...SCRIPT_TOOLS.map(def => local("script", def)),
  ...EXPERIMENTAL_AERO_SOLVER_TOOLS.map(def => local("aero", def)),
  ...appTools.map(tool => ({ type: "dashboard", tool })),
];
const output = JSON.stringify({
  groups: TOOL_GROUPS, profiles: TOOL_PROFILES, instructions: instructionText("BASE") + UNTRUSTED_INSTRUCTIONS,
  agentInstructions: instructionText("AGENT"), scriptInstructions: instructionText("SCRIPT"), untrustedNotice: UNTRUSTED_NOTICE,
  tools: TOOLS.map(serialize), aeroTools: EXPERIMENTAL_AERO_TOOLS.map(serialize), aeroTestTools: EXPERIMENTAL_AERO_TEST_TOOLS.map(serialize), experiments, variants,
  extensions, dashboardResource,
}, null, 2) + "\n";
const html = dashboardHtml().replace(/^[\t ]+$/gm, "");
for (const [file, content] of [["../src/catalogue.json", output], ["../web/agent-dashboard.html", html]]) {
  const destination = fileURLToPath(new URL(file, import.meta.url));
  if (process.argv.includes("--check")) {
    if ((await readFile(destination, "utf8")).replaceAll("\r\n", "\n") !== content.replaceAll("\r\n", "\n")) {
      throw Error(`${file} differs from the TypeScript source`);
    }
  } else {
    await writeFile(destination, content.replaceAll("\r\n", "\n"));
  }
}
