import { test } from "node:test";
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

import { buildCiShards, enumerateMatrixNodes } from "../../scripts/matrix-nodes.mjs";
import { validatePublishGate, verifyNodeJar } from "../../scripts/package-release.mjs";

const repoRoot = resolve(dirname(fileURLToPath(import.meta.url)), "..", "..");
const packageScript = join(repoRoot, "scripts", "package-release.mjs");
const version = "1.1.0-rc.2";

// Synthetic workspaces have their own Git identity. Supply GitHub metadata only
// in the cases that deliberately model CI provenance.
const fixtureEnv = Object.fromEntries(
  Object.entries(process.env).filter(([key]) => !/^GITHUB_/i.test(key))
);

function runPackager(args, options) {
  return execFileSync(process.execPath, [packageScript, ...args], { env: fixtureEnv, ...options });
}

function makeMinimalClassBytes(javaVersion) {
  const buf = Buffer.alloc(16);
  buf.writeUInt32BE(0xcafebabe, 0);
  buf.writeUInt16BE(0, 4);
  buf.writeUInt16BE(44 + javaVersion, 6);
  return buf;
}

function buildJarFromTree(jarPath, files) {
  const stage = mkdtempSync(join(tmpdir(), "mcbridge-jar-build-"));
  try {
    for (const [relPath, content] of Object.entries(files)) {
      const full = join(stage, relPath);
      mkdirSync(dirname(full), { recursive: true });
      writeFileSync(full, content);
    }
    mkdirSync(dirname(jarPath), { recursive: true });
    execFileSync("jar", ["--create", "--file", jarPath, "--no-manifest", "."], { cwd: stage });
  } finally {
    rmSync(stage, { recursive: true, force: true });
  }
}

