'use strict';
const { test, before, after } = require('node:test');
const assert = require('node:assert');
const WebSocket = require('ws');
const { createServer, TOOLS } = require('../server');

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

test('tools/list works with the phone offline and has at most 15 tools', async () => {
  const r = await rpc({ jsonrpc: '2.0', id: 2, method: 'tools/list' });
  assert.equal(r.json.result.tools.length, TOOLS.length);
  assert.ok(TOOLS.length <= 15, `tool count ${TOOLS.length}`);
  for (const t of TOOLS) assert.equal(t.inputSchema.type, 'object', t.name);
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
