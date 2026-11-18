import fs from 'node:fs/promises';
import path from 'node:path';
import { createHash, randomBytes } from 'node:crypto';
import { spawn, execFileSync } from 'node:child_process';
import { createWriteStream } from 'node:fs';
import net from 'node:net';

// Reproduce the local launcher environment without UI control or replaying its account arguments.
const launcherRoot = path.resolve('integration-test/production-client');
const minecraft = path.join(launcherRoot, '.minecraft');
const source = path.join(minecraft, 'versions/Mechanomania');
const runId = new Date().toISOString().replace(/\D/g, '').slice(0, 14) + '-' + randomBytes(3).toString('hex');
const planner = process.argv.includes('--planner');
const provenance = planner || process.argv.includes('--provenance');
const execution = provenance || process.argv.includes('--execution');
const feasibility = execution || process.argv.includes('--feasibility');
const game = path.resolve(planner ? 'integration-test/v11f-fullpack-candidate' : provenance ? 'integration-test/v11e-fullpack-candidate' : execution ? 'integration-test/v11d-fullpack-candidate' : feasibility ? 'integration-test/v11c-fullpack-candidate' : 'integration-test/v11b-fullpack-candidate', runId);
const modName = 'mechagent-bridge-neoforge-1.0.0.jar';
const artifact = path.resolve('versions/1.21.1-neoforge/build/libs', modName);
const java = path.resolve('.gradle-user/jdks/eclipse_adoptium-21-amd64-windows.2/bin/java.exe');
const world = 'MechAgent RC1 Test';
const port = 25675;
const mainClass = 'cpw.mods.bootstraplauncher.BootstrapLauncher';
await new Promise((resolve, reject) => {
  const check = net.createServer();
  check.once('error', reject);
  check.listen(port, '127.0.0.1', () => check.close(resolve));
});

const launchLogs = path.join(launcherRoot, '.hmcl/logs');
let localLaunch;
for (const name of (await fs.readdir(launchLogs)).filter(name => name.endsWith('.log')).sort().reverse()) {
  const log = await fs.readFile(path.join(launchLogs, name), 'utf8');
  const line = log.split(/\r?\n/).find(row => row.includes('Launched process: ') && row.includes('--launchTarget forgeclient') && row.includes('--version Mechanomania'));
  if (line) { localLaunch = line.split('Launched process: ')[1]; break; }
}
if (!localLaunch) throw Error('No prior isolated Mechanomania client launch found');
const tokens = [...localLaunch.matchAll(/"((?:\\.|[^"\\])*)"|([^\s"]+)/g)].map(match =>
  match[1] === undefined ? match[2] : JSON.parse(`"${match[1]}"`));
const mainIndex = tokens.indexOf(mainClass);
if (mainIndex < 0) throw Error('Unexpected client launch format');
const oldJvm = tokens.slice(1, mainIndex);
const oldGame = tokens.slice(mainIndex + 1);
const inheritedValues = new Set(['-cp', '-p', '--add-modules', '--add-opens', '--add-exports']);
const inheritedProperties = /^-D(minecraft\.client\.jar|minecraft\.launcher\.(brand|version)|ignoreList|libraryDirectory)=/;
const jvm = ['-Xmx5G', '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
  '-Dmechagent.experimentalRecipeIntelligence=true', '-Djava.library.path=' + path.join(source, 'natives-windows-x86_64')];
if (feasibility) jvm.push('-Dmechagent.experimentalProductionFeasibility=true');
if (execution) jvm.push('-Dmechagent.experimentalExecutionEvidence=true');
if (provenance) jvm.push('-Dmechagent.experimentalMaterialProvenance=true');
if (planner) jvm.push('-Dmechagent.experimentalFactoryPlanner=true', '-Dmechagent.experimentalLogisticsClosure=true');
for (let i = 0; i < oldJvm.length; i++) {
  if (inheritedValues.has(oldJvm[i])) jvm.push(oldJvm[i], oldJvm[++i]);
  else if (inheritedProperties.test(oldJvm[i])) jvm.push(oldJvm[i]);
}
const gameFlags = ['--version', '--assetsDir', '--assetIndex', '--versionType', '--fml.neoForgeVersion',
  '--fml.fmlVersion', '--fml.mcVersion', '--fml.neoFormVersion', '--launchTarget'];
const launch = [mainClass, '--username', 'MechAgentTest', '--uuid', 'a097126fe00f4bda97acf7d6b3eefd49',
  '--accessToken', '0', '--userType', 'legacy', '--gameDir', game, '--width', '854', '--height', '480',
  '--quickPlayPath', 'quickplay/log.json', '--quickPlaySingleplayer', world];
