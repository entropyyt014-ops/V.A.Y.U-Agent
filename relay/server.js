'use strict';
// VAYU relay: a public MCP endpoint (Streamable HTTP, JSON responses) for cloud AIs,
// bridged to the phone over an outbound WebSocket. All tool logic lives on the phone.
//
//   AI  --POST /mcp/<key>-->  relay  --ws {type:"call"}-->  phone
//   AI  <--JSON-RPC result--  relay  <--ws {type:"result"}-- phone

const http = require('http');
const path = require('path');
const fs = require('fs');
const os = require('os');
const crypto = require('crypto');
const { WebSocketServer } = require('ws');

const TOOLS = JSON.parse(fs.readFileSync(path.join(__dirname, 'shared', 'tools.json'), 'utf8'));
const VERSION = require('./package.json').version;
const SUPPORTED_PROTOCOLS = ['2025-06-18', '2025-03-26', '2024-11-05'];
const MAX_BODY = 24 * 1024 * 1024; // room for small base64 files in file/send
const FILES_DIR = process.env.FILES_DIR || path.join(os.tmpdir(), 'vayu-files');
const FILE_TTL_MS = Number(process.env.FILE_TTL_MS || 60 * 60 * 1000);
const MAX_FILE = Number(process.env.MAX_FILE_MB || 500) * 1024 * 1024;
const MAX_STORE = Number(process.env.MAX_STORE_MB || 1500) * 1024 * 1024;
const CALL_TIMEOUT_MS = Number(process.env.CALL_TIMEOUT_MS || 120000);

const INSTRUCTIONS = [
  'You control a real Android phone through VAYU.',
  'Start with get_screen (or open_app). Elements are lines like `[12] button "Post"`; act on them by id.',
  'Every action returns only what changed on screen, so do not call get_screen after each action.',
  'Prefer one-call buttons over tap-by-tap navigation: set_value (switches, sliders, dropdowns), device (toggles, volume, brightness, alarms, unlock),',
  'open_link settings=<page>, apps, notifications, message, call, file share.',
  'Batch known steps with run_steps; save flows you repeat as a routine and run them in one call.',
  'Use screenshot only when the text is not enough. Use ask_user for OTPs, CAPTCHAs, payments or anything the human must do.',
  'If a call says the user took control or stopped you, stop and wait for the user.',
].join(' ');

// Hidden old names still accepted (clients with a cached tool list, saved routines).
const ALIASES = new Set(['tap_text', 'list_apps']);
// ?tools=core: the smallest set that can still do everything by hand (for small-context models).
const CORE = new Set(['get_screen', 'screenshot', 'tap', 'long_press', 'swipe', 'type_text', 'set_value', 'press_key',
  'wait_for', 'open_app', 'open_link', 'device', 'run_steps', 'ask_user', 'file']);
const CORE_TOOLS = TOOLS.filter((t) => CORE.has(t.name));

/** Long-running buttons get more time than the default. */
function timeoutFor(name, args) {
  const a = args || {};
  if (name === 'ask_user') return Math.max(CALL_TIMEOUT_MS, (a.timeout_s || 300) * 1000 + 15000);
  if (name === 'run_steps' || name === 'routine') return Math.max(CALL_TIMEOUT_MS, 300000);
  if (name === 'file') return Math.max(CALL_TIMEOUT_MS, 900000); // big videos on mobile data
  if (name === 'apps' && a.action === 'install') return Math.max(CALL_TIMEOUT_MS, 600000);
  if (name === 'wait_for') return Math.max(CALL_TIMEOUT_MS, (a.timeout_ms || a.ms || 0) + 30000);
  return CALL_TIMEOUT_MS;
}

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

// ---------------------------------------------------------------- file store
// Files pass through the relay so big videos never go through the AI's context:
//   AI/shell --PUT /files/<key>?name=x--> relay --url--> phone downloads it
//   phone --PUT--> relay --url--> AI downloads it
// Stored on local disk for FILE_TTL_MS, only for keys whose phone is connected.

