import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { basename, join, resolve } from "node:path";

const read = file => readFileSync(file, "utf8");
const DISALLOWED_JAR_ENTRY = /AcceptanceFixture|(^|\/)(?:integration-test|test|saves)(?:\/|$)|(?:\.log|\.mca|\.nbt|\.jsonl)$|mcpfabric\.config\.json/i;

function parseArgs(argv) {
  const opts = { rc: false, withFabric: false, out: undefined, tag: undefined };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--rc") {
      opts.rc = true;
    } else if (arg === "--with-fabric") {
      opts.withFabric = true;
    } else if (arg === "--out") {
      const val = argv[++i];
      assert.ok(val && !val.startsWith("--"), "Expected a directory after --out");
      opts.out = val;
    } else if (arg === "--help" || arg === "-h") {
      console.log("Usage: node scripts/package-release.mjs [v<version>] [--rc [--with-fabric] [--out <dir>]]");
      process.exit(0);
    } else if (!arg.startsWith("--") && opts.tag === undefined) {
      opts.tag = arg;
    } else {
      throw new Error(`Unknown argument: ${arg}`);
    }
  }
  if (!opts.rc) {
    assert.ok(!opts.withFabric, "--with-fabric requires --rc");
    assert.ok(opts.out === undefined, "--out requires --rc");
  }
  return opts;
}

function readCargoPackageVersion(version) {
  const cargoToml = read("mcp-rust/Cargo.toml");
  const pkgMatch = /(?:^|\r?\n)\[package\][ \t]*\r?\n([\s\S]*?)(?=\r?\n\[|$)/.exec(cargoToml);
  assert.ok(pkgMatch, "mcp-rust/Cargo.toml must define a [package] section");
  const pkgSection = pkgMatch[1];
  assert.match(pkgSection, /^name\s*=\s*"mcbridge"\r?$/m, "mcp-rust/Cargo.toml package name must be mcbridge");
  const cargoVer = /^version\s*=\s*"([^"]+)"\r?$/m.exec(pkgSection)?.[1];
  assert.equal(cargoVer, version, "mcp-rust/Cargo.toml version differs from mod_version");

  const cargoLock = read("mcp-rust/Cargo.lock");
  const lockPattern = new RegExp(
    `\\[\\[package\\]\\]\\r?\\nname = "mcbridge"\\r?\\nversion = "${version.replaceAll(".", "\\.")}"`,
    "m"
  );
  assert.match(cargoLock, lockPattern, "mcp-rust/Cargo.lock must lock mcbridge at " + version);
}

function verifyJarCommon(jarPath, requiredEntries, stage) {
  assert.ok(existsSync(jarPath), `Missing mod JAR at ${jarPath}`);
  const entries = execFileSync("jar", ["tf", jarPath], { encoding: "utf8" }).trim().split(/\r?\n/);
  for (const required of requiredEntries) {
    assert.ok(entries.includes(required), `${basename(jarPath)} missing required entry ${required}`);
  }
  assert.ok(!entries.some(name => DISALLOWED_JAR_ENTRY.test(name)), `${basename(jarPath)} contains disallowed entry`);
  execFileSync("jar", ["xf", jarPath, ...requiredEntries], { cwd: stage });
  assert.deepEqual(readFileSync(join(stage, "LICENSE")), readFileSync("LICENSE"));
}

const opts = parseArgs(process.argv.slice(2));
const pkg = JSON.parse(read("mcp-server/package.json"));
const lock = JSON.parse(read("mcp-server/package-lock.json"));
const versionPattern = opts.rc
  ? /^mod_version=(\d+\.\d+\.\d+-rc\.[1-9]\d*)\r?$/m
  : /^mod_version=(\d+\.\d+\.\d+)\r?$/m;
