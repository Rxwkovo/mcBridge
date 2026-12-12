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

const ZIP_DATE = "2026-01-01T00:00:00Z";
const DEFAULT_OUT = "release-assets-rust";

const readText = (file) => readFileSync(file, "utf8");
const sha256 = (bytes) => createHash("sha256").update(bytes).digest("hex");

function parseArgs(argv) {
  const opts = {
    tag: undefined,
    bin: undefined,
    out: DEFAULT_OUT,
    target: undefined,
    requireClean: false,
    verify: false,
    verifyDir: undefined,
  };
  const takeValue = (flag, index) => {
    const val = argv[index + 1];
    assert.ok(val && !val.startsWith("--"), `Expected a value after ${flag}`);
    return val;
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--require-clean") {
      opts.requireClean = true;
    } else if (arg === "--bin") {
      opts.bin = takeValue(arg, i++);
    } else if (arg === "--out") {
      opts.out = takeValue(arg, i++);
    } else if (arg === "--target") {
      opts.target = takeValue(arg, i++);
    } else if (arg === "--verify") {
      opts.verify = true;
      const next = argv[i + 1];
      if (next && !next.startsWith("--")) {
        opts.verifyDir = next;
        i++;
      }
    } else if (arg === "--help" || arg === "-h") {
      console.log(
        "Usage: node scripts/package-rust-rc.mjs [v<version>] [--bin <exe>] [--out <dir>] [--target <triple>] [--require-clean] [--verify [dir]]"
      );
      process.exit(0);
    } else if (!arg.startsWith("--") && opts.tag === undefined) {
      opts.tag = arg;
    } else {
      throw new Error(`Unknown argument: ${arg}`);
    }
  }
  if (opts.verify && opts.verifyDir === undefined) {
    opts.verifyDir = opts.out;
  }
  return opts;
}