function keyDir(key) { return path.join(FILES_DIR, crypto.createHash('sha256').update(key).digest('hex').slice(0, 24)); }
function safeName(n) {
  const base = String(n || 'file').split(/[\\/]/).pop().replace(/[^\w.\- ()]+/g, '_').trim().slice(0, 120);
  return base && base !== '.' && base !== '..' ? base : 'file';
}
function baseUrl(req) {
  const proto = (req.headers['x-forwarded-proto'] || '').split(',')[0].trim() || 'http';
  return `${proto}://${req.headers['x-forwarded-host'] || req.headers.host}`;
}
function storeSize() {
  let total = 0;
  for (const d of safeReaddir(FILES_DIR)) {
    for (const f of safeReaddir(path.join(FILES_DIR, d))) {
      try { total += fs.statSync(path.join(FILES_DIR, d, f)).size; } catch (_) { /* gone */ }
    }
  }
  return total;
}
function safeReaddir(d) { try { return fs.readdirSync(d); } catch (_) { return []; } }
function sweepFiles(now = Date.now()) {
  for (const d of safeReaddir(FILES_DIR)) {
    const dir = path.join(FILES_DIR, d);
    for (const f of safeReaddir(dir)) {
      const p = path.join(dir, f);
      try { if (now - fs.statSync(p).mtimeMs > FILE_TTL_MS) fs.unlinkSync(p); } catch (_) { /* gone */ }
    }
  }
}

/** Saves a stream or buffer; resolves {id, name, size, path}. */
function saveFile(key, name, source) {
  return new Promise((resolve, reject) => {
    const dir = keyDir(key);
    fs.mkdirSync(dir, { recursive: true });
    const id = crypto.randomBytes(9).toString('base64url');
    const clean = safeName(name);
    const file = path.join(dir, `${id}__${clean}`);
    if (Buffer.isBuffer(source)) {
      if (source.length > MAX_FILE) return reject(new Error('file too large'));
      fs.writeFile(file, source, (e) => (e ? reject(e) : resolve({ id, name: clean, size: source.length, path: `/files/${key}/${id}/${encodeURIComponent(clean)}` })));
      return;
    }
    let size = 0;
    const out = fs.createWriteStream(file);
    source.on('data', (c) => {
      size += c.length;
      if (size > MAX_FILE) { source.destroy(); out.destroy(); fs.unlink(file, () => {}); reject(new Error('file too large')); }
    });
    source.on('error', (e) => { out.destroy(); fs.unlink(file, () => {}); reject(e); });
    out.on('error', reject);
    out.on('finish', () => resolve({ id, name: clean, size, path: `/files/${key}/${id}/${encodeURIComponent(clean)}` }));
    source.pipe(out);
  });
}

const MIME = {
  '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.png': 'image/png', '.gif': 'image/gif', '.webp': 'image/webp',
  '.mp4': 'video/mp4', '.mov': 'video/quicktime', '.webm': 'video/webm', '.3gp': 'video/3gpp', '.mkv': 'video/x-matroska',
  '.mp3': 'audio/mpeg', '.m4a': 'audio/mp4', '.ogg': 'audio/ogg', '.wav': 'audio/wav', '.opus': 'audio/ogg',
  '.pdf': 'application/pdf', '.txt': 'text/plain; charset=utf-8', '.json': 'application/json', '.zip': 'application/zip',
  '.apk': 'application/vnd.android.package-archive', '.csv': 'text/csv', '.html': 'text/html',
};

