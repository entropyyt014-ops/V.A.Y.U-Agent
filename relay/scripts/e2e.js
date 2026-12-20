#!/usr/bin/env node
'use strict';
// End-to-end check of the VAYU tools on a live phone (an emulator), through the relay, the way an AI calls them.
//   VAYU_E2E_CALLS=1 node scripts/e2e.js <mcp-link> [name-filter]   (VAYU_E2E_CALLS=1 only on an emulator:
//   it sends an SMS and places a call to 5551234)
// Prints one line per check (PASS/FAIL, ms, reply size) and a summary. The emulator needs the
// stock AOSP apps (Settings, Contacts, Messaging, Dialer, Clock). Checks run in order and some
// depend on the screen the previous one left behind.
const [link, only] = process.argv.slice(2);
if (!link) {
  console.error('usage: e2e.js <mcp-link> [name-filter]');
  process.exit(2);
}

async function call(name, args = {}) {
  const t0 = Date.now();
  const res = await fetch(link, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream' },
    body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name, arguments: args } }),
  });
  const j = await res.json();
  const ms = Date.now() - t0;
  if (j.error) return { ok: false, text: `RPC error ${JSON.stringify(j.error)}`, ms, chars: 0 };
  const text = j.result.content.filter((c) => c.type === 'text').map((c) => c.text).join('\n');
  const image = j.result.content.find((c) => c.type === 'image');
  return { ok: !j.result.isError, text, ms, chars: text.length, image };
}

const checks = [];
const check = (name, fn) => checks.push({ name, fn });
const has = (r, re) => r.ok && re.test(r.text);
/** Id of the first element line matching [re] in a screen text. */
const idOf = (text, re) => {
  for (const line of text.split('\n')) {
    const m = /^\[(\d+)\]/.exec(line);
    if (m && re.test(line)) return Number(m[1]);
  }
  return null;
};

// ---------------------------------------------------------------- reading
check('home + get_screen', async () => {
  await call('press_key', { key: 'home' });
  const r = await call('get_screen');
  return [has(r, /^app: .*launcher/im) && /\[1\]/.test(r.text), r];
});
check('get_screen ocr=true reads pixels', async () => {
  const r = await call('get_screen', { ocr: true });
  return [has(r, /ocr/i), r];
});
check('screenshot with marks', async () => {
  const r = await call('screenshot');
  return [r.ok && !!r.image && r.image.data.length > 10000, r];
});
check('find', async () => {
  const r = await call('find', { query: 'Phone' });
  return [has(r, /phone/i), r];
});

// ---------------------------------------------------------------- navigation
check('open_app Settings', async () => {
  const r = await call('open_app', { name: 'Settings' });
  return [has(r, /settings/i), r];
});
check('scroll_until System', async () => {
  const r = await call('scroll_until', { text: 'System' });
  return [has(r, /system/i), r];
});
check('tap text System', async () => {
  const r = await call('tap', { text: 'System' });
  return [has(r, /✓/), r];
});
check('press_key back', async () => {
  const r = await call('press_key', { key: 'back' });
  return [r.ok, r];
});
check('open_link settings=display', async () => {
  const r = await call('open_link', { settings: 'display' });
  return [has(r, /display|brightness|dark/i), r];
});
check('set_value switch Dark theme on/off', async () => {
  const a = await call('set_value', { text: 'Dark theme', value: 'on' });
  const b = await call('set_value', { text: 'Dark theme', value: 'off' });
  return [a.ok && b.ok && /off/i.test(b.text), b];
});
check('open_link settings=sound + set_value slider', async () => {
  await call('open_link', { settings: 'sound' });
  const r = await call('set_value', { text: 'Media volume', value: 40 });
  return [has(r, /%/), r];
});
check('open_link url', async () => {
  const r = await call('open_link', { url: 'https://example.com' });
  return [r.ok, r];
});

