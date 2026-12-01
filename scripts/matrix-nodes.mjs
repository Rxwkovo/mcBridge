import assert from "node:assert/strict";
import { existsSync, readdirSync, readFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";

/** Parse a Java .properties file into a key-value map. */
export function parseProperties(filePath) {
  const text = readFileSync(filePath, "utf8");
  const props = {};
  for (const rawLine of text.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#") || line.startsWith("!")) continue;
    const eq = line.indexOf("=");
    assert.ok(eq > 0, `Invalid property line in ${filePath}: ${rawLine}`);
    const key = line.slice(0, eq).trim();
    const value = line.slice(eq + 1).trim();
    props[key] = value;
  }
  return props;
}

function stripGroovyComments(source) {
  return source
    .replace(/\/\*[\s\S]*?\*\//g, "")
    .replace(/\/\/[^\r\n]*/g, "");
}

function extractQuotedStrings(block) {
  const values = [];
  for (const match of block.matchAll(/['"]([^'"]+)['"]/g)) {
    values.push(match[1]);
  }
  return values;
}

/**
 * Parse Stonecutter's Fabric and NeoForge node declarations from settings.gradle.
 * Single source of truth: no hardcoded node list is kept in JS or CI YAML.
 */
export function parseSettingsNodes(rootDir = ".") {
  const settingsPath = resolve(rootDir, "settings.gradle");
  assert.ok(existsSync(settingsPath), `Missing settings.gradle at ${settingsPath}`);
  const clean = stripGroovyComments(readFileSync(settingsPath, "utf8"));

  const fabricMatch = /\bversions\s*\(([\s\S]*?)\)/m.exec(clean);
  assert.ok(fabricMatch, "Could not locate Stonecutter Fabric versions(...) block in settings.gradle");
  const fabricMcs = extractQuotedStrings(fabricMatch[1]);
  assert.ok(fabricMcs.length > 0, "Fabric versions(...) block in settings.gradle is empty");

  const neoforgeMatch = /\[([\s\S]*?)\]\s*\.each\s*\{\s*mc\s*->\s*version\(\s*"\$\{mc\}-neoforge"\.toString\(\)\s*,\s*mc\s*\)\.buildscript\(\s*['"]build\.neoforge\.gradle['"]\s*\)\s*\}/m.exec(
    clean
  );
  assert.ok(
    neoforgeMatch,
    "Could not locate Stonecutter NeoForge [...].each { ... buildscript('build.neoforge.gradle') } block in settings.gradle"
  );
  const neoforgeMcs = extractQuotedStrings(neoforgeMatch[1]);
  assert.ok(neoforgeMcs.length > 0, "NeoForge node list in settings.gradle is empty");

  const seenNodes = new Set();
  const declared = [];

  for (const mc of fabricMcs) {
    assert.match(mc, /^\d+\.\d+(?:\.\d+)?$/, `Invalid Fabric MC version in settings.gradle: ${mc}`);
    assert.ok(!seenNodes.has(mc), `Duplicate Fabric node in settings.gradle: ${mc}`);
    seenNodes.add(mc);
    declared.push({ node: mc, loader: "fabric", minecraft: mc });
  }

  for (const mc of neoforgeMcs) {
    assert.match(mc, /^\d+\.\d+(?:\.\d+)?$/, `Invalid NeoForge MC version in settings.gradle: ${mc}`);
    const node = `${mc}-neoforge`;
    assert.ok(!seenNodes.has(node), `Duplicate NeoForge node in settings.gradle: ${node}`);
    seenNodes.add(node);
    declared.push({ node, loader: "neoforge", minecraft: mc });
  }

  return declared;
}

/**
 * Enumerate all configured Stonecutter nodes from settings.gradle and cross-check
 * against versions/<node>/gradle.properties on disk.
 */
export function enumerateMatrixNodes(rootDir = ".", options = {}) {
  const root = resolve(rootDir);
  const rootProps = parseProperties(join(root, "gradle.properties"));
  const modVersion = options.modVersion ?? rootProps.mod_version;
  assert.ok(modVersion, "gradle.properties is missing mod_version");
  assert.ok(rootProps.loader_version, "gradle.properties is missing loader_version");
  const fabricArchivesBase = rootProps.archives_base_name;
  assert.ok(fabricArchivesBase, "gradle.properties is missing archives_base_name");

  const declared = parseSettingsNodes(root);
  const versionsDir = join(root, "versions");
  assert.ok(existsSync(versionsDir), `Missing versions/ directory at ${versionsDir}`);

  const diskDirs = readdirSync(versionsDir, { withFileTypes: true })
    .filter((entry) => entry.isDirectory())
    .map((entry) => entry.name)
    .sort();
  const declaredSet = new Set(declared.map((d) => d.node));

  for (const dirName of diskDirs) {
    assert.ok(
      declaredSet.has(dirName),
      `Undeclared node directory versions/${dirName} is missing from settings.gradle`
    );
  }

  const releaseNames = new Set();
  const nodes = declared.map((entry) => {
    const propsPath = join(versionsDir, entry.node, "gradle.properties");
    assert.ok(existsSync(propsPath), `Missing node gradle.properties for ${entry.node} at ${propsPath}`);
    const props = parseProperties(propsPath);

    assert.equal(
      props.minecraft_version,
      entry.minecraft,
      `Node ${entry.node} gradle.properties minecraft_version (${props.minecraft_version}) disagrees with settings.gradle (${entry.minecraft})`
    );
    const javaVersion = Number(props.java_version);
    assert.ok(
      Number.isInteger(javaVersion) && javaVersion >= 21,
      `Node ${entry.node} has invalid java_version: ${props.java_version}`
    );
    assert.ok(props.minecraft_dep, `Node ${entry.node} is missing minecraft_dep`);

    let loaderVersion;
    let fabricApiVersion = null;
    let builtJarName;
    let internalVersion;
    let neoforgeIconProperty = null;

    if (entry.loader === "fabric") {
      assert.ok(props.fabric_api_version, `Fabric node ${entry.node} is missing fabric_api_version`);
      loaderVersion = rootProps.loader_version;
      fabricApiVersion = props.fabric_api_version;
      internalVersion = `${modVersion}+${entry.minecraft}`;
      builtJarName = `${fabricArchivesBase}-${internalVersion}.jar`;
    } else {
      assert.ok(props.neoforge_version, `NeoForge node ${entry.node} is missing neoforge_version`);
      loaderVersion = props.neoforge_version;
      internalVersion = modVersion;
      builtJarName = `mechagent-bridge-neoforge-${modVersion}.jar`;
      neoforgeIconProperty = props.neoforge_icon_property ?? "logoFile";
    }

    const releaseJarName = `mechagent-bridge-${entry.loader}-${modVersion}+mc${entry.minecraft}.jar`;
    assert.ok(
      !releaseNames.has(releaseJarName),
      `Duplicate release JAR filename computed: ${releaseJarName}`
    );
    releaseNames.add(releaseJarName);

    return {
      node: entry.node,
      loader: entry.loader,
      minecraft: entry.minecraft,
      java: javaVersion,
      modVersion,
      internalVersion,
      loaderVersion,
      fabricApiVersion,
      minecraftDep: props.minecraft_dep,
      neoforgeIconProperty,
      gradleTask: `:${entry.node}:build`,
      builtLibsDir: `versions/${entry.node}/build/libs`,
      builtJarName,
      releaseJarName,
      evidenceEntry: `docs/release/v${modVersion}-checklist.md#node-${entry.node}`,
    };
  });

  const fabricCount = nodes.filter((n) => n.loader === "fabric").length;
  const neoforgeCount = nodes.filter((n) => n.loader === "neoforge").length;
  assert.ok(fabricCount > 0 && neoforgeCount > 0, "Both Fabric and NeoForge nodes must be present");

  return {
    modVersion,
    fabricLoaderVersion: rootProps.loader_version,
    fabricArchivesBase,
    counts: {
      fabric: fabricCount,
      neoforge: neoforgeCount,
      total: nodes.length,
    },
    nodes,
  };
}

/**
 * Group the enumerated nodes into balanced CI build shards by loader and Java version,
 * preserving full coverage with no hand-written node list.
 */
export function buildCiShards(nodes, maxPerShard = 6) {
  const groups = new Map();
  for (const node of nodes) {
    const key = `${node.loader}-java${node.java}`;
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(node);
  }
  const shards = [];
  for (const [key, list] of groups.entries()) {
    const parts = Math.ceil(list.length / maxPerShard);
    const chunkSize = Math.ceil(list.length / parts);
    for (let i = 0; i < list.length; i += chunkSize) {
      const slice = list.slice(i, i + chunkSize);
      const partIndex = Math.floor(i / chunkSize) + 1;
      const id = parts > 1 ? `${key}-${partIndex}` : key;
      shards.push({
        id,
        loader: slice[0].loader,
        java: slice[0].java,
        nodes: slice.map((n) => n.node),
        tasks: slice.map((n) => n.gradleTask).join(" "),
        count: slice.length,
      });
    }
  }
  const covered = shards.flatMap((s) => s.nodes);
  assert.equal(covered.length, nodes.length, "CI shard slicing dropped or duplicated nodes");
  assert.equal(new Set(covered).size, nodes.length, "CI shard slicing produced duplicate nodes");
  return shards;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const args = process.argv.slice(2);
  const mode = args[0] ?? "--check";
  const matrix = enumerateMatrixNodes(".");
  if (mode === "--json") {
    console.log(JSON.stringify(matrix, null, 2));
  } else if (mode === "--ci-shards") {
    const shards = buildCiShards(matrix.nodes);
    console.log(JSON.stringify({ include: shards }));
  } else if (mode === "--check") {
    console.log(
      `Verified ${matrix.counts.total} Stonecutter nodes (fabric=${matrix.counts.fabric}, neoforge=${matrix.counts.neoforge}, mod_version=${matrix.modVersion})`
    );
  } else {
    throw new Error(`Unknown flag: ${mode}`);
  }
}
