#!/usr/bin/env node
'use strict';
// Measures what the one-call buttons save an AI, on an emulator, through the relay. Emulator only: it adds a
// contact, starts a timer and switches DND and dark theme.
//   node scripts/measure.js <mcp-link> [task-filter]
// Each task runs twice: "primitive" (only taps, swipes, typing and screen reads, reading element
// ids from replies the way a model does) and "button" (the composite tools). For each run it prints
// calls (= model turns), reply characters (what the model has to read) and wall time, then a token
// model: every turn re-reads the context so far (schema + conversation + earlier replies).
const [link, only] = process.argv.slice(2);
if (!link) {
  console.error('usage: measure.js <mcp-link> [task-filter]');
  process.exit(2);
}

let log = null; // calls of the run in progress

async function rpc(method, params) {
  const res = await fetch(link, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream' },
    body: JSON.stringify({ jsonrpc: '2.0', id: 1, method, params }),
  });
  return res.json();
}

async function call(name, args = {}) {
  const t0 = Date.now();
  const j = await rpc('tools/call', { name, arguments: args });
  const ms = Date.now() - t0;
  const text = j.error ? `RPC error ${JSON.stringify(j.error)}` : j.result.content.filter((c) => c.type === 'text').map((c) => c.text).join('\n');
  const ok = !j.error && !j.result.isError;
  const argChars = JSON.stringify(args).length + name.length;
  if (log) log.push({ name, ok, ms, chars: text.length, argChars });
  if (log && !ok) console.log(`  ${name} failed: ${text.split('\n').slice(0, 3).join(' | ')}`);
  return { ok, text, ms };
}

/** Calls made to put the phone in a known state: not counted. */
async function quiet(name, args) {
  const saved = log;
  log = null;
  try { return await call(name, args); } finally { log = saved; }
}

const tasks = [];
const task = (name, setup, primitive, button) => tasks.push({ name, setup, primitive, button });

const idOf = (text, re) => {
  for (const line of text.split('\n')) {
    const m = /^\s*\[(\d+)\]/.exec(line);
    if (m && re.test(line)) return Number(m[1]);
  }
  return null;
};

// ---------------------------------------------------------------- tasks
task('Turn on Do Not Disturb',
  async () => { await quiet('device', { action: 'toggle', name: 'dnd', value: 'off' }); await quiet('press_key', { key: 'home' }); },
  async () => {
    let s = await call('swipe', { x1: 540, y1: 2, x2: 540, y2: 1300 });
    let id = idOf(s.text, /do not disturb/i);
    if (id == null) { s = await call('get_screen'); id = idOf(s.text, /do not disturb/i); }
    if (id == null) return false;
    await call('tap', { id });
    await call('press_key', { key: 'back' });
    return /already on/i.test((await quiet('device', { action: 'toggle', name: 'dnd', value: 'on' })).text);
  },
  async () => (await call('device', { action: 'toggle', name: 'dnd', value: 'on' })).ok);

task('Set a 90 second timer',
  async () => { await quiet('apps', { action: 'force_stop', name: 'Clock' }); await quiet('press_key', { key: 'home' }); },
  async () => {
    await call('open_app', { name: 'Clock' });
    const t = await call('tap', { text: 'Timer' });
    if (!t.ok) return false;
    for (const d of ['1', '3', '0']) await call('tap', { text: d, exact: true });
    const s = await call('tap', { text: 'Start' });
    return s.ok && /pause|stop|delete|reset|0?1:[23]\d/i.test(s.text);
  },
  async () => (await call('device', { action: 'timer', value: '90s' })).ok);

task('Search the web',
  async () => { await quiet('press_key', { key: 'home' }); },
  async () => {
    // The emulator's only browser is the WebView shell: a bare URL bar, so the model types a search URL.
    const o = await call('open_app', { name: 'WebView Browser Tester' });
    let id = idOf(o.text, /input|http|url/i);
    if (id == null) { const s = await call('get_screen'); id = idOf(s.text, /input|http|url/i); }
    if (id == null) return false;
    await call('tap', { id });
    await call('type_text', { text: 'https://www.google.com/search?q=weather+in+Paris' });
    const k = await call('press_key', { key: 'enter' });
    return k.ok;
  },
  async () => (await call('open_link', { search: 'weather in Paris' })).ok);

task('Read the notifications',
  async () => { await quiet('press_key', { key: 'home' }); },
  async () => {
    const s = await call('swipe', { x1: 540, y1: 2, x2: 540, y2: 1300 });
    // A model reads the shade; the swipe reply only lists what changed, so it asks for the full screen.
    await call('get_screen');
    await call('press_key', { key: 'back' });
    return s.ok;
  },
  async () => (await call('notifications', { action: 'list' })).ok);

task('Turn on dark theme',
  async () => { await quiet('device', { action: 'toggle', name: 'dark_mode', value: 'off' }); await quiet('press_key', { key: 'home' }); },
  async () => {
    await call('open_app', { name: 'Settings' });
    const d = await call('tap', { text: 'Display' });
    if (!d.ok) return false;
    const t = await call('tap', { text: 'Dark theme' });
    await call('press_key', { key: 'home' });
    return t.ok && /already on/i.test((await quiet('device', { action: 'toggle', name: 'dark_mode', value: 'on' })).text);
  },
  async () => (await call('device', { action: 'toggle', name: 'dark_mode', value: 'on' })).ok);

