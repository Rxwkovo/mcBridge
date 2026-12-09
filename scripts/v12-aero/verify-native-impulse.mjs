import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { cp, mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { configureBridge } from './fixture-bridge.mjs';

const args = process.argv.slice(2);
assert.ok(args.length === 4 || args.length === 5,
  'Usage: node scripts/v12-aero/verify-native-impulse.mjs <NeoForge-server-template> <java-exe> <mods-directory> <output-directory> [mcbridge-candidate-jar]');
const [template, java, mods, output, candidate] = args.map(value => resolve(value));
const releases = {
  'sable-neoforge-1.21.1-2.0.4.jar': '1536c676531f59d4658f994c698a8f649f3b21b0f7ff754644be5ff4154c88aba5f933686359198519bbe7d295e8d53f7d9148cfe0e93b09fe168f52ef4a33ed',
  'create-aeronautics-bundled-1.21.1-1.3.3.jar': 'e28026fd6447b997f2c9b81c1d939094cf26c5c8572c6194b65282106f17257729efaecec670d0f2c84c6d7b2160102b08abb4e5822cf0fc01a4f4c74e5640a8',
  'create-1.21.1-6.0.10.jar': '11cc8fc049d2f67f6548c7abfada6b82a3adb5c7ca410a742de04bbca76e03862c518721b88d806f6e6d768a4d68531fdb903a85859b25d1484d550cc7bafd4b',
};
await mkdir(output, { recursive: true });
const game = await mkdtemp(join(output, 'native-'));
console.log(game);
await cp(join(template, 'libraries'), join(game, 'libraries'), { recursive: true });
await cp(join(template, 'eula.txt'), join(game, 'eula.txt'));
assert.match(await readFile(join(game, 'eula.txt'), 'utf8'), /^eula=true\s*$/m);
await mkdir(join(game, 'mods'));
for (const [file, expected] of Object.entries(releases)) {
  const artifact = await readFile(join(mods, file));
  assert.equal(createHash('sha512').update(artifact).digest('hex'), expected, file);
  await writeFile(join(game, 'mods', file), artifact);
}
await mkdir(join(game, 'tmp'));
await writeFile(join(game, 'server.properties'), [
  'server-ip=127.0.0.1', 'server-port=0', 'enable-rcon=false', 'enable-query=false',
  'level-name=flight-calibration', 'level-type=minecraft:flat',
  'generate-structures=false', 'view-distance=3', 'simulation-distance=3',
].join('\n'));
const rpc = candidate ? await configureBridge(game, candidate) : null;
const server = spawn(java, [
  ...(candidate ? ['-Dmechagent.experimentalAeroTelemetry=true'] : []),
  '-Xmx3G', '-XX:ActiveProcessorCount=4', '-Duser.home=' + game, '-Djava.io.tmpdir=' + join(game, 'tmp'),
  '@libraries/net/neoforged/neoforge/21.1.248/win_args.txt', 'nogui',
], { cwd: game, windowsHide: true });
const dimension = 'minecraft:overworld';
async function call(method, params, credential) {
  const reply = await rpc(method, params, credential);
  assert.equal(reply.httpStatus, 200, JSON.stringify(reply));
  assert.equal(reply.error, undefined, JSON.stringify(reply));
  return reply.result;
}
let log = '';
let didExit = false;
for (const stream of [server.stdout, server.stderr]) stream.setEncoding('utf8').on('data', value => { log += value; });
server.stdin.on('error', () => {});
const exited = new Promise((resolve, reject) => {
  server.once('error', reject);
  server.once('exit', code => { didExit = true; resolve(code); });
});
exited.catch(() => {});
async function waitFor(pattern, offset = 0, timeout = 15000) {
  const end = Date.now() + timeout;
  do {
    const match = log.slice(offset).match(pattern);
    if (match) return match;
    if (didExit) throw new Error('Server exited before ' + pattern);
    await delay(50);
  } while (Date.now() < end);
  throw new Error('Timed out waiting for ' + pattern);
}
function command(text) {
  const offset = log.length;
  server.stdin.write(text + '\n');
  return offset;
}
const report = { minecraft: "1.21.1", neoforge: "21.1.248", sha512: releases };
let error;
try {
  await waitFor(/For help, type "help"/, 0, 160000);
  report.booted = true;
  if (rpc) {
    const unauthenticated = await rpc('experimental.aeroCatalog', { dimension }, 'none');
    assert.equal(unauthenticated.httpStatus, 401);
    const catalogue = await call('experimental.aeroCatalog', { dimension, blockIds: ['minecraft:stone'] });
    assert.equal(catalogue.status, 'ok', JSON.stringify(catalogue));
    assert.equal(catalogue.realClock.substepsPerTick, 2);
    assert.equal(catalogue.realClock.substepDtSeconds, 0.025);
    assert.ok(catalogue.dimensionPhysics.pressureCurveKnots.length > 2);
    assert.equal(catalogue.blocks[0].mass, 2);
    report.catalogue = catalogue;
  }
  await waitFor(/marked.*to be force loaded|already force loaded/i, command('forceload add 0 0'));
  await waitFor(/Changed the block/, command('setblock 0 100 0 minecraft:stone'));
  await waitFor(/Changed the block/, command('setblock 1 100 0 minecraft:stone'));
  await waitFor(/Changed the block/, command('setblock 1 101 0 minecraft:stone'));
  await waitFor(/as a new sub-level|to a new sub-level/i, command('sable assemble area 0 100 0 1 101 0'));
  command('sable paused true');
  const info = command('sable info @e');
  const found = await waitFor(/([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}):/i, info);
  report.mass = Number((await waitFor(/Mass: ([0-9.]+)/, info))[1]);
  assert.ok(report.mass > 0);
  const linear = /Linear Velocity:\s+(-?[0-9.]+(?:[Ee][+-]?[0-9]+)?)\s+(-?[0-9.]+(?:[Ee][+-]?[0-9]+)?)\s+(-?[0-9.]+(?:[Ee][+-]?[0-9]+)?)/;
  const parseVector = match => match.slice(1, 4).map(Number);
  report.before = parseVector(await waitFor(linear, info));
  assert.equal(report.mass, 6);
  const impulse = 12;
  await waitFor(/Applied .*linear impulse/, command('sable physics impulse ' + found[1] + ' linear ' + impulse + ' 0 0 global'));
  report.after = parseVector(await waitFor(linear, command('sable info ' + found[1])));
  report.deltaV = report.after.map((value, index) => value - report.before[index]);
  assert.ok(Math.abs(report.deltaV[0] - 2) <= 0.03, 'Unexpected native impulse response');
  const voxelMass = report.mass / 3;
  const a = 7 * voxelMass / 6;
  const b = -voxelMass / 3;
  const c = 11 * voxelMass / 6;
  const det = a * a - b * b;
  const inverse = [[a / det, -b / det, 0], [-b / det, a / det, 0], [0, 0, 1 / c]];
  const angular = /Angular Velocity:\s+(-?[0-9.]+(?:[Ee][+-]?[0-9]+)?)\s+(-?[0-9.]+(?:[Ee][+-]?[0-9]+)?)\s+(-?[0-9.]+(?:[Ee][+-]?[0-9]+)?)/;
  let before = parseVector(await waitFor(angular, command('sable info ' + found[1])));
  report.angular = [];
  for (let axis = 0; axis < 3; axis++) {
    const k = [0, 0, 0];
    k[axis] = voxelMass;
    await waitFor(/Applied .*angular impulse/, command('sable physics impulse ' + found[1] + ' angular ' + k.join(' ') + ' local'));
    const after = parseVector(await waitFor(angular, command('sable info ' + found[1])));
    const measured = after.map((value, index) => value - before[index]);
    const predicted = inverse.map(row => row[axis] * voxelMass);
    report.angular.push({ axis, impulse: k, measured, predicted });
    before = after;
  }
  const tolerance = 1e-5;
  for (const { measured, predicted } of report.angular) {
    assert.ok(measured.every((value, index) => Math.abs(value - predicted[index]) <= tolerance),
      'Unexpected native angular impulse response');
  }
  await waitFor(/Set rotation of/, command('sable physics rotation ' + found[1] + ' set axis 0 1 0 90'));
  const rotated = command('sable info ' + found[1]);
  const orientation = /Orientation:\s+([-+\d.eE]+)\s+([-+\d.eE]+)\s+([-+\d.eE]+)\s+([-+\d.eE]+)/;
  report.rotatedOrientation = (await waitFor(orientation, rotated)).slice(1, 5).map(Number);
  assert.ok(Math.abs(report.rotatedOrientation[1] - Math.SQRT1_2) <= tolerance);
  assert.ok(Math.abs(report.rotatedOrientation[3] - Math.SQRT1_2) <= tolerance);
  const rotatedBefore = parseVector(await waitFor(angular, rotated));
  await waitFor(/Applied .*angular impulse/, command('sable physics impulse ' + found[1] + ' angular 2 0 0 local'));
  const rotatedAfter = parseVector(await waitFor(angular, command('sable info ' + found[1])));
  report.rotatedAngular = {
    impulsePlot: [2, 0, 0],
    measuredWorld: rotatedAfter.map((value, index) => value - rotatedBefore[index]),
    predictedWorld: [0, inverse[1][0] * voxelMass, -inverse[0][0] * voxelMass],
  };
  assert.ok(report.rotatedAngular.measuredWorld.every((value, index) =>
    Math.abs(value - report.rotatedAngular.predictedWorld[index]) <= tolerance),
    'Local angular impulse must rotate into world space');
  if (rpc) {
    const uuid = found[1];
    const list = await call('experimental.aeroSublevels', { dimension });
    assert.equal(list.status, 'ok', JSON.stringify(list));
    assert.equal(list.subLevels.length, 1);
    assert.equal(list.subLevels[0].uuid, uuid);
    const state = await call('experimental.aeroSublevelState', { dimension, uuid });
    assert.equal(state.status, 'ok', JSON.stringify(state));
    assert.equal(state.mass.mass, report.mass);
    assert.equal(state.mass.inverseInertiaTensorRowMajor.length, 9);
    for (let row = 0; row < 3; row++) {
      for (let column = 0; column < 3; column++) {
        assert.ok(Math.abs(state.mass.inverseInertiaTensorRowMajor[row * 3 + column] - inverse[row][column]) <= tolerance);
      }
    }
    assert.deepEqual(state.velocities.rigidBodyWorldAngular, rotatedAfter);

    const lease = await call('experimental.aeroTrace', { mode: 'start', dimension, uuid });
    assert.equal(lease.status, 'tracing', JSON.stringify(lease));
    const handle = lease.handle;
    const sample = { mode: 'sample', handle, limit: 20 };
    const otherOwner = await call('experimental.aeroTrace', sample, 'operator');
    assert.equal(otherOwner.status, 'unavailable_or_expired');
    await waitFor(/Set physics paused to be false/, command('sable paused false'));
    let samples = [];
    for (let attempt = 0; attempt < 20 && samples.length < 4; attempt++) {
      await delay(100);
      samples = (await call('experimental.aeroTrace', sample)).samples;
    }
    assert.ok(samples.length >= 4, 'Expected native physics events');
    const tick = new Map();
    for (const sample of samples) {
      assert.equal(sample.clockSource, 'sable_post_physics_substep');
      assert.equal(sample.substepDtSeconds, 0.025);
      const indexes = tick.get(sample.gameTime) ?? [];
      indexes.push(sample.substepIndex);
      tick.set(sample.gameTime, indexes);
    }
    assert.ok([...tick.values()].some(indexes => indexes.join(',') === '0,1'));
    assert.equal((await call('experimental.aeroTrace', { mode: 'stop', handle })).status, 'stopped');
    report.bridge = { mass: state.mass.mass, traceSamples: samples.length, ticks: [...tick.values()], samples };
  }
} catch (cause) {
  error = cause;
} finally {
  if (!didExit) command('stop');
  let timer;
  try {
    report.exitCode = await Promise.race([exited, new Promise(resolve => {
      timer = setTimeout(() => { server.kill(); resolve(null); }, 25000);
    })]);
  } finally {
    clearTimeout(timer);
    if (candidate) await rm(join(game, 'config', 'mcpfabric.config.json'), { force: true });
    await writeFile(join(game, 'console.log'), log);
    await writeFile(join(game, 'evidence.json'), JSON.stringify(report, null, 2) + '\n');
  }
}
if (error) throw error;
assert.equal(report.exitCode, 0);
console.log(JSON.stringify(report));