function createSyntheticWorkspace(version = '1.1.0-rc.2') {
  const ws = mkdtempSync(join(tmpdir(), "mcbridge-pkg-ws-"));
  const license = readFileSync(join(repoRoot, "LICENSE"));
  writeFileSync(join(ws, "LICENSE"), license);
  writeFileSync(join(ws, "README.md"), "# Test\n");
  writeFileSync(
    join(ws, "gradle.properties"),
    `loader_version=0.19.5\nmod_version=${version}\nmaven_group=dev.mcpfabric\narchives_base_name=mechagent-bridge-fabric\n`
  );
  writeFileSync(
    join(ws, "settings.gradle"),
    `stonecutter {\n  create(rootProject) {\n    versions('1.21.1')\n    ['1.21.1'].each { mc -> version("\${mc}-neoforge".toString(), mc).buildscript('build.neoforge.gradle') }\n  }\n}\n`
  );

  mkdirSync(join(ws, "versions/1.21.1"), { recursive: true });
  writeFileSync(
    join(ws, "versions/1.21.1/gradle.properties"),
    "minecraft_version=1.21.1\nfabric_api_version=0.116.17+1.21.1\nminecraft_dep=1.21.1\njava_version=21\n"
  );

  mkdirSync(join(ws, "versions/1.21.1-neoforge"), { recursive: true });
  writeFileSync(
    join(ws, "versions/1.21.1-neoforge/gradle.properties"),
    "minecraft_version=1.21.1\nneoforge_version=21.1.248\nminecraft_dep=[1.21.1]\njava_version=21\n"
  );

  mkdirSync(join(ws, "mcp-server/dist"), { recursive: true });
  writeFileSync(join(ws, "mcp-server/dist/index.js"), "console.log('ok');\n");
  writeFileSync(
    join(ws, "mcp-server/package.json"),
    JSON.stringify({ name: "mechagent-bridge-mcp-server", version, private: true }, null, 2)
  );
  writeFileSync(
    join(ws, "mcp-server/package-lock.json"),
    JSON.stringify({ name: "mechagent-bridge-mcp-server", version, packages: { "": { version } } }, null, 2)
  );

  mkdirSync(join(ws, "mcp-rust"), { recursive: true });
  writeFileSync(
    join(ws, "mcp-rust/Cargo.toml"),
    `[package]\nname = "mcbridge"\nversion = "${version}"\nedition = "2024"\nlicense = "MIT"\npublish = false\n`
  );
  writeFileSync(
    join(ws, "mcp-rust/Cargo.lock"),
    `[[package]]\nname = "mcbridge"\nversion = "${version}"\n`
  );

  const class21 = makeMinimalClassBytes(21);
  buildJarFromTree(join(ws, `versions/1.21.1/build/libs/mechagent-bridge-fabric-${version}+1.21.1.jar`), {
    LICENSE: license,
    "fabric.mod.json": JSON.stringify({
      id: "mcpfabric",
      version: `${version}+1.21.1`,
      entrypoints: {
        main: ["dev.mcpfabric.fabric.FabricEntrypoint"],
        client: ["dev.mcpfabric.client.fabric.FabricClientEntrypoint"],
      },
      depends: {
        fabricloader: ">=0.19.5",
        minecraft: "1.21.1",
        java: ">=21",
        "fabric-api": "*",
      },
    }),
    "dev/mcpfabric/McpFabric.class": class21,
    "dev/mcpfabric/fabric/FabricEntrypoint.class": class21,
    "dev/mcpfabric/client/fabric/FabricClientEntrypoint.class": class21,
  });

  buildJarFromTree(join(ws, `versions/1.21.1-neoforge/build/libs/mechagent-bridge-neoforge-${version}.jar`), {
    LICENSE: license,
    "META-INF/neoforge.mods.toml": [
      'modLoader = "javafml"',
      "[[mods]]",
      'modId = "mcpfabric"',
      `version = "${version}"`,
      'logoFile = "assets/mcpfabric/icon.png"',
      "[[dependencies.mcpfabric]]",
      'modId = "neoforge"',
      'type = "required"',
      'versionRange = "[21.1.248]"',
      "[[dependencies.mcpfabric]]",
      'modId = "minecraft"',
      'type = "required"',
      'versionRange = "[1.21.1]"',
    ].join("\n"),
    "dev/mcpfabric/McpFabric.class": class21,
    "dev/mcpfabric/neoforge/NeoForgeEntrypoint.class": class21,
    "dev/mcpfabric/client/neoforge/NeoForgeClientEntrypoint.class": class21,
  });

  return ws;
}

test("matrix-nodes enumerates all 27 Stonecutter nodes (14 Fabric + 13 NeoForge) without duplicates", () => {
  const matrix = enumerateMatrixNodes(repoRoot);
  const { version } = JSON.parse(readFileSync(join(repoRoot, "mcp-server/package.json"), "utf8"));
  assert.equal(matrix.modVersion, version);
  assert.equal(matrix.counts.fabric, 14);
  assert.equal(matrix.counts.neoforge, 13);
  assert.equal(matrix.counts.total, 27);
  assert.equal(new Set(matrix.nodes.map((n) => n.node)).size, 27);
  assert.equal(new Set(matrix.nodes.map((n) => n.releaseJarName)).size, 27);
  for (const n of matrix.nodes) {
    assert.equal(n.releaseJarName, `mechagent-bridge-${n.loader}-${version}+mc${n.minecraft}.jar`);
  }
  const shards = buildCiShards(matrix.nodes);
  assert.equal(shards.reduce((acc, s) => acc + s.count, 0), 27);
});

