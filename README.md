<div align="center">

<img src="docs/media/hero.svg" width="100%" alt="VAYU: your AI, with hands on your phone. Aurora the bot points at a phone screen while the AI taps, types and scrolls.">

[![Download APK](https://img.shields.io/github/v/release/entropyyt014-ops/V.A.Y.U-Agent?style=for-the-badge&label=Download%20APK&logo=android&logoColor=white&labelColor=1A1A1A&color=FFD84D)](https://github.com/entropyyt014-ops/V.A.Y.U-Agent/releases/latest/download/vayu.apk)
&nbsp;
[![Deploy your relay](https://img.shields.io/badge/Deploy%20your%20relay-Render-1A1A1A?style=for-the-badge&logo=render&logoColor=white)](https://render.com/deploy?repo=https://github.com/entropyyt014-ops/V.A.Y.U-Agent)

![Android 9+](https://img.shields.io/badge/Android-9%2B-1A1A1A?style=flat-square&logo=android&logoColor=FFD84D)
![MCP](https://img.shields.io/badge/MCP-Claude%20%C2%B7%20ChatGPT%20%C2%B7%20Claude%20Code-1A1A1A?style=flat-square)
![Tokens](https://img.shields.io/badge/tokens-%E2%88%9269%25%20measured-FFD84D?style=flat-square&labelColor=1A1A1A)
![License](https://img.shields.io/badge/license-Apache%202.0-1A1A1A?style=flat-square)

Claude, ChatGPT or Claude Code reads your Android screen, then taps, types and scrolls.<br>
**Aurora**, a small bot, runs to every button it presses, so you see each move.

</div>

## Watch it work

<p align="center">
<a href="docs/media/vayu-film.mp4"><img src="docs/media/vayu-film.webp" width="100%" alt="33-second VAYU film: the AI reads a Settings screen as text, taps Dark theme, the live task screen counts tokens, and Aurora holds STOP to kill the session."></a>
</p>
<p align="center"><sub>33 s, loops. <a href="docs/media/vayu-film.mp4">Full-quality MP4 (1080p)</a></sub></p>

---

## How it works

<p align="center">
<img src="docs/media/flow.svg" width="100%" alt="Your AI talks MCP over HTTPS to your relay on Render; VAYU on your phone dials out to the relay over WebSocket.">
</p>


The phone dials out to the relay, so it needs no public IP and no open port.
Every install is its own: your phone gets a secret link, and the relay runs on **your** Render account.

## What you get

<p align="center">
<img src="docs/media/metrics.svg" width="100%" alt="Measured on 6 real tasks: 30 to 6 calls, 9,363 to 989 reply characters, 189,668 to 58,886 tokens without prompt caching.">
</p>

<table>
<tr>
<td width="33%" valign="top">

**👀 Reads the screen as text**<br>
One short line per button, like `[12] switch "Dark mode" =off`. A screen costs 70 to 170 tokens; a screenshot costs about 1,400.

</td>
<td width="33%" valign="top">

**👆 One call, one job**<br>
Toggles, sliders, apps, messages, calls, files and alarms are single buttons, so the AI makes 1 call where it used to make 5.

</td>
<td width="33%" valign="top">

**🤖 Aurora shows every move**<br>
The bot glides to each target and points at it, then disappears when idle so your phone stays fast.

</td>
</tr>
<tr>
<td valign="top">

**💸 Measured, not guessed**<br>
6 real tasks: 30 → 6 calls, −69% tokens, 232 s → 87 s. Numbers in [`docs/RESULTS.md`](docs/RESULTS.md).

</td>
<td valign="top">

**✋ You stay in charge**<br>
Take over, Stop or Kill from the pill, the notification, a Quick Settings tile, or Volume Down ×3.

</td>
<td valign="top">

**🔁 Routines cost zero tokens**<br>
Save a sequence once; run it from the AI in one call, or from the app's home screen with no AI at all.

</td>
</tr>
</table>

## Meet Aurora

<p align="center">
<img src="docs/assets/aurora-lineup.svg" width="560" alt="Aurora waving, pointing and working">
</p>

<p align="center"><sub>Says hi &nbsp;·&nbsp; points at what it taps &nbsp;·&nbsp; works through your task</sub></p>

Aurora is the AI's hand on your screen. It moves with cheap view transforms only (no redrawing), and its
layer is removed 4.5 s after the last action, so it costs nothing while your AI is quiet.
The art comes from one script, [`tools/art/aurora.py`](tools/art/aurora.py).

## Set up in 10 minutes (all free)

1. **Install the app.** Tap **Download APK** above and open the file. Android asks you to allow installs from your browser once.
2. **Deploy your relay.** In VAYU, tap **Set up your relay › Deploy**. Render opens: sign in (GitHub, Google or email),
   tap **Deploy Blueprint** and wait until it says **Live** (about 3 minutes).
3. **Connect.** On the phone, open the relay's address (`https://vayu-relay-….onrender.com`) and tap
   **Connect VAYU to this relay**. Or copy the address and switch back to VAYU: it picks it up from the clipboard.
4. **Finish setup** in the app: *Accessibility › Installed apps › VAYU › On*, and battery optimisation off.
5. **Add VAYU to your AI.** When the chip says **Ready**, tap **Copy MCP link** on the home screen:

<details>
<summary><b>Claude</b> (web and app)</summary>

Settings › Connectors › Add custom connector › paste the link.
</details>

<details>
<summary><b>ChatGPT</b></summary>

Settings › Connectors › Advanced › Developer mode › Create › paste the link.
</details>

<details>
<summary><b>Claude Code</b></summary>

```bash
claude mcp add --transport http vayu <link>
```
</details>

6. **Try it:** *"Open Settings on my phone and turn on dark mode."*

> [!IMPORTANT]
> The link contains your phone's secret key. Anyone with it can use the phone. **New link** in the app replaces it.
> One relay can serve several phones; each has its own link and only sees its own phone.

> [!TIP]
> Use the release APK. The debug build is not compiled ahead of time and its screens run several times slower.

## You stay in charge

| Control | Where | What it does |
|---|---|---|
| **✋ Take over** | pill, app, notification | Pauses the AI until you tap **Resume** |
| **■ STOP** | pill, app, notification | Cancels the current action; the AI is refused until **Resume** |
| **⏻ Kill** | hold STOP on the pill, Quick Settings tile **Kill VAYU**, app, notification, Volume Down ×3 | Disconnects from the relay and refuses everything until you re-arm it in the app |
| **🙋 ask_user** | started by the AI | Hands over for OTPs, CAPTCHAs and payments; you tap **Done** or **I can't** |

## The 25 buttons

Each tool is one thing a person does with their thumb, so the AI presses one button instead of
composing taps and reading screenshots. The full map is in [`docs/ACTIONS.md`](docs/ACTIONS.md).

| 👀 See | 👆 Touch | ⌨️ Type | 🧭 Move around | 📱 Phone | 💬 People | 🔁 Flow |
|---|---|---|---|---|---|---|
| `get_screen` `screenshot` `find` | `tap` `long_press` `swipe` `drag` `pinch` `scroll_until` `set_value` | `type_text` `edit` | `press_key` `open_app` `open_link` `apps` | `device` | `notifications` `call` `message` `file` | `wait_for` `run_steps` `routine` `ask_user` |

<details>
<summary><b>More about the buttons</b></summary>

- `get_screen` is the screen reader: one line per element (`[12] switch "Dark theme" =off`), ids the AI
  acts on, on-device OCR for text that only exists as pixels (`ocr=true`, also automatic when the
  accessibility tree is nearly empty). `screenshot` adds numbered boxes that match the ids.
- `device` covers what Quick Settings and the volume keys do: Wi-Fi, Bluetooth, DND, dark mode, torch,
  flight mode, rotation, battery saver (checks Android's own state first and touches nothing if it is
  already right), volume, brightness, ringer, media keys, wake, unlock, alarm, timer.
- `routine` saves a sequence of calls on the phone as a new button with `{{params}}`; running it costs one
  call and zero model turns inside.
- Old names `tap_text` and `list_apps` still work.
- **Smaller tool list:** add `?tools=core` to the MCP link to expose only the 15 everyday tools
  (get_screen, screenshot, tap, long_press, swipe, type_text, set_value, press_key, wait_for, open_app,
  open_link, device, run_steps, ask_user, file). Every tool still works when called by name.
</details>

<details>
<summary><b>Files between the AI and the phone</b></summary>

Bytes go through the relay, never through the AI's context, so a 100 MB video costs about 40 tokens.

- **AI → phone:** `curl -sT clip.mp4 "<relay>/files/<key>?name=clip.mp4"` → url → `file action=send url=…`.
  Small files can go inline: `file action=send name=x.jpg data=<base64>`.
  Videos land in `Movies/VAYU`, photos in `Pictures/VAYU` (indexed at once: newest item in Gallery and in
  Instagram/WhatsApp pickers), everything else in `Download/VAYU`.
- **Phone → AI:** `file action=get latest=photo|video|screenshot|download` or `path=…` → a download url (1 h);
  `view=true` also shows an image.
- `file action=list` prints the newest files and the exact upload command for this phone.
- Needs **Setup › Let VAYU move files** (All files access) in the app. The relay keeps files 1 h, max 500 MB each,
  only while the phone is connected.
</details>

<details>
<summary><b>Why it is cheap on tokens</b></summary>

- `get_screen` returns one short line per element and the AI acts by id. Ids stay stable while an element is on screen.
- Every action waits for the UI to settle, then returns **only what changed** (`~ [12] switch "Dark mode" =on`).
- Screenshots are opt-in and downscaled; OCR reads text inside images without sending an image.
- `run_steps` runs a known sequence in one call and stops at the first failed `expect`.
- One-call buttons replace multi-turn flows. Each model turn re-reads the whole conversation, so the
  number of calls, not the size of one reply, drives the bill. Measured numbers: [`docs/RESULTS.md`](docs/RESULTS.md).
</details>

## For developers

<details>
<summary><b>Repo layout</b></summary>

| Path | What |
|---|---|
| `app/` | Android app `com.vayu.agent` (Kotlin, Compose UI) |
| `app/.../screen/` | Screen → compact text, stable ids, diffs (pure Kotlin, unit-tested) |
| `app/.../a11y/` | Accessibility service: tree, gestures, settle detection, screenshots, Volume-Down kill |
| `app/.../overlay/` | Aurora bot layer (moves by view transforms only; hidden when idle) and the control pill |
| `app/.../ui/` | The app: Home, Live task, Settings (flat Compose, paper and ink) |
| `app/.../tools/` | The executor (`ToolRouter.kt`) and one file per group of buttons |
| `tools/art/aurora.py` | Generates the Aurora bot, the app icons and the README art; edit it, not the XML |
| `relay/` | Node MCP relay for Render; `relay/shared/tools.json` holds the tool definitions |
| `relay/scripts/e2e.js` | Calls every button on a live phone through the relay and checks the reply |
| `relay/scripts/measure.js` | Same tasks done with primitives vs buttons: calls, reply size, time, token model |
| `docs/PLAN.md` | Phase status and decisions |
</details>

<details>
<summary><b>Build and test</b></summary>

```bash
./gradlew :app:testDebugUnitTest :app:assembleRelease   # app
cd relay && npm ci && npm test                           # relay
node relay/scripts/e2e.js <mcp-link>                     # every button on a live phone
```

- The relay deploys to Render from `render.yaml` (the free plan sleeps when idle; the app pings it every 10 minutes).
  `autoDeployTrigger: off` keeps pushes here from redeploying relays other people deployed with the button.
- Build an APK with a relay built in: `./gradlew assembleRelease -Pvayu.relayUrl=https://your-relay.onrender.com`.
- Publishing a GitHub release builds the APK and attaches it as `vayu-<tag>.apk` and `vayu.apk`
  (the **Download APK** button always points at the newest `vayu.apk`). It refuses to attach an APK
  whose `versionName` does not match the tag.
- A release built from the wrong commit: **Actions › Republish release › Run workflow** deletes it and rebuilds it
  from the commit you give, then checks the downloaded `vayu.apk`.
</details>

---

<div align="center">

<a href="https://www.youtube.com/@AceBuilds333"><img src="docs/media/creator.svg" width="100%" alt="Developed by Aryan Sharma, creator of VAYU at ACE BUILDS. YouTube @AceBuilds333, Instagram @acebuilds777."></a>

[![YouTube](https://img.shields.io/badge/YouTube-@AceBuilds333-FF0000?style=for-the-badge&logo=youtube&logoColor=white)](https://www.youtube.com/@AceBuilds333)
&nbsp;
[![Instagram](https://img.shields.io/badge/Instagram-@acebuilds777-E4405F?style=for-the-badge&logo=instagram&logoColor=white)](https://www.instagram.com/acebuilds777/)

<sub>Developed by Aryan Sharma &nbsp;·&nbsp; Apache 2.0 license &nbsp;·&nbsp; README art is generated by <a href="docs/media/src"><code>docs/media/src</code></a></sub>

</div>