for (const flag of gameFlags) {
  const value = oldGame[oldGame.indexOf(flag) + 1];
  if (!oldGame.includes(flag) || !value || value.startsWith('--')) throw Error(`Missing local launch parameter ${flag}`);
  launch.push(flag, value);
}

await fs.mkdir(game, { recursive: true });
for (const dir of ['mods', 'config', 'configureddefaults', 'defaultconfigs', 'kubejs', 'resourcepacks', 'patchouli_books', 'tlm_custom_pack']) {
  const from = path.join(source, dir);
  if (await fs.stat(from).catch(() => null)) await fs.cp(from, path.join(game, dir), { recursive: true, filter: p => !p.endsWith('mcpfabric.config.json') });
}
await fs.copyFile(artifact, path.join(game, 'mods', modName));
const token = () => randomBytes(32).toString('hex');
await fs.writeFile(path.join(game, 'config/mcpfabric.config.json'), JSON.stringify({
  host: '127.0.0.1', port, requireAuth: true, token: token(), readToken: token(),
  enableRegistryRead: true, enableWorldWrite: false, enableCommands: false, enablePlayerControl: false,
}, null, 2));
await fs.writeFile(path.join(game, 'options.txt'), 'fullscreen:false\nmaxFps:25\nrenderDistance:5\nsimulationDistance:5\npauseOnLostFocus:false\nenableVsync:false\n');
await fs.writeFile(path.join(game, 'config/iris.properties'), 'enableShaders=false\n');
const backups = path.join(source, 'simplebackups');
const backup = (await fs.readdir(backups, { recursive: true })).filter(name => path.basename(name).startsWith(world + '_') && name.endsWith('.zip')).sort().at(-1);
if (!backup) throw Error('Isolated test world backup missing');
const archive = path.join(backups, backup);
const entries = execFileSync('tar.exe', ['-tf', archive], { encoding: 'utf8', windowsHide: true }).trim().split(/\r?\n/);
if (!entries.includes(`${world}/level.dat`) || entries.some(name => !name.startsWith(`${world}/`) || name.split('/').includes('..') || /[:\\]/.test(name))) throw Error('Unexpected isolated world backup contents');
await fs.mkdir(path.join(game, 'saves'));
execFileSync('tar.exe', ['-xf', archive, '-C', path.join(game, 'saves')], { windowsHide: true });
await fs.rm(path.join(game, 'saves', world, 'session.lock'), { force: true });
const candidateSha256 = createHash('sha256').update(await fs.readFile(artifact)).digest('hex');
const argsFile = path.join(game, 'java.args');
await fs.writeFile(argsFile, [...jvm, ...launch].map(value => `"${value.replace(/\\/g, '\\\\').replace(/"/g, '\\"')}"`).join('\n'), 'utf8');
console.log(JSON.stringify({ game, candidateSha256, backup: path.basename(backup) }));

const log = createWriteStream(path.join(game, 'client-console.log'));
const client = spawn(java, ['@' + argsFile], { cwd: game, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] });
client.stdout.pipe(log, { end: false });
client.stderr.pipe(log, { end: false });
const close = proc => new Promise((resolve, reject) => {
  proc.once('error', reject);
  proc.once('close', (code, signal) => resolve({ code, signal }));
});
const clientDone = close(client);
const verifier = spawn(process.execPath, ['scripts/v11b-recipes/verify-client-live.mjs', '--game-dir=' + game, '--require-complete',
  planner ? '--planner' : provenance ? '--provenance' : execution ? '--execution' : feasibility ? '--feasibility' : '--catalog'], { windowsHide: true, stdio: 'inherit' });
const checkDone = close(verifier);
const timeout = setTimeout(() => { verifier.kill(); client.kill(); }, 10 * 60 * 1000);
try {
  const first = await Promise.race([clientDone.then(result => ({ client: result })), checkDone.then(result => ({ verifier: result }))]);
  if (first.client) { verifier.kill(); await checkDone; throw Error('Candidate exited before MCP validation: ' + JSON.stringify(first.client)); }
  if (first.verifier.code !== 0) throw Error('MCP full-pack assertions failed');
} finally {
  clearTimeout(timeout);
  // This process and its disposable world copy are created by the harness. The prior client is untouched.
  if (verifier.exitCode === null && verifier.signalCode === null) verifier.kill();
  if (client.exitCode === null && client.signalCode === null) client.kill();
  const outcome = await clientDone;
  log.end();
  await fs.writeFile(path.join(game, 'candidate.json'), JSON.stringify({ candidateSha256, backup: path.basename(backup), outcome }, null, 2));
}
