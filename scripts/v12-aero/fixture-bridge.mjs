import { randomBytes } from 'node:crypto';
import { createServer } from 'node:net';
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { join } from 'node:path';

export async function configureBridge(game, candidate) {
  const port = await new Promise((resolve, reject) => {
    const probe = createServer();
    probe.once('error', reject);
    probe.listen(0, '127.0.0.1', () => {
      const { port } = probe.address();
      probe.close(error => error ? reject(error) : resolve(port));
    });
  });
  const token = randomBytes(24).toString('hex');
  const readToken = randomBytes(24).toString('hex');
  const artifact = await readFile(candidate);
  await writeFile(join(game, 'mods', 'mcbridge-candidate.jar'), artifact);
  await mkdir(join(game, 'config'));
  await writeFile(join(game, 'config', 'mcpfabric.config.json'), JSON.stringify({
    host: '127.0.0.1',
    port,
    token,
    readToken,
    requireAuth: true,
    writeDiscoveryFile: false,
    accessMode: 'READ_ONLY',
    allowAdmin: false,
    enableWorldWrite: false,
    enableCommands: false,
    enablePlayerControl: false,
    enableSupervisedControl: false,
    enableUiControl: false,
    enableVision: true,
    enableRegistryRead: true,
  }));

  return async (method, params = {}, credential = 'reader') => {
    const headers = { 'content-type': 'application/json' };
    if (credential !== 'none') {
      headers.authorization = 'Bearer ' + (credential === 'operator' ? token : readToken);
    }
    const response = await fetch('http://127.0.0.1:' + port + '/rpc', {
      method: 'POST',
      headers,
      body: JSON.stringify({ method, params }),
      signal: AbortSignal.timeout(5000),
    });
    return { httpStatus: response.status, ...(await response.json()) };
  };
}