// ---------------------------------------------------------------- touch
check('swipe down (finger up) on home opens all apps', async () => {
  await call('press_key', { key: 'home' });
  const r = await call('swipe', { direction: 'down' });
  return [has(r, /search apps|all apps/i), r];
});
check('long_press app icon shows its menu', async () => {
  await call('press_key', { key: 'home' });
  const r = await call('long_press', { text: 'Phone' });
  const ok = has(r, /app info|widgets|shortcut/i);
  await call('press_key', { key: 'back' });
  return [ok, r];
});
check('pinch out returns', async () => {
  const r = await call('pinch', { direction: 'out' });
  return [r.ok, r];
});

// ---------------------------------------------------------------- typing
check('type_text into a new contact', async () => {
  await call('open_app', { name: 'Contacts' });
  const t = await call('tap', { text: 'Create new contact' });
  // First run: "add an account?" dialog.
  if (/CANCEL/.test(t.text)) await call('tap', { text: 'CANCEL' });
  await call('wait_for', { text: 'First name', timeout_ms: 8000 });
  const r = await call('type_text', { text: 'Vayu Test' });
  return [has(r, /Vayu Test/), r];
});
check('edit select_all + cut + paste', async () => {
  const a = await call('edit', { action: 'select_all' });
  const b = await call('edit', { action: 'cut' });
  const c = await call('edit', { action: 'paste' });
  return [a.ok && b.ok && has(c, /Vayu Test/), c];
});
check('edit get_clipboard', async () => {
  const r = await call('edit', { action: 'get_clipboard' });
  return [has(r, /Vayu Test/), r];
});
check('edit backspace count', async () => {
  const r = await call('edit', { action: 'backspace', count: 5 });
  return [has(r, /Vayu\b/), r];
});
check('leave the contact form', async () => {
  await call('edit', { action: 'hide_keyboard' });
  const r = await call('press_key', { key: 'back', times: 2 });
  return [r.ok, r];
});

// ---------------------------------------------------------------- waits, batches, routines
check('wait_for ms', async () => {
  const r = await call('wait_for', { ms: 500 });
  return [r.ok, r];
});
check('run_steps batch', async () => {
  const r = await call('run_steps', {
    steps: [
      { tool: 'press_key', args: { key: 'home' } },
      { tool: 'open_app', args: { name: 'Clock' } },
      { tool: 'find', args: { query: 'Alarm' } },
    ],
  });
  return [has(r, /alarm/i), r];
});
check('routine save/run/delete with params', async () => {
  const s = await call('routine', {
    action: 'save', name: 'e2e_page', description: 'open a settings page',
    steps: [{ tool: 'open_link', args: { settings: '{{page}}' } }],
  });
  const run = await call('routine', { action: 'run', name: 'e2e_page', args: { page: 'display' } });
  const list = await call('routine', { action: 'list' });
  const del = await call('routine', { action: 'delete', name: 'e2e_page' });
  return [s.ok && run.ok && /display|brightness/i.test(run.text) && /e2e_page/.test(list.text) && del.ok, run];
});
check('hidden alias tap_text still works', async () => {
  await call('press_key', { key: 'home' });
  const r = await call('tap_text', { text: 'Phone' });
  await call('press_key', { key: 'home' });
  return [r.ok, r];
});