async function onFiles(req, res, url) {
  // PUT|POST /files/<key>?name=x  -> upload ;  GET /files/<key>/<id>/<name> -> download
  const parts = url.pathname.split('/').filter(Boolean); // ['files', key, id?, name?]
  const key = parts[1];
  if (!key || !/^[A-Za-z0-9_-]{8,128}$/.test(key)) return sendJson(res, 404, { error: 'not found' });
  if ((req.method === 'PUT' || req.method === 'POST') && parts.length === 2) {
    if (!phones.has(key)) return sendJson(res, 403, { error: 'phone offline: uploads are accepted only while this phone is connected' });
    const len = Number(req.headers['content-length'] || 0);
    if (len > MAX_FILE) return sendJson(res, 413, { error: `max ${MAX_FILE >> 20} MB` });
    sweepFiles();
    if (storeSize() + len > MAX_STORE) return sendJson(res, 507, { error: 'relay storage full, try again later' });
    try {
      const f = await saveFile(key, url.searchParams.get('name') || 'file', req);
      log('file in', key.slice(0, 4) + '…', f.name, f.size);
      return sendJson(res, 200, { url: baseUrl(req) + f.path, name: f.name, size: f.size, expires_in_s: FILE_TTL_MS / 1000 });
    } catch (e) {
      return sendJson(res, e.message === 'file too large' ? 413 : 500, { error: e.message });
    }
  }
  if ((req.method === 'GET' || req.method === 'HEAD') && parts.length === 4) {
    const id = parts[2];
    if (!/^[A-Za-z0-9_-]{6,32}$/.test(id)) return sendJson(res, 404, { error: 'not found' });
    const dir = keyDir(key);
    const hit = safeReaddir(dir).find((f) => f.startsWith(id + '__'));
    if (!hit) return sendJson(res, 404, { error: 'expired or not found' });
    const file = path.join(dir, hit);
    const st = fs.statSync(file);
    if (Date.now() - st.mtimeMs > FILE_TTL_MS) { fs.unlink(file, () => {}); return sendJson(res, 404, { error: 'expired' }); }
    const name = hit.slice(id.length + 2);
    res.writeHead(200, {
      'Content-Type': MIME[path.extname(name).toLowerCase()] || 'application/octet-stream',
      'Content-Length': st.size,
      'Content-Disposition': `attachment; filename="${name.replace(/"/g, '')}"`,
      'Access-Control-Allow-Origin': '*',
    });
    if (req.method === 'HEAD') return res.end();
    return fs.createReadStream(file).pipe(res);
  }
  return sendJson(res, 405, { error: 'use PUT /files/<key>?name=NAME to upload, GET the returned url to download' });
}

