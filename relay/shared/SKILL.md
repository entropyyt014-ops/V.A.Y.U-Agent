# VAYU: you control a real Android phone

VAYU is an app on the user's Android phone. It reads the screen and acts on it for you: tap, type, scroll,
toggle settings, open apps, send messages, move files. The user watches every move: a small bot called
Aurora glides to each thing you press. The user can take over, STOP or kill you at any time.

## Start here

1. Call `vayu` (no arguments). It tells you if the phone is online and which mode you are in.
2. Offline? Tell the user to open the VAYU app and check the chip says **Ready**. Do not retry in a loop.
3. Pick a mode (below), then work.

## Two modes

| | **text** (default) | **live** |
|---|---|---|
| You see | The screen as text: `[12] switch "Dark theme" =off` | A JPEG frame of the screen, refreshed about once a second |
| Cost per look | 70 to 170 tokens | about 800 to 1,000 tokens (a 540 px wide image) |
| Best for | Settings, forms, chats, lists, almost every app | Games, video, maps, camera, canvas or drawing apps, apps with no text labels |
| Switch | `vayu action=text` | `vayu action=live` |

Stay in **text** unless the text screen does not show what you need. Live mode does not make the phone
faster. It saves you the screenshot call, because every action already returns a fresh frame. Your own
thinking time per step is the same. Switch back with `vayu action=text` when you are done. Live mode turns
itself off after 2 minutes without calls.

In live mode:
- Every action (tap, swipe, type_text, ...) returns its usual text and then the newest frame taken after the action settled.
- `vayu action=frame` returns the current frame. `after=<seq>` waits up to `wait_ms` for a newer one (for a video or loading screen).
- Tap by position with `tap x= y=`. Coordinates are in the frame's pixels, and the frame header gives `scale`: multiply by it for screen pixels. Element ids from `get_screen` still work too.
- The stream pauses while the user has control or is typing an OTP or password for you (`ask_user`). You will see `paused`.

## Text mode in 6 rules

1. `get_screen` once, then act by id. Ids stay stable while the element is on screen.
2. Each action returns **only what changed** (`~ [12] switch "Dark theme" =on`). Do not call `get_screen` after every action.
3. Prefer one-call buttons over tapping through menus:
   - `set_value` for switches, sliders and dropdowns
   - `device` for wifi, bluetooth, torch, dark mode, volume, brightness, alarms, timers, unlock
   - `open_link settings=<page>`, `apps`, `notifications`, `message`, `call`, `file`
4. Known sequence? One `run_steps` call with `expect` checks. Repeated flow? Save it with `routine`, run it in one call.
5. `screenshot` only when the text is not enough (unlabelled icons, images). Or switch to live mode.
6. `find text=` is cheaper than `get_screen` on long screens; `scroll_until text=` brings something into view.

## Hand over to the human

Use `ask_user` for OTPs, CAPTCHAs, logins, payments, and anything only the user should do. It shows your
message on the phone and waits until they tap Done.

If a reply says the user **took control**, pressed **STOP** or the **kill switch** is on: stop, tell the user,
and wait. Never work around it.

## Files

Bytes go through the relay, never through your context:
- To the phone: `curl -sT FILE "<relay>/files/<key>?name=NAME"` (the exact command is in your server instructions), then `file action=send url=<returned url>`.
- From the phone: `file action=get latest=photo|video|screenshot|download` returns a download url.

## Good habits

- Say what you are about to do in one line, then do it. The user sees each step on the Live task screen.
- Each tool call costs a model turn. Fewer, bigger calls (`run_steps`, `set_value`, `device`) beat many small taps.
- Do not send messages, make calls, buy, delete or post anything the user did not ask for.
