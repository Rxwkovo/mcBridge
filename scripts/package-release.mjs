import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import {
  cpSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readdirSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { basename, join, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { enumerateMatrixNodes } from "./matrix-nodes.mjs";

const read = (file) => readFileSync(file, "utf8");
const sha256 = (bytes) => createHash("sha256").update(bytes).digest("hex");
const ZIP_DATE = "2026-01-01T00:00:00Z";
const DISALLOWED_JAR_ENTRY =
  /AcceptanceFixture|(^|\/)(?:integration-test|test|saves)(?:\/|$)|(?:\.log|\.mca|\.nbt|\.jsonl)$|mcpfabric\.config\.json/i;
const AUXILIARY_JAR_SUFFIX = /(?:-sources|-javadoc|-dev|-dev-shadow|-all|sources|dev)\.jar$/i;
const TRUSTED_REPO = "Rxwkovo/mcBridge";
const TRUSTED_BUILD_WORKFLOW = ".github/workflows/build.yml";

function parseArgs(argv) {
  const opts = {
    rc: false,
    withFabric: false,
    out: undefined,
    rustDir: undefined,
    internalTsOut: undefined,
    tag: undefined,
    verify: false,
    verifyDir: undefined,
    requireClean: false,
    requirePublishGate: false,
    evidenceFile: undefined,
    ciRunJson: undefined,
    checkNodes: undefined,
  };
  const takeValue = (flag, index) => {
    const val = argv[index + 1];
    assert.ok(val && !val.startsWith("--"), `Expected a value after ${flag}`);
    return val;
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--stable-matrix") {
      opts.stableMatrix = true;
    } else if (arg === "--rc") {
      opts.rc = true;
    } else if (arg === "--with-fabric") {
      opts.withFabric = true;
    } else if (arg === "--require-clean") {
      opts.requireClean = true;
    } else if (arg === "--require-publish-gate") {
      opts.requirePublishGate = true;
      opts.requireClean = true;
    } else if (arg === "--out") {
      opts.out = takeValue(arg, i++);
    } else if (arg === "--rust-dir") {
      opts.rustDir = takeValue(arg, i++);
    } else if (arg === "--internal-ts-out") {
      opts.internalTsOut = takeValue(arg, i++);
    } else if (arg === "--evidence") {
      opts.evidenceFile = takeValue(arg, i++);
    } else if (arg === "--ci-run-json") {
      opts.ciRunJson = takeValue(arg, i++);
    } else if (arg === "--check-nodes") {
      opts.checkNodes = takeValue(arg, i++)
        .split(",")
        .map((s) => s.trim())
        .filter(Boolean);
    } else if (arg === "--verify") {
      opts.verify = true;
      const next = argv[i + 1];
      if (next && !next.startsWith("--")) {
        opts.verifyDir = next;
        i++;
      }
    } else if (arg === "--help" || arg === "-h") {
      console.log(
        "Usage: node scripts/package-release.mjs [v<version>] [--rc | --stable-matrix] [--out <dir>] [--rust-dir <dir>] [--internal-ts-out <dir>] [--require-clean] [--verify [dir] [--require-publish-gate --ci-run-json <file> [--evidence <file>]]] [--check-nodes <a,b,...>]]"
      );
      process.exit(0);
    } else if (!arg.startsWith("--") && opts.tag === undefined) {
      opts.tag = arg;
    } else {
      throw new Error(`Unknown argument: ${arg}`);
    }
  }
  if (opts.stableMatrix) {
    assert.ok(!opts.rc, "Cannot combine --stable-matrix and --rc");
    assert.ok(!opts.requirePublishGate && !opts.evidenceFile && !opts.ciRunJson, "RC evidence options require --rc");
    assert.ok(!opts.internalTsOut && !opts.withFabric, "Unexpected stable matrix option");
    assert.ok(!opts.checkNodes || !opts.verify, "Cannot combine --check-nodes and --verify");
    opts.requireClean = true;
    opts.out ??= "release-assets";
    assert.notEqual(resolve(opts.out), resolve("release-assets-rc"), "Stable and RC output must be separate");
  } else if (!opts.rc) {
    assert.ok(!opts.withFabric, "--with-fabric requires --rc");
    assert.ok(opts.out === undefined, "--out requires --rc");
    assert.ok(opts.rustDir === undefined, "--rust-dir requires --rc");
    assert.ok(opts.internalTsOut === undefined, "--internal-ts-out requires --rc");
    assert.ok(!opts.verify, "--verify requires --rc");
    assert.ok(!opts.requireClean, "--require-clean requires --rc");
    assert.ok(!opts.requirePublishGate, "--require-publish-gate requires --rc");
    assert.ok(opts.evidenceFile === undefined, "--evidence requires --rc");
    assert.ok(opts.ciRunJson === undefined, "--ci-run-json requires --rc");
    assert.ok(opts.checkNodes === undefined, "--check-nodes requires --rc");
  }
  if (opts.requirePublishGate) {
    assert.ok(opts.verify, "--require-publish-gate requires --verify");
  }
  if (opts.verify && opts.verifyDir === undefined) {
    opts.verifyDir = opts.out ?? "release-assets-rc";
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

function readGitState(requireClean) {
  if (!existsSync(".git")) {
    if (requireClean) {
      throw new Error(
        "Refusing to package or verify with --require-clean: current directory has no .git checkout to verify a fixed commit"
      );
    }
    return {
      gitAvailable: false,
      commit: null,
      worktreeClean: false,
    };
  }
  const commit = execFileSync("git", ["rev-parse", "HEAD"], { encoding: "utf8" }).trim();
  assert.match(commit, /^[0-9a-f]{40}$/, `Expected a 40-char git commit SHA, got "${commit}"`);
  const status = execFileSync("git", ["status", "--porcelain"], { encoding: "utf8" }).trimEnd();
  const worktreeClean = status.length === 0;
  if (requireClean) {
    assert.ok(worktreeClean, "Refusing to package or verify with --require-clean on a dirty worktree:\n" + status);
  }
  return {
    gitAvailable: true,
    commit,
    worktreeClean,
  };
}

function verifyJarCommon(jarPath, requiredEntries, stage) {
  assert.ok(existsSync(jarPath), `Missing mod JAR at ${jarPath}`);
  const entries = execFileSync("jar", ["tf", jarPath], { encoding: "utf8" })
    .trim()
    .split(/\r?\n/)
    .filter(Boolean);
  for (const required of requiredEntries) {
    assert.ok(entries.includes(required), `${basename(jarPath)} missing required entry ${required}`);
  }
  assert.ok(!entries.some((name) => DISALLOWED_JAR_ENTRY.test(name)), `${basename(jarPath)} contains disallowed entry`);
  execFileSync("jar", ["xf", jarPath, ...requiredEntries], { cwd: stage });
  assert.deepEqual(readFileSync(join(stage, "LICENSE")), readFileSync("LICENSE"));
  return entries;
}

function assertClassMajorVersion(classFilePath, expectedJavaVersion, label) {
  const bytes = readFileSync(classFilePath);
  assert.ok(bytes.length >= 8, `${label} classfile is truncated: ${classFilePath}`);
  assert.equal(bytes.readUInt32BE(0), 0xcafebabe, `${label} invalid Java classfile magic`);
  const major = bytes.readUInt16BE(6);
  const expectedMajor = 44 + expectedJavaVersion;
  assert.equal(
    major,
    expectedMajor,
    `${label} classfile major version ${major} does not match expected Java ${expectedJavaVersion} (major ${expectedMajor})`
  );
}

function parseNeoForgeDependencyBlocks(tomlText) {
  const blocks = [];
  const parts = tomlText.split(/\[\[dependencies\.mcpfabric\]\]/);
  for (let i = 1; i < parts.length; i++) {
    const block = parts[i].split(/\r?\n\[/)[0];
    const modId = /^\s*modId\s*=\s*"([^"]+)"/m.exec(block)?.[1];
    const type = /^\s*type\s*=\s*"([^"]+)"/m.exec(block)?.[1];
    const versionRange = /^\s*versionRange\s*=\s*"([^"]+)"/m.exec(block)?.[1];
    blocks.push({ modId, type, versionRange });
  }
  return blocks;
}