test("matrix-nodes hard-fails on undeclared directory, missing properties, or MC mismatch", () => {
  const ws = createSyntheticWorkspace();
  try {
    mkdirSync(join(ws, "versions/1.21.99"), { recursive: true });
    writeFileSync(join(ws, "versions/1.21.99/gradle.properties"), "minecraft_version=1.21.99\n");
    assert.throws(() => enumerateMatrixNodes(ws), /Undeclared node directory/);
    rmSync(join(ws, "versions/1.21.99"), { recursive: true, force: true });

    writeFileSync(
      join(ws, "versions/1.21.1/gradle.properties"),
      "minecraft_version=1.21.8\nfabric_api_version=0.116.17+1.21.1\nminecraft_dep=1.21.1\njava_version=21\n"
    );
    assert.throws(() => enumerateMatrixNodes(ws), /disagrees with settings\.gradle/);

    writeFileSync(
      join(ws, "versions/1.21.1/gradle.properties"),
      "minecraft_version=1.21.1\nfabric_api_version=0.116.17+1.21.1\nminecraft_dep=1.21.1\njava_version=21\n"
    );
    writeFileSync(
      join(ws, "settings.gradle"),
      `stonecutter {\n  create(rootProject) {\n    versions('1.21.1', '1.21.1')\n    ['1.21.1'].each { mc -> version("\${mc}-neoforge".toString(), mc).buildscript('build.neoforge.gradle') }\n  }\n}\n`
    );
    assert.throws(() => enumerateMatrixNodes(ws), /Duplicate Fabric node/);
  } finally {
    rmSync(ws, { recursive: true, force: true });
  }
});

test("package-release --rc packages valid workspace and passes --verify, while enforcing hard failures", () => {
  const ws = createSyntheticWorkspace();
  try {
    runPackager(["--rc"], { cwd: ws, encoding: "utf8" });
    const info = JSON.parse(readFileSync(join(ws, "release-assets-rc/RC-BUILD-INFO.json"), "utf8"));
    assert.equal(info.ciProvenance, null);
    assert.equal(info.officialCandidate, false);
    runPackager(["--rc", "--verify", "release-assets-rc"], { cwd: ws, encoding: "utf8" });

    assert.throws(
      () => runPackager(["--rc", "--out", "release-assets"], { cwd: ws, stdio: "pipe" }),
      /stable release-assets/
    );
    assert.throws(
      () => runPackager(["--rc", "--verify", "release-assets-rc", "--require-clean"], { cwd: ws, stdio: "pipe" }),
      /no \.git checkout/
    );

    // Extra / duplicate file in verified RC directory must hard-fail --verify
    cpSync(
      join(ws, `release-assets-rc/mechagent-bridge-fabric-${version}+mc1.21.1.jar`),
      join(ws, `release-assets-rc/mechagent-bridge-fabric-${version}+mc1.21.1-dup.jar`)
    );
    assert.throws(
      () => runPackager(["--rc", "--verify", "release-assets-rc"], { cwd: ws, stdio: "pipe" }),
      /RC directory file mismatch/
    );
  } finally {
    rmSync(ws, { recursive: true, force: true });
  }
});

test("package-release --rc hard-fails on missing target JAR and mixed-version JAR", () => {
  const wsMissing = createSyntheticWorkspace();
  try {
    rmSync(join(wsMissing, `versions/1.21.1-neoforge/build/libs/mechagent-bridge-neoforge-${version}.jar`));
    assert.throws(
      () => runPackager(["--rc"], { cwd: wsMissing, stdio: "pipe" }),
      /No JARs found|Missing built mod JAR/
    );
  } finally {
    rmSync(wsMissing, { recursive: true, force: true });
  }

  const wsMixed = createSyntheticWorkspace();
  try {
    cpSync(
      join(wsMixed, `versions/1.21.1/build/libs/mechagent-bridge-fabric-${version}+1.21.1.jar`),
      join(wsMixed, "versions/1.21.1/build/libs/mechagent-bridge-fabric-1.1.0-rc.1+1.21.1.jar")
    );
    assert.throws(
      () => runPackager(["--rc"], { cwd: wsMixed, stdio: "pipe" }),
      /Mixed-version or unexpected JAR/
    );
  } finally {
    rmSync(wsMixed, { recursive: true, force: true });
  }
});

