import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { existsSync } from "node:fs";
import { mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import {
  ISOLATED_ROOT,
  RUNS_DIR,
  callMcpTool,
  ensurePortFree,
  ensureServerInstalled,
  extractJarInputArgs,
  loadNodeMeta,
  prepareIsolatedModsAndConfig,
  resolveJavaExecutable,
  runTimestampId,
  sha256File,
  startNeoForgeServer,
  stopNeoForgeServer,
  withMcpClient,
} from "./neoforge-common.mjs";

const CREATE_RELEASES = [
  {
    version: "6.0.5",
    filename: "create-1.21.1-6.0.5.jar",
    url: "https://cdn.modrinth.com/data/LNytGWDc/versions/jwSLN3Lu/create-1.21.1-6.0.5.jar",
    expectedMeterBoundary: "unsupported",
    expectedContractKind: "conditional_recipe_contract",
    classification: "create_recipe_metadata_only",
  },
  {
    version: "6.0.6",
    filename: "create-1.21.1-6.0.6.jar",
    url: "https://cdn.modrinth.com/data/LNytGWDc/versions/tS7ygzAE/create-1.21.1-6.0.6.jar",
    expectedMeterBoundary: "unsupported",
    expectedContractKind: "conditional_recipe_contract",
    classification: "create_recipe_metadata_only",
  },
  {
    version: "6.0.7",
    filename: "create-1.21.1-6.0.7.jar",
    url: "https://cdn.modrinth.com/data/LNytGWDc/versions/Q66bMLkk/create-1.21.1-6.0.7.jar",
    expectedMeterBoundary: "unsupported",
    expectedContractKind: "conditional_recipe_contract",
    classification: "create_recipe_metadata_only",
  },
  {
    version: "6.0.10",
    filename: "create-1.21.1-6.0.10.jar",
    url: "https://cdn.modrinth.com/data/LNytGWDc/versions/UjX6dr61/create-1.21.1-6.0.10.jar",
    expectedMeterBoundary: "create_depot_to_vanilla_hopper",
    expectedContractKind: "native_recipe_contract",
    classification: "create_6_0_10_native_runtime",
  },
];

async function queryModrinthCreateMatrix() {
  const res = await fetch("https://api.modrinth.com/v2/project/create/version", {
    signal: AbortSignal.timeout(30_000),
  });
  if (!res.ok) throw new Error(`Modrinth query failed: HTTP ${res.status}`);
  const versions = await res.json();
  const neoforgeVersions = versions
    .filter(v => Array.isArray(v.loaders) && v.loaders.includes("neoforge"))
    .map(v => ({
      versionNumber: v.version_number,
      gameVersions: v.game_versions,
      datePublished: v.date_published,
      versionType: v.version_type,
    }));
  const mcSet = [...new Set(neoforgeVersions.flatMap(v => v.gameVersions))].sort();
  return { projectId: "LNytGWDc", slug: "create", neoforgeGameVersions: mcSet, releaseCount: neoforgeVersions.length };
}

async function ensureCreateJar(release) {
  const cacheDir = join(ISOLATED_ROOT, "create-jars");
  await mkdir(cacheDir, { recursive: true });
  const dest = join(cacheDir, release.filename);
  if (!existsSync(dest)) {
    const res = await fetch(release.url, { signal: AbortSignal.timeout(120_000) });
    if (!res.ok) throw new Error(`Failed to download ${release.url}: HTTP ${res.status}`);
    await writeFile(dest, Buffer.from(await res.arrayBuffer()));
  }
  return { path: dest, sha256: await sha256File(dest) };
}

async function waitForIndexReady(client, timeoutMs = 45_000) {
  const deadline = performance.now() + timeoutMs;
  while (performance.now() < deadline) {
    const caps = await callMcpTool(client, "get_recipe_decoder_capabilities");
    if (caps.index_status === "ready") return caps;
    await delay(300);
  }
  throw new Error("Timed out waiting for RuntimeRecipeIndex to reach ready");
}

async function verifyCreateRelease(release, index, nodeMeta, javaExe, installInfo, runDir) {
  const gamePort = 25970 + index * 2;
  const bridgePort = 25971 + index * 2;
  await ensurePortFree(gamePort);
  await ensurePortFree(bridgePort);

  const jarInfo = await ensureCreateJar(release);
  const levelName = `rc2-create-${release.version}-${runTimestampId()}`;
  const token = randomBytes(24).toString("hex");
  const readToken = randomBytes(24).toString("hex");
  const modPrep = await prepareIsolatedModsAndConfig(installInfo.serverDir, nodeMeta, {
    gamePort,
    bridgePort,
    levelName,
    token,
    readToken,
    extraJars: [jarInfo.path],
  });

  const bridgeUrl = `http://127.0.0.1:${bridgePort}`;
  const report = {
    node: nodeMeta.node,
    createVersion: release.version,
    classification: release.classification,
    bridgeJarSha256: modPrep.bridgeJarSha256,
    createJarSha256: jarInfo.sha256,
    passed: false,
  };

  let handle;
  try {
    handle = await startNeoForgeServer(installInfo.serverDir, nodeMeta, javaExe, {
      jvmArgs: [
        "-Dmechagent.experimentalRecipeIntelligence=true",
        "-Dmechagent.experimentalProductionFeasibility=true",
      ],
      readyTimeoutMs: 120_000,
    });

    report.observations = await withMcpClient(
      bridgeUrl,
      readToken,
      async client => {
        const env = await callMcpTool(client, "get_environment_capabilities");
        assert.equal(env.create?.status, "detected");
        assert.equal(env.create?.version, release.version);
        assert.equal(env.create?.meterBoundary, release.expectedMeterBoundary);

        const decoderCaps = await waitForIndexReady(client);
        assert.equal(decoderCaps.decoder_contracts?.create_status, "detected");
        assert.equal(decoderCaps.decoder_contracts?.create_loaded_version, release.version);
        assert.equal(decoderCaps.failures, 0);

        const pressing = await callMcpTool(client, "inspect_process_recipe", {
          epoch: decoderCaps.epoch,
          recipeId: "create:pressing/iron_ingot",
        });
        assert.equal(pressing.recipe?.decoder, `create-${release.version}`);

        const filling = await callMcpTool(client, "inspect_process_recipe", {
          epoch: decoderCaps.epoch,
          recipeId: "create:filling/honey_bottle",
        });
        assert.equal(filling.recipe?.decoder, `create-${release.version}`);

        const seq = await callMcpTool(client, "inspect_process_recipe", {
          epoch: decoderCaps.epoch,
          recipeId: "create:sequenced_assembly/precision_mechanism",
        });
        assert.equal(seq.recipe?.decoder, `create-${release.version}-sequence`);

        const semantics = await callMcpTool(client, "inspect_machine_semantics", {
          epoch: decoderCaps.epoch,
          recipeId: "create:pressing/iron_ingot",
        });
        assert.equal(semantics.semantics?.category_compatibility, release.expectedContractKind);

        return {
          createEnv: env.create,
          decoderCoverage: decoderCaps.coverage,
          activeRecipeCount: decoderCaps.active_recipe_count,
          pressingDecoder: pressing.recipe?.decoder,
          fillingDecoder: filling.recipe?.decoder,
          fillingInputs: filling.recipe?.inputs,
          sequenceDecoder: seq.recipe?.decoder,
          semanticsContract: semantics.semantics?.category_compatibility,
        };
      },
      "world,entities,operator,readonly",
      {
        MECHAGENT_EXPERIMENTAL_RECIPES: "true",
        MECHAGENT_EXPERIMENTAL_PRODUCTION: "true",
      }
    );

    report.stop = await stopNeoForgeServer(handle);
    report.passed = true;
  } catch (err) {
    report.error = err instanceof Error ? err.stack || err.message : String(err);
    if (handle) {
      try {
        await stopNeoForgeServer(handle, 10_000);
      } catch {
        handle.child.kill("SIGKILL");
      }
    }
  } finally {
    if (handle) {
      await writeFile(join(runDir, `create-${release.version}.server.log`), handle.getLog(), "utf8");
    }
    await writeFile(join(runDir, `create-${release.version}.json`), JSON.stringify(report, null, 2) + "\n", "utf8");
  }
  return report;
}

const { remaining, jarOpts } = extractJarInputArgs(process.argv.slice(2));
let createVersionsFilter = null;
for (let i = 0; i < remaining.length; i++) {
  if (remaining[i] === "--create-versions") {
    const val = remaining[++i];
    if (!val) throw new Error("Expected comma-separated versions after --create-versions");
    createVersionsFilter = new Set(val.split(",").map(s => s.trim()).filter(Boolean));
  } else {
    throw new Error(`Unknown argument: ${remaining[i]}`);
  }
}

const runId = runTimestampId();
const runDir = join(RUNS_DIR, `create1211-${runId}`);
await mkdir(runDir, { recursive: true });

const modrinthRecord = await queryModrinthCreateMatrix();
assert.deepEqual(modrinthRecord.neoforgeGameVersions, ["1.20.1", "1.21.1"]);

const nodeMeta = await loadNodeMeta("1.21.1-neoforge", jarOpts);
const javaExe = await resolveJavaExecutable(nodeMeta.javaMajor);
const installInfo = await ensureServerInstalled(nodeMeta, javaExe);

const selectedReleases = createVersionsFilter
  ? CREATE_RELEASES.filter(r => createVersionsFilter.has(r.version))
  : CREATE_RELEASES;
assert.ok(selectedReleases.length > 0, "No Create releases matched filter");

const results = [];
for (let i = 0; i < selectedReleases.length; i++) {
  const rel = selectedReleases[i];
  console.log(`[rc2-create] (${i + 1}/${selectedReleases.length}) Testing 1.21.1-neoforge + Create ${rel.version}...`);
  const r = await verifyCreateRelease(rel, i, nodeMeta, javaExe, installInfo, runDir);
  results.push(r);
  console.log(`[rc2-create] Create ${rel.version}: ${r.passed ? "PASS" : "FAIL"} (${r.classification})`);
}

const summary = {
  runId,
  runDir,
  modrinthRecord,
  total: results.length,
  passed: results.filter(r => r.passed).length,
  failed: results.filter(r => !r.passed).length,
  results: results.map(r => ({
    createVersion: r.createVersion,
    classification: r.classification,
    passed: r.passed,
    bridgeJarSha256: r.bridgeJarSha256,
    createJarSha256: r.createJarSha256,
    meterBoundary: r.observations?.createEnv?.meterBoundary ?? null,
    semanticsContract: r.observations?.semanticsContract ?? null,
    error: r.error ?? null,
  })),
};
await writeFile(join(runDir, "summary.json"), JSON.stringify(summary, null, 2) + "\n", "utf8");
console.log(JSON.stringify(summary, null, 2));
if (summary.failed > 0) process.exitCode = 1;