function resolveAndAuditNodeBuiltJar(node) {
  const libsDir = resolve(node.builtLibsDir);
  assert.ok(existsSync(libsDir), `Missing build output directory for node ${node.node}: ${libsDir}`);
  const jarFiles = readdirSync(libsDir).filter((name) => name.endsWith(".jar")).sort();
  assert.ok(jarFiles.length > 0, `No JARs found in ${libsDir} for node ${node.node}`);

  const builtStem = node.builtJarName.replace(/\.jar$/, "");
  const allowedAux = new Set([`${builtStem}-sources.jar`, `${builtStem}-dev.jar`]);

  for (const file of jarFiles) {
    if (file === node.builtJarName) continue;
    if (allowedAux.has(file)) continue;
    throw new Error(
      `Mixed-version or unexpected JAR "${file}" found in ${node.builtLibsDir} (expected only "${node.builtJarName}")`
    );
  }

  assert.ok(
    jarFiles.includes(node.builtJarName),
    `Missing built mod JAR "${node.builtJarName}" for node ${node.node} in ${libsDir} (found: ${jarFiles.join(", ")})`
  );
  return join(libsDir, node.builtJarName);
}

export function verifyNodeJar(node, jarPath, fabricLoaderVersion, stageRoot) {
  const fileName = basename(jarPath);
  assert.ok(existsSync(jarPath), `Missing JAR for node ${node.node}: ${jarPath}`);
  assert.ok(!AUXILIARY_JAR_SUFFIX.test(fileName), `Refusing source/dev/auxiliary JAR for node ${node.node}: ${fileName}`);

  const nodeStage = join(stageRoot, node.node);
  mkdirSync(nodeStage, { recursive: true });

  const commonClass = "dev/mcpfabric/McpFabric.class";
  if (node.loader === "fabric") {
    const mainEntryClass = "dev/mcpfabric/fabric/FabricEntrypoint.class";
    const clientEntryClass = "dev/mcpfabric/client/fabric/FabricClientEntrypoint.class";
    const entries = verifyJarCommon(
      jarPath,
      ["fabric.mod.json", "LICENSE", commonClass, mainEntryClass, clientEntryClass],
      nodeStage
    );
    assert.ok(
      !entries.includes("META-INF/neoforge.mods.toml"),
      `Fabric JAR ${fileName} contains NeoForge metadata META-INF/neoforge.mods.toml`
    );
    assert.ok(
      !entries.some((e) => e.endsWith(".java")),
      `Fabric JAR ${fileName} contains .java source files (source JAR rejected)`
    );
    assert.ok(
      !entries.some((e) => e.startsWith("dev/mcpfabric/neoforge/") || e.startsWith("dev/mcpfabric/client/neoforge/")),
      `Fabric JAR ${fileName} contains NeoForge loader classes`
    );

    const fabricMod = JSON.parse(read(join(nodeStage, "fabric.mod.json")));
    assert.equal(fabricMod.id, "mcpfabric", `${fileName}: fabric.mod.json id mismatch`);
    assert.equal(
      fabricMod.version,
      node.internalVersion,
      `${fileName}: fabric.mod.json version "${fabricMod.version}" != expected "${node.internalVersion}"`
    );
    assert.equal(
      fabricMod.depends?.minecraft,
      node.minecraftDep,
      `${fileName}: fabric.mod.json minecraft dep "${fabricMod.depends?.minecraft}" != "${node.minecraftDep}"`
    );
    assert.equal(
      fabricMod.depends?.fabricloader,
      `>=${fabricLoaderVersion}`,
      `${fileName}: fabric.mod.json fabricloader dep "${fabricMod.depends?.fabricloader}" != ">=${fabricLoaderVersion}"`
    );
    assert.equal(
      fabricMod.depends?.java,
      `>=${node.java}`,
      `${fileName}: fabric.mod.json java dep "${fabricMod.depends?.java}" != ">=${node.java}"`
    );
    assert.ok(fabricMod.depends?.["fabric-api"], `${fileName}: fabric.mod.json missing fabric-api dependency`);
    assert.ok(
      Array.isArray(fabricMod.entrypoints?.main) &&
        fabricMod.entrypoints.main.includes("dev.mcpfabric.fabric.FabricEntrypoint"),
      `${fileName}: fabric.mod.json missing FabricEntrypoint`
    );
    assert.ok(
      Array.isArray(fabricMod.entrypoints?.client) &&
        fabricMod.entrypoints.client.includes("dev.mcpfabric.client.fabric.FabricClientEntrypoint"),
      `${fileName}: fabric.mod.json missing FabricClientEntrypoint`
    );

    assertClassMajorVersion(join(nodeStage, commonClass), node.java, `${fileName} (${node.node})`);
    assertClassMajorVersion(join(nodeStage, mainEntryClass), node.java, `${fileName} (${node.node})`);
  } else {
    const mainEntryClass = "dev/mcpfabric/neoforge/NeoForgeEntrypoint.class";
    const clientEntryClass = "dev/mcpfabric/client/neoforge/NeoForgeClientEntrypoint.class";
    const entries = verifyJarCommon(
      jarPath,
      ["META-INF/neoforge.mods.toml", "LICENSE", commonClass, mainEntryClass, clientEntryClass],
      nodeStage
    );
    assert.ok(
      !entries.includes("fabric.mod.json"),
      `NeoForge JAR ${fileName} contains Fabric metadata fabric.mod.json`
    );
    assert.ok(
      !entries.some((e) => e.endsWith(".java")),
      `NeoForge JAR ${fileName} contains .java source files (source JAR rejected)`
    );
    assert.ok(
      !entries.some((e) => e.startsWith("dev/mcpfabric/fabric/") || e.startsWith("dev/mcpfabric/client/fabric/")),
      `NeoForge JAR ${fileName} contains Fabric loader classes`
    );

    const metadata = read(join(nodeStage, "META-INF/neoforge.mods.toml"));
    assert.match(metadata, /^modId\s*=\s*"mcpfabric"\r?$/m, `${fileName}: neoforge.mods.toml modId mismatch`);
    const modVersionLine = /^version\s*=\s*"([^"]+)"\r?$/m.exec(metadata)?.[1];
    assert.equal(
      modVersionLine,
      node.internalVersion,
      `${fileName}: neoforge.mods.toml version "${modVersionLine}" != expected "${node.internalVersion}"`
    );
    const iconRe = new RegExp(`^${node.neoforgeIconProperty}\\s*=\\s*"assets/mcpfabric/icon\\.png"\\r?$`, "m");
    assert.match(metadata, iconRe, `${fileName}: neoforge.mods.toml missing ${node.neoforgeIconProperty}`);

    const deps = parseNeoForgeDependencyBlocks(metadata);
    const nfDep = deps.find((d) => d.modId === "neoforge");
    assert.ok(nfDep && nfDep.type === "required", `${fileName}: missing required neoforge dependency block`);
    assert.equal(
      nfDep.versionRange,
      `[${node.loaderVersion}]`,
      `${fileName}: neoforge versionRange "${nfDep.versionRange}" != "[${node.loaderVersion}]"`
    );
    const mcDep = deps.find((d) => d.modId === "minecraft");
    assert.ok(mcDep && mcDep.type === "required", `${fileName}: missing required minecraft dependency block`);
    assert.equal(
      mcDep.versionRange,
      node.minecraftDep,
      `${fileName}: minecraft versionRange "${mcDep.versionRange}" != "${node.minecraftDep}"`
    );

    assertClassMajorVersion(join(nodeStage, commonClass), node.java, `${fileName} (${node.node})`);
    assertClassMajorVersion(join(nodeStage, mainEntryClass), node.java, `${fileName} (${node.node})`);
  }
}