// ---------------------------------------------------------------- apps, device
check('apps list query', async () => {
  const r = await call('apps', { action: 'list', query: 'cal' });
  return [has(r, /calendar|calculator/i), r];
});
check('apps current + recent', async () => {
  const a = await call('apps', { action: 'current' });
  const b = await call('apps', { action: 'recent' });
  return [a.ok && b.ok, b];
});
check('apps info', async () => {
  const r = await call('apps', { action: 'info', name: 'Clock' });
  return [has(r, /clock/i), r];
});
check('apps force_stop', async () => {
  const r = await call('apps', { action: 'force_stop', name: 'Clock' });
  return [has(r, /stop/i), r];
});
check('apps clear_cache', async () => {
  const r = await call('apps', { action: 'clear_cache', name: 'Clock' });
  return [r.ok, r];
});
check('device status', async () => {
  const r = await call('device', { action: 'status' });
  return [has(r, /battery/), r];
});
check('device toggle dnd on/off', async () => {
  const a = await call('device', { action: 'toggle', name: 'dnd', value: 'on' });
  const b = await call('device', { action: 'toggle', name: 'dnd', value: 'off' });
  return [has(a, /on/) && has(b, /off/), b];
});
check('device volume', async () => {
  const r = await call('device', { action: 'volume', value: 30 });
  return [has(r, /volume/), r];
});
check('device ringer vibrate/normal', async () => {
  const a = await call('device', { action: 'ringer', value: 'vibrate' });
  const b = await call('device', { action: 'ringer', value: 'normal' });
  return [a.ok && b.ok, b];
});
check('device alarm', async () => {
  const r = await call('device', { action: 'alarm', value: '7:30', label: 'e2e' });
  return [has(r, /7:30|07:30/), r];
});
check('device timer', async () => {
  const r = await call('device', { action: 'timer', value: '90s' });
  return [has(r, /1 min 30 s/), r];
});
check('device wake', async () => {
  const r = await call('device', { action: 'wake' });
  return [r.ok, r];
});

// ---------------------------------------------------------------- notifications, calls, messages
check('notifications list', async () => {
  const r = await call('notifications', { action: 'list' });
  return [r.ok, r];
});
// These two send a real SMS and place a real call to 5551234: emulator only (VAYU_E2E_CALLS=1).
const callsOk = process.env.VAYU_E2E_CALLS === '1';
if (callsOk) check('message sms', async () => {
  const r = await call('message', { app: 'sms', to: '5551234', text: 'hello from vayu e2e' });
  return [has(r, /sent|✓/i), r];
});
if (callsOk) check('call dial + end', async () => {
  const a = await call('call', { number: '5551234' });
  await call('wait_for', { ms: 2500 });
  const b = await call('call', { action: 'end' });
  return [a.ok && b.ok, b];
});

// ---------------------------------------------------------------- files, user
check('file list Download', async () => {
  const r = await call('file', { action: 'list', path: 'Download' });
  return [r.ok, r];
});
check('ask_user without waiting', async () => {
  const r = await call('ask_user', { message: 'e2e: nothing to do', wait: false });
  return [r.ok, r];
});

// ---------------------------------------------------------------- more buttons (filter: "x:")
check('x: tap double', async () => {
  await call('press_key', { key: 'home' });
  const r = await call('tap', { x: 540, y: 1100, double: true });
  return [r.ok, r];
});
check('x: swipe to_end in a list', async () => {
  await call('open_app', { name: 'Settings' });
  // Settings keeps its scroll position between visits: go to the top first.
  await call('swipe', { direction: 'up', to_end: true });
  const r = await call('swipe', { direction: 'down', to_end: true });
  await call('press_key', { key: 'home' });
  return [has(r, /reached the bottom/), r];
});
check('x: press_key previous_app', async () => {
  await call('open_app', { name: 'Clock' });
  await call('open_app', { name: 'Contacts' });
  const r = await call('press_key', { key: 'previous_app' });
  return [has(r, /clock|deskclock|alarm/i), r];
});
check('x: device brightness', async () => {
  const r = await call('device', { action: 'brightness', value: 40 });
  return [has(r, /brightness/i), r];
});
check('x: device media play_pause', async () => {
  const r = await call('device', { action: 'media', value: 'play_pause' });
  return [r.ok, r];
});
check('x: edit set_clipboard + get_clipboard', async () => {
  const a = await call('edit', { action: 'set_clipboard', text: 'vayu clip' });
  const b = await call('edit', { action: 'get_clipboard' });
  return [a.ok && has(b, /vayu clip/), b];
});
check('x: file send data + delete', async () => {
  const data = Buffer.from('hello from the e2e').toString('base64');
  const s = await call('file', { action: 'send', data, name: 'e2e-note.txt' });
  const path = (/saved (\S+e2e-note[^\s·]*)/.exec(s.text) || [])[1];
  const del = path ? await call('file', { action: 'delete', path }) : { ok: false, text: `no path in: ${s.text}`, ms: 0, chars: 0 };
  return [s.ok && del.ok, del];
});