test("verifyNodeJar hard-fails on source/dev JARs, loader swap, MC mismatch, and Java version mismatch", () => {
  const ws = createSyntheticWorkspace();
  const stage = mkdtempSync(join(tmpdir(), "mcbridge-verify-unit-"));
  const origCwd = process.cwd();
  process.chdir(ws);
  try {
    const matrix = enumerateMatrixNodes(ws);
    const fabricNode = matrix.nodes.find((n) => n.loader === "fabric");
    const neoforgeNode = matrix.nodes.find((n) => n.loader === "neoforge");
    const license = readFileSync(join(ws, "LICENSE"));
    const class21 = makeMinimalClassBytes(21);
    const class25 = makeMinimalClassBytes(25);

    const srcNamedJar = join(ws, "bad-sources.jar");
    cpSync(join(ws, fabricNode.builtLibsDir, fabricNode.builtJarName), srcNamedJar);
    assert.throws(
      () => verifyNodeJar(fabricNode, srcNamedJar, "0.19.5", stage),
      /Refusing source\/dev\/auxiliary JAR/
    );

    const devNamedJar = join(ws, "bad-dev.jar");
    cpSync(join(ws, fabricNode.builtLibsDir, fabricNode.builtJarName), devNamedJar);
    assert.throws(
      () => verifyNodeJar(fabricNode, devNamedJar, "0.19.5", stage),
      /Refusing source\/dev\/auxiliary JAR/
    );

    const javaInsideJar = join(ws, "polluted.jar");
    buildJarFromTree(javaInsideJar, {
      LICENSE: license,
      "fabric.mod.json": JSON.stringify({
        id: "mcpfabric",
        version: `${version}+1.21.1`,
        entrypoints: {
          main: ["dev.mcpfabric.fabric.FabricEntrypoint"],
          client: ["dev.mcpfabric.client.fabric.FabricClientEntrypoint"],
        },
        depends: { fabricloader: ">=0.19.5", minecraft: "1.21.1", java: ">=21", "fabric-api": "*" },
      }),
      "dev/mcpfabric/McpFabric.class": class21,
      "dev/mcpfabric/fabric/FabricEntrypoint.class": class21,
      "dev/mcpfabric/client/fabric/FabricClientEntrypoint.class": class21,
      "dev/mcpfabric/McpFabric.java": "class McpFabric {}",
    });
    assert.throws(
      () => verifyNodeJar(fabricNode, javaInsideJar, "0.19.5", stage),
      /contains \.java source files/
    );

    // Loader swap: feed NeoForge JAR to Fabric node verifier
    assert.throws(
      () =>
        verifyNodeJar(
          fabricNode,
          join(ws, neoforgeNode.builtLibsDir, neoforgeNode.builtJarName),
          "0.19.5",
          stage
        ),
      /missing required entry fabric\.mod\.json/
    );

    // MC metadata mismatch on NeoForge
    const wrongMcJar = join(ws, "wrong-mc-neoforge.jar");
    buildJarFromTree(wrongMcJar, {
      LICENSE: license,
      "META-INF/neoforge.mods.toml": [
        'modLoader = "javafml"',
        "[[mods]]",
        'modId = "mcpfabric"',
        `version = "${version}"`,
        'logoFile = "assets/mcpfabric/icon.png"',
        "[[dependencies.mcpfabric]]",
        'modId = "neoforge"',
        'type = "required"',
        'versionRange = "[21.1.248]"',
        "[[dependencies.mcpfabric]]",
        'modId = "minecraft"',
        'type = "required"',
        'versionRange = "[1.21.8]"',
      ].join("\n"),
      "dev/mcpfabric/McpFabric.class": class21,
      "dev/mcpfabric/neoforge/NeoForgeEntrypoint.class": class21,
      "dev/mcpfabric/client/neoforge/NeoForgeClientEntrypoint.class": class21,
    });
    assert.throws(
      () => verifyNodeJar(neoforgeNode, wrongMcJar, "0.19.5", stage),
      /minecraft versionRange/
    );

    // Java bytecode version mismatch (Java 25 class in Java 21 node)
    const wrongJavaJar = join(ws, "wrong-java-fabric.jar");
    buildJarFromTree(wrongJavaJar, {
      LICENSE: license,
      "fabric.mod.json": JSON.stringify({
        id: "mcpfabric",
        version: `${version}+1.21.1`,
        entrypoints: {
          main: ["dev.mcpfabric.fabric.FabricEntrypoint"],
          client: ["dev.mcpfabric.client.fabric.FabricClientEntrypoint"],
        },
        depends: { fabricloader: ">=0.19.5", minecraft: "1.21.1", java: ">=21", "fabric-api": "*" },
      }),
      "dev/mcpfabric/McpFabric.class": class25,
      "dev/mcpfabric/fabric/FabricEntrypoint.class": class25,
      "dev/mcpfabric/client/fabric/FabricClientEntrypoint.class": class25,
    });
    assert.throws(
      () => verifyNodeJar(fabricNode, wrongJavaJar, "0.19.5", stage),
      /does not match expected Java 21/
    );
  } finally {
    process.chdir(origCwd);
    rmSync(stage, { recursive: true, force: true });
    rmSync(ws, { recursive: true, force: true });
  }
});