const version = versionPattern.exec(read("gradle.properties"))?.[1];
assert.ok(
  version,
  opts.rc
    ? "Expected a release candidate version (<major>.<minor>.<patch>-rc.<n>)"
    : "Expected a stable release version"
);
assert.equal(pkg.version, version);
assert.equal(lock.version, version);
assert.equal(lock.packages[""].version, version);
assert.equal(pkg.private, true);
if (opts.tag !== undefined) assert.equal(opts.tag, "v" + version);
if (opts.rc) readCargoPackageVersion(version);

const out = resolve(opts.rc ? (opts.out ?? "release-assets-rc") : "release-assets");
if (opts.rc) {
  assert.notEqual(out, resolve("release-assets"), "Refusing to write RC artifacts into stable release-assets/");
}
mkdirSync(out);
const stage = mkdtempSync(join(tmpdir(), opts.rc ? "mechagent-rc-" : "mechagent-release-"));
const neoforgeJar = resolve("versions/1.21.1-neoforge/build/libs/mechagent-bridge-neoforge-" + version + ".jar");
const fabricJar = resolve("versions/1.21.1/build/libs/mechagent-bridge-fabric-" + version + "+1.21.1.jar");
const zip = join(out, "mechagent-bridge-mcp-server-" + version + ".zip");

try {
  verifyJarCommon(neoforgeJar, ["META-INF/neoforge.mods.toml", "LICENSE"], stage);
  const metadata = read(join(stage, "META-INF/neoforge.mods.toml"));
  assert.ok(metadata.includes('version = "' + version + '"'), "JAR version differs from the release");
  assert.match(metadata, /modId = "neoforge"\s+type = "required"\s+versionRange = "\[21\.1\.248\]"/);
  assert.match(metadata, /modId = "minecraft"\s+type = "required"\s+versionRange = "\[1\.21\.1\]"/);
  cpSync(neoforgeJar, join(out, basename(neoforgeJar)));

  if (opts.rc && opts.withFabric) {
    const fabricStage = join(stage, "fabric-meta");
    mkdirSync(fabricStage);
    verifyJarCommon(fabricJar, ["fabric.mod.json", "LICENSE"], fabricStage);
    const fabricMod = JSON.parse(read(join(fabricStage, "fabric.mod.json")));
    assert.equal(fabricMod.id, "mcpfabric");
    assert.equal(fabricMod.version, version + "+1.21.1", "Fabric JAR version differs from the release");
    assert.ok(fabricMod.depends?.minecraft, "Fabric JAR missing minecraft dependency");
    assert.ok(fabricMod.depends?.fabricloader, "Fabric JAR missing fabricloader dependency");
    cpSync(fabricJar, join(out, basename(fabricJar)));
  }

  cpSync("mcp-server/dist", join(stage, "dist"), { recursive: true });
  for (const file of ["package.json", "package-lock.json"]) cpSync("mcp-server/" + file, join(stage, file));
  cpSync("README.md", join(stage, "README.md"));
  execFileSync("jar", ["--create", "--file", zip, "--no-manifest", "--date=2026-01-01T00:00:00Z",
    "dist", "package.json", "package-lock.json", "README.md", "LICENSE"], { cwd: stage });

  if (opts.rc) {
    const rcInfo = {
      package: "mechagent-bridge",
      version,
      prerelease: true,
      stableRelease: false,
      classification: "ci-release-candidate",
      withFabric: opts.withFabric,
      note: "Isolated RC CI verification artifact; must not be published to v1.0/stable GitHub Releases.",
      artifacts: readdirSync(out).sort(),
    };
    writeFileSync(join(out, "RC-BUILD-INFO.json"), JSON.stringify(rcInfo, null, 2) + "\n", { flag: "wx" });
  }

  const checksums = readdirSync(out).sort().map(name => {
    const hash = createHash("sha256").update(readFileSync(join(out, name))).digest("hex");
    return hash + "  " + name;
  });
  writeFileSync(join(out, "SHA256SUMS.txt"), checksums.join("\n") + "\n", { flag: "wx" });
  console.log(checksums.join("\n"));
} finally {
  rmSync(stage, { recursive: true, force: true });
}
