'use strict';
// The vayu tool (status, guide, modes) and live mode, with a fake phone that streams frames.
process.env.LIVE_IDLE_MS = '400';
const { test, before, after } = require('node:test');
const assert = require('node:assert');
const WebSocket = require('ws');
const { createServer, RELAY_TOOLS, SKILL } = require('../server');

const KEY = 'livekey_1234567890';
let server;
let base;

before(async () => {
  server = createServer();
  await new Promise((r) => server.listen(0, r));
  base = `http://127.0.0.1:${server.address().port}`;
});
after(() => new Promise((r) => server.close(r)));

async function rpc(body) {
  const res = await fetch(`${base}/mcp/${KEY}`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  return res.json();
}
const call = (name, args = {}) => rpc({ jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name, arguments: args } }).then((r) => r.result);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function frame(seq) {
  const head = Buffer.from(JSON.stringify({ seq, w: 540, h: 1170, sw: 1080, sh: 2340 }));
  const len = Buffer.alloc(4);
  len.writeUInt32BE(head.length);
  return Buffer.concat([Buffer.from('F'), len, head, Buffer.from(`JPEG${seq}`)]);
}

/** A phone that streams one frame on start and one after every call, like the app does. */
function fakePhone(opts = {}) {
  const live = 'live' in opts ? opts.live : true; // undefined = an app older than live mode
  const st = { seq: 0, on: false, liveMsgs: [] };
  return new Promise((resolve) => {
    const ws = new WebSocket(`${base.replace('http', 'ws')}/phone?key=${KEY}`);
    st.ws = ws;
    st.push = () => { if (st.on) ws.send(frame(++st.seq)); };
    ws.on('open', () => { ws.send(JSON.stringify({ type: 'hello', device: 'Fake A30', android: 30, app: '2.5.0', live })); resolve(st); });
    ws.on('message', (d) => {
      const m = JSON.parse(d.toString());
      if (m.type === 'live') { st.liveMsgs.push(m); st.on = m.on; if (m.on) setTimeout(st.push, 20); }
      if (m.type === 'call') {
        ws.send(JSON.stringify({ type: 'result', id: m.id, result: { content: [{ type: 'text', text: `did ${m.name}` }], isError: false } }));
        setTimeout(st.push, 30);
      }
    });
  });
}

test('the vayu tool is small, first, and answers while the phone is offline', async () => {
  assert.ok(JSON.stringify(RELAY_TOOLS).length <= 700);
  const r = await call('vayu');
  assert.equal(r.isError, false);
  assert.match(r.content[0].text, /OFFLINE/);
  assert.ok(r.content[0].text.includes(SKILL), 'status carries the full guide');
  const live = await call('vayu', { action: 'live' });
  assert.equal(live.isError, true);
});

test('guide is an MCP resource, a prompt, a public page, and named in the instructions', async () => {
  const init = await rpc({ jsonrpc: '2.0', id: 1, method: 'initialize', params: { protocolVersion: '2025-06-18' } });
  assert.match(init.result.instructions, /Call the vayu tool first/);
  assert.ok(init.result.capabilities.resources && init.result.capabilities.prompts);
  const list = await rpc({ jsonrpc: '2.0', id: 2, method: 'resources/list' });
  assert.equal(list.result.resources[0].uri, 'vayu://skill');
  const read = await rpc({ jsonrpc: '2.0', id: 3, method: 'resources/read', params: { uri: 'vayu://skill' } });
  assert.equal(read.result.contents[0].text, SKILL);
  const pr = await rpc({ jsonrpc: '2.0', id: 4, method: 'prompts/get', params: { name: 'vayu' } });
  assert.equal(pr.result.messages[0].content.text, SKILL);
  assert.equal(await (await fetch(`${base}/skill.md`)).text(), SKILL);
});