function buildMcpServerZip(out, version, stage) {
  assert.ok(
    existsSync("mcp-server/dist/index.js"),
    "Missing mcp-server/dist/index.js; run npm --prefix mcp-server run build first"
  );
  const zipName = `mechagent-bridge-mcp-server-${version}.zip`;
  const zipPath = join(out, zipName);
  const serverStage = join(stage, "mcp-server");
  mkdirSync(serverStage, { recursive: true });
  cpSync("mcp-server/dist", join(serverStage, "dist"), { recursive: true });
  for (const file of ["package.json", "package-lock.json"]) cpSync("mcp-server/" + file, join(serverStage, file));
  cpSync("README.md", join(serverStage, "README.md"));
  cpSync("LICENSE", join(serverStage, "LICENSE"));
  execFileSync(
    "jar",
    [
      "--create",
      "--file",
      zipPath,
      "--no-manifest",
      `--date=${ZIP_DATE}`,
      "dist",
      "package.json",
      "package-lock.json",
      "README.md",
      "LICENSE",
    ],
    { cwd: serverStage }
  );
  return { zipName, zipPath, sha256: sha256(readFileSync(zipPath)) };
}

function verifyAndReadRustBundle(rustDir, version, expectedCommit, requireClean) {
  const dir = resolve(rustDir);
  assert.ok(existsSync(dir), `Missing --rust-dir directory: ${dir}`);
  const buildInfoPath = join(dir, "BUILD-INFO.json");
  assert.ok(existsSync(buildInfoPath), `Missing Rust BUILD-INFO.json in ${dir}`);
  const buildInfo = JSON.parse(read(buildInfoPath));
  assert.equal(buildInfo.package, "mcbridge", "Rust BUILD-INFO.json package mismatch");
  assert.equal(buildInfo.version, version, "Rust BUILD-INFO.json version mismatch");
  assert.equal(buildInfo.license, "MIT", "Rust BUILD-INFO.json license mismatch");
  assert.equal(buildInfo.cargoLocked, true, "Rust BUILD-INFO.json cargoLocked must be true");
  assert.match(buildInfo.target ?? "", /^x86_64-pc-windows-(?:msvc|gnu)$/, `Unexpected Rust target: ${buildInfo.target}`);
  if (requireClean) {
    assert.equal(buildInfo.officialCandidate, true, "Rust BUILD-INFO.json must be officialCandidate: true under --require-clean");
    assert.equal(buildInfo.worktreeClean, true, "Rust BUILD-INFO.json must be worktreeClean: true under --require-clean");
    assert.equal(buildInfo.commit, expectedCommit, "Rust BUILD-INFO.json commit does not match expected artifact commit");
  }
  const suffix = buildInfo.officialCandidate ? "" : "-diagnostic";
  if (requireClean) {
    assert.equal(suffix, "", "Refusing diagnostic Rust bundle under --require-clean");
  }
  const exeName = `mcbridge-${version}-windows-x86_64${suffix}.exe`;
  const zipName = `mcbridge-${version}-windows-x86_64${suffix}.zip`;
  const exePath = join(dir, exeName);
  const zipPath = join(dir, zipName);
  assert.ok(existsSync(exePath), `Missing Rust executable ${exeName} in ${dir}`);
  assert.ok(existsSync(zipPath), `Missing Rust ZIP ${zipName} in ${dir}`);

  const exeBytes = readFileSync(exePath);
  assert.equal(exeBytes[0], 0x4d, "Rust EXE missing MZ header");
  assert.equal(exeBytes[1], 0x5a, "Rust EXE missing MZ header");
  const peOffset = exeBytes.readUInt32LE(0x3c);
  assert.equal(exeBytes.subarray(peOffset, peOffset + 4).toString("ascii"), "PE\0\0", "Rust EXE invalid PE header");
  assert.equal(exeBytes.readUInt16LE(peOffset + 4), 0x8664, "Rust EXE PE machine is not x86_64");
  const exeHash = sha256(exeBytes);
  assert.equal(exeHash, buildInfo.binarySha256, "Rust EXE SHA-256 differs from BUILD-INFO.json binarySha256");
  const zipEntries = execFileSync("jar", ["tf", zipPath], { encoding: "utf8" })
    .trim()
    .split(/\r?\n/)
    .filter(Boolean)
    .sort();
  const expectedZipEntries = buildInfo.officialCandidate
    ? ["BUILD-INFO.json", "LICENSE", "README.md", "mcbridge.exe"]
    : ["BUILD-INFO.json", "DIAGNOSTIC-NOTICE.txt", "LICENSE", "README.md", "mcbridge.exe"];
  assert.deepEqual(zipEntries, expectedZipEntries, `Rust ZIP ${zipName} entries mismatch`);
  const zipHash = sha256(readFileSync(zipPath));

  return {
    dir,
    buildInfoPath,
    exeName,
    exePath,
    exeHash,
    zipName,
    zipPath,
    zipHash,
    buildInfo,
  };
}

