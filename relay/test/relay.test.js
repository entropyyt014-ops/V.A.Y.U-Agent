'use strict';
const { test, before, after } = require('node:test');
const assert = require('node:assert');
const WebSocket = require('ws');
const { createServer, TOOLS, CORE_TOOLS, RELAY_TOOLS, SKILL, timeoutFor } = require('../server');

const KEY = 'testkey_1234567890';
let server;
let base;

before(async () => {
  server = createServer();
  await new Promise((r) => server.listen(0, r));
  base = `http://127.0.0.1:${server.address().port}`;
});
after(() => new Promise((r) => server.close(r)));

async function rpc(body, path = `/mcp/${KEY}`, headers = {}) {
  const res = await fetch(base + path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream', ...headers },
    body: JSON.stringify(body),
  });
  const text = await res.text();
  return { status: res.status, headers: res.headers, json: text ? JSON.parse(text) : null };
}

function fakePhone(handler) {
  return new Promise((resolve) => {
    const ws = new WebSocket(`${base.replace('http', 'ws')}/phone?key=${KEY}`);
    ws.on('open', () => {
      ws.send(JSON.stringify({ type: 'hello', device: 'TestPhone' }));
      resolve(ws);
    });
    ws.on('message', (d) => {
      const m = JSON.parse(d.toString());
      if (m.type === 'call') ws.send(JSON.stringify({ type: 'result', id: m.id, result: handler(m) }));
    });
  });
}

test('initialize negotiates protocol and returns session id', async () => {
  const r = await rpc({ jsonrpc: '2.0', id: 1, method: 'initialize', params: { protocolVersion: '2025-03-26', capabilities: {}, clientInfo: { name: 't', version: '1' } } });
  assert.equal(r.status, 200);
  assert.equal(r.json.result.protocolVersion, '2025-03-26');
  assert.equal(r.json.result.serverInfo.name, 'vayu');
  assert.ok(r.headers.get('mcp-session-id'));
});

test('unknown protocol version falls back to latest', async () => {
  const r = await rpc({ jsonrpc: '2.0', id: 1, method: 'initialize', params: { protocolVersion: '1999-01-01' } });
  assert.equal(r.json.result.protocolVersion, '2025-06-18');
});

test('notification gets 202 and no body', async () => {
  const r = await rpc({ jsonrpc: '2.0', method: 'notifications/initialized' });
  assert.equal(r.status, 202);
  assert.equal(r.json, null);
});

test('tools/list works with the phone offline; schemas are objects and stay small', async () => {
  const r = await rpc({ jsonrpc: '2.0', id: 2, method: 'tools/list' });
  assert.equal(r.json.result.tools.length, TOOLS.length + RELAY_TOOLS.length);
  for (const t of TOOLS) assert.equal(t.inputSchema.type, 'object', t.name);
  // Token diet: every tool schema is sent with every model request.
  const size = JSON.stringify(TOOLS).length;
  assert.ok(size <= 11000, `tool schemas are ${size} chars`);
});

test('core tier lists fewer tools', async () => {
  const r = await rpc({ jsonrpc: '2.0', id: 2, method: 'tools/list' }, `/mcp/${KEY}?tools=core`);
  assert.equal(r.json.result.tools.length, CORE_TOOLS.length + RELAY_TOOLS.length);
  assert.equal(r.json.result.tools[0].name, 'vayu');
  assert.ok(CORE_TOOLS.length < TOOLS.length && CORE_TOOLS.length >= 12);
  assert.ok(CORE_TOOLS.some((t) => t.name === 'get_screen'));
});

test('long buttons get longer timeouts', () => {
  assert.equal(timeoutFor('tap', {}), 120000);
  assert.equal(timeoutFor('routine', { action: 'run' }), 300000);
  assert.equal(timeoutFor('apps', { action: 'install' }), 600000);
  assert.ok(timeoutFor('wait_for', { timeout_ms: 110000 }) > 120000);
});
test('tools/call while offline returns a tool error, not a protocol error', async () => {
  const r = await rpc({ jsonrpc: '2.0', id: 3, method: 'tools/call', params: { name: 'get_screen', arguments: {} } });
  assert.equal(r.json.result.isError, true);
  assert.match(r.json.result.content[0].text, /offline/i);
});

test('missing key is 401', async () => {
  const r = await rpc({ jsonrpc: '2.0', id: 1, method: 'tools/list' }, '/mcp');
  assert.equal(r.status, 401);
});

