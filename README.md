# VAYU v2 — your phone as an AI agent's computer

Any cloud AI that speaks MCP (Claude, ChatGPT, Claude Code) uses an Android phone the way you do:
it reads the screen, taps, types and scrolls, with a visible pointer showing every move.

```
Claude / ChatGPT ──HTTPS MCP──▶ relay (Render) ◀──WebSocket── VAYU app on the phone
```

The phone dials out to the relay, so it needs no public IP and no open port.

## Set up (5 minutes)

1. **Install the APK.** Download `vayu-debug-apk` from the latest GitHub Actions run (or `./gradlew assembleDebug`).
2. **Open VAYU** and follow the setup card:
   - turn on *Accessibility › Installed apps › VAYU agent*;
   - allow it to ignore battery optimisation.
3. The header turns **Online**. Tap **Copy** under *Paste this MCP link into your AI*.
4. Add the link to your AI:
   - **Claude** (web/app): Settings › Connectors › Add custom connector › paste.
   - **ChatGPT**: Settings › Connectors › Advanced › Developer mode › Create › paste.
   - **Claude Code**: `claude mcp add --transport http vayu <link>`
5. Ask: *"Open Settings on my phone and turn on dark mode."*

The link contains the phone's secret key. Anyone with it can use the phone; **New link** in the app rotates it.

## You stay in charge

| Control | Where | Effect |
|---|---|---|
| **✋ Take over** | status pill, app, notification | AI actions pause until you tap **Resume** |
| **■ STOP** | status pill, app, notification | Cancels the current action; AI actions are refused until **Resume** |
| **⏻ Kill** | **hold STOP** on the pill, **Quick Settings tile "Kill VAYU"** (tap again to re-arm), app, notification, Volume Down ×3 | Disconnects from the relay and refuses everything until you re-arm in the app |
| **ask_user** | AI-initiated | The AI hands over for OTPs, CAPTCHAs, payments; you tap **Done** or **Can't** |

## Tools (15)

| See | Act | Macros | Human | Files |
|---|---|---|---|---|
| `get_screen` (`image=true` = screenshot) `find` | `tap` `tap_text` `type_text` `swipe` `press_key` | `open_app` `open_link` `list_apps` `scroll_until` `wait_for` `run_steps` | `ask_user` | `file` |

### Files between the AI and the phone

Bytes go through the relay, never through the AI's context, so a 100 MB video costs ~40 tokens.

- **AI → phone:** `curl -sT clip.mp4 "<relay>/files/<key>?name=clip.mp4"` → url → `file action=send url=…`.
  Small files can go inline: `file action=send name=x.jpg data=<base64>`.
  Videos land in `Movies/VAYU`, photos in `Pictures/VAYU` (indexed at once: newest item in Gallery and in
  Instagram/WhatsApp pickers), everything else in `Download/VAYU`.
- **Phone → AI:** `file action=get latest=photo|video|screenshot|download` or `path=…` → a download url (1 h);
  `view=true` also shows an image.
- `file action=list` prints the newest files and the exact upload command for this phone.
- Needs **Setup › Let VAYU move files** (All files access) in the app. Relay keeps files 1 h, max 500 MB each,
  only while the phone is connected.

### Why it is cheap on tokens

- `get_screen` returns one short line per element, e.g. `[12] switch "Dark mode" =off`, and the AI acts by id.
- Ids stay stable while an element is on screen.
- Every action waits for the UI to settle, then returns **only what changed** (`~ [12] switch "Dark mode" =on`).
- Screenshots are opt-in and downscaled; OCR (`get_screen ocr=true`) reads text inside images without sending an image.
- `run_steps` runs a known sequence in one call and stops at the first failed `expect`.

## Repo layout

| Path | What |
|---|---|
| `app/` | Android app `com.vayu.agent` (Kotlin, Compose UI) |
| `app/.../screen/` | Screen → compact text, stable ids, diffs (pure Kotlin, unit-tested) |
| `app/.../a11y/` | Accessibility service: tree, gestures, settle detection, screenshots, Volume-Down kill |
| `app/.../overlay/` | Pointer layer and control pill |
| `app/.../tools/ToolRouter.kt` | The executor: every tool call goes through it |
| `relay/` | Node MCP relay for Render; `relay/shared/tools.json` holds the tool definitions |
| `docs/PLAN.md` | Phase status |

## Develop

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

```bash
cd relay && npm ci && npm test
```

The relay deploys to Render from `render.yaml` (free plan sleeps when idle; the app pings it every 10 minutes to keep it up).