// Each run saves its own name, so the check cannot pass on the other run's contact.
const contact = (last) => [
  ['tap', { text: 'First name' }], ['type_text', { text: 'Measure' }],
  ['tap', { text: 'Last name' }], ['type_text', { text: last }],
  ['tap', { text: 'Phone' }], ['type_text', { text: '5550100' }],
];
// Checked afterwards, outside the count: the contact list (or its last opened card) shows the name.
const saved = async (name) => {
  await quiet('open_app', { name: 'Contacts' });
  const r = await quiet('wait_for', { text: name, timeout_ms: 15000 });
  await quiet('press_key', { key: 'home' });
  return r.ok;
};
task('Add a contact',
  async () => {
    await quiet('press_key', { key: 'home' });
    // Get past the first-run account dialog so both runs see the same form, then start from the list.
    await quiet('open_app', { name: 'Contacts' });
    const t = await quiet('tap', { text: 'Create new contact' });
    if (/CANCEL/.test(t.text)) await quiet('tap', { text: 'CANCEL' });
    await quiet('press_key', { key: 'back', times: 3 });
    await quiet('apps', { action: 'force_stop', name: 'Contacts' });
    await quiet('press_key', { key: 'home' });
  },
  async () => {
    await call('open_app', { name: 'Contacts' });
    await call('tap', { text: 'Create new contact' });
    for (const [n, a] of contact('Primitive')) if (!(await call(n, a)).ok) return false;
    const s = await call('tap', { text: 'Save' });
    await call('press_key', { key: 'home' });
    return s.ok && saved('Measure Primitive');
  },
  async () => {
    const steps = [['open_app', { name: 'Contacts' }], ['tap', { text: 'Create new contact' }], ...contact('Button'), ['tap', { text: 'Save' }], ['press_key', { key: 'home' }]]
      .map(([tool, args]) => ({ tool, args }));
    const r = await call('run_steps', { steps });
    return r.ok && saved('Measure Button');
  });

// ---------------------------------------------------------------- token model
// Every turn the model re-reads the context so far: tool schemas, a short system prompt and
// request, then each earlier call and reply. ~3.6 characters per token for this JSON/English mix.
// Cost is in input-token equivalents: output tokens cost 5x input; with prompt caching a cached
// prefix costs 0.1x and newly written context 1.25x (Anthropic's published multipliers).
const CPT = 3.6;
const TURN_OUT = 60; // tokens a model writes per tool call: the call JSON plus a short thought
function model(calls, schemaChars) {
  const base = schemaChars / CPT + 1500;
  let ctx = base; let input = 0; let output = 0;
  let cached = 1.25 * base; // first turn writes the whole prefix to the cache
  for (const c of calls) {
    input += ctx;
    const out = TURN_OUT + c.argChars / CPT;
    output += out;
    const grown = out + c.chars / CPT;
    cached += 0.1 * ctx + 1.25 * grown; // next turn: prefix read from cache, new tail written
    ctx += grown;
  }
  input += ctx; // the final answer turn
  cached += 0.1 * ctx;
  output += 40;
  return { input: Math.round(input), output: Math.round(output), cost: Math.round(input + 5 * output), cachedCost: Math.round(cached + 5 * output) };
}

(async () => {
  const full = (await rpc('tools/list', {})).result.tools;
  const schemaChars = JSON.stringify(full).length;
  const core = await fetch(link + (link.includes('?') ? '&' : '?') + 'tools=core', {
    method: 'POST', headers: { 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream' },
    body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/list', params: {} }),
  }).then((r) => r.json());
  const coreChars = JSON.stringify(core.result.tools).length;
  console.log(`schema: full ${full.length} tools ${schemaChars} chars (~${Math.round(schemaChars / CPT)} tok), core ${core.result.tools.length} tools ${coreChars} chars (~${Math.round(coreChars / CPT)} tok)`);
  const rows = [];
  for (const t of tasks) {
    if (only && !t.name.toLowerCase().includes(only.toLowerCase())) continue;
    const res = {};
    for (const kind of ['primitive', 'button']) {
      await t.setup();
      log = [];
      const t0 = Date.now();
      let ok = false;
      try { ok = await t[kind](); } catch (e) { console.log(`  ${kind} threw ${e.message}`); }
      const ms = Date.now() - t0;
      const calls = log; log = null;
      const chars = calls.reduce((a, c) => a + c.chars, 0);
      const m = model(calls, schemaChars);
      res[kind] = { ok, calls: calls.length, chars, ms, ...m };
      console.log(`${t.name.padEnd(26)} ${kind.padEnd(9)} ${ok ? 'ok  ' : 'FAIL'} calls ${String(calls.length).padStart(2)}  reply ${String(chars).padStart(5)}ch  ${String(ms).padStart(6)}ms  model in ${m.input} out ${m.output} cost ${m.cost} cached ${m.cachedCost}  [${calls.map((c) => c.name).join(' ')}]`);
    }
    rows.push({ name: t.name, ...res });
  }
  const sum = (k, f) => rows.reduce((a, r) => a + r[k][f], 0);
  if (rows.length) {
    console.log('\ntotals          primitive    button   saved');
    for (const f of ['calls', 'chars', 'ms', 'input', 'output', 'cost', 'cachedCost']) {
      const p = sum('primitive', f); const b = sum('button', f);
      console.log(`${f.padEnd(14)} ${String(p).padStart(10)} ${String(b).padStart(9)}   ${Math.round(100 * (1 - b / p))}%`);
    }
  }
  await quiet('device', { action: 'toggle', name: 'dnd', value: 'off' });
  await quiet('device', { action: 'toggle', name: 'dark_mode', value: 'off' });
  await quiet('press_key', { key: 'home' });
})();