// ---------------------------------------------------------------- vayu check-in + live mode (needs a v2.5+ relay)
// Run alone: node scripts/e2e.js <mcp-link> vayu
check('vayu: status says online + carries the guide', async () => {
  const r = await call('vayu');
  return [has(r, /ONLINE/) && /## Two modes/.test(r.text), { ...r, text: r.text.split('\n')[0] }];
});
let lastSeq = 0;
const seqOf = (r) => Number((/frame #(\d+)/.exec(r.text) || [])[1] || 0);
check('vayu: live mode returns a frame', async () => {
  const r = await call('vayu', { action: 'live' });
  lastSeq = seqOf(r);
  return [has(r, /Mode: live/) && !!r.image && lastSeq > 0, r];
});
check('vayu: action in live mode returns a newer frame', async () => {
  const r = await call('open_app', { name: 'Settings' });
  const s = seqOf(r);
  const ok = r.ok && !!r.image && s > lastSeq;
  lastSeq = s || lastSeq;
  return [ok, r];
});
check('vayu: frame after=seq waits for a change', async () => {
  await call('press_key', { key: 'home' });
  const r = await call('vayu', { action: 'frame', after: lastSeq, wait_ms: 5000 });
  return [r.ok && !!r.image && seqOf(r) > lastSeq, r];
});
check('vayu: back to text, no frames on actions', async () => {
  const t = await call('vayu', { action: 'text' });
  const r = await call('press_key', { key: 'home' });
  return [has(t, /Mode: text/) && r.ok && !r.image, r];
});

// Install + uninstall needs a small throwaway APK (package com.vayu.testapp): VAYU_TEST_APK=/path/to.apk
if (process.env.VAYU_TEST_APK) {
  check('x: apps install + uninstall', async () => {
    const data = require('fs').readFileSync(process.env.VAYU_TEST_APK).toString('base64');
    const s = await call('file', { action: 'send', data, name: 'vayu-test.apk' });
    const path = (/saved (.+?\.apk) ·/.exec(s.text) || [])[1];
    if (!path) return [false, s];
    let i = await call('apps', { action: 'install', path });
    if (/Install unknown apps/.test(i.text) && !/installed/.test(i.text)) {
      // First install: VAYU switches the permission on and Android restarts it. Wait for it, then retry.
      await new Promise((r) => setTimeout(r, 45000));
      i = await call('apps', { action: 'install', path });
    }
    if (!has(i, /installed/)) return [false, i];
    const u = await call('apps', { action: 'uninstall', name: 'com.vayu.testapp' });
    await call('file', { action: 'delete', path });
    return [has(u, /uninstalled/), u];
  });
}

(async () => {
  let pass = 0; let fail = 0; let ms = 0; let chars = 0;
  for (const c of checks) {
    if (only && !c.name.includes(only)) continue;
    let ok = false; let r = { text: '', ms: 0, chars: 0 };
    try { [ok, r] = await c.fn(); } catch (e) { r = { text: String(e), ms: 0, chars: 0 }; }
    ok ? pass++ : fail++;
    ms += r.ms; chars += r.chars;
    const first = (r.text || '').split('\n').slice(0, ok ? 1 : 6).join(' ⏎ ').slice(0, ok ? 90 : 400);
    console.log(`${ok ? 'PASS' : 'FAIL'}  ${c.name.padEnd(44)} ${String(r.ms).padStart(6)}ms ${String(r.chars).padStart(5)}ch  ${first}`);
  }
  console.log(`\n${pass} passed, ${fail} failed`);
  process.exit(fail ? 1 : 0);
})();
