#!/usr/bin/env node
'use strict';
// Call a VAYU tool through the relay, like an AI would.
//   node scripts/call.js <mcp-link> <tool> ['{"json":"args"}']
//   node scripts/call.js <mcp-link> tools        # list tools
const [link, tool, raw] = process.argv.slice(2);
if (!link || !tool) {
  console.error('usage: call.js <mcp-link> <tool|tools> [json-args]');
  process.exit(2);
}

async function rpc(method, params) {
  const t0 = Date.now();
  const res = await fetch(link, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream' },
    body: JSON.stringify({ jsonrpc: '2.0', id: 1, method, params }),
  });
  const json = await res.json();
  return { json, ms: Date.now() - t0 };
}

(async () => {
  if (tool === 'tools') {
    const { json } = await rpc('tools/list', {});
    for (const t of json.result.tools) console.log(t.name);
    return;
  }
  const { json, ms } = await rpc('tools/call', { name: tool, arguments: raw ? JSON.parse(raw) : {} });
  if (json.error) { console.error('RPC error:', json.error); process.exit(1); }
  const r = json.result;
  let chars = 0;
  for (const c of r.content) {
    if (c.type === 'text') { console.log(c.text); chars += c.text.length; }
    else { console.log(`[${c.type} ${c.mimeType}, ${c.data.length} b64 chars]`); }
  }
  console.error(`-- ${r.isError ? 'ERROR' : 'ok'} · ${ms} ms · ${chars} chars (~${Math.ceil(chars / 4)} tokens)`);
  process.exit(r.isError ? 1 : 0);
})().catch((e) => { console.error(e.message); process.exit(1); });
