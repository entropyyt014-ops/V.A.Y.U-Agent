# REUSE.md — Legacy audit for VAYU v2

Audited 2026-12-09. Sources:

| Repo | Commit | Notes |
|---|---|---|
| `rinkusharma79346-droid/V.A.Y.U-Agent` (v1) | `5ed88d0` | Identical to `main` of this fork (`entropyyt014-ops/V.A.Y.U-Agent`). |
| `rinkusharma79346-droid/Vayu.Agentic.Browser.` | `d03165c` (v1.6.2) | Cloned anonymously: the repo is **public**, not private. |
| `ShawnPana/phone-harness` | `f509660` (v0.3.3) | Baseline to beat. Python ≥3.10, uv. |

## Verdict

Very little code carries over. Both legacy repos are prototypes whose central
pieces do not match what the kickoff prompt says they are:

- v1 is **not** Flutter / LangGraph / Flask. It is Kotlin (Views, not Compose) +
  an on-device ReAct loop calling Gemini/OpenAI/NVIDIA directly + three
  copy-pasted Node relay servers on Render + a stdio Node MCP server that talks
  to the phone *through the Render relay by polling*.
- The browser's "MCP server" is **not MCP**. It speaks a custom protocol
  (`{"type":"tool/call","tool":..}` over WebSocket with a SHA-256 challenge, plus
  a legacy-SSE shim). No JSON-RPC 2.0, no `initialize`, no `tools/list`.
  Claude Code cannot connect to it.
- The browser's "Workflows engine" is **not record/replay**. A `Workflow` is a
  stored *goal prompt* that re-runs the LLM agent loop (`runWorkflow` →
  `agentLoop.runGoal(goalPrompt)`). Replay costs the same model calls as the
  first run.
- No tests exist in either repo. No `v1.0.0-rc1` tag exists (tags: v1.0.0-alpha … v1.4.0; HEAD is v1.6.2).
  Tool count is 59, not 54.
- Hygiene: v1 commits 3,487 `node_modules` files; the browser commits 2,852
  `app/build/` files. Neither will be carried into v2.

## Port (copy and adapt)

| What | From | Why |
|---|---|---|
| `dispatchGesture` → suspend wrapper (`dispatchGestureAndWait`) | v1 `app/src/main/java/com/vayu/agent/VayuService.kt:790-815` | Correct callback→coroutine bridge. ~25 lines. |
| Text-setting fallbacks (`ACTION_SET_TEXT` on focused/editable node, clipboard paste) | v1 `VayuService.kt:551-596, 840-930` | Hard-won WebView/Chrome typing quirks. Rewrite around node ids. |
| Node scoring for text match (`findBestNodeByText`) | v1 `VayuService.kt:597-632` | Seed for `tap_text`. |
| `takeScreenshot` (API 30) callback → base64 | v1 `VayuService.kt:311-366` | A30 is Android 11 = API 30, so this path works. |
| Accessibility config flags | v1 `app/src/main/res/xml/accessibility_config.xml` | Add `flagRetrieveInteractiveWindows`, `typeWindowsChanged`, `typeViewScrolled` for settle detection. |
| Committed debug keystore pattern | v1 `app/debug.keystore`, `app/build.gradle.kts` signing block | CI debug APKs must share one signing key or `adb install -r` fails on every upgrade. Generate a fresh one for v2. |
| CI skeleton (JDK 17, setup-android, gradle cache, upload-artifact) | browser `.github/workflows/build.yml:1-60` | Works as a template. Drop the release/Codemagic parts. |
| Ktor CIO `embeddedServer` bootstrap | browser `app/src/main/java/com/vayu/agenticbrowser/agent/McpServer.kt:180-190` | Boilerplate only; transport is rewritten. |
| Foreground service pattern (`startForegroundService`, `START_STICKY`) | browser `app/src/main/java/com/vayu/agenticbrowser/McpForegroundService.kt` | Phase 1 keep-alive. |
| AlarmManager `RTC_WAKEUP` scheduling | browser `app/src/main/java/com/vayu/agenticbrowser/brain/GoalScheduler.kt:110-145` | Phase 6 scheduler seed. |
| SMS OTP read (`content://sms/inbox`) | browser `app/src/main/java/com/vayu/agenticbrowser/vault/SmsOtpReader.kt` | Phase 6 human-handoff shortcut for OTPs. |
| Tool-call log shape (`RecordedCommand(tool,args,timestamp)`) | browser `app/src/main/java/com/vayu/agenticbrowser/agent/SessionRecorder.kt` | Idea only: v2 records selectors + expectations, not CSS selectors. |

## Drop

| What | Where | Reason |
|---|---|---|
| On-device ReAct loop, `ApiProvider` (Gemini/OpenAI/NVIDIA), `AgentMemory` | v1 `VayuService.kt:126-287`, `ApiProvider.kt`, `AgentMemory.kt` | Brain is Claude Code now. |
| Render relay + polling client | v1 `RelayClient.kt`, `relay-server/`, `vayu-relay/`, `jarvis-relay/`, `render.yaml` | LAN HTTP MCP replaces it. Two of the relays are byte-identical copies. |
| Node MCP servers | v1 `mcp-server/`, `vayu-mcp-server/` | MCP server moves into the APK. |
| Vite/React web UI | v1 `src/`, `index.html`, `vite.config.ts`, root `package.json`, `server.js` | Unused by the phone. |
| `parseUITree` | v1 `VayuService.kt:752-785` | Indented dump capped at 12,000 chars, no ids. The opposite of the token diet. |
| HUD bubble + animated orb | v1 `HUDService.kt`, `VayuView.kt` | `TYPE_APPLICATION_OVERLAY` status bubble, no per-action visuals. Overlay is rebuilt from the spec. |
| Codemagic | v1 `codemagic.yaml` | GitHub Actions only. |
| Browser engine, tabs, downloads, vault, stealth, tunnel, plugins, brain | browser `engine/`, `tabs/`, `downloads/`, `vault/` (except SmsOtpReader), `tunnel/`, `plugins/`, `brain/` | WebView/DOM-specific or LLM-loop-specific. |
| Custom WS protocol, pairing-code auth, `ToolRegistry` (59 tools) | browser `agent/McpServer.kt`, `agent/ToolRegistry.kt` | Not MCP; tool set is the opposite of ≤15. |
| `WorkflowEngine` | browser `brain/WorkflowEngine.kt` | Stored prompts, not replay. Phase 4 is new code. |
| Hilt + kapt | browser `app/build.gradle.kts` | Slows CI, buys nothing in a one-module app. Manual wiring. |

## phone-harness: what the baseline actually is

- Agent writes Python heredocs: `phone-harness <<'PY' ... PY`. One Bash call can
  run many actions, so it **already batches** (its own `run_steps`).
- Android backend: `adb exec-out screencap -p` + `uiautomator dump`. The dump is
  the slow part (seconds; up to ~10 s wait on never-idle screens, see
  `src/phone_harness/android.py:53, 679`).
- `screen()` returns compact text objects; `wait_stable`, `wait_for_text`,
  `scroll_until`, `tap_text` all exist (`src/phone_harness/helpers.py`).
- Standing context cost is a skill file, not MCP tool schemas.

Implication: VAYU's token/turn advantage is **not** guaranteed. The realistic
wins are latency (in-process tree read vs `uiautomator dump`), settle-detection
from accessibility events instead of polling, replay with zero model calls,
and the overlay. Phase 3 must measure, not assume.
