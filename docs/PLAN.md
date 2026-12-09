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
| 3 Token diet | built; partly measured (Display screen 113 tok vs 4,400 dump; toggle diff ~23 tok; schemas ~1.3k) | Beat phone-harness on 5 baseline tasks (RESULTS.md) | — |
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
3. Tools (15): get_screen, screenshot, find, tap, tap_text, type_text, swipe, press_key, open_app, open_link, list_apps, scroll_until, wait_for, run_steps, ask_user. OCR is `get_screen ocr=true`. Workflows/shell come later and must replace or merge tools to stay ≤15.
4. Standing schema cost: 5,170 bytes of tool JSON (~1.3k tokens) per conversation.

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