function readCiProvenanceFromEnv(expectedCommit) {
  if (process.env.GITHUB_ACTIONS !== "true") return null;
  const repository = process.env.GITHUB_REPOSITORY ?? "";
  const workflowRef = process.env.GITHUB_WORKFLOW_REF ?? "";
  const runId = process.env.GITHUB_RUN_ID ?? "";
  const runAttempt = process.env.GITHUB_RUN_ATTEMPT ?? "";
  const sha = process.env.GITHUB_SHA ?? "";
  const ref = process.env.GITHUB_REF ?? "";
  const eventName = process.env.GITHUB_EVENT_NAME ?? "";
  assert.equal(repository, TRUSTED_REPO, `Refusing CI provenance from untrusted repository: ${repository}`);
  assert.match(runId, /^\d+$/, `Invalid GITHUB_RUN_ID: ${runId}`);
  assert.equal(sha, expectedCommit, `GITHUB_SHA (${sha}) does not match git HEAD (${expectedCommit})`);
  return {
    provider: "github-actions",
    repository,
    workflowRef,
    runId,
    runAttempt,
    sha,
    ref,
    eventName,
  };
}

function assertAllowedPostArtifactDiff(artifactCommit, headCommit) {
  if (artifactCommit === headCommit) return;
  execFileSync("git", ["merge-base", "--is-ancestor", artifactCommit, headCommit], { stdio: "pipe" });
  const changed = execFileSync("git", ["diff", "--name-only", artifactCommit, headCommit], { encoding: "utf8" })
    .trim()
    .split(/\r?\n/)
    .filter(Boolean);
  assert.ok(changed.length > 0, "Expected diff when artifactCommit differs from HEAD");
  for (const file of changed) {
    assert.ok(
      /^docs\/releases?\//.test(file),
      `Refusing CI artifact from older commit ${artifactCommit}: non-evidence/release-note file "${file}" changed before HEAD ${headCommit}`
    );
  }
}