test('bearer header works as key', async () => {
  const r = await rpc({ jsonrpc: '2.0', id: 1, method: 'ping' }, '/mcp', { Authorization: `Bearer ${KEY}` });
  assert.deepEqual(r.json.result, {});
});

test('tools/call is forwarded to the phone and the result returned', async () => {
  const ws = await fakePhone((m) => ({ content: [{ type: 'text', text: `did ${m.name} ${JSON.stringify(m.arguments)}` }], isError: false }));
  const r = await rpc({ jsonrpc: '2.0', id: 4, method: 'tools/call', params: { name: 'tap', arguments: { id: 7 } } });
  assert.equal(r.json.id, 4);
  assert.equal(r.json.result.content[0].text, 'did tap {"id":7}');
  const st = await (await fetch(`${base}/status/${KEY}`)).json();
  assert.equal(st.online, true);
  assert.equal(st.device, 'TestPhone');
  ws.close();
});

test('unknown tool is rejected', async () => {
  const r = await rpc({ jsonrpc: '2.0', id: 5, method: 'tools/call', params: { name: 'rm_rf', arguments: {} } });
  assert.equal(r.json.error.code, -32602);
});

test('disconnect mid-call resolves with an error', async () => {
  const ws = await fakePhone(() => null);
  ws.removeAllListeners('message');
  ws.on('message', () => ws.terminate());
  const r = await rpc({ jsonrpc: '2.0', id: 6, method: 'tools/call', params: { name: 'get_screen', arguments: {} } });
  assert.equal(r.json.result.isError, true);
  assert.match(r.json.result.content[0].text, /disconnected/i);
});

test('file upload is refused while the phone is offline', async () => {
  const r = await fetch(`${base}/files/${KEY}?name=a.txt`, { method: 'PUT', body: 'hi' });
  assert.equal(r.status, 403);
});

test('upload, download, and inline base64 send become phone-fetchable urls', async () => {
  let seen;
  const ws = await fakePhone((m) => { seen = m; return { content: [{ type: 'text', text: 'saved' }], isError: false }; });
  await new Promise((r) => setTimeout(r, 50));
  const up = await (await fetch(`${base}/files/${KEY}?name=../../evil clip.mp4`, { method: 'PUT', body: Buffer.from('VIDEO') })).json();
  assert.equal(up.name, 'evil clip.mp4');
  assert.equal(up.size, 5);
  const dl = await fetch(up.url);
  assert.equal(dl.status, 200);
  assert.equal(dl.headers.get('content-type'), 'video/mp4');
  assert.equal(await dl.text(), 'VIDEO');
  assert.equal((await fetch(`${base}/files/${KEY}/nopeNOPE12/x.mp4`)).status, 404);
  assert.equal((await fetch(`${base}/files/other_key_123456/${up.url.split('/')[5]}/x.mp4`)).status, 404);

  const r = await rpc({ jsonrpc: '2.0', id: 9, method: 'tools/call',
    params: { name: 'file', arguments: { action: 'send', name: 'note.txt', data: Buffer.from('hello').toString('base64') } } });
  assert.equal(r.json.result.content[0].text, 'saved');
  assert.equal(seen.arguments.data, undefined);
  assert.match(seen.arguments.url, /^\/files\/testkey_1234567890\/[\w-]+\/note\.txt$/);
  assert.equal(await (await fetch(base + seen.arguments.url)).text(), 'hello');

  const init = await rpc({ jsonrpc: '2.0', id: 10, method: 'initialize', params: { protocolVersion: '2025-06-18' } });
  assert.match(init.json.result.instructions, new RegExp(`curl -sT FILE "${base}/files/${KEY}\\?name=NAME"`));
  ws.close();
});

test('root page in a browser links the phone app to this relay', async () => {
  const res = await fetch(`${base}/`, { headers: { Accept: 'text/html', 'X-Forwarded-Proto': 'https', 'X-Forwarded-Host': 'my-relay.onrender.com' } });
  assert.equal(res.status, 200);
  const html = await res.text();
  assert.match(html, /href="vayu:\/\/relay\?url=https%3A%2F%2Fmy-relay\.onrender\.com"/);
  const json = await (await fetch(`${base}/`)).json();
  assert.equal(json.name, 'vayu-relay');
  const bad = await fetch(`${base}/`, { headers: { Accept: 'text/html', 'X-Forwarded-Host': 'evil"><script>' } });
  assert.equal(bad.status, 400);
});
