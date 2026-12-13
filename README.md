<p align="center">
  <img src="docs/assets/hero.png" alt="VAYU: Give your AI a phone. An AI taps 'Display' in Android Settings while VAYU's pointer and status pill show the move." width="100%">
</p>

<p align="center">
  <a href="https://github.com/entropyyt014-ops/V.A.Y.U-Agent/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/entropyyt014-ops/V.A.Y.U-Agent?style=flat-square&labelColor=0A1030&color=8C7CFF&label=release"></a>
  <a href="https://github.com/entropyyt014-ops/V.A.Y.U-Agent/actions/workflows/build.yml"><img alt="Build" src="https://img.shields.io/github/actions/workflow/status/entropyyt014-ops/V.A.Y.U-Agent/build.yml?branch=main&style=flat-square&labelColor=0A1030&label=build"></a>
  <img alt="Android 9+" src="https://img.shields.io/badge/Android-9%2B-4CF0B0?style=flat-square&labelColor=0A1030&logo=android&logoColor=white">
  <img alt="MCP" src="https://img.shields.io/badge/MCP-Streamable%20HTTP-FF6FB5?style=flat-square&labelColor=0A1030">
  <a href="LICENSE"><img alt="License: Apache 2.0" src="https://img.shields.io/badge/license-Apache%202.0-46E1FF?style=flat-square&labelColor=0A1030"></a>
  <a href="https://github.com/entropyyt014-ops/V.A.Y.U-Agent/stargazers"><img alt="Stars" src="https://img.shields.io/github/stars/entropyyt014-ops/V.A.Y.U-Agent?style=flat-square&labelColor=0A1030&color=FFC35C"></a>
</p>

<p align="center">
  <a href="https://github.com/entropyyt014-ops/V.A.Y.U-Agent/releases/latest"><b>Download the APK</b></a> ·
  <a href="#set-up-in-10-minutes"><b>Set up</b></a> ·
  <a href="#what-you-can-ask"><b>Examples</b></a> ·
  <a href="#how-it-works"><b>How it works</b></a> ·
  <a href="#faq"><b>FAQ</b></a>
</p>

**VAYU** turns an Android phone into a computer your AI can use. Claude, ChatGPT, Claude Code or any
other MCP client reads the screen, taps, types and scrolls, the way you do with your thumb. A glowing
pointer shows every move, and one press takes the phone back.

No root. No PC. No cable. You install one app, deploy a free relay to your own Render account, and paste
one link into your AI.

## See it work

<p align="center">
  <img src="docs/assets/demo.gif" alt="A chat asks to turn on dark mode. The AI calls open_app Settings, tap Display, set_value Dark theme on; the phone beside it opens Settings, the pointer taps Display, flips the Dark theme switch, and the screen turns dark." width="100%">
</p>

## What you can ask

| You say | What happens on the phone |
|---|---|
| *"Turn on Do Not Disturb and set an alarm for 7:30."* | Two `device` calls. No screen is opened; Android's own state is checked first. |
| *"Set a timer for 90 seconds."* | One `device` call: 2.8 s, where driving the Clock app by taps took six calls and 53 s. |
| *"Read my notifications and reply 'on my way' to the last SMS."* | `notifications` lists them and replies inline, without opening the app. |
| *"Text Sam that I'm running late."* | `message` fills in the SMS and presses Send. |
| *"Here's a video. Put it in my gallery."* | The file goes through your relay, not the chat, and lands in Gallery and the share pickers. |
| *"Log in to my bank app."* | The AI fills what it can, then `ask_user` hands you the phone for the OTP and waits for **Done**. |
| *"Save that as a routine."* | `routine` stores the steps on the phone as a new button. Next time it is one call, with no model turns inside. |

Anything without a button, the AI does like a person: `get_screen`, `tap`, `type_text`, `swipe`.

## Set up in 10 minutes

Every install is its own. Your phone gets a secret link, and the relay runs on **your** Render account.
Nothing goes through anyone else's server.

1. **Install the APK** from the [latest release](https://github.com/entropyyt014-ops/V.A.Y.U-Agent/releases/latest).
   Android asks you to allow installs from your browser.
2. **Open VAYU and tap Deploy.** Render opens. Sign in (GitHub, Google or email; the free plan is enough),
   tap **Deploy Blueprint**, and wait until the service says **Live**, about 3 minutes.
   From a computer, the same button:

   <a href="https://render.com/deploy?repo=https://github.com/entropyyt014-ops/V.A.Y.U-Agent"><img src="https://render.com/images/deploy-to-render-button.svg" alt="Deploy to Render" height="32"></a>
3. **Connect it.** On the phone, open the relay's address (top of its Render page,
   `https://vayu-relay-….onrender.com`) and tap **Connect VAYU to this relay**. Or copy the address and
   switch back to VAYU: it picks it up from the clipboard.
