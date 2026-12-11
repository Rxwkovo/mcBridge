import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { cp, mkdir, realpath, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:net';
import { join, resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

const args = process.argv.slice(2);
const template = resolve(args[0] || 'D:/mcBridge/mechagent-bridge/integration-test/production-server-base');
const java = resolve(args[1] || 'D:/DevData/.gradle/jdks/eclipse_adoptium-21-amd64-windows.2/bin/java.exe');
const modsSrc = resolve(args[2] || 'D:/mcBridge/mcbridge-worktrees/aeronautics/versions/1.21.1-neoforge/run/mods');
const candidate = resolve(args[3] || 'D:/mcBridge/mcbridge-worktrees/aeronautics/versions/1.21.1-neoforge/build/libs/mechagent-bridge-neoforge-1.1.0-rc.2.jar');
const game = resolve(args[4] || 'D:/mcBridge/mcbridge-worktrees/aeronautics/.test-tmp/aero-acceptance-server');

await rm(game, { recursive: true, force: true });
await mkdir(join(game, 'mods'), { recursive: true });
await mkdir(join(game, 'config'), { recursive: true });
await mkdir(join(game, 'tmp'), { recursive: true });
const worldDir = join(game, 'aero-accept');
await mkdir(worldDir, { recursive: true });
const worldRealPath = await realpath(worldDir);

await cp(join(template, 'libraries'), join(game, 'libraries'), { recursive: true });
await cp(join(template, 'eula.txt'), join(game, 'eula.txt'));

for (const file of [
  'sable-neoforge-1.21.1-2.0.5.jar',
  'create-1.21.1-6.0.10.jar',
  'create-aeronautics-bundled-1.21.1-1.3.2.jar',
]) {
  await cp(join(modsSrc, file), join(game, 'mods', file));
}
await cp(candidate, join(game, 'mods', 'mechagent-bridge-neoforge-1.1.0-rc.2.jar'));

const port = await new Promise((resolvePort, reject) => {
  const s = createServer();
  s.once('error', reject);
  s.listen(0, '127.0.0.1', () => {
    const p = s.address().port;
    s.close(err => err ? reject(err) : resolvePort(p));
  });
});

const token = randomBytes(24).toString('hex');
const readToken = randomBytes(24).toString('hex');

await writeFile(join(game, 'config', 'mcpfabric.config.json'), JSON.stringify({
  host: '127.0.0.1',
  port,
  token,
  readToken,
  requireAuth: true,
  writeDiscoveryFile: false,
  accessMode: 'ADMIN',
  allowAdmin: true,
  enableWorldWrite: true,
  enableCommands: true,
  enablePlayerControl: false,
  enableSupervisedControl: false,
  enableUiControl: false,
  enableVision: true,
  enableRegistryRead: true,
}, null, 2));

// 40 x 40 x 40 = 64,000 <= WorkAreaPolicy MAX_VOLUME (65,536)
await writeFile(join(game, 'config', 'mechagent-construction.json'), JSON.stringify({
  enabled: true,
  worldPath: worldRealPath,
  maxBatch: 64,
  maxVolume: 64000,
  areas: [
    {
      id: 'flight-sandbox',
      dimension: 'minecraft:overworld',
      min: { x: -10, y: 160, z: -10 },
      max: { x: 29, y: 199, z: 29 },
    },
  ],
}, null, 2));

await writeFile(join(game, 'server.properties'), [
  'server-ip=127.0.0.1',
  'server-port=0',
  'online-mode=false',
  'enable-rcon=false',
  'enable-query=false',
  'level-name=aero-accept',
  'level-type=minecraft\\:flat',
  'generate-structures=false',
  'view-distance=3',
  'simulation-distance=3',
].join('\n'));

const server = spawn(java, [
  '-Dmechagent.experimentalAeroTelemetry=true',
  '-Dmechagent.experimentalAeroTestPrimitives=true',
  '-Xmx3G',
  '-XX:ActiveProcessorCount=4',
  '-Duser.home=' + game,
  '-Djava.io.tmpdir=' + join(game, 'tmp'),
  '@libraries/net/neoforged/neoforge/21.1.248/win_args.txt',
  'nogui',
], { cwd: game, windowsHide: true });

let log = '';
let didExit = false;
for (const stream of [server.stdout, server.stderr]) {
  stream.setEncoding('utf8').on('data', chunk => { log += chunk; });
}
server.stdin.on('error', () => {});
const exited = new Promise((resolveExit, reject) => {
  server.once('error', reject);
  server.once('exit', code => { didExit = true; resolveExit(code); });
});

async function waitFor(pattern, offset = 0, timeout = 150000) {
  const end = Date.now() + timeout;
  while (Date.now() < end) {
    const match = log.slice(offset).match(pattern);
    if (match) return match;
    if (didExit) throw new Error('Server exited early: ' + log.slice(-2000));
    await delay(80);
  }
  throw new Error('Timed out waiting for ' + pattern + '\nTail:\n' + log.slice(-1500));
}

function cmd(text) {
  const offset = log.length;
  server.stdin.write(text + '\n');
  return offset;
}

async function rpc(method, params = {}, cred = 'operator') {
  const headers = { 'content-type': 'application/json' };
  if (cred !== 'none') headers.authorization = 'Bearer ' + (cred === 'operator' ? token : readToken);
  const res = await fetch(`http://127.0.0.1:${port}/rpc`, {
    method: 'POST',
    headers,
    body: JSON.stringify({ method, params }),
    signal: AbortSignal.timeout(8000),
  });
  let body = null;
  try { body = await res.json(); } catch {}
  return { httpStatus: res.status, ...(body || {}) };
}

function normVec(v) {
  return Math.hypot(v[0], v[1], v[2]);
}

function rotateWorldToPlot(q, v) {
  const qx = -q.x, qy = -q.y, qz = -q.z, qw = q.w;
  const tx = 2 * (qy * v[2] - qz * v[1]);
  const ty = 2 * (qz * v[0] - qx * v[2]);
  const tz = 2 * (qx * v[1] - qy * v[0]);
  return [
    v[0] + qw * tx + (qy * tz - qz * ty),
    v[1] + qw * ty + (qz * tx - qx * tz),
    v[2] + qw * tz + (qx * ty - qy * tx),
  ];
}

function rotatePlotToWorld(q, v) {
  const tx = 2 * (q.y * v[2] - q.z * v[1]);
  const ty = 2 * (q.z * v[0] - q.x * v[2]);
  const tz = 2 * (q.x * v[1] - q.y * v[0]);
  return [
    v[0] + q.w * tx + (q.y * tz - q.z * ty),
    v[1] + q.w * ty + (q.z * tx - q.x * tz),
    v[2] + q.w * tz + (q.x * ty - q.y * tx),
  ];
}

function matVec(mRowMajor, v) {
  return [
    mRowMajor[0] * v[0] + mRowMajor[1] * v[1] + mRowMajor[2] * v[2],
    mRowMajor[3] * v[0] + mRowMajor[4] * v[1] + mRowMajor[5] * v[2],
    mRowMajor[6] * v[0] + mRowMajor[7] * v[1] + mRowMajor[8] * v[2],
  ];
}

const report = {
  runtime: 'MC 1.21.1 + NeoForge 21.1.248 + Sable 2.0.5 + Create 6.0.10 + Aeronautics/Simulated 1.3.2',
  gates: {},
};

const createdUuids = [];
try {
  await waitFor(/For help, type "help"/, 0, 150000);
  await waitFor(/marked.*force loaded|already force loaded/i, cmd('forceload add -1 -1 2 2'), 15000);

  // Gate 1: Security & policy boundaries
  const envCaps = await rpc('info.environmentCapabilities', {}, 'reader');
  assert.equal(envCaps.httpStatus, 200);
  assert.equal(envCaps.result.aero.status, 'detected');
  assert.equal(envCaps.result.aero.experimentalTelemetryEnabled, true);
  assert.equal(envCaps.result.aero.writePrimitivesEnabled, true);

  const unauth = await rpc('experimental.aeroTestAssemble', {
    areaId: 'flight-sandbox', minX: 0, minY: 180, minZ: 0, maxX: 0, maxY: 180, maxZ: 0,
  }, 'none');
  assert.equal(unauth.httpStatus, 401);

  for (const m of ['experimental.aeroTestAssemble', 'experimental.aeroTestFreeze', 'experimental.aeroTestImpulse', 'experimental.aeroTestControl', 'experimental.aeroTestRemove']) {
    const deniedReader = await rpc(m, {}, 'reader');
    assert.equal(deniedReader.httpStatus, 403, `${m} must return 403 for readToken`);
  }

  const outOfBounds = await rpc('experimental.aeroTestAssemble', {
    areaId: 'flight-sandbox', minX: -50, minY: 180, minZ: 0, maxX: -50, maxY: 180, maxZ: 0,
  });
  assert.equal(outOfBounds.ok, false);
  assert.equal(outOfBounds.error.code, 'forbidden');

  const badArea = await rpc('experimental.aeroTestAssemble', {
    areaId: 'nonexistent-area', minX: 0, minY: 180, minZ: 0, maxX: 0, maxY: 180, maxZ: 0,
  });
  assert.equal(badArea.ok, false);
  assert.equal(badArea.error.code, 'unavailable');

  report.gates.security = { passed: true, unauthHttp: 401, readerHttp: 403, outOfBoundsCode: 'forbidden', unknownAreaCode: 'unavailable' };

  // Gate 2: Fixture A — 1-stone freefall + universal_drag parity via aeroTestAssemble + aeroTestFreeze + aeroTrace
  cmd('sable paused true');
  await waitFor(/Changed the block/, cmd('setblock 0 180 0 minecraft:stone'), 15000);
  const asmA = await rpc('experimental.aeroTestAssemble', {
    areaId: 'flight-sandbox', minX: 0, minY: 180, minZ: 0, maxX: 0, maxY: 180, maxZ: 0,
  });
  assert.equal(asmA.ok, true, JSON.stringify(asmA));
  const uuidA = asmA.result.uuid;
  createdUuids.push(uuidA);
  assert.equal(asmA.result.mass.mass, 2);

  const frzA = await rpc('experimental.aeroTestFreeze', {
    areaId: 'flight-sandbox', uuid: uuidA, x: 0.5, y: 180.5, z: 0.5, yaw: 0, pitch: 0, roll: 0,
  });
  assert.equal(frzA.ok, true, JSON.stringify(frzA));
  assert.ok(normVec(frzA.result.residualLinear) < 1e-6);
  assert.ok(normVec(frzA.result.residualAngular) < 1e-6);

  const trA = (await rpc('experimental.aeroTrace', { mode: 'start', uuid: uuidA }, 'reader')).result.handle;
  cmd('sable paused false');
  await delay(650);
  const samplesA = (await rpc('experimental.aeroTrace', { mode: 'sample', handle: trA, sinceSequence: 0, limit: 40 }, 'reader')).result.samples;
  await rpc('experimental.aeroTrace', { mode: 'stop', handle: trA }, 'reader');
  cmd('sable paused true');
  assert.ok(samplesA.length >= 20, `Expected >= 20 freefall samples, got ${samplesA.length}`);

  const dt = 0.025, damp = 1 / (1 + 0.09 * dt);
  let vySim = 0, ySim = 180.5;
  let maxErrY = 0, maxErrVy = 0;
  for (let i = 0; i < 20; i++) {
    const vPrev = vySim;
    vySim = (vySim - 11.0 * dt) * damp;
    ySim += 0.5 * (vPrev + vySim) * dt;
    maxErrY = Math.max(maxErrY, Math.abs(ySim - samplesA[i].logicalPose.position[1]));
    maxErrVy = Math.max(maxErrVy, Math.abs(vySim - samplesA[i].rigidBodyWorldLinear[1]));
  }
  assert.ok(maxErrVy < 1e-4, `Freefall vy error too large: ${maxErrVy}`);
  assert.ok(maxErrY < 1e-2, `Freefall y error too large: ${maxErrY}`);
  report.gates.fixtureAFreefall = { passed: true, substepsChecked: 20, maxErrVy, maxErrY };

  // Clean up Fixture A before Fixture B
  const rmA = await rpc('experimental.aeroTestRemove', { areaId: 'flight-sandbox', uuid: uuidA });
  assert.equal(rmA.ok, true, JSON.stringify(rmA));
  createdUuids.pop();

  // Gate 3: Fixture B — Asymmetric 3-stone L-body world-space linear & angular impulse parity
  await waitFor(/Changed the block/, cmd('setblock 2 180 2 minecraft:stone'), 15000);
  await waitFor(/Changed the block/, cmd('setblock 3 180 2 minecraft:stone'), 15000);
  await waitFor(/Changed the block/, cmd('setblock 3 181 2 minecraft:stone'), 15000);
  cmd('sable paused false');
  const asmB = await rpc('experimental.aeroTestAssemble', {
    areaId: 'flight-sandbox', minX: 2, minY: 180, minZ: 2, maxX: 3, maxY: 181, maxZ: 2,
  });
  assert.equal(asmB.ok, true, JSON.stringify(asmB));
  const uuidB = asmB.result.uuid;
  createdUuids.push(uuidB);
  assert.equal(asmB.result.mass.mass, 6);
  // Let Rapier run >= 1 substep so effective_inv_mass / world_inv_inertia_sqrt initialize.
  await delay(150);
  cmd('sable paused true');
  await delay(100);

  const frzB = await rpc('experimental.aeroTestFreeze', {
    areaId: 'flight-sandbox', uuid: uuidB, x: 5.0, y: 180.0, z: 5.0, yaw: 35.0, pitch: 18.0, roll: -12.0,
  });
  assert.equal(frzB.ok, true, JSON.stringify(frzB));

  // Verify out-of-bounds freeze fails closed without moving body
  const oobFreeze = await rpc('experimental.aeroTestFreeze', {
    areaId: 'flight-sandbox', uuid: uuidB, x: -50.0, y: 180.0, z: 5.0,
  });
  assert.equal(oobFreeze.ok, false);
  assert.equal(oobFreeze.error.code, 'forbidden');

  const impB = await rpc('experimental.aeroTestImpulse', {
    areaId: 'flight-sandbox', uuid: uuidB, space: 'world', linear: [12.0, 0.0, -6.0], angular: [3.0, 0.0, 0.0], wake: true,
  });
  assert.equal(impB.ok, true, JSON.stringify(impB));
  const dvB = impB.result.deltaLinear;
  assert.ok(Math.abs(dvB[0] - 2.0) < 1e-4 && Math.abs(dvB[1]) < 1e-4 && Math.abs(dvB[2] + 1.0) < 1e-4, JSON.stringify(dvB));

  const invI = asmB.result.mass.inverseInertiaTensorRowMajor;
  const qB = frzB.result.logicalPose.orientation;
  const angPlot = rotateWorldToPlot(qB, [3.0, 0.0, 0.0]);
  const expectedOmegaWorld = rotatePlotToWorld(qB, matVec(invI, angPlot));
  const dwB = impB.result.deltaAngular;
  const errDw = normVec([dwB[0] - expectedOmegaWorld[0], dwB[1] - expectedOmegaWorld[1], dwB[2] - expectedOmegaWorld[2]]);
  assert.ok(errDw < 1e-3, `3D rotated inertia mismatch: ${errDw} expected=${expectedOmegaWorld} got=${dwB}`);
  report.gates.fixtureBAsymmetricLBody = { passed: true, deltaLinear: dvB, deltaAngular: dwB, errDw };

  const rmB = await rpc('experimental.aeroTestRemove', { areaId: 'flight-sandbox', uuid: uuidB });
  assert.equal(rmB.ok, true, JSON.stringify(rmB));
  createdUuids.pop();

  // Gate 4: Fixture C — Wing Sail Flight Response (ballast + create:white_sail[facing=up] propelled forward)
  await waitFor(/Changed the block/, cmd('setblock 10 185 10 minecraft:stone'), 15000);
  await waitFor(/Changed the block/, cmd('setblock 11 185 10 create:white_sail[facing=up]'), 15000);
  cmd('sable paused false');
  const asmC = await rpc('experimental.aeroTestAssemble', {
    areaId: 'flight-sandbox', minX: 10, minY: 185, minZ: 10, maxX: 11, maxY: 185, maxZ: 10,
  });
  assert.equal(asmC.ok, true, JSON.stringify(asmC));
  const uuidC = asmC.result.uuid;
  createdUuids.push(uuidC);
  await delay(150);
  cmd('sable paused true');
  await delay(100);

  const frzC = await rpc('experimental.aeroTestFreeze', {
    areaId: 'flight-sandbox', uuid: uuidC, x: 10.6, y: 185.5, z: 15.0, yaw: 0, pitch: 0, roll: 0,
  });
  assert.equal(frzC.ok, true, JSON.stringify(frzC));

  const impC = await rpc('experimental.aeroTestImpulse', {
    areaId: 'flight-sandbox', uuid: uuidC, space: 'world', linear: [0.0, 0.0, -22.5], angular: [0.0, 0.0, 0.0], wake: true,
  });
  assert.equal(impC.ok, true, JSON.stringify(impC));
  assert.ok(impC.result.deltaLinear[2] < -9.5, JSON.stringify(impC.result));

  const trC = (await rpc('experimental.aeroTrace', { mode: 'start', uuid: uuidC }, 'reader')).result.handle;
  cmd('sable paused false');
  await delay(300);
  const samplesC = (await rpc('experimental.aeroTrace', { mode: 'sample', handle: trC, sinceSequence: 0, limit: 25 }, 'reader')).result.samples;
  await rpc('experimental.aeroTrace', { mode: 'stop', handle: trC }, 'reader');
  cmd('sable paused true');
  assert.ok(samplesC.length >= 6, `Expected >= 6 sail flight samples, got ${samplesC.length}`);
  const firstC = samplesC[0], lastC = samplesC[samplesC.length - 1];
  // Sail lift raises vertical velocity relative to pure freefall (-0.27438 at seq 1) and slows forward speed via drag.
  assert.ok(firstC.rigidBodyWorldLinear[1] > -0.2743826, `Expected upward sail lift on first substep, got vy=${firstC.rigidBodyWorldLinear[1]}`);
  assert.ok(lastC.rigidBodyWorldLinear[2] > impC.result.afterLinear[2], `Expected aerodynamic drag slowing -Z velocity`);
  report.gates.fixtureCSailFlight = {
    passed: true,
    samples: samplesC.length,
    firstSubstepVy: firstC.rigidBodyWorldLinear[1],
    initialVz: impC.result.afterLinear[2],
    finalVz: lastC.rigidBodyWorldLinear[2],
  };

  // Gate 5: Sandbox cleanup check after Fixture C before Gates 6-7
  const rmC = await rpc('experimental.aeroTestRemove', { areaId: 'flight-sandbox', uuid: uuidC });
  assert.equal(rmC.ok, true, JSON.stringify(rmC));
  createdUuids.pop();
  const listMid = await rpc('experimental.aeroSublevels', { offset: 0, limit: 16 }, 'reader');
  assert.equal(listMid.result.totalCount, 0, JSON.stringify(listMid.result));

  // Gate 6: Fixture D — Hot-Air Balloon + Burner actuation & live ServerBalloon buoyancy parity
  // 5x5x5 sealed white_envelope shell (x=14..18, y=180..184, z=14..18) with open bottom center (16,180,16) above burner (16,179,16).
  await waitFor(/Successfully filled/i, cmd('fill 14 180 14 18 184 18 aeronautics:white_envelope'), 15000);
  await waitFor(/Successfully filled|No blocks were filled/i, cmd('fill 15 181 15 17 183 17 minecraft:air'), 15000);
  await waitFor(/Changed the block/, cmd('setblock 16 180 16 minecraft:air'), 15000);
  await waitFor(/Changed the block/, cmd('setblock 16 179 16 aeronautics:adjustable_burner'), 15000);
  cmd('sable paused false');
  const asmD = await rpc('experimental.aeroTestAssemble', {
    areaId: 'flight-sandbox', minX: 14, minY: 179, minZ: 14, maxX: 18, maxY: 184, maxZ: 18,
  });
  assert.equal(asmD.ok, true, JSON.stringify(asmD));
  const uuidD = asmD.result.uuid;
  createdUuids.push(uuidD);
  await delay(200);

  const devD = await rpc('experimental.aeroTestControl', {
    areaId: 'flight-sandbox', uuid: uuidD, action: 'list_devices',
  });
  assert.equal(devD.ok, true, JSON.stringify(devD));
  const burner = devD.result.devices.find(d => d.deviceType === 'hot_air_burner');
  assert.ok(burner, `Expected hot_air_burner in devices: ${JSON.stringify(devD.result.devices)}`);

  const burnOn = await rpc('experimental.aeroTestControl', {
    areaId: 'flight-sandbox', uuid: uuidD, action: 'set_burner', plotPos: burner.plotPos, signalStrength: 15, targetVolume: 500,
  });
  assert.equal(burnOn.ok, true, JSON.stringify(burnOn));
  assert.equal(burnOn.result.canOutputGas, true);
  assert.ok(burnOn.result.gasOutput > 0);
  await delay(650);

  const stateD = await rpc('experimental.aeroSublevelState', { uuid: uuidD, includeForceGroups: true }, 'reader');
  assert.equal(stateD.ok, true, JSON.stringify(stateD));
  assert.equal(stateD.result.balloons.status, 'ok', JSON.stringify(stateD.result.balloons));
  assert.ok(stateD.result.balloons.items.length >= 1, `Expected active ServerBalloon: ${JSON.stringify(stateD.result.balloons)}`);
  const balloon = stateD.result.balloons.items[0];
  assert.ok(balloon.capacity >= 27, `Expected balloon capacity >= 27, got ${balloon.capacity}`);
  assert.ok(balloon.totalFilledVolume > 0, `Expected filled hot air > 0, got ${balloon.totalFilledVolume}`);
  assert.ok(balloon.totalLift > 0, `Expected balloon totalLift > 0, got ${balloon.totalLift}`);
  assert.equal(balloon.valid, true);

  cmd('sable paused true');
  await delay(100);
  const frzD = await rpc('experimental.aeroTestFreeze', {
    areaId: 'flight-sandbox', uuid: uuidD, x: 16.0, y: 175.0, z: 16.0, yaw: 0, pitch: 0, roll: 0,
  });
  assert.equal(frzD.ok, true, JSON.stringify(frzD));
  const trD = (await rpc('experimental.aeroTrace', { mode: 'start', uuid: uuidD }, 'reader')).result.handle;
  cmd('sable paused false');
  await delay(350);
  const samplesD = (await rpc('experimental.aeroTrace', { mode: 'sample', handle: trD, sinceSequence: 0, limit: 25 }, 'reader')).result.samples;
  await rpc('experimental.aeroTrace', { mode: 'stop', handle: trD }, 'reader');
  cmd('sable paused true');
  assert.ok(samplesD.length >= 6, `Expected >= 6 balloon trace samples, got ${samplesD.length}`);
  const firstD = samplesD[0];
  assert.ok(firstD.rigidBodyWorldLinear[1] > -0.2743826, `Expected balloon buoyancy raising vy above freefall (-0.27438), got ${firstD.rigidBodyWorldLinear[1]}`);

  const burnOff = await rpc('experimental.aeroTestControl', {
    areaId: 'flight-sandbox', uuid: uuidD, action: 'set_burner', plotPos: burner.plotPos, signalStrength: 0,
  });
  assert.equal(burnOff.ok, true, JSON.stringify(burnOff));
  assert.equal(burnOff.result.canOutputGas, false);
  assert.equal(burnOff.result.gasOutput, 0);

  const balloonForceGroup = (stateD.result.queuedForceGroups.groups || []).find(
    g => g.substepMeanForceN && g.substepMeanForceN[1] > 0.1
  );
  report.gates.fixtureDBalloon = {
    passed: true,
    capacity: balloon.capacity,
    totalFilledVolume: balloon.totalFilledVolume,
    totalLift: balloon.totalLift,
    firstSubstepVy: firstD.rigidBodyWorldLinear[1],
    forceGroupName: balloonForceGroup ? balloonForceGroup.group : null,
    substepMeanForceN: balloonForceGroup ? balloonForceGroup.substepMeanForceN : null,
  };

  const rmD = await rpc('experimental.aeroTestRemove', { areaId: 'flight-sandbox', uuid: uuidD });
  assert.equal(rmD.ok, true, JSON.stringify(rmD));
  createdUuids.pop();

  // Gate 7: Fixture E — Propeller + Creative Motor + Wing Sails closed-loop thrust & flight
  await waitFor(/Changed the block/, cmd('setblock 10 185 11 create:creative_motor[facing=north]'), 15000);
  await waitFor(/Changed the block/, cmd('setblock 10 185 10 aeronautics:wooden_propeller[facing=north]'), 15000);
  await waitFor(/Changed the block/, cmd('setblock 9 185 10 create:white_sail[facing=up]'), 15000);
  await waitFor(/Changed the block/, cmd('setblock 11 185 10 create:white_sail[facing=up]'), 15000);
  cmd('sable paused false');
  const asmE = await rpc('experimental.aeroTestAssemble', {
    areaId: 'flight-sandbox', minX: 9, minY: 185, minZ: 10, maxX: 11, maxY: 185, maxZ: 11,
  });
  assert.equal(asmE.ok, true, JSON.stringify(asmE));
  const uuidE = asmE.result.uuid;
  createdUuids.push(uuidE);
  await delay(200);

  const devE = await rpc('experimental.aeroTestControl', {
    areaId: 'flight-sandbox', uuid: uuidE, action: 'list_devices',
  });
  assert.equal(devE.ok, true, JSON.stringify(devE));
  const motor = devE.result.devices.find(d => d.deviceType === 'creative_motor');
  assert.ok(motor, `Expected creative_motor in devices: ${JSON.stringify(devE.result.devices)}`);

  const rpmSet = await rpc('experimental.aeroTestControl', {
    areaId: 'flight-sandbox', uuid: uuidE, action: 'set_motor_rpm', plotPos: motor.plotPos, rpm: 128,
  });
  assert.equal(rpmSet.ok, true, JSON.stringify(rpmSet));
  assert.equal(rpmSet.result.rpm, 128);
  await delay(250);

  const devEAfter = await rpc('experimental.aeroTestControl', {
    areaId: 'flight-sandbox', uuid: uuidE, action: 'list_devices',
  });
  assert.equal(devEAfter.ok, true, JSON.stringify(devEAfter));
  const prop = devEAfter.result.devices.find(d => d.deviceType === 'propeller');
  assert.ok(prop, `Expected propeller in devices: ${JSON.stringify(devEAfter.result.devices)}`);
  assert.equal(prop.active, true, `Expected active propeller after motor set_motor_rpm: ${JSON.stringify(prop)}`);
  assert.ok(Math.abs(prop.thrust) > 0, `Expected non-zero propeller thrust: ${JSON.stringify(prop)}`);

  cmd('sable paused true');
  await delay(100);
  const frzE = await rpc('experimental.aeroTestFreeze', {
    areaId: 'flight-sandbox', uuid: uuidE, x: 10.0, y: 186.0, z: 15.0, yaw: 0, pitch: 0, roll: 0,
  });
  assert.equal(frzE.ok, true, JSON.stringify(frzE));
  const trE = (await rpc('experimental.aeroTrace', { mode: 'start', uuid: uuidE }, 'reader')).result.handle;
  cmd('sable paused false');
  await delay(450);
  const samplesE = (await rpc('experimental.aeroTrace', { mode: 'sample', handle: trE, sinceSequence: 0, limit: 30 }, 'reader')).result.samples;
  await rpc('experimental.aeroTrace', { mode: 'stop', handle: trE }, 'reader');
  const stateE = await rpc('experimental.aeroSublevelState', { uuid: uuidE, includeForceGroups: true }, 'reader');
  cmd('sable paused true');

  assert.ok(samplesE.length >= 8, `Expected >= 8 propeller craft trace samples, got ${samplesE.length}`);
  const lastE = samplesE[samplesE.length - 1];
  const horizSpeedE = Math.hypot(lastE.rigidBodyWorldLinear[0], lastE.rigidBodyWorldLinear[2]);
  assert.ok(horizSpeedE > 0.2, `Expected horizontal acceleration from propeller thrust, got ${JSON.stringify(lastE.rigidBodyWorldLinear)}`);
  const propForceGroup = (stateE.result.queuedForceGroups.groups || []).find(
    g => g.substepMeanForceN && normVec(g.substepMeanForceN) > 0.5
  );
  assert.ok(propForceGroup, `Expected non-zero propeller force group: ${JSON.stringify(stateE.result.queuedForceGroups)}`);

  report.gates.fixtureEPropellerCraft = {
    passed: true,
    rpm: 128,
    propellerThrust: prop.thrust,
    samples: samplesE.length,
    finalWorldLinear: lastE.rigidBodyWorldLinear,
    horizontalSpeed: horizSpeedE,
    forceGroupName: propForceGroup.group,
    substepMeanForceN: propForceGroup.substepMeanForceN,
  };

  // Final cleanup verification
  const rmE = await rpc('experimental.aeroTestRemove', { areaId: 'flight-sandbox', uuid: uuidE });
  assert.equal(rmE.ok, true, JSON.stringify(rmE));
  createdUuids.pop();
  const listEnd = await rpc('experimental.aeroSublevels', { offset: 0, limit: 16 }, 'reader');
  assert.equal(listEnd.result.totalCount, 0, JSON.stringify(listEnd.result));
  report.gates.cleanup = { passed: true, remainingSublevels: listEnd.result.totalCount };

  console.log('V12_ACCEPTANCE_OK:' + JSON.stringify(report));
} finally {
  if (!didExit) {
    try { cmd('stop'); } catch {}
    await Promise.race([exited, delay(12000)]);
    if (!didExit) { server.kill('SIGKILL'); await exited; }
  }
  await rm(game, { recursive: true, force: true }).catch(() => {});
}
