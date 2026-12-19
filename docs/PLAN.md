# VAYU v2 — Plan and phase status

Source of truth for any session picking this up. Update at the end of every step.

Target: Samsung Galaxy A30, Android 11 (API 30), arm64, Exynos 7904.
Brain: Claude Code (tablet). Body: one Kotlin app, package `com.vayu.agent`.
Repo: `entropyyt014-ops/V.A.Y.U-Agent` (fork of v1). Working branch: `claude/sweet-sagan-3uaz3o` (v1 still on `main`).
Relay: Render service `vayu-relay` (srv-dcco2kflot8c73diipag), https://vayu-relay.onrender.com, free plan, Singapore, auto-deploys this branch.

## Status

| Phase | Status | Exit test | Result |
|---|---|---|---|
| 0 Audit + baseline | **in progress** | REUSE.md + BASELINE.md written; adb works; CI builds empty APK | — |
| 1 Body core | **passed on emulator**, untested on A30 | Claude Code toggles a Settings option via element ids only | Dark theme on/off by id via relay (emulator, Android 11 image) |
| 2 Pointer overlay | **passed on emulator**, untested on A30 | 10-step task fully visible; STOP halts mid-run | Cursor/ripple/pill visible in screenshots; STOP cancels a running wait_for |
| 3 Token diet | built; measured on the emulator: buttons vs primitives (`docs/RESULTS.md`) | Beat phone-harness on 5 baseline tasks (RESULTS.md) | phone-harness baseline still not run (needs the tablet) |
| 4 Record/replay | not started | Recorded task replays 3× with zero model calls | — |
| 5 ADB power + logs | not started | `shell` works without tablet; every run logged + recorded | — |
| 6 24/7 layer | not started | Scheduled task runs daily 7 days, no manual restarts | — |
| 7 Brain on A30 | optional | — | — |

## Phase 0 checklist

- [x] 1. Clone + audit legacy repos → `docs/REUSE.md`
- [ ] 2. adb from tablet Ubuntu to A30 (`adb devices`) — **must run on the tablet session**
- [ ] 3. Install phone-harness, `phone-harness doctor android` — **tablet session**
- [ ] 4. Agree 5 baseline tasks, run with phone-harness → `docs/BASELINE.md` — **tablet session**
- [ ] 5. v2 skeleton `com.vayu.agent` + GitHub Actions debug APK

## Decisions

1. v2 replaces v1 in this repo (decided). v1 stays on `main`; the `v1-final` tag could not be pushed from the cloud session.
2. Brain = any cloud AI via MCP through the Render relay (decided).
3. ~~Tools (15)~~ Superseded 2026-12-09 by Aryan's "many buttons" request: **25 tools** (see `docs/ACTIONS.md`).
   This breaks the kickoff rule "≤15 tools". Mitigation: `?tools=core` on the MCP link lists only 15 everyday
   tools (every tool still answers when called by name); `tap_text` and `list_apps` stay as hidden aliases.
4. Standing schema cost: full list 10,835 chars (~3.0k tokens), core list 6,998 chars (~1.9k tokens), was
   5,170 bytes (~1.3k tokens) with 15 tools. With prompt caching it is paid once per conversation, then ~10%.

5. **Live mode (2026-12-19, requested by Aryan): opt-in, text stays the default.** Design, limits and test plan
   in [`LIVE.md`](LIVE.md). Built on `claude/live-screen`, not released. A relay-side realtime-model bridge
   (Gemini Live / OpenAI Realtime) would need an API key on the relay: not built, needs a decision.

## Open (awaiting Aryan)

- Three weekly tasks for the baseline.
- First install on the A30 and the Phase 1 exit test.

## Architecture change (2026-12-09, decided by Aryan)

Brain = any cloud AI (Claude.ai, ChatGPT, Claude Code) over MCP. Cloud AIs cannot reach the phone's LAN, so:

```
Cloud AI ──HTTPS MCP──> Render relay (public /mcp, bearer token) <──outbound WebSocket── VAYU app on A30
```

- Relay is a dumb pipe: forwards JSON-RPC to the phone, returns the reply. All tool logic stays in the app.
- Render free tier sleeps when idle → use a paid instance for 24/7, or swap to Cloudflare Tunnel.
- Token cost is fixed by the tool design (compact text screen, diffs, run_steps, replay), not by the transport.

## Design corrections agreed / proposed