export function validatePublishGate({
  version,
  rcInfo,
  matrix,
  recordedHashes,
  headCommit,
  evidencePath,
  ciRunJsonPath,
}) {
  assert.equal(rcInfo.officialCandidate, true, "RC-BUILD-INFO.json officialCandidate must be true for publication");
  assert.equal(rcInfo.worktreeClean, true, "RC-BUILD-INFO.json worktreeClean must be true for publication");
  assert.match(rcInfo.commit ?? "", /^[0-9a-f]{40}$/, "RC-BUILD-INFO.json missing valid 40-char commit SHA");
  assertAllowedPostArtifactDiff(rcInfo.commit, headCommit);

  assert.ok(rcInfo.rustCore, "RC-BUILD-INFO.json must include verified Windows x64 Rust Core for publication");
  assert.equal(rcInfo.rustCore.officialCandidate, true, "rustCore.officialCandidate must be true for publication");
  assert.equal(rcInfo.rustCore.commit, rcInfo.commit, "rustCore.commit must match RC-BUILD-INFO.json commit");
  assert.equal(
    rcInfo.rustCore.target,
    "x86_64-pc-windows-msvc",
    `Expected CI Windows x64 MSVC target for RC publication, got ${rcInfo.rustCore.target}`
  );

  const prov = rcInfo.ciProvenance;
  assert.ok(prov && typeof prov === "object", "RC-BUILD-INFO.json is missing trusted ciProvenance");
  assert.equal(prov.provider, "github-actions", "ciProvenance.provider must be github-actions");
  assert.equal(prov.repository, TRUSTED_REPO, `Untrusted ciProvenance.repository: ${prov.repository}`);
  assert.match(String(prov.runId ?? ""), /^\d+$/, `Invalid ciProvenance.runId: ${prov.runId}`);
  assert.equal(prov.sha, rcInfo.commit, "ciProvenance.sha must match RC-BUILD-INFO.json commit");
  assert.ok(
    String(prov.workflowRef ?? "").startsWith(`${TRUSTED_REPO}/${TRUSTED_BUILD_WORKFLOW}@`),
    `Untrusted ciProvenance.workflowRef: ${prov.workflowRef}`
  );

  assert.ok(ciRunJsonPath && existsSync(ciRunJsonPath), `Missing --ci-run-json metadata file: ${ciRunJsonPath}`);
  const ciRun = JSON.parse(read(ciRunJsonPath));
  assert.equal(String(ciRun.id), String(prov.runId), `CI run ID (${ciRun.id}) mismatches ciProvenance.runId (${prov.runId})`);
  assert.equal(ciRun.path, TRUSTED_BUILD_WORKFLOW, `Untrusted CI workflow path: ${ciRun.path}`);
  assert.equal(ciRun.status, "completed", `CI run ${ciRun.id} status is "${ciRun.status}", expected "completed"`);
  assert.equal(ciRun.conclusion, "success", `CI run ${ciRun.id} conclusion is "${ciRun.conclusion}", expected "success"`);
  assert.equal(ciRun.head_sha, rcInfo.commit, `CI run head_sha (${ciRun.head_sha}) mismatches artifact commit (${rcInfo.commit})`);
  assert.ok(
    ["push", "workflow_dispatch"].includes(ciRun.event),
    `Refusing CI run from untrusted event "${ciRun.event}"; expected push or workflow_dispatch`
  );
  assert.equal(
    ciRun.head_repository?.full_name,
    TRUSTED_REPO,
    `Refusing CI run from untrusted head_repository: ${ciRun.head_repository?.full_name}`
  );

  const evPath = resolve(evidencePath ?? `docs/release/v${version}-evidence.json`);
  assert.ok(existsSync(evPath), `Missing reviewed runtime evidence manifest: ${evPath}`);
  const evidence = JSON.parse(read(evPath));

  assert.equal(evidence.version, version, `Evidence version (${evidence.version}) != ${version}`);
  assert.equal(
    evidence.artifactCommit,
    rcInfo.commit,
    `Evidence artifactCommit (${evidence.artifactCommit}) != RC artifact commit (${rcInfo.commit})`
  );
  assert.equal(
    String(evidence.ciRunId),
    String(prov.runId),
    `Evidence ciRunId (${evidence.ciRunId}) != trusted CI run ID (${prov.runId})`
  );
  assert.ok(
    typeof evidence.reviewedBy === "string" && evidence.reviewedBy.trim().length > 0,
    "Evidence manifest missing reviewedBy"
  );
  assert.ok(
    typeof evidence.reviewedAt === "string" && !Number.isNaN(Date.parse(evidence.reviewedAt)),
    `Evidence manifest has invalid reviewedAt timestamp: ${evidence.reviewedAt}`
  );
  assert.ok(Array.isArray(evidence.nodes), "Evidence manifest nodes must be an array");

  const expectedByNode = new Map(matrix.nodes.map((n) => [n.node, n]));
  const seenNodes = new Set();
  for (const item of evidence.nodes) {
    assert.ok(item && typeof item === "object" && typeof item.node === "string", "Malformed node entry in evidence manifest");
    assert.ok(!seenNodes.has(item.node), `Duplicate runtime evidence entry for node ${item.node}`);
    assert.ok(expectedByNode.has(item.node), `Unknown/unexpected node in evidence manifest: ${item.node}`);
    seenNodes.add(item.node);

    const spec = expectedByNode.get(item.node);
    assert.equal(item.loader, spec.loader, `Evidence loader mismatch for ${item.node}`);
    assert.equal(item.minecraft, spec.minecraft, `Evidence minecraft version mismatch for ${item.node}`);
    assert.equal(item.artifact, spec.releaseJarName, `Evidence artifact filename mismatch for ${item.node}`);
    assert.equal(item.commit, rcInfo.commit, `Evidence commit mismatch for ${item.node}`);
    assert.equal(
      item.jarSha256,
      recordedHashes.get(spec.releaseJarName),
      `Evidence jarSha256 mismatch for ${item.node} (expected ${recordedHashes.get(spec.releaseJarName)}, got ${item.jarSha256})`
    );
    assert.equal(
      item.runtimeStatus,
      "passed",
      `Node ${item.node} runtimeStatus is "${item.runtimeStatus}", expected "passed"`
    );
    assert.equal(
      item.reviewStatus,
      "approved",
      `Node ${item.node} reviewStatus is "${item.reviewStatus}", expected "approved"`
    );
    assert.ok(
      typeof item.reviewedBy === "string" && item.reviewedBy.trim().length > 0,
      `Node ${item.node} evidence missing reviewedBy`
    );
    assert.ok(
      typeof item.reviewedAt === "string" && !Number.isNaN(Date.parse(item.reviewedAt)),
      `Node ${item.node} evidence has invalid reviewedAt`
    );
    assert.ok(
      typeof item.evidenceLog === "string" && item.evidenceLog.trim().length > 0,
      `Node ${item.node} evidence missing evidenceLog`
    );
    if (!item.evidenceLog.startsWith(`https://github.com/${TRUSTED_REPO}/`)) {
      assert.ok(
        !/^https?:\/\//i.test(item.evidenceLog) && existsSync(resolve(item.evidenceLog)),
        `Node ${item.node} evidenceLog does not point to an existing repo artifact or trusted repo URL: ${item.evidenceLog}`
      );
    }
    if (item.rustCoreSha256 !== undefined) {
      assert.ok(
        item.rustCoreSha256 === rcInfo.rustCore.exeSha256 || item.rustCoreSha256 === rcInfo.rustCore.zipSha256,
        `Node ${item.node} evidence rustCoreSha256 does not match verified Rust Core`
      );
    }
  }

  for (const spec of matrix.nodes) {
    assert.ok(seenNodes.has(spec.node), `Missing reviewed runtime evidence for node ${spec.node}`);
  }
}