function callPhone(key, name, args) {
  const phone = phones.get(key);
  if (!phone) {
    return Promise.resolve(textResult(
      'Phone offline. Ask the user to open the VAYU app on the phone and check it shows Online.', true));
  }
  const id = String(++callSeq);
  const timeoutMs = timeoutFor(name, args);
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

async function handleRpc(key, msg, sessionCreated, base, tier) {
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
        instructions: INSTRUCTIONS + ` Files: to send a local file to the phone, run curl -sT FILE "${base}/files/${key}?name=NAME" and pass the returned url to file action=send.`,
      });
    }
    case 'ping':
      return isNotification ? null : rpcResult(msg.id, {});
    case 'tools/list':
      return rpcResult(msg.id, { tools: tier === 'core' ? CORE_TOOLS : TOOLS });
    case 'tools/call': {
      const name = p.name;
      if (!TOOLS.some((t) => t.name === name) && !ALIASES.has(name)) return rpcError(msg.id, -32602, `Unknown tool: ${name}`);
      let args = p.arguments || {};
      // Inline base64 file: park it on the relay so the phone downloads it like any url.
      if (name === 'file' && args.action === 'send' && typeof args.data === 'string' && args.data) {
        if (!phones.has(key)) return rpcResult(msg.id, textResult('Phone offline. Ask the user to open the VAYU app on the phone and check it shows Online.', true));
        let f;
        try { f = await saveFile(key, args.name || 'file', Buffer.from(args.data, 'base64')); } catch (e) {
          return rpcResult(msg.id, textResult('Could not store the file on the relay: ' + e.message, true));
        }
        args = { ...args, data: undefined, url: f.path };
      }
      const result = await callPhone(key, name, args);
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

/** Opened in the phone's browser after deploying: one tap hands this relay's address to the VAYU app. */
function sendConnectPage(req, res) {
  const host = String(req.headers['x-forwarded-host'] || req.headers.host || '').split(',')[0].trim();
  if (!/^[A-Za-z0-9.-]+(:\d+)?$/.test(host)) return sendJson(res, 400, { error: 'bad host' });
  const proto = String(req.headers['x-forwarded-proto'] || 'http').split(',')[0].trim() === 'https' ? 'https' : 'http';
  const origin = `${proto}://${host}`;
  const link = `vayu://relay?url=${encodeURIComponent(origin)}`;
  const html = `<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>VAYU relay</title>
<style>body{margin:0;min-height:100vh;display:grid;place-items:center;background:#0d1024;color:#eef1ff;font:16px/1.5 system-ui,sans-serif}
main{max-width:22rem;padding:2rem}h1{font-weight:300;font-size:1.8rem;margin:0 0 .5rem}p{color:#a9b0d6}
a.go{display:block;margin:1.5rem 0 1rem;padding:1rem;border-radius:1rem;background:#5be3ff;color:#0d1024;text-align:center;font-weight:600;text-decoration:none}
code{word-break:break-all;color:#eef1ff}</style></head><body><main>
<h1>Your relay is live.</h1><p>Open this page on the phone that has VAYU installed, then tap the button.</p>
<a class="go" href="${link}">Connect VAYU to this relay</a>
<p>Button does nothing? Copy this address and open VAYU: it picks it up from the clipboard.</p><p><code>${origin}</code></p>
</main></body></html>`;
  res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(html);
}

async function onHttp(req, res) {
  const url = new URL(req.url, 'http://relay');
  if (req.method === 'OPTIONS') {
    res.writeHead(204, {
      'Access-Control-Allow-Origin': '*',
      'Access-Control-Allow-Methods': 'GET, POST, PUT, DELETE, OPTIONS',
      'Access-Control-Allow-Headers': 'Content-Type, Authorization, Mcp-Session-Id, Mcp-Protocol-Version',
    });
    return res.end();
  }
  if (url.pathname === '/' && /text\/html/.test(req.headers.accept || '')) return sendConnectPage(req, res);
  if (url.pathname === '/' || url.pathname === '/health') {
    return sendJson(res, 200, { ok: true, name: 'vayu-relay', version: VERSION, phones: phones.size });
  }
  if (url.pathname.startsWith('/status/')) {
    const key = url.pathname.slice('/status/'.length);
    const p = phones.get(key);
    return sendJson(res, 200, { online: !!p, device: p ? p.device : null, since: p ? p.since : null });
  }
  if (url.pathname.startsWith('/files/')) return onFiles(req, res, url);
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
  const tier = url.searchParams.get('tools');
  let newSession = null;
  const created = () => { newSession = 'vayu-' + Math.random().toString(36).slice(2); };
  const headers = () => (newSession ? { 'Mcp-Session-Id': newSession } : {});

  if (Array.isArray(body)) {
    const out = (await Promise.all(body.map((m) => handleRpc(key, m, created, baseUrl(req), tier)))).filter(Boolean);
    if (!out.length) { res.writeHead(202, headers()); return res.end(); }
    return sendJson(res, 200, out, headers());
  }
  const out = await handleRpc(key, body, created, baseUrl(req), tier);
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
  const sweep = setInterval(() => sweepFiles(), 10 * 60 * 1000);
  server.on('close', () => { clearInterval(beat); clearInterval(sweep); });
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

module.exports = { createServer, phones, TOOLS, CORE_TOOLS, FILES_DIR, timeoutFor };
