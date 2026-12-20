VAYU turns an Android phone into a computer your AI can use. Claude, ChatGPT or Claude Code connect over MCP, then read the screen, tap, type and scroll. 2.5 adds an opt-in **live mode** and a check-in tool that hands every AI the full VAYU guide.

## Install

1. Download **`vayu.apk`** below (the same file as `vayu-v2.5.0.apk`) and open it. It installs over 2.4.0 and keeps your relay link.
2. **Redeploy your relay** (Render › your relay › Manual Deploy, from `main`). Without it, the app works as before, with no live mode.
3. New here? Open VAYU and follow **Set up your relay**, then tap **Copy MCP link** and add it to your AI as a custom connector.

## What's new

- **`vayu` check-in tool.** Your AI calls it first. It answers even while the phone is offline: online or not, which mode you are in, and the full guide. The guide also comes as MCP instructions, a resource (`vayu://skill`), a prompt, and `<relay>/skill.md`.
- **Live mode (beta, opt-in).** `vayu action=live` streams the screen to your AI about once a second. Every action then returns a fresh frame, and `vayu action=frame` returns the current one. Text mode stays the default.
  - Use it for games, video, maps, camera and canvas apps: screens text cannot describe.
  - It does not make the AI faster per step, and a frame costs about 800 to 1,000 tokens against 70 to 170 for a text screen.
  - It needs Android 11 or newer.
  - No frames are sent while you have control, after STOP, or during `ask_user`. Live mode turns itself off 2 minutes after the AI's last call.
  - The Home chip says **● Live: AI sees screen** and the pill says **● Live**.
- **Watch in a browser.** `<relay>/live/<your key>` shows the stream.
- **Safer releases.** A release refuses an APK whose version does not match its tag.

## Tested

- Live mode on a Xiaomi tablet (Android 16): frames on switch, a fresh frame after an action, frames on change, none back in text mode.
- Relay: 23 automated tests, including live mode with a simulated phone.
- **Not yet tested:**
  - Pausing during Take over, STOP and `ask_user` on a real phone.
  - Performance on 4 GB phones such as the Galaxy A30.

Tell us how it runs.