function runStableRelease(opts, version) {
  const out = resolve("release-assets");
  mkdirSync(out);
  const stage = mkdtempSync(join(tmpdir(), "mechagent-release-"));
  const neoforgeJar = resolve("versions/1.21.1-neoforge/build/libs/mechagent-bridge-neoforge-" + version + ".jar");
  try {
    verifyJarCommon(neoforgeJar, ["META-INF/neoforge.mods.toml", "LICENSE"], stage);
    const metadata = read(join(stage, "META-INF/neoforge.mods.toml"));
    assert.ok(metadata.includes('version = "' + version + '"'), "JAR version differs from the release");
    assert.match(metadata, /modId = "neoforge"\s+type = "required"\s+versionRange = "\[21\.1\.248\]"/);
    assert.match(metadata, /modId = "minecraft"\s+type = "required"\s+versionRange = "\[1\.21\.1\]"/);
    cpSync(neoforgeJar, join(out, basename(neoforgeJar)));

    buildMcpServerZip(out, version, stage);

    const checksums = readdirSync(out)
      .sort()
      .map((name) => `${sha256(readFileSync(join(out, name)))}  ${name}`);
    writeFileSync(join(out, "SHA256SUMS.txt"), checksums.join("\n") + "\n", { flag: "wx" });
    console.log(checksums.join("\n"));
  } finally {
    rmSync(stage, { recursive: true, force: true });
  }
}

function runRcCheckNodes(opts, matrix, version) {
  const stage = mkdtempSync(join(tmpdir(), "mechagent-rc-shard-"));
  try {
    const byName = new Map(matrix.nodes.map((n) => [n.node, n]));
    for (const nodeName of opts.checkNodes) {
      const node = byName.get(nodeName);
      assert.ok(node, `Unknown node in --check-nodes: ${nodeName}`);
      const builtJar = resolveAndAuditNodeBuiltJar(node);
      verifyNodeJar(node, builtJar, matrix.fabricLoaderVersion, stage);
    }
    console.log(`Verified ${opts.checkNodes.length} shard node JAR(s) for ${version}`);
  } finally {
    rmSync(stage, { recursive: true, force: true });
  }
}

function packageInternalTsCompatibility(opts, version, stage) {
  const tsOut = resolve(opts.internalTsOut);
  assert.notEqual(tsOut, resolve("release-assets"), "Refusing to write internal TS artifacts into stable release-assets/");
  assert.notEqual(tsOut, resolve(opts.out ?? "release-assets-rc"), "Refusing to mix internal TS ZIP into public RC directory");
  assert.ok(!existsSync(tsOut), `Refusing to overwrite existing internal TS output directory: ${tsOut}`);
  mkdirSync(tsOut, { recursive: true });
  const serverZip = buildMcpServerZip(tsOut, version, stage);
  const info = {
    package: "mechagent-bridge-mcp-server",
    version,
    scope: "internal-compatibility-only",
    publicReleaseAsset: false,
    artifact: serverZip.zipName,
    sha256: serverZip.sha256,
  };
  writeFileSync(join(tsOut, "TS-COMPAT-INFO.json"), JSON.stringify(info, null, 2) + "\n", { flag: "wx" });
  const checksums = readdirSync(tsOut)
    .sort()
    .map((name) => `${sha256(readFileSync(join(tsOut, name)))}  ${name}`);
  writeFileSync(join(tsOut, "SHA256SUMS.txt"), checksums.join("\n") + "\n", { flag: "wx" });
}

