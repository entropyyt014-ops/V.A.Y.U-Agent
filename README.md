# VAYU v2 — your phone as an AI agent's computer

Any cloud AI that speaks MCP (Claude, ChatGPT, Claude Code) uses an Android phone the way you do:
it reads the screen, taps, types and scrolls, and **Aurora**, a small bot, runs to every button it presses so you see each move.

```
Claude / ChatGPT ──HTTPS MCP──▶ relay (Render) ◀──WebSocket── VAYU app on the phone
```

The phone dials out to the relay, so it needs no public IP and no open port.

## Set up (10 minutes, all free)

Every install is its own: your phone gets a secret link, and the relay runs on **your** Render account.
Nothing goes through anyone else's server.

1. **Install the APK** from the [latest release](https://github.com/entropyyt014-ops/V.A.Y.U-Agent/releases/latest) (or `./gradlew assembleRelease`).
   Use the release APK: the debug APK is not compiled ahead of time and its UI runs several times slower.
2. **Open VAYU › Set up your relay › Deploy.** Render opens. Sign in (GitHub, Google or email; free),
   tap **Deploy Blueprint**, wait until the service says **Live** (~3 minutes).
   Same thing from a computer:

   [![Deploy to Render](https://render.com/images/deploy-to-render-button.svg)](https://render.com/deploy?repo=https://github.com/entropyyt014-ops/V.A.Y.U-Agent)
3. **Connect it.** On the phone, open the relay's address (top of its Render page, `https://vayu-relay-….onrender.com`)
   and tap **Connect VAYU to this relay**. Or copy the address and switch back to VAYU: it picks it up from the clipboard.
4. **Finish setup** in the app: *Accessibility › Installed apps › VAYU › On*, battery optimisation off.
5. The header chip turns **Ready**. Tap **Copy MCP link** on the home screen and add it to your AI:
   - **Claude** (web/app): Settings › Connectors › Add custom connector › paste.
   - **ChatGPT**: Settings › Connectors › Advanced › Developer mode › Create › paste.
   - **Claude Code**: `claude mcp add --transport http vayu <link>`
6. Ask: *"Open Settings on my phone and turn on dark mode."*

The link contains the phone's secret key. Anyone with it can use the phone; **New link** in the app rotates it.
One relay can serve several phones: each has its own link and only sees its own phone.

## You stay in charge

| Control | Where | Effect |
|---|---|---|
| **✋ Take over** | status pill, app, notification | AI actions pause until you tap **Resume** |
| **■ STOP** | status pill, app, notification | Cancels the current action; AI actions are refused until **Resume** |
| **⏻ Kill** | **hold STOP** on the pill, **Quick Settings tile "Kill VAYU"** (tap again to re-arm), app, notification, Volume Down ×3 | Disconnects from the relay and refuses everything until you re-arm in the app |
| **ask_user** | AI-initiated | The AI hands over for OTPs, CAPTCHAs, payments; you tap **Done** or **Can't** |

## Tools (25 buttons)

Each tool is one thing a person does with their thumb, so the AI presses one button instead of
composing taps and reading screenshots. The full map, human action → button, is in
[`docs/ACTIONS.md`](docs/ACTIONS.md).

| See | Touch | Type | Move around | Phone | People | Flow |
|---|---|---|---|---|---|---|
| `get_screen` `screenshot` `find` | `tap` `long_press` `swipe` `drag` `pinch` `scroll_until` `set_value` | `type_text` `edit` | `press_key` `open_app` `open_link` `apps` | `device` | `notifications` `call` `message` `file` | `wait_for` `run_steps` `routine` `ask_user` |

- `get_screen` is the screen reader: one line per element (`[12] switch "Dark theme" =off`), ids the AI
  acts on, on-device OCR for text that only exists as pixels (`ocr=true`, also automatic when the
  accessibility tree is nearly empty). `screenshot` adds numbered boxes that match the ids.
- `device` covers what Quick Settings and the volume keys do: Wi-Fi, Bluetooth, DND, dark mode, torch,
  flight mode, rotation, battery saver (checks Android's own state first and touches nothing if it is
  already right), volume, brightness, ringer, media keys, wake, unlock, alarm, timer.
- `routine` saves a sequence of calls on the phone as a new button with `{{params}}`; running it costs one
  call and zero model turns inside.
- Old names `tap_text` and `list_apps` still work.

**Smaller tool list.** Add `?tools=core` to the MCP link to expose only the 15 everyday tools
(get_screen, screenshot, tap, long_press, swipe, type_text, set_value, press_key, wait_for, open_app,
open_link, device, run_steps, ask_user, file). Every tool still works when called by name.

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
- One-call buttons replace multi-turn flows. Each model turn re-reads the whole conversation, so the
  number of calls, not the size of one reply, drives the bill. Measured numbers: `docs/RESULTS.md`.

## Repo layout

| Path | What |
|---|---|
| `app/` | Android app `com.vayu.agent` (Kotlin, Compose UI) |
| `app/.../screen/` | Screen → compact text, stable ids, diffs (pure Kotlin, unit-tested) |
| `app/.../a11y/` | Accessibility service: tree, gestures, settle detection, screenshots, Volume-Down kill |
| `app/.../overlay/` | Aurora bot layer (moves by view transforms only; hidden when idle) and the control pill |
| `app/.../ui/` | The app: Home, Live task, Settings (flat Compose, paper and ink) |
| `tools/art/aurora.py` | Generates the Aurora bot and icon vectors; edit it, not the XML |
| `app/.../tools/` | The executor (`ToolRouter.kt`) and one file per group of buttons |
| `relay/` | Node MCP relay for Render; `relay/shared/tools.json` holds the tool definitions |
| `relay/scripts/e2e.js` | Calls every button on a live phone through the relay and checks the reply |
| `relay/scripts/measure.js` | Same tasks done with primitives vs buttons: calls, reply size, time, token model |
| `docs/PLAN.md` | Phase status |

## Develop

```bash
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

```bash
node relay/scripts/e2e.js <mcp-link>
```

```bash
cd relay && npm ci && npm test
```

The relay deploys to Render from `render.yaml` (free plan sleeps when idle; the app pings it every 10 minutes to keep it up).
`autoDeployTrigger: off` keeps pushes here from redeploying relays that other people deployed with the button.
Build an APK with a relay built in: `./gradlew assembleRelease -Pvayu.relayUrl=https://your-relay.onrender.com`.
