import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { basename, dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const repo = fileURLToPath(new URL("../../", import.meta.url));
const legacy = join(repo, "mcp-server");
const executable = resolve(process.argv[2] ?? join(repo, "mcp-rust/target/debug", process.platform === "win32" ? "mcbridge.exe" : "mcbridge"));
const parent = join(legacy, ".test-build");
await mkdir(parent, { recursive: true });
const folder = await mkdtemp(join(parent, "rust-parity-"));
const specs = ["bridge-tools", "toolsets", "aero-tools", "script-server", "dashboard-server", "channel"];

try {
  for (const name of specs) {
    const source = await readFile(join(legacy, "test", name + ".test.mjs"), "utf8");
    const replaced = source.replaceAll(/command:\s*process\.execPath,\s*args:\s*\[serverEntry\]/g,
      'command: process.env.MCBRIDGE_PARITY_BIN, args: ["stdio"]');
    assert.notEqual(replaced, source, name + " still invokes the TypeScript MCP server");
    const bridged = replaced.replace('const { tools } = await client.listTools();',
      'const tools = (await client.listTools()).tools.filter((t) => !["factory_overview", "factory_history"].includes(t.name));');
    const checked = name === "bridge-tools" ? bridged.replace(
      "  await client?.close();", '  await client?.close();\n  assert.ok(received.some(c => c.method === "supervised.end"), "session close must release the Java supervisor grant");',
    ) : bridged;
    await writeFile(join(folder, name + ".test.mjs"), checked.replaceAll('"../dist/', '"../../dist/'));
  }
  const env = Object.fromEntries(Object.entries(process.env).filter(([key]) => key.toLowerCase() !== "path"));
  // The test runner uses its absolute path. The bridge runs without Node on PATH.
  env.PATH = process.platform === "win32" ? join(process.env.SystemRoot ?? "C:\\Windows", "System32") : "/nonexistent";
  env.MCBRIDGE_PARITY_BIN = executable;
  const result = spawnSync(process.execPath, ["--test", ...specs.map(name => join(folder, name + ".test.mjs"))],
    { cwd: legacy, stdio: "inherit", env });
  if (result.error) throw result.error;
  process.exitCode = result.status ?? 1;
} finally {
  assert.ok(resolve(dirname(folder)) === resolve(parent) && basename(folder).startsWith("rust-parity-"));
  await rm(folder, { recursive: true, force: true });
}