function runRcPackage(opts, matrix, version) {
  const { gitAvailable, commit, worktreeClean } = readGitState(opts.requireClean);
  const out = resolve(opts.out ?? "release-assets-rc");
  if (opts.rc) assert.notEqual(out, resolve("release-assets"), "Refusing to write RC artifacts into stable release-assets/");
  assert.ok(!existsSync(out), `Refusing to overwrite existing RC output directory: ${out}`);

  if (opts.stableMatrix) assert.ok(opts.rustDir, "Stable releases require the Windows Rust bundle");
  const manifestName = opts.rc ? "RC-BUILD-INFO.json" : "RELEASE-INFO.json";
  const stage = mkdtempSync(join(tmpdir(), "mechagent-matrix-"));
  const stagedOutputs = new Set();

  try {
    const verifiedNodes = [];
    for (const node of matrix.nodes) {
      const builtJar = resolveAndAuditNodeBuiltJar(node);
      verifyNodeJar(node, builtJar, matrix.fabricLoaderVersion, stage);
      assert.ok(!stagedOutputs.has(node.releaseJarName), `Duplicate release JAR name: ${node.releaseJarName}`);
      stagedOutputs.add(node.releaseJarName);
      verifiedNodes.push({ node, builtJar });
    }

    let rustBundle = null;
    if (opts.rustDir !== undefined) {
      rustBundle = verifyAndReadRustBundle(opts.rustDir, version, commit, opts.requireClean);
    }

    if (opts.internalTsOut !== undefined) {
      packageInternalTsCompatibility(opts, version, stage);
    }

    mkdirSync(out, { recursive: true });
    const nodeManifestEntries = [];
    for (const { node, builtJar } of verifiedNodes) {
      const destPath = join(out, node.releaseJarName);
      cpSync(builtJar, destPath);
      const digest = sha256(readFileSync(destPath));
      nodeManifestEntries.push({
        node: node.node,
        version,
        internalVersion: node.internalVersion,
        minecraft: node.minecraft,
        java: node.java,
        loader: node.loader,
        loaderVersion: node.loaderVersion,
        fabricApiVersion: node.fabricApiVersion,
        artifact: node.releaseJarName,
        sha256: digest,
        commit,
        evidence: {
          entry: node.evidenceEntry,
          buildAndUnitTest: "verified",
          runtimeSmoke: "unverified",
          note: "Compiled and verified JAR metadata; live in-game smoke requires separate reviewed evidence.",
        },
      });
    }

    let rustCoreInfo = null;
    if (rustBundle) {
      cpSync(rustBundle.exePath, join(out, rustBundle.exeName));
      cpSync(rustBundle.zipPath, join(out, rustBundle.zipName));
      cpSync(rustBundle.buildInfoPath, join(out, "BUILD-INFO.json"));
      rustCoreInfo = {
        target: rustBundle.buildInfo.target,
        rustc: rustBundle.buildInfo.rustc,
        exe: rustBundle.exeName,
        exeSha256: rustBundle.exeHash,
        zip: rustBundle.zipName,
        zipSha256: rustBundle.zipHash,
        buildInfo: "BUILD-INFO.json",
        commit: rustBundle.buildInfo.commit,
        officialCandidate: rustBundle.buildInfo.officialCandidate,
      };
    }

    const officialCandidate = gitAvailable && worktreeClean;
    const ciProvenance = readCiProvenanceFromEnv(commit);
    const filesBeforeManifest = readdirSync(out).sort();
    const rcInfo = {
      schemaVersion: 3,
      package: "mechagent-bridge",
      version,
      prerelease: !!opts.rc,
      stableRelease: !opts.rc,
      publicScope: ["java-mods", "rust-core"],
      tsCompatibility: "internal-only",
      officialCandidate,
      classification: !officialCandidate ? "local-diagnostic-candidate" : opts.rc ? "ci-release-candidate" : "stable",
      gitAvailable,
      commit,
      worktreeClean,
      ciProvenance,
      nodeCount: matrix.counts.total,
      matrixSummary: matrix.counts,
      note: opts.stableMatrix ? "Stable Java mods and Windows x64 Rust Core. Experimental capabilities remain opt-in." : "Isolated RC public bundle (Java Mods + Rust Core only; TS compatibility build stays internal). Must not be published to v1.0/stable GitHub Releases.",
      rustCore: rustCoreInfo,
      nodes: nodeManifestEntries,
      artifacts: [...filesBeforeManifest, manifestName].sort(),
    };
    writeFileSync(join(out, manifestName), JSON.stringify(rcInfo, null, 2) + "\n", { flag: "wx" });

    const checksums = readdirSync(out)
      .sort()
      .map((name) => `${sha256(readFileSync(join(out, name)))}  ${name}`);
    writeFileSync(join(out, "SHA256SUMS.txt"), checksums.join("\n") + "\n", { flag: "wx" });
    console.log(checksums.join("\n"));
  } finally {
    rmSync(stage, { recursive: true, force: true });
  }
}

