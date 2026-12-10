VAYU turns an Android phone into a computer your AI can use. Claude, ChatGPT or Claude Code connect over MCP, then read the screen, tap, type and scroll, and you see every move as a glowing pointer.

## Install

1. Download `vayu-v2.3.0.apk` below and install it. Android asks you to allow installs from your browser.
2. Open VAYU and follow **Set up your relay**:
   - **Deploy:** sign in to Render (free) and tap **Deploy Blueprint**. Wait until the service says **Live**.
   - **Connect:** on the phone, open the relay's address and tap **Connect VAYU to this relay**. You can also copy the address and switch back to VAYU, or paste it.
3. Finish setup in the app: turn on Accessibility for VAYU and turn battery optimisation off.
4. Tap **Copy** under *Your MCP link* and add the link to your AI as a custom connector.

Or deploy the relay from a computer:

[![Deploy to Render](https://render.com/images/deploy-to-render-button.svg)](https://render.com/deploy?repo=https://github.com/entropyyt014-ops/V.A.Y.U-Agent)

Each install has its own secret link, and the relay runs on your own Render account. **New link** in the app replaces the link.

## What's in it

- **One-call actions:** switches, sliders and dropdowns, device toggles, apps, notifications, messages, calls, files, routines, plus `run_steps` to chain several steps in one call.
- **Measured** on 6 tasks: 30 → 6 calls, 9,363 → 989 reply characters, 232 s → 87 s. See [docs/RESULTS.md](https://github.com/entropyyt014-ops/V.A.Y.U-Agent/blob/main/docs/RESULTS.md).
- **Screen as text:** one screen costs 70–170 tokens. A screenshot costs about 1,420.
- **Liquid-glass app**, a glowing AI pointer and a floating control pill.
- **Kill switch:** hold STOP on the pill, the Quick Settings tile, the notification, or press Volume Down three times.
- **Updates itself:** your AI can send a new APK and VAYU installs it over its old self, keeping the same link.

Tested on a Samsung Galaxy A30 with Android 11, and on an Android 11 emulator.
