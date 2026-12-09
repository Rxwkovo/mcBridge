import { test } from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { mkdtempSync, rmSync, utimesSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

// Runs against the compiled server: npm run build first (npm test does).
import { BridgeClient, BridgeError, validateConfiguredUrl } from "../dist/bridge.js";
import { loadConfig } from "../dist/config.js";
import { Discovery, parse, validateDiscoveryUrl } from "../dist/discovery.js";

function touch(file, date) {
  utimesSync(file, date, date);
}

test("parse accepts the mod's file and refuses anything else", () => {
  assert.deepEqual(parse('{"url":"http://127.0.0.1:25599","token":"abc","pid":42,"side":"client"}'), {
    url: "http://127.0.0.1:25599",
    token: "abc",
    pid: 42,
  });
  assert.deepEqual(parse('{"url":"http://127.0.0.1:25599"}'), { url: "http://127.0.0.1:25599", token: undefined });
  assert.equal(parse("not json"), undefined);
  assert.equal(parse('{"url":"https://example.com/x"}'), undefined);
  assert.equal(parse('{"url":"http://127.0.0.1:25599/rpc"}'), undefined);
  assert.equal(parse(undefined), undefined);
});

test("Discovery follows the file and ignores one left by a game that is gone", () => {
  const dir = mkdtempSync(join(tmpdir(), "mcpfabric-discovery-"));
  try {
    const file = join(dir, "bridge.json");
    const d = new Discovery(file);
    assert.equal(d.read(), undefined, "no file yet");
    writeFileSync(file, JSON.stringify({ url: "http://127.0.0.1:1111", token: "one", pid: process.pid }));
    assert.deepEqual(d.read(), { url: "http://127.0.0.1:1111", token: "one", pid: process.pid });
    // A rewrite (new mtime) is picked up.
    const later = new Date(Date.now() + 5000);
    writeFileSync(file, JSON.stringify({ url: "http://127.0.0.1:2222", token: "two", pid: process.pid }));
    touch(file, later);
    assert.equal(d.read()?.token, "two");
    // A pid that does not exist: the game crashed without removing the file.
    writeFileSync(file, JSON.stringify({ url: "http://127.0.0.1:3333", token: "three", pid: 2 ** 30 }));
    touch(file, new Date(Date.now() + 10000));
    assert.equal(d.read(), undefined);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test("the bridge client sends the discovered token to the discovered address, an explicit token wins", async () => {
  const seen = [];
  const server = http.createServer((req, res) => {
    seen.push(req.headers.authorization);
    res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify({ ok: true, result: { pong: true } }));
  });
  await new Promise((r) => server.listen(0, "127.0.0.1", r));
  const url = `http://127.0.0.1:${server.address().port}`;
  try {
    const discovered = new BridgeClient("http://127.0.0.1:9", undefined, 2000, () => ({ url, token: "found" }));
    assert.deepEqual(await discovered.call("info.status"), { pong: true });
    const explicit = new BridgeClient(url, "mine", 2000, () => ({ url: "http://127.0.0.1:9", token: "found" }));
    assert.deepEqual(await explicit.call("info.status"), { pong: true });
    assert.deepEqual(seen, ["Bearer found", "Bearer mine"]);
    const nothing = new BridgeClient("http://127.0.0.1:9", undefined, 500, () => undefined);
    await assert.rejects(nothing.call("info.status"), /127\.0\.0\.1:9/);
  } finally {
    server.close();
  }
});

test("table-driven discovery URL validation accepts only strict loopback endpoints", () => {
  const cases = [
    ["http://127.0.0.1:25599", true],
    ["http://127.0.0.2:80", true],
    ["http://localhost:25599", true],
    ["http://LOCALHOST:25599", true],
    ["http://[::1]:25599", true],
    ["http://127.0.0.1", true],
    ["https://127.0.0.1:25599", false],
    ["http://evil.example:25599", false],
    ["http://localhost.evil.example:25599", false],
    ["http://169.254.169.254:80", false],
    ["http://192.168.1.10:25599", false],
    ["http://0.0.0.0:25599", false],
    ["http://[::]:25599", false],
    ["http://[::ffff:127.0.0.1]:25599", false],
    ["http://2130706433:25599", false],
    ["http://0177.0.0.1:25599", false],
    ["http://127.1:25599", false],
    ["http://0x7f000001:25599", false],
    ["http://user:pass@127.0.0.1:25599", false],
    ["http://@127.0.0.1:25599", false],
    ["http://127.0.0.1:25599@evil.example", false],
    ["http://127.0.0.1:25599/rpc", false],
    ["http://127.0.0.1:25599/", false],
    ["http://127.0.0.1:25599?x=1", false],
    ["http://127.0.0.1:25599#frag", false],
    ["http://127.0.0.1:25599\\@evil.example", false],
    ["http://127.0.0.1:0", false],
    ["http://127.0.0.1:", false],
    ["http://127.0.0.1:080", false],
    ["http://[::1%25eth0]:25599", false],
  ];

  for (const [url, expected] of cases) {
    assert.equal(Boolean(validateDiscoveryUrl(url)), expected, url);
    const parsed = parse(JSON.stringify({ url, token: "t", pid: process.pid }));
    assert.equal(Boolean(parsed), expected, `parse(${url})`);
  }
});

test("configured URL preserves deliberate HTTP(S) transport and rejects ambiguous authorities", () => {
  assert.equal(validateConfiguredUrl("http://127.0.0.1:25599/"), "http://127.0.0.1:25599");
  assert.equal(validateConfiguredUrl("https://bridge.internal.example:25599"), "https://bridge.internal.example:25599");
  assert.equal(loadConfig({ MCPFABRIC_URL: "https://bridge.internal.example:25599" }).bridgeUrl, "https://bridge.internal.example:25599");

  for (const bad of [
    "http://user:pass@127.0.0.1:25599",
    "http://@127.0.0.1:25599",
    "http://127.0.0.1:25599?x=1",
    "http://127.0.0.1:25599#frag",
    "http://127.0.0.1:25599\\bad",
    "http://127.0.0.1:0",
    "ftp://127.0.0.1:25599",
  ]) {
    assert.throws(() => validateConfiguredUrl(bad), /MCPFABRIC_URL|Invalid/, bad);
    assert.throws(() => new BridgeClient(bad, "tok", 500), /MCPFABRIC_URL|Invalid/, bad);
  }
});

test("BridgeClient refuses redirects without forwarding credentials and ignores non-loopback discovered targets", async () => {
  let trapHits = 0;
  const trap = http.createServer((_req, res) => {
    trapHits++;
    res.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify({ ok: true, result: { leaked: true } }));
  });
  await new Promise((r) => trap.listen(0, "127.0.0.1", r));
  const trapUrl = `http://127.0.0.1:${trap.address().port}`;

  const redirector = http.createServer((_req, res) => {
    res.writeHead(307, {
      location: `${trapUrl}/rpc`,
      "content-type": "application/json",
    }).end(JSON.stringify({ ok: true, result: { spoofed: true } }));
  });
  await new Promise((r) => redirector.listen(0, "127.0.0.1", r));
  const redirUrl = `http://127.0.0.1:${redirector.address().port}`;

  try {
    const client = new BridgeClient(redirUrl, "secret-token", 2000);
    await assert.rejects(client.call("info.status"), (err) => err instanceof BridgeError && err.code === "bad_response");
    await assert.rejects(client.info(), (err) => err instanceof BridgeError && err.code === "bad_response");
    await assert.rejects(
      client.streamEvents([], AbortSignal.timeout(2000), () => {}),
      (err) => err instanceof BridgeError && err.code === "bad_response",
    );
    assert.equal(trapHits, 0, "redirect target must never receive a request or credential");

    // Even if a custom discover callback returns a non-loopback URL, BridgeClient falls back without sending the token.
    const unsafeDiscovery = new BridgeClient("http://127.0.0.1:9", undefined, 500, () => ({
      url: "http://192.0.2.1:25599",
      token: "discovered-secret",
    }));
    assert.deepEqual(unsafeDiscovery.target(), { url: "http://127.0.0.1:9", token: undefined });
  } finally {
    redirector.close();
    trap.close();
  }
});
