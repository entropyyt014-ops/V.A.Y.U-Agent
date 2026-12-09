'use strict';
// VAYU relay: a public MCP endpoint (Streamable HTTP, JSON responses) for cloud AIs,
// bridged to the phone over an outbound WebSocket. All tool logic lives on the phone.
//
//   AI  --POST /mcp/<key>-->  relay  --ws {type:"call"}-->  phone
//   AI  <--JSON-RPC result--  relay  <--ws {type:"result"}-- phone

const http = require('http');
const path = require('path');
const fs = require('fs');
const { WebSocketServer } = require('ws');

const TOOLS = JSON.parse(fs.readFileSync(path.join(__dirname, 'shared', 'tools.json'), 'utf8'));
const VERSION = require('./package.json').version;
const SUPPORTED_PROTOCOLS = ['2025-06-18', '2025-03-26', '2024-11-05'];
const MAX_BODY = 1024 * 1024;
const CALL_TIMEOUT_MS = Number(process.env.CALL_TIMEOUT_MS || 120000);

const INSTRUCTIONS = [
  'You control a real Android phone through VAYU.',
  'Start with get_screen (or open_app). Elements are lines like `[12] button "Post"`; act on them by id.',
  'Every action already returns only what changed on screen, so do not call get_screen after each action.',
  'Batch known steps with run_steps. Use ask_user for OTPs, CAPTCHAs, payments or anything the human must do.',
  'If a call says the user took control or stopped you, stop and wait for the user.',
].join(' ');

/** key -> { ws, device, since, pending: Map<id, {resolve, timer}> } */
const phones = new Map();
let callSeq = 0;

function log(...a) { console.log(new Date().toISOString(), ...a); }

function sendJson(res, status, obj, extraHeaders = {}) {
  const body = obj === undefined ? '' : JSON.stringify(obj);
  res.writeHead(status, {
    'Content-Type': 'application/json',
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Expose-Headers': 'Mcp-Session-Id',
    ...extraHeaders,
  });
  res.end(body);
}

function rpcResult(id, result) { return { jsonrpc: '2.0', id, result }; }
function rpcError(id, code, message) { return { jsonrpc: '2.0', id: id ?? null, error: { code, message } }; }
function textResult(text, isError = false) { return { content: [{ type: 'text', text }], isError }; }

function readBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (c) => {
      size += c.length;
      if (size > MAX_BODY) { reject(new Error('body too large')); req.destroy(); return; }
      chunks.push(c);
    });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

function callPhone(key, name, args) {
  const phone = phones.get(key);
  if (!phone) {
    return Promise.resolve(textResult(
      'Phone offline. Ask the user to open the VAYU app on the phone and check it shows Online.', true));
  }
  const id = String(++callSeq);
  let timeoutMs = CALL_TIMEOUT_MS;
  if (name === 'ask_user') timeoutMs = Math.max(timeoutMs, ((args && args.timeout_s) || 300) * 1000 + 15000);
  if (name === 'run_steps') timeoutMs = Math.max(timeoutMs, 300000);
  return new Promise((resolve) => {
    const timer = setTimeout(() => {
      phone.pending.delete(id);
      resolve(textResult(`Phone did not answer within ${Math.round(timeoutMs / 1000)}s.`, true));
    }, timeoutMs);
    phone.pending.set(id, { resolve, timer });
    try {
      phone.ws.send(JSON.stringify({ type: 'call', id, name, arguments: args || {} }));
    } catch (e) {
      clearTimeout(timer);
      phone.pending.delete(id);
      resolve(textResult('Phone connection broke: ' + e.message, true));
    }
  });
}

async function handleRpc(key, msg, sessionCreated) {
  if (!msg || msg.jsonrpc !== '2.0' || typeof msg.method !== 'string') {
    return rpcError(msg && msg.id, -32600, 'Invalid Request');
  }
  const isNotification = msg.id === undefined || msg.id === null;
  const p = msg.params || {};
  switch (msg.method) {
    case 'initialize': {
      sessionCreated();
      const want = p.protocolVersion;
      const protocolVersion = SUPPORTED_PROTOCOLS.includes(want) ? want : SUPPORTED_PROTOCOLS[0];
      return rpcResult(msg.id, {
        protocolVersion,
        capabilities: { tools: { listChanged: false } },
        serverInfo: { name: 'vayu', title: 'VAYU phone agent', version: VERSION },
        instructions: INSTRUCTIONS,
      });
    }
    case 'ping':
      return isNotification ? null : rpcResult(msg.id, {});
    case 'tools/list':
      return rpcResult(msg.id, { tools: TOOLS });
    case 'tools/call': {
      const name = p.name;
      if (!TOOLS.some((t) => t.name === name)) return rpcError(msg.id, -32602, `Unknown tool: ${name}`);
      const result = await callPhone(key, name, p.arguments || {});
      return rpcResult(msg.id, result);
    }
    case 'resources/list': return rpcResult(msg.id, { resources: [] });
    case 'prompts/list': return rpcResult(msg.id, { prompts: [] });
    default:
      if (msg.method.startsWith('notifications/') || isNotification) return null;
      return rpcError(msg.id, -32601, `Method not found: ${msg.method}`);
  }
}

function keyFromRequest(req, url) {
  const m = url.pathname.match(/^\/mcp\/([A-Za-z0-9_-]{8,128})\/?$/);
  if (m) return m[1];
  if (url.pathname === '/mcp' || url.pathname === '/mcp/') {
    const auth = req.headers.authorization || '';
    const b = auth.match(/^Bearer\s+([A-Za-z0-9_-]{8,128})$/i);
    if (b) return b[1];
    const q = url.searchParams.get('key');
    if (q && /^[A-Za-z0-9_-]{8,128}$/.test(q)) return q;
  }
  return null;
}