test("public RC bundle excludes TS compatibility ZIP and rejects leaked TS ZIP during --verify", () => {
  const ws = createSyntheticWorkspace();
  try {
    runPackager(["--rc", "--internal-ts-out", "internal-ts-assets"], {
      cwd: ws,
      encoding: "utf8",
    });
    assert.ok(!existsSync(join(ws, `release-assets-rc/mechagent-bridge-mcp-server-${version}.zip`)));
    assert.ok(existsSync(join(ws, `internal-ts-assets/mechagent-bridge-mcp-server-${version}.zip`)));
    runPackager(["--rc", "--verify", "release-assets-rc"], { cwd: ws, encoding: "utf8" });

    // Leaking TS ZIP into public RC directory must fail --verify
    cpSync(
      join(ws, `internal-ts-assets/mechagent-bridge-mcp-server-${version}.zip`),
      join(ws, `release-assets-rc/mechagent-bridge-mcp-server-${version}.zip`)
    );
    assert.throws(
      () => runPackager(["--rc", "--verify", "release-assets-rc"], { cwd: ws, stdio: "pipe" }),
      /RC directory file mismatch/
    );
  } finally {
    rmSync(ws, { recursive: true, force: true });
  }
});

test("publish gate enforces reviewed runtime evidence bound to exact JAR SHA-256 and trusted CI provenance", () => {
  const ws = createSyntheticWorkspace();
  const rustDir = mkdtempSync(join(tmpdir(), "mcbridge-rust-fixture-"));
  const origCwd = process.cwd();
  try {
    // Initialize an isolated local git repository with clean commit A for artifact build
    execFileSync("git", ["init"], { cwd: ws, stdio: "pipe" });
    execFileSync("git", ["config", "user.email", "test@example.com"], { cwd: ws, stdio: "pipe" });
    execFileSync("git", ["config", "user.name", "Test User"], { cwd: ws, stdio: "pipe" });
    writeFileSync(join(ws, ".gitignore"), "release-assets-rc/\nrejected-ci-assets/\nci-run.json\nversions/*/build/\n");
    execFileSync("git", ["add", "-A"], { cwd: ws, stdio: "pipe" });
    execFileSync("git", ["commit", "-m", "chore: baseline"], { cwd: ws, stdio: "pipe" });
    const artifactCommit = execFileSync("git", ["rev-parse", "HEAD"], { cwd: ws, encoding: "utf8" }).trim();

    // Synthesize an official Windows x64 MSVC Rust bundle matching artifactCommit outside git worktree
    const exeBytes = Buffer.alloc(2048);
    exeBytes[0] = 0x4d;
    exeBytes[1] = 0x5a;
    exeBytes.writeUInt32LE(0x80, 0x3c);
    exeBytes.write("PE\0\0", 0x80, "ascii");
    exeBytes.writeUInt16LE(0x8664, 0x84);
    const exeHash = createHash("sha256").update(exeBytes).digest("hex");
    const rustBuildInfo = {
      package: "mcbridge",
      version,
      license: "MIT",
      officialCandidate: true,
      classification: "release-candidate",
      target: "x86_64-pc-windows-msvc",
      rustc: "rustc 1.100.1",
      cargoLocked: true,
      gitAvailable: true,
      commit: artifactCommit,
      worktreeClean: true,
      binary: "mcbridge.exe",
      binarySha256: exeHash,
    };
    const rustBuildInfoText = JSON.stringify(rustBuildInfo, null, 2) + "\n";
    const rustStage = join(ws, "rust-stage");
    mkdirSync(rustStage, { recursive: true });
    writeFileSync(join(rustStage, "mcbridge.exe"), exeBytes);
    cpSync(join(ws, "LICENSE"), join(rustStage, "LICENSE"));
    writeFileSync(join(rustStage, "README.md"), "# Rust\n");
    writeFileSync(join(rustStage, "BUILD-INFO.json"), rustBuildInfoText);
    const rustExeName = `mcbridge-${version}-windows-x86_64.exe`;
    const rustZipName = `mcbridge-${version}-windows-x86_64.zip`;
    writeFileSync(join(rustDir, rustExeName), exeBytes);
    writeFileSync(join(rustDir, "BUILD-INFO.json"), rustBuildInfoText);
    execFileSync(
      "jar",
      ["--create", "--file", join(rustDir, rustZipName), "--no-manifest", "mcbridge.exe", "LICENSE", "README.md", "BUILD-INFO.json"],
      { cwd: rustStage }
    );
    rmSync(rustStage, { recursive: true, force: true });

    // Run CI-style clean RC packaging with trusted GitHub Actions provenance env
    const runId = "987654321";
    const ciEnv = {
      ...fixtureEnv,
      GITHUB_ACTIONS: "true",
      GITHUB_REPOSITORY: "Rxwkovo/mcBridge",
      GITHUB_WORKFLOW_REF: "Rxwkovo/mcBridge/.github/workflows/build.yml@refs/heads/integration/mcbridge-1.1",
      GITHUB_RUN_ID: runId,
      GITHUB_RUN_ATTEMPT: "1",
      GITHUB_SHA: artifactCommit,
      GITHUB_REF: "refs/heads/integration/mcbridge-1.1",
      GITHUB_EVENT_NAME: "push",
    };
    const args = ["--rc", "--rust-dir", rustDir, "--require-clean"];
    assert.throws(
      () => runPackager([...args, "--out", "rejected-ci-assets"], { cwd: ws, env: { ...ciEnv, GITHUB_SHA: "f".repeat(40) } }),
      /does not match git HEAD/
    );
    runPackager(args, { cwd: ws, encoding: "utf8", env: ciEnv });

    const rcInfo = JSON.parse(readFileSync(join(ws, "release-assets-rc/RC-BUILD-INFO.json"), "utf8"));
    const matrix = enumerateMatrixNodes(ws);
    const recordedHashes = new Map();
    for (const line of readFileSync(join(ws, "release-assets-rc/SHA256SUMS.txt"), "utf8").trim().split(/\r?\n/)) {
      const m = /^([0-9a-f]{64})  (.+)$/.exec(line);
      recordedHashes.set(m[2], m[1]);
    }

    const validCiRun = {
      id: Number(runId),
      path: ".github/workflows/build.yml",
      status: "completed",
      conclusion: "success",
      head_sha: artifactCommit,
      event: "push",
      head_repository: { full_name: "Rxwkovo/mcBridge" },
    };
    writeFileSync(join(ws, "ci-run.json"), JSON.stringify(validCiRun, null, 2));

    mkdirSync(join(ws, "docs/release/logs"), { recursive: true });
    writeFileSync(join(ws, "docs/release/logs/smoke.log"), "ok\n");
    const makeValidEvidence = () => ({
      schemaVersion: 1,
      version,
      artifactCommit,
      ciRunId: runId,
      reviewedBy: "reviewer-ci",
      reviewedAt: "2026-11-30T12:00:00Z",
      nodes: matrix.nodes.map((n) => ({
        node: n.node,
        loader: n.loader,
        minecraft: n.minecraft,
        artifact: n.releaseJarName,
        commit: artifactCommit,
        jarSha256: recordedHashes.get(n.releaseJarName),
        rustCoreSha256: exeHash,
        runtimeStatus: "passed",
        reviewStatus: "approved",
        reviewedBy: "reviewer-ci",
        reviewedAt: "2026-11-30T12:00:00Z",
        evidenceLog: "docs/release/logs/smoke.log",
      })),
    });

    // Commit B adds only docs/release/* evidence and passes CLI --require-publish-gate
    const evidenceFile = join(ws, `docs/release/v${version}-evidence.json`);
    writeFileSync(evidenceFile, JSON.stringify(makeValidEvidence(), null, 2) + "\n");
    execFileSync("git", ["add", "docs/release/"], { cwd: ws, stdio: "pipe" });
    execFileSync("git", ["commit", "-m", "docs: add reviewed runtime evidence"], { cwd: ws, stdio: "pipe" });

    runPackager(
      [
        "--rc",
        "--verify",
        "release-assets-rc",
        "--require-publish-gate",
        "--ci-run-json",
        "ci-run.json",
      ],
      { cwd: ws, encoding: "utf8" }
    );

    // Focused negative checks on validatePublishGate
    process.chdir(ws);
    const headCommit = execFileSync("git", ["rev-parse", "HEAD"], { cwd: ws, encoding: "utf8" }).trim();
    const callGate = (evPath = evidenceFile, ciPath = join(ws, "ci-run.json"), infoOverride = rcInfo) =>
      validatePublishGate({
        version,
        rcInfo: infoOverride,
        matrix,
        recordedHashes,
        headCommit,
        evidencePath: evPath,
        ciRunJsonPath: ciPath,
      });

    // 1. Missing evidence file
    assert.throws(() => callGate(join(ws, "docs/release/missing.json")), /Missing reviewed runtime evidence/);

    // 2. Duplicate node in evidence
    const dupEv = makeValidEvidence();
    dupEv.nodes.push({ ...dupEv.nodes[0] });
    const dupPath = join(rustDir, "dup.json");
    writeFileSync(dupPath, JSON.stringify(dupEv));
    assert.throws(() => callGate(dupPath), /Duplicate runtime evidence/);

    // 3. Missing node in evidence
    const missingNodeEv = makeValidEvidence();
    missingNodeEv.nodes.pop();
    const missingNodePath = join(rustDir, "missing-node.json");
    writeFileSync(missingNodePath, JSON.stringify(missingNodeEv));
    assert.throws(() => callGate(missingNodePath), /Missing reviewed runtime evidence for node/);

    // 4. Extra/unknown node in evidence
    const extraNodeEv = makeValidEvidence();
    extraNodeEv.nodes.push({ ...extraNodeEv.nodes[0], node: "1.21.99" });
    const extraNodePath = join(rustDir, "extra-node.json");
    writeFileSync(extraNodePath, JSON.stringify(extraNodeEv));
    assert.throws(() => callGate(extraNodePath), /Unknown\/unexpected node in evidence/);

    // 5. Mismatched JAR SHA-256
    const badShaEv = makeValidEvidence();
    badShaEv.nodes[0].jarSha256 = "0".repeat(64);
    const badShaPath = join(rustDir, "bad-sha.json");
    writeFileSync(badShaPath, JSON.stringify(badShaEv));
    assert.throws(() => callGate(badShaPath), /jarSha256 mismatch/);

    // 6. Unreviewed / non-passed runtime status
    const unreviewedEv = makeValidEvidence();
    unreviewedEv.nodes[1].runtimeStatus = "unverified";
    const unreviewedPath = join(rustDir, "unreviewed.json");
    writeFileSync(unreviewedPath, JSON.stringify(unreviewedEv));
    assert.throws(() => callGate(unreviewedPath), /runtimeStatus is "unverified", expected "passed"/);

    const pendingReviewEv = makeValidEvidence();
    pendingReviewEv.nodes[1].reviewStatus = "pending";
    const pendingReviewPath = join(rustDir, "pending-review.json");
    writeFileSync(pendingReviewPath, JSON.stringify(pendingReviewEv));
    assert.throws(() => callGate(pendingReviewPath), /reviewStatus is "pending", expected "approved"/);

    // 7. Untrusted CI run (pull_request event / fork / wrong sha)
    const prRunPath = join(rustDir, "ci-run-pr.json");
    writeFileSync(prRunPath, JSON.stringify({ ...validCiRun, event: "pull_request" }));
    assert.throws(() => callGate(evidenceFile, prRunPath), /untrusted event "pull_request"/);

    const forkRunPath = join(rustDir, "ci-run-fork.json");
    writeFileSync(forkRunPath, JSON.stringify({ ...validCiRun, head_repository: { full_name: "attacker/mcBridge" } }));
    assert.throws(() => callGate(evidenceFile, forkRunPath), /untrusted head_repository/);

    const failedRunPath = join(rustDir, "ci-run-fail.json");
    writeFileSync(failedRunPath, JSON.stringify({ ...validCiRun, conclusion: "failure" }));
    assert.throws(() => callGate(evidenceFile, failedRunPath), /conclusion is "failure"/);

    // 8. Code change after artifactCommit must fail publish gate
    writeFileSync(join(ws, "README.md"), "# Changed after CI\n");
    execFileSync("git", ["add", "README.md"], { cwd: ws, stdio: "pipe" });
    execFileSync("git", ["commit", "-m", "chore: code change after CI"], { cwd: ws, stdio: "pipe" });
    assert.throws(
      () =>
        runPackager(
          [
            "--rc",
            "--verify",
            "release-assets-rc",
            "--require-publish-gate",
            "--ci-run-json",
            "ci-run.json",
          ],
          { cwd: ws, stdio: "pipe" }
        ),
      /non-evidence\/release-note file "README\.md" changed/
    );
  } finally {
    process.chdir(origCwd);
    rmSync(rustDir, { recursive: true, force: true });
    rmSync(ws, { recursive: true, force: true });
  }
});

test("stable matrix rejects RC flags, RC versions and incomplete stable packages", () => {
  const ws = createSyntheticWorkspace("1.2.0");
  try {
    const invoke = (...args) => runPackager(args, { cwd: ws, stdio: "pipe" });
    assert.throws(() => invoke("--stable-matrix", "--rc"), /Cannot combine/);
    assert.throws(() => invoke("--rc"), /release candidate version/);
    assert.throws(() => invoke("--stable-matrix", "v1.2.1"), /v1.2.1/);
    assert.throws(() => invoke("--stable-matrix"), /no .git checkout/);
    assert.throws(() => invoke("--stable-matrix", "--require-publish-gate"), /RC evidence/);
    invoke("--stable-matrix", "--check-nodes", "1.21.1,1.21.1-neoforge");
  } finally {
    rmSync(ws, { recursive: true, force: true });
  }
});