test('live mode: frames on switch, after each action, on demand; off again with text', async () => {
  const ph = await fakePhone();
  await sleep(30);
  const st = await call('vayu');
  assert.match(st.content[0].text, /ONLINE \(Fake A30, API 30, app 2\.5\.0/);
  assert.match(st.content[0].text, /Mode: text/);

  const on = await call('vayu', { action: 'live' });
  assert.equal(on.isError, false, JSON.stringify(on));
  assert.equal(ph.liveMsgs.at(-1).on, true);
  assert.equal(on.content[1].type, 'image');
  assert.equal(Buffer.from(on.content[1].data, 'base64').toString(), 'JPEG1');
  assert.match(on.content[2].text, /#1, 540x1170.*x 2\.00/);

  const tap = await call('tap', { id: 3 });
  assert.equal(tap.content[0].text, 'did tap');
  assert.equal(Buffer.from(tap.content[1].data, 'base64').toString(), 'JPEG2', 'the frame after the action');

  const read = await call('get_screen');
  assert.equal(read.content.length, 1, 'reads get no frame');
  await sleep(60);

  const fr = await call('vayu', { action: 'frame' });
  assert.equal(Buffer.from(fr.content[0].data, 'base64').toString(), 'JPEG3');
  const none = await call('vayu', { action: 'frame', after: 3, wait_ms: 100 });
  assert.equal(none.isError, true);
  assert.match(none.content[0].text, /did not change/);

  const jpg = await fetch(`${base}/live/${KEY}/frame.jpg`);
  assert.equal(jpg.headers.get('x-frame-seq'), '3');

  const off = await call('vayu', { action: 'text' });
  assert.match(off.content[0].text, /Mode: text/);
  assert.equal(ph.liveMsgs.at(-1).on, false);
  assert.equal((await call('tap', { id: 3 })).content.length, 1);
  ph.ws.close();
  await sleep(30);
});

test('live mode turns itself off when the AI goes quiet', async () => {
  const ph = await fakePhone();
  await sleep(30);
  await call('vayu', { action: 'live' });
  assert.equal(ph.on, true);
  await sleep(900);
  assert.equal(ph.on, false);
  ph.ws.close();
  await sleep(30);
});

test('paused stream says so instead of sending stale frames', async () => {
  const ph = await fakePhone();
  await sleep(30);
  await call('vayu', { action: 'live' });
  ph.ws.send(JSON.stringify({ type: 'live', state: 'paused', reason: 'the user is typing an OTP' }));
  ph.push = () => {};
  await sleep(30);
  const tap = await call('tap', { id: 1 });
  assert.match(tap.content.at(-1).text, /live paused: the user is typing an OTP/);
  ph.ws.close();
  await sleep(30);
});

test('viewer socket starts the stream, gets frames and can call tools', async () => {
  const ph = await fakePhone();
  await sleep(30);
  const v = new WebSocket(`${base.replace('http', 'ws')}/live/${KEY}`);
  const got = [];
  v.on('message', (d, bin) => got.push(bin ? d.toString() : JSON.parse(d.toString())));
  await new Promise((r) => v.on('open', r));
  await sleep(80);
  assert.equal(ph.on, true);
  assert.ok(got.some((m) => m.type === 'frame' && m.seq === 1));
  assert.ok(got.includes('JPEG1'));
  v.send(JSON.stringify({ type: 'call', id: 'a', name: 'tap', arguments: { id: 2 } }));
  await sleep(80);
  assert.ok(got.some((m) => m.type === 'result' && m.id === 'a' && m.result.content[0].text === 'did tap'));
  v.close();
  await sleep(50);
  assert.equal(ph.on, false, 'last viewer gone: stream stops');
  const page = await fetch(`${base}/live/${KEY}`);
  assert.match(await page.text(), /VAYU live/);
  ph.ws.close();
  await sleep(30);
});

test('an app older than live mode (no live flag) is told to update, not left waiting', async () => {
  const ph = await fakePhone({ live: undefined });
  await sleep(30);
  const st = await call('vayu');
  assert.match(st.content[0].text, /live: not available \(the VAYU app on the phone \(2\.5\.0\) is older than live mode/);
  const r = await call('vayu', { action: 'live' });
  assert.equal(r.isError, true);
  assert.match(r.content[0].text, /install the newer build/);
  assert.equal(ph.liveMsgs.length, 0, 'no stream asked of an app that cannot stream');
  ph.ws.close();
  await sleep(30);
});

test('phones without live support are told so', async () => {
  const ph = await fakePhone({ live: false });
  await sleep(30);
  const r = await call('vayu', { action: 'live' });
  assert.equal(r.isError, true);
  assert.match(r.content[0].text, /Android 11/);
  ph.ws.close();
  await sleep(30);
});