async function onHttp(req, res) {
  const url = new URL(req.url, 'http://relay');
  if (req.method === 'OPTIONS') {
    res.writeHead(204, {
      'Access-Control-Allow-Origin': '*',
      'Access-Control-Allow-Methods': 'GET, POST, DELETE, OPTIONS',
      'Access-Control-Allow-Headers': 'Content-Type, Authorization, Mcp-Session-Id, Mcp-Protocol-Version',
    });
    return res.end();
  }
  if (url.pathname === '/' || url.pathname === '/health') {
    return sendJson(res, 200, { ok: true, name: 'vayu-relay', version: VERSION, phones: phones.size });
  }
  if (url.pathname.startsWith('/status/')) {
    const key = url.pathname.slice('/status/'.length);
    const p = phones.get(key);
    return sendJson(res, 200, { online: !!p, device: p ? p.device : null, since: p ? p.since : null });
  }
  if (!url.pathname.startsWith('/mcp')) return sendJson(res, 404, { error: 'not found' });

  const key = keyFromRequest(req, url);
  if (!key) return sendJson(res, 401, rpcError(null, -32001, 'Missing device key. Use the link shown in the VAYU app.'));

  if (req.method === 'GET') {
    // No server-initiated stream: allowed by the Streamable HTTP spec.
    return sendJson(res, 405, { error: 'SSE stream not offered; POST JSON-RPC instead.' }, { Allow: 'POST' });
  }
  if (req.method === 'DELETE') return sendJson(res, 200, {});
  if (req.method !== 'POST') return sendJson(res, 405, { error: 'method not allowed' }, { Allow: 'POST' });

  let body;
  try {
    body = JSON.parse(await readBody(req));
  } catch (e) {
    return sendJson(res, 400, rpcError(null, -32700, 'Parse error'));
  }
  let newSession = null;
  const created = () => { newSession = 'vayu-' + Math.random().toString(36).slice(2); };
  const headers = () => (newSession ? { 'Mcp-Session-Id': newSession } : {});

  if (Array.isArray(body)) {
    const out = (await Promise.all(body.map((m) => handleRpc(key, m, created)))).filter(Boolean);
    if (!out.length) { res.writeHead(202, headers()); return res.end(); }
    return sendJson(res, 200, out, headers());
  }
  const out = await handleRpc(key, body, created);
  if (!out) { res.writeHead(202, headers()); return res.end(); }
  return sendJson(res, 200, out, headers());
}

function createServer() {
  const server = http.createServer((req, res) => {
    onHttp(req, res).catch((e) => {
      log('http error', e);
      if (!res.headersSent) sendJson(res, 500, rpcError(null, -32603, 'Internal error'));
    });
  });
  // Long tool calls (ask_user) must not be cut by Node's default timeouts.
  server.requestTimeout = 0;
  server.headersTimeout = 60000;

  const wss = new WebSocketServer({ noServer: true, maxPayload: 16 * 1024 * 1024 });
  server.on('upgrade', (req, socket, head) => {
    const url = new URL(req.url, 'http://relay');
    const key = url.searchParams.get('key');
    if (url.pathname !== '/phone' || !key || !/^[A-Za-z0-9_-]{8,128}$/.test(key)) {
      socket.write('HTTP/1.1 400 Bad Request\r\n\r\n');
      return socket.destroy();
    }
    wss.handleUpgrade(req, socket, head, (ws) => attachPhone(key, ws));
  });

  const beat = setInterval(() => {
    for (const ws of wss.clients) {
      if (ws.isAlive === false) { ws.terminate(); continue; }
      ws.isAlive = false;
      try { ws.ping(); } catch (_) { /* ignore */ }
    }
  }, 25000);
  server.on('close', () => clearInterval(beat));
  return server;
}

function attachPhone(key, ws) {
  const old = phones.get(key);
  if (old) { try { old.ws.close(4000, 'replaced'); } catch (_) { /* ignore */ } }
  const phone = { ws, device: null, since: Date.now(), pending: new Map() };
  phones.set(key, phone);
  ws.isAlive = true;
  ws.on('pong', () => { ws.isAlive = true; });
  log('phone connected', key.slice(0, 4) + '…');

  ws.on('message', (data) => {
    ws.isAlive = true;
    let m;
    try { m = JSON.parse(data.toString()); } catch (_) { return; }
    if (m.type === 'hello') { phone.device = m.device || null; return; }
    if (m.type === 'ping') { ws.send(JSON.stringify({ type: 'pong' })); return; }
    if (m.type === 'result' && m.id) {
      const p = phone.pending.get(String(m.id));
      if (!p) return;
      clearTimeout(p.timer);
      phone.pending.delete(String(m.id));
      p.resolve(m.result || textResult('Empty result from phone', true));
    }
  });
  ws.on('close', () => {
    if (phones.get(key) === phone) phones.delete(key);
    for (const p of phone.pending.values()) {
      clearTimeout(p.timer);
      p.resolve(textResult('Phone disconnected during the call.', true));
    }
    phone.pending.clear();
    log('phone disconnected', key.slice(0, 4) + '…');
  });
  ws.on('error', () => {});
}

if (require.main === module) {
  const port = Number(process.env.PORT || 10000);
  createServer().listen(port, () => log(`vayu-relay ${VERSION} on :${port}`));
}

module.exports = { createServer, phones, TOOLS };