4. **Finish setup** in the app: *Accessibility › Installed apps › VAYU › On*, and battery optimisation off.
5. The header turns **Online**. Tap **Copy** under *Your MCP link* and add it to your AI:

   | AI | Where to paste |
   |---|---|
   | Claude (web, desktop, mobile) | Settings › Connectors › Add custom connector |
   | ChatGPT | Settings › Connectors › Advanced › Developer mode › Create |
   | Claude Code | `claude mcp add --transport http vayu <link>` |

6. Ask: *"Open Settings on my phone and turn on dark mode."*

Anyone with the link can use the phone; **New link** in the app replaces it. One relay serves as many
phones as you like, and each link reaches only its own phone.

## The app

<p align="center">
  <img src="docs/assets/screens.png" alt="Four VAYU screens: the app online with Take over, Stop and Kill; the glowing pointer tapping Screen timeout with the status pill; a handoff asking for a bank code with Done and I can't; first-run relay setup with Deploy and Paste." width="100%">
</p>

## How it works

<p align="center">
  <img src="docs/assets/how-it-works.png" alt="Your AI connects over HTTPS MCP to your relay on Render; the VAYU app on the phone dials out to the relay over a WebSocket." width="100%">
</p>

- **The phone dials out.** It keeps a WebSocket open to your relay, so it needs no public IP, no open
  port and no PC.
- **The screen is text.** `get_screen` sends one short line per element, such as
  `[12] switch "Dark theme" =off`. The AI acts by id. Screenshots are only sent when the AI asks for one.
- **Every action reports what changed,** not the whole screen again.
- **Buttons, not taps.** One call does what a thumb does in several: `device` flips Quick Settings,
  `set_value` sets a switch or slider, and `run_steps` chains known steps.

### Measured, not claimed

Six everyday tasks done twice on the same phone: once with taps only, once with VAYU's buttons
([method and raw numbers](docs/RESULTS.md)).

| | Taps only | VAYU buttons |
|---|---|---|
| Model calls | 30 | **6** |
| Reply text the AI reads | 9,363 chars | **989 chars** |
| Time on the phone | 232 s | **87 s** |
| Modeled cost, no prompt cache | 189,668 tokens | **58,886** (−69%) |
| Modeled cost, cached, later in a chat | 37,608 tokens | **13,174** (−65%) |
| One screen, as text vs. screenshot | ~1,420 tokens | **70–170 tokens** |

## You stay in charge

| Control | Where | What it does |
|---|---|---|
| **Take over** | status pill, app, notification | Pauses the AI until you tap **Resume** |
| **STOP** | status pill, app, notification | Cancels the current action and refuses new ones until **Resume** |
| **Kill** | hold STOP on the pill, Quick Settings tile *Kill VAYU*, app, notification, Volume Down ×3 | Disconnects and refuses everything until you turn VAYU back on |
| **ask_user** | started by the AI | Hands you the phone for OTPs, CAPTCHAs and payments; you tap **Done** or **I can't** |

## All 25 tools

| See | Touch | Type | Move around | Phone | People | Flow |
|---|---|---|---|---|---|---|
| `get_screen` `screenshot` `find` | `tap` `long_press` `swipe` `drag` `pinch` `scroll_until` `set_value` | `type_text` `edit` | `press_key` `open_app` `open_link` `apps` | `device` | `notifications` `call` `message` `file` | `wait_for` `run_steps` `routine` `ask_user` |

Every human action and the button that does it is in [`docs/ACTIONS.md`](docs/ACTIONS.md), with what has
been verified on which device. Add `?tools=core` to the MCP link to show the AI only the 15 everyday
tools; the rest still work when called by name.

<details>
<summary><b>Tool details</b></summary>

- `get_screen` is the screen reader: one line per element with an id the AI acts on, and on-device OCR
  for text that only exists as pixels (`ocr=true`, automatic when the accessibility tree is nearly empty).
  `screenshot` adds numbered boxes that match the ids.
- `device` covers Quick Settings and the volume keys: Wi-Fi, Bluetooth, DND, dark mode, torch, flight
  mode, rotation, battery saver, volume, brightness, ringer, media keys, wake, unlock, alarm, timer.
  It checks Android's own state first and touches nothing if it is already right.