function runRcVerify(opts, matrix, version) {
  const { gitAvailable, commit, worktreeClean } = readGitState(opts.requireClean);
  const outDir = resolve(opts.verifyDir);
  assert.ok(existsSync(outDir), `Missing RC verification directory: ${outDir}`);

  const manifestName = opts.rc ? "RC-BUILD-INFO.json" : "RELEASE-INFO.json";
  const infoPath = join(outDir, manifestName);
  assert.ok(existsSync(infoPath), `Missing RC-BUILD-INFO.json in ${outDir}`);
  const rcInfo = JSON.parse(read(infoPath));

  assert.equal(rcInfo.package, "mechagent-bridge");
  assert.equal(rcInfo.version, version, "RC-BUILD-INFO.json version mismatch");
  assert.equal(rcInfo.prerelease, opts.rc, "Bundle prerelease mode mismatch");
  assert.equal(rcInfo.stableRelease, !opts.rc, "Bundle stable mode mismatch");
  if (opts.stableMatrix) {
    assert.equal(rcInfo.classification, "stable");
    assert.equal(rcInfo.rustCore?.target, "x86_64-pc-windows-msvc");
  }
  assert.deepEqual(rcInfo.publicScope, ["java-mods", "rust-core"], "RC-BUILD-INFO.json publicScope must be [java-mods, rust-core]");
  assert.equal(rcInfo.tsCompatibility, "internal-only", "RC-BUILD-INFO.json tsCompatibility must be internal-only");
  assert.equal(rcInfo.nodeCount, matrix.counts.total, "RC-BUILD-INFO.json nodeCount mismatch");
  assert.deepEqual(rcInfo.matrixSummary, matrix.counts, "RC-BUILD-INFO.json matrixSummary mismatch");
  assert.ok(Array.isArray(rcInfo.nodes) && rcInfo.nodes.length === matrix.counts.total, "RC-BUILD-INFO.json nodes length mismatch");

  if (opts.requireClean) {
    assert.equal(gitAvailable, true);
    assert.equal(worktreeClean, true);
    assert.equal(rcInfo.officialCandidate, true, "RC-BUILD-INFO.json must be officialCandidate: true under --require-clean");
    assert.equal(rcInfo.worktreeClean, true, "RC-BUILD-INFO.json must record worktreeClean: true");
    if (!opts.requirePublishGate) {
      assert.equal(rcInfo.commit, commit, "RC-BUILD-INFO.json commit does not match git HEAD");
    }
  }

  const expectedFiles = [
    ...matrix.nodes.map((n) => n.releaseJarName),
    manifestName,
  ];

  if (rcInfo.rustCore) {
    if (opts.requireClean) {
      assert.equal(rcInfo.rustCore.officialCandidate, true, "rustCore.officialCandidate must be true under --require-clean");
      assert.equal(rcInfo.rustCore.commit, rcInfo.commit, "rustCore.commit mismatch");
    }
    expectedFiles.push(rcInfo.rustCore.exe, rcInfo.rustCore.zip, rcInfo.rustCore.buildInfo);
  }

  assert.equal(new Set(expectedFiles).size, expectedFiles.length, "Duplicate expected artifact filename");
  const expectedWithSums = [...expectedFiles, "SHA256SUMS.txt"].sort();
  const actualFiles = readdirSync(outDir).sort();
  assert.deepEqual(
    actualFiles,
    expectedWithSums,
    `RC directory file mismatch.\nExpected: ${expectedWithSums.join(", ")}\nActual:   ${actualFiles.join(", ")}`
  );

  const sumsLines = read(join(outDir, "SHA256SUMS.txt"))
    .trim()
    .split(/\r?\n/)
    .filter(Boolean);
  assert.equal(sumsLines.length, expectedFiles.length, "SHA256SUMS.txt line count mismatch");
  const recorded = new Map();
  for (const line of sumsLines) {
    const match = /^([0-9a-f]{64})  (.+)$/.exec(line);
    assert.ok(match, `Malformed SHA256SUMS.txt line: ${line}`);
    assert.ok(!recorded.has(match[2]), `Duplicate entry in SHA256SUMS.txt: ${match[2]}`);
    recorded.set(match[2], match[1]);
  }
  assert.deepEqual([...recorded.keys()].sort(), [...expectedFiles].sort(), "SHA256SUMS.txt keys mismatch");

  for (const file of expectedFiles) {
    const actualHash = sha256(readFileSync(join(outDir, file)));
    assert.equal(actualHash, recorded.get(file), `SHA-256 mismatch for ${file}`);
  }

  const stage = mkdtempSync(join(tmpdir(), "mechagent-rc-verify-"));
  try {
    const manifestByNode = new Map();
    for (const item of rcInfo.nodes) {
      assert.ok(!manifestByNode.has(item.node), `Duplicate node in RC-BUILD-INFO.json: ${item.node}`);
      manifestByNode.set(item.node, item);
    }

    for (const node of matrix.nodes) {
      const entry = manifestByNode.get(node.node);
      assert.ok(entry, `Missing node ${node.node} in RC-BUILD-INFO.json`);
      assert.equal(entry.version, version, `Manifest version mismatch for ${node.node}`);
      assert.equal(entry.java, node.java, `Manifest java mismatch for ${node.node}`);
      assert.equal(entry.loader, node.loader, `Manifest loader mismatch for ${node.node}`);
      assert.equal(entry.artifact, node.releaseJarName, `Manifest artifact name mismatch for ${node.node}`);
      assert.ok(entry.evidence?.entry, `Manifest missing evidence entry for ${node.node}`);
      assert.equal(entry.sha256, recorded.get(node.releaseJarName), `Manifest sha256 mismatch for ${node.node}`);
      if (opts.requireClean) {
        assert.equal(entry.commit, rcInfo.commit, `Manifest commit mismatch for ${node.node}`);
      }
      verifyNodeJar(node, join(outDir, node.releaseJarName), matrix.fabricLoaderVersion, stage);
    }

    if (rcInfo.rustCore) {
      const verifiedRust = verifyAndReadRustBundle(outDir, version, rcInfo.commit, opts.requireClean);
      assert.equal(verifiedRust.exeHash, recorded.get(rcInfo.rustCore.exe), "Manifest rustCore exeSha256 mismatch");
      assert.equal(verifiedRust.zipHash, recorded.get(rcInfo.rustCore.zip), "Manifest rustCore zipSha256 mismatch");
    }

    if (opts.requirePublishGate) {
      validatePublishGate({
        version,
        rcInfo,
        matrix,
        recordedHashes: recorded,
        headCommit: commit,
        evidencePath: opts.evidenceFile,
        ciRunJsonPath: opts.ciRunJson,
      });
    }
  } finally {
    rmSync(stage, { recursive: true, force: true });
  }

  console.log(
    `Verified matrix bundle in ${basename(outDir)} (${version}, ${matrix.counts.total} JARs: ${matrix.counts.fabric} Fabric + ${matrix.counts.neoforge} NeoForge, commit ${rcInfo.commit ?? "unavailable"})`
  );
}

export function main(argv = process.argv.slice(2)) {
  const opts = parseArgs(argv);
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
  assert.equal(pkg.version, version, "mcp-server/package.json version differs from mod_version");
  assert.equal(lock.version, version, "mcp-server/package-lock.json version differs from mod_version");
  assert.equal(lock.packages[""].version, version, "mcp-server/package-lock.json root package version differs from mod_version");
  assert.equal(pkg.private, true, "mcp-server/package.json private must be true");
  if (opts.tag !== undefined) assert.equal(opts.tag, "v" + version);

  if (!opts.rc && !opts.stableMatrix) {
    runStableRelease(opts, version);
    return;
  }

  readCargoPackageVersion(version);
  const matrix = enumerateMatrixNodes(".", { modVersion: version });

  if (opts.checkNodes !== undefined) {
    runRcCheckNodes(opts, matrix, version);
  } else if (opts.verify) {
    runRcVerify(opts, matrix, version);
  } else {
    runRcPackage(opts, matrix, version);
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main();
}
