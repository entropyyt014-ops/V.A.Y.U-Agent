# VAYU v2 — Plan and phase status

Source of truth for any session picking this up. Update at the end of every step.

Target: Samsung Galaxy A30, Android 11 (API 30), arm64, Exynos 7904.
Brain: Claude Code (tablet). Body: one Kotlin app, package `com.vayu.agent`.
Repo: `entropyyt014-ops/V.A.Y.U-Agent` (fork of v1). Working branch: `claude/sweet-sagan-3uaz3o`.

## Status

| Phase | Status | Exit test | Result |
|---|---|---|---|
| 0 Audit + baseline | **in progress** | REUSE.md + BASELINE.md written; adb works; CI builds empty APK | — |
| 1 Body core | not started | Claude Code toggles a Settings option via element ids only | — |
| 2 Pointer overlay | not started | 10-step task fully visible; STOP halts mid-run | — |
| 3 Token diet | not started | Beat phone-harness on 5 baseline tasks (RESULTS.md) | — |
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

## Open decisions (awaiting Aryan)

1. Where v2 lives: replace v1 in this repo (v1 preserved by tag `v1-final`) vs new repo. Default: this repo.
2. Five baseline tasks: 3 from Aryan + 2 proposed (Dark mode on; set an alarm for 07:00).
3. Tool count: prompt lists 16 tools against a ≤15 cap. Proposal: fold `ocr` into `get_screen(ocr=true)`.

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