- `set_value` sets a switch, slider, text field, dropdown or settings row, and taps only if needed.
- `routine` saves a sequence of calls on the phone as a new button with `{{params}}`; running it costs one
  call and no model turns inside.
- `apps` lists, opens App info, force-stops, clears, uninstalls and installs apps, VAYU included: your AI
  can update VAYU and it comes back with the same link.
- Old names `tap_text` and `list_apps` still work.

</details>

<details>
<summary><b>Files between the AI and the phone</b></summary>

Bytes go through your relay, never through the AI's context, so a 100 MB video costs about 40 tokens.

- **AI → phone:** `curl -sT clip.mp4 "<relay>/files/<key>?name=clip.mp4"` returns a url; then
  `file action=send url=…`. Small files can go inline: `file action=send name=x.jpg data=<base64>`.
  Videos land in `Movies/VAYU`, photos in `Pictures/VAYU` (indexed at once, so they are the newest item in
  Gallery and in share pickers), everything else in `Download/VAYU`.
- **Phone → AI:** `file action=get latest=photo|video|screenshot|download` or `path=…` returns a download
  url for 1 hour; `view=true` also shows an image.
- `file action=list` prints the newest files and the exact upload command for this phone.
- Needs *Move files with your AI* (All files access) in the app. The relay keeps files for 1 hour,
  up to 500 MB each, while the phone is connected.

</details>

## FAQ

<details>
<summary><b>Does it need root, a PC or ADB?</b></summary>

No. VAYU is an ordinary app that uses Android's Accessibility service to read the screen and perform
gestures, the same service screen readers use. The phone connects out to your relay over the internet.
</details>

<details>
<summary><b>Which phones does it run on?</b></summary>

Android 9 and newer. It is tested on a Samsung Galaxy A30 (Android 11, One UI) and on an Android 11
emulator. iPhones can't run it: iOS doesn't let one app operate others.
</details>

<details>
<summary><b>What does it cost?</b></summary>

The app is free and open source. The relay runs on Render's free plan, which sleeps when idle; the app
pings it every 10 minutes to keep it awake. You use the AI subscription you already have.
</details>

<details>
<summary><b>Who can reach my phone?</b></summary>

Whoever has your MCP link, and only through your own relay. The key in the link is random and per
install; **New link** replaces it, and **Kill** cuts the connection from the phone.
</details>

<details>
<summary><b>Does the AI get screenshots of everything?</b></summary>

No. By default it gets the screen as short text lines. It gets an image only when it calls `screenshot`.
</details>

<details>
<summary><b>Which AI works best?</b></summary>

Any client that supports remote MCP servers over Streamable HTTP. It was built and measured with Claude;
ChatGPT's developer-mode connectors and Claude Code use the same link.
</details>

## Develop

```bash
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

```bash
cd relay && npm ci && npm test
```

```bash
node relay/scripts/e2e.js <mcp-link>
```

`e2e.js` presses every button on a live phone through the relay and checks each reply;
`measure.js` reruns the cost comparison above. To build an APK with a relay built in:
`./gradlew assembleRelease -Pvayu.relayUrl=https://your-relay.onrender.com`.

<details>
<summary><b>Repo layout</b></summary>

| Path | What |
|---|---|
| `app/` | Android app `com.vayu.agent` (Kotlin, Jetpack Compose) |
| `app/.../screen/` | Screen → compact text, stable ids, diffs (pure Kotlin, unit-tested) |
| `app/.../a11y/` | Accessibility service: tree, gestures, settle detection, screenshots, Volume Down kill |
| `app/.../overlay/` | The glowing pointer and the glass control pill |
| `app/.../ui/` | The app's liquid-glass UI (`Glass.kt` draws refraction without blur, which Android 11 lacks) |
| `app/.../tools/` | The executor (`ToolRouter.kt`) and one file per group of buttons |
| `relay/` | Node MCP relay; `relay/shared/tools.json` holds the tool definitions |
| `render.yaml` | Render Blueprint used by the Deploy button (`autoDeployTrigger: off`, so pushes here don't redeploy your relay) |
| `docs/` | `ACTIONS.md` (every action and its status), `RESULTS.md` (measurements), `PLAN.md` (log) |

</details>

Issues and pull requests are welcome. Please run the tests above, and say which phone and Android
version you tried on.

---

<p align="center">
  <img src="docs/assets/avatar.png" alt="VAYU's avatar: a glass orb with a white pointer riding currents of air" width="96"><br>
  <sub><b>Vayu</b> (वायु) is Sanskrit for wind. You don't see it; you see what it moves.<br>
  Apache 2.0 · Made for people who'd rather say it than tap it.</sub>
</p>
