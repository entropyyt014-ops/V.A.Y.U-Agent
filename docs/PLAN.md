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
| 1 Body core | **built, untested on A30** | Claude Code toggles a Settings option via element ids only | — |
| 2 Pointer overlay | **built, untested on A30** | 10-step task fully visible; STOP halts mid-run | — |
| 3 Token diet | partly built (diffs, settle, macros, OCR, 15 tools); not measured | Beat phone-harness on 5 baseline tasks (RESULTS.md) | — |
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