function readReleaseMetadata(expectedTag) {
  const cargoToml = readText("mcp-rust/Cargo.toml");
  const pkgMatch = /(?:^|\r?\n)\[package\][ \t]*\r?\n([\s\S]*?)(?=\r?\n\[|$)/.exec(cargoToml);
  assert.ok(pkgMatch, "mcp-rust/Cargo.toml must define a [package] section");
  const pkgSection = pkgMatch[1];

  assert.match(pkgSection, /^name\s*=\s*"mcbridge"\r?$/m, "mcp-rust/Cargo.toml package name must be mcbridge");
  const version = /^version\s*=\s*"(\d+\.\d+\.\d+(?:-rc\.[1-9]\d*)?)"\r?$/m.exec(pkgSection)?.[1];
  assert.ok(version, "Expected a stable or release candidate version in mcp-rust/Cargo.toml");
  assert.match(pkgSection, /^edition\s*=\s*"2024"\r?$/m, "mcp-rust/Cargo.toml edition must be 2024");
  assert.match(pkgSection, /^license\s*=\s*"MIT"\r?$/m, "mcp-rust/Cargo.toml license must be MIT");
  assert.match(pkgSection, /^publish\s*=\s*false\r?$/m, "mcp-rust/Cargo.toml publish must be false");

  if (expectedTag !== undefined) {
    assert.equal(expectedTag, "v" + version);
  }

  const cargoLock = readText("mcp-rust/Cargo.lock");
  const mcbridgeLockPattern = new RegExp(
    `\\[\\[package\\]\\]\\r?\\nname = "mcbridge"\\r?\\nversion = "${version.replaceAll(".", "\\.")}"`,
    "m"
  );
  assert.match(cargoLock, mcbridgeLockPattern, "mcp-rust/Cargo.lock must lock mcbridge at " + version);

  const modVersion = /^mod_version=([^\r\n]+)\r?$/m.exec(readText("gradle.properties"))?.[1];
  assert.equal(modVersion, version, "gradle.properties mod_version must match mcp-rust/Cargo.toml version");
  const serverPkg = JSON.parse(readText("mcp-server/package.json"));
  const serverLock = JSON.parse(readText("mcp-server/package-lock.json"));
  assert.equal(serverPkg.version, version, "mcp-server/package.json version must match mcp-rust/Cargo.toml version");
  assert.equal(serverPkg.private, true, "mcp-server/package.json private must be true");
  assert.equal(serverLock.version, version, "mcp-server/package-lock.json version must match mcp-rust/Cargo.toml version");
  assert.equal(
    serverLock.packages?.[""]?.version,
    version,
    "mcp-server/package-lock.json root package version must match mcp-rust/Cargo.toml version"
  );

  const licenseBytes = readFileSync("LICENSE");
  assert.ok(licenseBytes.toString("utf8").includes("MIT License"), "LICENSE must contain the MIT License");

  assert.ok(existsSync("mcp-rust/README.md"), "Missing mcp-rust/README.md");
  assert.ok(readFileSync("mcp-rust/README.md").length > 0, "mcp-rust/README.md must not be empty");

  return { version, licenseBytes };
}

function readRustToolchain() {
  let info;
  try {
    info = execFileSync("rustc", ["-vV"], { encoding: "utf8" });
  } catch (err) {
    throw new Error(`Unable to invoke rustc -vV (Rust >= 1.85 is required for edition = 2024): ${err.message}`);
  }
  const rustc = info.split(/\r?\n/)[0]?.trim();
  const verMatch = /^rustc\s+(\d+)\.(\d+)\.(\d+)/.exec(rustc ?? "");
  assert.ok(verMatch, `Unable to parse rustc version from "${rustc}"`);
  const major = Number(verMatch[1]);
  const minor = Number(verMatch[2]);
  assert.ok(
    major > 1 || (major === 1 && minor >= 85),
    `Rust >= 1.85 is required for edition = 2024 in mcp-rust/Cargo.toml, got ${rustc}`
  );
  const host = /^host:\s+(\S+)\r?$/m.exec(info)?.[1];
  assert.ok(host, "Unable to detect Rust host target from rustc -vV");
  return { rustc, host };
}

function resolveTargetAndBin(opts, host) {
  const envTarget = process.env.CARGO_BUILD_TARGET?.trim() || undefined;
  const binTargetMatch = opts.bin
    ? /[/\\]target[/\\]([a-z0-9_]+-[a-z0-9_]+-windows-[a-z0-9_]+)[/\\]release[/\\][^/\\]+$/i.exec(opts.bin)
    : null;
  const binPathTarget = binTargetMatch?.[1];
  if (opts.target && binPathTarget) {
    assert.equal(
      opts.target,
      binPathTarget,
      `Explicit --target (${opts.target}) disagrees with --bin path target (${binPathTarget})`
    );
  }
  const target = opts.target ?? envTarget ?? binPathTarget ?? host;
  assert.match(
    target,
    /^[a-z0-9_]+-[a-z0-9_]+-windows-[a-z0-9_]+$/,
    `Expected a Windows Rust target triple, got ${target}`
  );
  const binPath = resolve(
    opts.bin ??
      (opts.target || envTarget
        ? join("mcp-rust/target", target, "release/mcbridge.exe")
        : "mcp-rust/target/release/mcbridge.exe")
  );
  return { target, binPath };
}

function platformLabel(target) {
  assert.ok(target.includes("windows"), `Expected a Windows Rust target triple, got ${target}`);
  if (target.startsWith("x86_64-")) return "windows-x86_64";
  if (target.startsWith("aarch64-")) return "windows-aarch64";
  return "windows-" + target.split("-")[0];
}

function strippedEnv() {
  const env = Object.fromEntries(
    Object.entries(process.env).filter(([key]) => key.toLowerCase() !== "path")
  );
  env.PATH =
    process.platform === "win32"
      ? join(process.env.SystemRoot ?? "C:\\Windows", "System32")
      : "/nonexistent";
  return env;
}

function expectedPeMachine(target) {
  if (target.startsWith("x86_64-")) return 0x8664;
  if (target.startsWith("aarch64-")) return 0xaa64;
  if (target.startsWith("i686-") || target.startsWith("i586-")) return 0x014c;
  return undefined;
}

function canExecuteTargetOnHost(target) {
  if (process.platform !== "win32") return false;
  if (process.arch === "x64") return target.startsWith("x86_64-") || target.startsWith("i686-") || target.startsWith("i586-");
  if (process.arch === "arm64") return target.startsWith("aarch64-") || target.startsWith("x86_64-");
  if (process.arch === "ia32") return target.startsWith("i686-") || target.startsWith("i586-");
  return false;
}

function assertValidWindowsBinary(binPath, target) {
  assert.ok(existsSync(binPath), `Missing Rust executable at ${binPath}`);
  const bytes = readFileSync(binPath);
  assert.ok(bytes.length > 1024, `Executable ${binPath} is unexpectedly small`);
  assert.equal(bytes[0], 0x4d, "Executable missing MZ DOS header");
  assert.equal(bytes[1], 0x5a, "Executable missing MZ DOS header");
  const peOffset = bytes.readUInt32LE(0x3c);
  assert.ok(peOffset + 6 <= bytes.length, "Invalid PE header offset");
  assert.equal(bytes.subarray(peOffset, peOffset + 4).toString("ascii"), "PE\0\0", "Invalid PE signature");
  const machine = bytes.readUInt16LE(peOffset + 4);
  const expectedMachine = expectedPeMachine(target);
  if (expectedMachine !== undefined) {
    assert.equal(
      machine,
      expectedMachine,
      `PE machine 0x${machine.toString(16)} does not match target ${target} (expected 0x${expectedMachine.toString(16)})`
    );
  }

  if (canExecuteTargetOnHost(target)) {
    const help = execFileSync(binPath, ["--help"], { env: strippedEnv(), encoding: "utf8" });
    assert.match(help, /mcbridge \[serve \| stdio\]/);
  }
  return bytes;
}

function normalizePathForCompare(p) {
  const resolved = resolve(p);
  return process.platform === "win32" ? resolved.toLowerCase() : resolved;
}

function readGitState(requireClean) {
  if (!existsSync(".git")) {
    if (requireClean) {
      throw new Error(
        "Refusing to package with --require-clean: current directory has no .git checkout to verify a fixed clean commit"
      );
    }
    return {
      gitAvailable: false,
      commit: null,
      worktreeClean: false,
      diagnosticReason: "no_git_checkout",
    };
  }
  const topLevel = execFileSync("git", ["rev-parse", "--show-toplevel"], { encoding: "utf8" }).trim();
  assert.equal(
    normalizePathForCompare(topLevel),
    normalizePathForCompare("."),
    "Git top-level differs from current working directory; refusing to read an ancestor repository"
  );
  const commit = execFileSync("git", ["rev-parse", "HEAD"], { encoding: "utf8" }).trim();
  assert.match(commit, /^[0-9a-f]{40}$/, `Expected a 40-char git commit SHA, got "${commit}"`);
  const status = execFileSync("git", ["status", "--porcelain"], { encoding: "utf8" }).trimEnd();
  const worktreeClean = status.length === 0;
  if (requireClean) {
    assert.ok(
      worktreeClean,
      "Refusing to package with --require-clean on a dirty worktree:\n" + status
    );
  }
  return {
    gitAvailable: true,
    commit,
    worktreeClean,
    diagnosticReason: worktreeClean ? null : "dirty_worktree",
  };
}

function assertJarAvailable() {
  try {
    execFileSync("jar", ["--version"], { encoding: "utf8" });
  } catch (err) {
    throw new Error(`JDK jar tool (Java 21+) is required for deterministic ZIP packaging: ${err.message}`);
  }
}

function diagnosticNoticeText(buildInfo) {
  return [
    "INFORMAL DIAGNOSTIC ARTIFACT - NOT AN OFFICIAL RELEASE CANDIDATE",
    `Package: ${buildInfo.package}`,
    `Version: ${buildInfo.version}`,
    `Target: ${buildInfo.target}`,
    `Reason: ${buildInfo.diagnosticReason}`,
    `Git available: ${buildInfo.gitAvailable}`,
    `Git HEAD base: ${buildInfo.commit ?? "unavailable (no .git)"}`,
    `Worktree clean: ${buildInfo.worktreeClean}`,
    "Do not distribute or cite this bundle as a verified release candidate.",
    "",
  ].join("\n");
}

function verifyArchiveContents(zipPath, expectedExeBytes, expectedLicenseBytes, expectedBuildInfoText, buildInfo) {
  const entries = execFileSync("jar", ["tf", zipPath], { encoding: "utf8" })
    .trim()
    .split(/\r?\n/)
    .filter(Boolean)
    .sort();
  const expectedEntries = buildInfo.officialCandidate
    ? ["BUILD-INFO.json", "LICENSE", "README.md", "mcbridge.exe"]
    : ["BUILD-INFO.json", "DIAGNOSTIC-NOTICE.txt", "LICENSE", "README.md", "mcbridge.exe"];
  assert.deepEqual(entries, expectedEntries);
  assert.ok(
    !entries.some((name) =>
      /\.(?:db|jsonl|log|env|pdb)$|mcpfabric\.config\.json|bridge\.json|mcbridge-monitor\.json|mechagent-construction\.json/i.test(
        name
      )
    ),
    "Archive contains disallowed runtime or debug files"
  );

  const stage = mkdtempSync(join(tmpdir(), "mcbridge-rust-verify-"));
  try {
    execFileSync("jar", ["xf", zipPath, ...entries], { cwd: stage });
    assert.deepEqual(readFileSync(join(stage, "LICENSE")), expectedLicenseBytes);
    assert.deepEqual(readFileSync(join(stage, "README.md")), readFileSync("mcp-rust/README.md"));
    assert.deepEqual(readFileSync(join(stage, "mcbridge.exe")), expectedExeBytes);
    assert.equal(readText(join(stage, "BUILD-INFO.json")), expectedBuildInfoText);
    if (!buildInfo.officialCandidate) {
      assert.equal(readText(join(stage, "DIAGNOSTIC-NOTICE.txt")), diagnosticNoticeText(buildInfo));
    }
    assertValidWindowsBinary(join(stage, "mcbridge.exe"), buildInfo.target);
  } finally {
    rmSync(stage, { recursive: true, force: true });
  }
}

function packageArtifacts(opts) {
  const { version, licenseBytes } = readReleaseMetadata(opts.tag);
  const { gitAvailable, commit, worktreeClean, diagnosticReason } = readGitState(opts.requireClean);
  const { rustc, host } = readRustToolchain();
  const { target, binPath } = resolveTargetAndBin(opts, host);
  const label = platformLabel(target);
  assertJarAvailable();

  const exeBytes = assertValidWindowsBinary(binPath, target);
  const binarySha256 = sha256(exeBytes);

  const outDir = resolve(opts.out);
  assert.notEqual(outDir, resolve("release-assets"), "Refusing to write Rust RC artifacts into stable release-assets/");
  assert.ok(!existsSync(outDir), `Refusing to overwrite existing output directory: ${outDir}`);
  mkdirSync(outDir, { recursive: true });

  const officialCandidate = gitAvailable && worktreeClean;
  const classification = officialCandidate ? (version.includes("-rc.") ? "release-candidate" : "stable") : "informal-diagnostic";
  const suffix = officialCandidate ? "" : "-diagnostic";
  const exeName = `mcbridge-${version}-${label}${suffix}.exe`;
  const zipName = `mcbridge-${version}-${label}${suffix}.zip`;
  const buildInfo = {
    package: "mcbridge",
    version,
    license: "MIT",
    officialCandidate,
    classification,
    ...(officialCandidate ? {} : { diagnosticReason }),
    target,
    rustc,
    cargoLocked: true,
    gitAvailable,
    commit,
    worktreeClean,
    binary: "mcbridge.exe",
    binarySha256,
    ...(officialCandidate
      ? {}
      : {
          notice:
            "INFORMAL DIAGNOSTIC ARTIFACT - NOT AN OFFICIAL RELEASE CANDIDATE. Built without a clean fixed Git checkout; commit records HEAD base only (or null if no .git).",
        }),
  };
  const buildInfoText = JSON.stringify(buildInfo, null, 2) + "\n";

  const stage = mkdtempSync(join(tmpdir(), "mcbridge-rust-rc-"));
  try {
    cpSync(binPath, join(stage, "mcbridge.exe"));
    cpSync("LICENSE", join(stage, "LICENSE"));
    cpSync("mcp-rust/README.md", join(stage, "README.md"));
    writeFileSync(join(stage, "BUILD-INFO.json"), buildInfoText);
    const archiveFiles = ["mcbridge.exe", "LICENSE", "README.md", "BUILD-INFO.json"];
    if (!officialCandidate) {
      writeFileSync(join(stage, "DIAGNOSTIC-NOTICE.txt"), diagnosticNoticeText(buildInfo));
      archiveFiles.push("DIAGNOSTIC-NOTICE.txt");
    }

    const zipPath = join(outDir, zipName);
    execFileSync(
      "jar",
      ["--create", "--file", zipPath, "--no-manifest", `--date=${ZIP_DATE}`, ...archiveFiles],
      { cwd: stage }
    );

    cpSync(binPath, join(outDir, exeName));
    writeFileSync(join(outDir, "BUILD-INFO.json"), buildInfoText);

    verifyArchiveContents(zipPath, exeBytes, licenseBytes, buildInfoText, buildInfo);

    const checksums = readdirSync(outDir)
      .sort()
      .map((name) => `${sha256(readFileSync(join(outDir, name)))}  ${name}`);
    writeFileSync(join(outDir, "SHA256SUMS.txt"), checksums.join("\n") + "\n", { flag: "wx" });
    if (!officialCandidate) {
      console.error(
        `[diagnostic] Packaged INFORMAL DIAGNOSTIC bundle (NOT an official RC; reason=${diagnosticReason}) to ${outDir}`
      );
    }
    console.log(checksums.join("\n"));
  } finally {
    rmSync(stage, { recursive: true, force: true });
  }
}

function verifyDirectory(opts) {
  assertJarAvailable();
  const { version, licenseBytes } = readReleaseMetadata(opts.tag);
  const outDir = resolve(opts.verifyDir);
  const buildInfoText = readText(join(outDir, "BUILD-INFO.json"));
  const buildInfo = JSON.parse(buildInfoText);
  assert.equal(buildInfo.package, "mcbridge");
  assert.equal(buildInfo.version, version);
  assert.equal(buildInfo.license, "MIT");
  assert.equal(buildInfo.cargoLocked, true);
  assert.equal(typeof buildInfo.gitAvailable, "boolean");
  assert.equal(typeof buildInfo.worktreeClean, "boolean");
  const expectedOfficial = buildInfo.gitAvailable && buildInfo.worktreeClean;
  assert.equal(buildInfo.officialCandidate, expectedOfficial, "BUILD-INFO.json officialCandidate mismatch");
  assert.equal(
    buildInfo.classification,
    expectedOfficial ? (version.includes("-rc.") ? "release-candidate" : "stable") : "informal-diagnostic",
    "BUILD-INFO.json classification mismatch"
  );
  if (buildInfo.gitAvailable) {
    assert.match(buildInfo.commit, /^[0-9a-f]{40}$/);
  } else {
    assert.equal(buildInfo.commit, null);
    assert.equal(buildInfo.worktreeClean, false);
  }
  if (opts.requireClean) {
    assert.equal(buildInfo.gitAvailable, true, "BUILD-INFO.json must record gitAvailable: true under --require-clean");
    assert.equal(buildInfo.worktreeClean, true, "BUILD-INFO.json must record worktreeClean: true under --require-clean");
    assert.equal(
      buildInfo.officialCandidate,
      true,
      "BUILD-INFO.json must record officialCandidate: true under --require-clean"
    );
  }
  assert.match(buildInfo.binarySha256, /^[0-9a-f]{64}$/);

  const label = platformLabel(buildInfo.target);
  const suffix = expectedOfficial ? "" : "-diagnostic";
  const exeName = `mcbridge-${version}-${label}${suffix}.exe`;
  const zipName = `mcbridge-${version}-${label}${suffix}.zip`;
  const expectedAssets = ["BUILD-INFO.json", exeName, zipName].sort();

  const actualFiles = readdirSync(outDir).sort();
  assert.deepEqual(actualFiles, [...expectedAssets, "SHA256SUMS.txt"].sort());

  const sumsLines = readText(join(outDir, "SHA256SUMS.txt"))
    .trim()
    .split(/\r?\n/)
    .filter(Boolean);
  assert.equal(sumsLines.length, expectedAssets.length);

  const recorded = new Map();
  for (const line of sumsLines) {
    const match = /^([0-9a-f]{64})  (.+)$/.exec(line);
    assert.ok(match, `Malformed SHA256SUMS.txt line: ${line}`);
    recorded.set(match[2], match[1]);
  }
  assert.deepEqual([...recorded.keys()].sort(), expectedAssets);
  for (const name of expectedAssets) {
    const actualHash = sha256(readFileSync(join(outDir, name)));
    assert.equal(actualHash, recorded.get(name), `SHA-256 mismatch for ${name}`);
  }

  const exeBytes = assertValidWindowsBinary(join(outDir, exeName), buildInfo.target);
  assert.equal(sha256(exeBytes), buildInfo.binarySha256, "BUILD-INFO.json binarySha256 mismatch");
  verifyArchiveContents(join(outDir, zipName), exeBytes, licenseBytes, buildInfoText, buildInfo);

  const kindLabel = expectedOfficial
    ? "Rust RC assets"
    : `INFORMAL DIAGNOSTIC (NOT an official RC; ${buildInfo.diagnosticReason ?? "unclean"}) assets`;
  console.log(
    `Verified ${kindLabel} in ${basename(outDir)} (${version}, ${buildInfo.target}, commit ${buildInfo.commit ?? "unavailable (no .git)"})`
  );
}

const opts = parseArgs(process.argv.slice(2));
if (opts.verifyDir !== undefined) {
  verifyDirectory(opts);
} else {
  packageArtifacts(opts);
}