- MCP transport: hand-rolled stateless Streamable HTTP (`POST /mcp`, JSON responses, no SSE) on Ktor CIO. Evaluate the official Kotlin MCP SDK first; use it only if it is light enough for the A30.
- Overlay: two windows. Full-screen `TYPE_ACCESSIBILITY_OVERLAY` + `FLAG_NOT_TOUCHABLE` for drawing; a separate small touchable window for the status pill + STOP. One window cannot be both untouchable and have a tappable STOP.
- ADB power layer is optional at runtime: Android 11 Wireless debugging dies on reboot and Wi-Fi change, so nothing in phases 1–4 or the 24/7 path may depend on it. Evaluate `dadb` (TLS pairing support is the question) vs Shizuku.
- Token measurement: read per-message `usage` from Claude Code transcripts (`~/.claude/projects/**/*.jsonl`); count model turns from the same file. Also record the standing cost of VAYU's MCP tool schemas.
- No Hilt/kapt. Compose only for the settings screen.

## Log

- 2026-12-09: Phase 0 step 1 done. Audit in `docs/REUSE.md`.
- 2026-12-09: v2 app + relay built. Unit tests (screen parser/diff, tool contract) and relay tests pass. Relay live on Render.
- 2026-12-09: Emulator E2E via relay passed: get_screen, open_app, tap by id, run_steps 3/3 with expect, find, type_text, swipe, press_key, list_apps, ask_user (Done via pill), STOP (reads allowed, actions refused), STOP mid-wait_for, Resume, Kill via notification, Re-arm, volume-down x3 kill (via VOLUME_CHANGED broadcast; vol-up x4 does not kill), auto-reconnect after relay restart.
- 2026-12-09: Fixes from E2E: startService before startForegroundService (crash), settle waits for first event after the action, empty-root snapshots don't reset ids, diff ignores stale window titles, pill stays visible unless a tap lands on it, unlabeled elements carry @x,y.
- Unverified until A30: hardware volume key filter path, real settle timings, Samsung One UI quirks, battery-optimisation survival.
- 2026-12-09: **First A30 run via Render relay (Claude Code as brain).** Phase 1 exit test passed on the real phone: Settings > Display > Light/Dark radio toggled by id, diff `~ [14] radio "Light" =on / ~ [15] radio "Dark" =off`. Also worked: open_app, scroll_until, find, run_steps, type_text in Settings search, press_key, list_apps, open_link (Chrome Beta). Home screen ~27 lines.
- 2026-12-09: A30 defects found and fixed: pill covered the app's top bar (now slim, over the status bar, draggable); screenshots showed pill/cursor (now frame-synced draw hiding, verified clean); taps next to the pill could be swallowed while its flags updated (80 ms wait); tap that opens another app returned the in-between screen (now waits 350 ms for a window change); wait_for matched the text just typed into an input (inputs excluded); animated per-letter headings ("G","r","e","a","t") merged into one line; tap_text prefers exact labels; OCR failure is a clear error, not an internal error.
- Open from A30 run: web pages (Chrome) come out as many small text/link fragments (Wikipedia intro ≈ 45 lines) — needs a web-text compaction pass; slow search results (Samsung Settings search spinner) are not waited for automatically — use wait_for.
- 2026-12-09: STOP verified on the A30 (pill STOP during ask_user → call refused with the STOP message). Kill via notification verified on the A30 (call cut: "Phone disconnected", then "Phone offline"). A30 volume buttons are broken, so added **hold STOP = kill** and a **"Kill VAYU" Quick Settings tile** (tap again re-arms); both verified on the emulator. Fixed: kill while the socket was still connecting could leave it online.
- 2026-12-09: Bug from A30: wait_for matched VAYU's own notification ("waiting for X") in the shade. VAYU's notification is now filtered out of every screen read.
- 2026-12-09: **File transfer** (`file` tool; `screenshot` folded into `get_screen image=true` to stay at 15). Relay file store (PUT/GET /files/<key>, 1 h TTL, 500 MB cap, phone must be online). Emulator: 5 s mp4 up and back byte-identical; 40 MB in 54 s (emulator CPU-bound); duplicate names become "clip (1).mp4"; videos indexed in MediaStore Movies/VAYU. Untested on A30.
- 2026-12-09: **Tools v3 + UI v3 (emulator).** 25 one-call buttons (`docs/ACTIONS.md`), relay core tier,
  per-tool timeouts. `relay/scripts/e2e.js` runs 48 checks through the relay: all pass on the Android 11
  emulator (release build). Bugs found and fixed on the way: the Volume Down kill detector counted the AI's
  own ringer/DND/volume changes and killed VAYU mid-run (now ignored for 2.5 s after each AI action; three real
  presses still kill, verified); Quick Settings tiles read as "On"/"Off" (now named from their description);
  toggles took 38 s (Android's own state first, direct DND/rotation/Bluetooth, tile by name); App info, Settings
  pages, SMS and the dialer opened late or under the shade on a slow phone; VAYU ANR'd from overlay redraws.
  Notification reply now also uses the smartwatch reply action (a real SMS was answered from its notification).
- 2026-12-09: **UI v3.** Liquid-glass app (refraction drawn by re-rendering the background magnified inside each
  shape, since Android 11 has no blur), glowing gradient cursor, glass control pill. Release build is R8-shrunk,
  17 MB, not debuggable. Not yet seen on the A30: performance of the glass on a Mali-G71 MP2 is unmeasured.
- 2026-12-10: **Measured** (`docs/RESULTS.md`, emulator): six tasks, 30 → 6 calls, 9,363 → 989 reply chars;
  modeled cost −69% uncached, −65% for later tasks in a cached conversation, −36% for the first task (−14% against a
  lean 15-tool list). get_screen 70–170 tokens vs ~1,420 for one screenshot. Fixed while measuring: tap/type by
  text now waits up to 3 s for the text (slow pages); `home` waits for the launcher; run_steps re-reads before its
  final report; install switches on "Install unknown apps" after answering, because Android 11 kills the app when
  that permission changes (seen in logcat: "Killing com.vayu.agent: REQUEST_INSTALL_PACKAGES changed"); setup
  screen has a new "Install apps your AI sends" step. Install + uninstall of a test APK verified.
  Regression runs then found: wait_for could never wait for a form field's name ("First name"), because inputs
  were skipped entirely (now only their typed text is ignored); a cold Messaging app could miss the launch wait
  (Send button now gets 8 s more); type_text could report "no visible change" while the text had landed (it now
  reads the field back).
- 2026-12-10: **A30 pass (release build, real phone, production relay).** Worked first time: device status;
  toggles DND, torch, rotation, dark mode (each ~1 s); timer + cancelling it from its notification button;
  set_value on a switch and a slider; force stop, clear cache and info on Samsung's App info; Settings search
  typing + wait_for; edit select/cut/paste/backspace/clipboard; scroll_until; install + uninstall of a test APK;
  file delete; **VAYU updating itself** over the relay (twice; same key, back online in ~18 s). Most calls take
  1-2 s end to end. Defects found and fixed: One UI radio lists (Screen timeout) expose no option text, so
  set_value could not pick "5 minutes" (now falls back to OCR); Samsung's brightness slider read as "133"
  (sliders are now named after the line above: "Brightness"); open_app refused VAYU itself; run_steps cut the
  answer of read steps (clipboard text); type_text returned while search results were still loading (a new
  spinner now gets 3 s); torch state showed "?"; VAYU's own kill button, switches and relay field had no labels.
- 2026-12-10: **Public builds bring their own relay.** The APK has no built-in relay; a fresh install shows
  "Set up your relay": Deploy (Render Deploy button, repo + branch from `vayu.deployRepo`), then Connect by tapping
  *Connect VAYU* on the relay's own page (`vayu://relay?url=…`), copying its address (read from the clipboard when
  VAYU returns to the front) or pasting it; the address is checked against `/health` before it is saved.
  Installs that used the old built-in relay keep it (A30 self-updated: same relay, same key, online).
  `render.yaml` has `autoDeployTrigger: off` so pushes here do not redeploy other people's relays.
  Not automatable further: deploying needs the user's own Render sign-in.
- 2026-12-10: **v2 merged into `main` and released as v2.3.0** (Aryan's go-ahead). The Deploy button now deploys `main`.
- Open: ACTIONS.md rows not listed in the A30 pass above are still emulator-only; One UI tile names, App info layout and Samsung dialogs need an A30 pass.
- 2026-12-10: **v2.4 (branch `claude/project-thread-e9upbo`): lag and UI rebuild.** Aryan: v2.3.0 stutters on the
  A30 (4 GB) and on an 8 GB phone. Causes found in the code, fixed, not yet measured on a phone:
  (1) the accessibility service asked every app for content-changed, scrolled and text events at 50 ms all the
  time, so every app built and shipped events to VAYU while idle; now idle = window changes only, full set only
  while a call runs (+15 s). (2) The pointer was a full-screen translucent window that stayed attached and visible,
  an extra full-screen layer composed on every frame of every app; now it is GONE 4.5 s after the last action.
  (3) The glass UI redrew the whole background scene several times per element (clipPath + gradients) and on
  every scroll frame; replaced by flat Compose. (4) The notification was reposted on every status line
  (System UI rebuilds it each time); now only on state changes. (5) A 10 MB screenshot copy was kept forever; now
  3 s. Also: profileinstaller (Compose baseline profiles on sideloaded installs), permissions read on resume
  instead of a 1.5 s poll. New UI picked by Aryan (paper #FAF7F0, ink, sunflower #FFD84D, Aurora bot); he chose
  **no input box / no in-app brain**: tasks start in the AI app; Home shows status, MCP link, routines (run
  locally, zero tokens) and Recent tasks. Bursts of MCP calls become tasks (live timeline, reply-token meter).
  Built on CI only (this container cannot reach dl.google.com for the Android SDK).
