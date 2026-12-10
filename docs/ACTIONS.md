# What a human does with a phone → which VAYU button does it

Every row is one thing a person does with their thumb. The AI presses **one button** (one MCP call)
instead of composing taps, reading screenshots or writing code. Status is filled from real runs
(emulator = Android 11 AOSP image; A30 = the real Galaxy A30, One UI, Android 11).

Legend: ✅ verified · 🟡 built, not yet verified on that device · ❌ not possible / not built.
Emulator checks are scripted in `relay/scripts/e2e.js` (48 checks plus an install + uninstall check given a test APK, run through the relay exactly as an AI
calls them). The 2026-12-10 A30 pass (`docs/PLAN.md` log) covered toggles, timer, notification buttons, set_value, App info actions, install/uninstall, self-update, typing and editing; other rows are emulator-only.

## See

| Human action | Button | How | Status |
|---|---|---|---|
| Look at the screen | `get_screen` | Accessibility tree → one line per element with an id | ✅ emulator ✅ A30 |
| Read text inside pictures / games / canvas | `get_screen ocr=true` (also automatic when the tree is thin) | On-device ML Kit OCR, ids you can tap | ✅ emulator (explicit); auto 🟡 |
| Look at a picture when text is not enough | `screenshot` | Downscaled screenshot with numbered boxes on every element (ids match the text) | ✅ emulator |
| Zoom into one thing | `screenshot id=N` | Crop around element N | 🟡 |
| Read a whole long page / chat | `get_screen scroll_all=true` | Scrolls to the end, returns every line once | 🟡 |
| Read full long texts | `get_screen full=true` | No 80-char cut | 🟡 |
| Find something on screen | `find` | Word search over labels, hints, ids | ✅ |
| Check battery, Wi-Fi, volume, time, lock | `device action=status` | System APIs, no screen | ✅ emulator |
| Read notifications | `notifications action=list` | Notification listener | ✅ emulator |

## Touch

| Human action | Button | How | Status |
|---|---|---|---|
| Tap a thing | `tap id=` / `tap text=` / `tap x= y=` | Gesture at the element centre | ✅ |
| Double tap (like, zoom) | `tap double=true` | Two strokes in one gesture | ✅ emulator |
| Hold (long press: app menu, select text) | `long_press` | Hold gesture; returns the menu that opened | ✅ emulator |
| Scroll / swipe | `swipe direction=` | Finger swipe in the screen or inside a list id | ✅ |
| Fling fast | `swipe fast=true` | Short-duration swipe | 🟡 |
| Scroll to the very top / bottom | `swipe to_end=true` | Repeats until nothing moves | ✅ emulator |
| Pull to refresh | `swipe direction=down` at the top of a list | | 🟡 |
| Swipe an item away (archive, dismiss) | `swipe id= direction=left/right` | Swipe inside the item | ✅ |
| Scroll until something appears | `scroll_until text=` | Swipe + check, max 10 | ✅ |
| Drag and drop (move icon, reorder) | `drag from_id= to_id=` | Hold, then move (continued stroke) | 🟡 |
| Pinch zoom in / out | `pinch direction=in/out` | Two-finger gesture | ✅ emulator |
| Turn a switch on/off (only if needed) | `set_value id=/text= value=on` | Reads state first; taps only if different; a text label finds the switch in its row | ✅ emulator |
| Move a slider (brightness, volume, seek) | `set_value id=/text= value=70%` | Accessibility set-progress | ✅ emulator |
| Pick from a dropdown | `set_value id= value="Option"` | Opens it, taps the option | 🟡 |

## Type

| Human action | Button | How | Status |
|---|---|---|---|
| Type into a field | `type_text` | Set text (paste fallback) | ✅ |
| Type and press Enter/Search/Send | `type_text submit=true` | IME action | ✅ |
| Add to existing text | `type_text append=true` | | ✅ |
| Clear a field | `edit action=clear` | | 🟡 |
| Delete characters (backspace) | `edit action=backspace count=` | Removes before the cursor | ✅ emulator |
| Select all / copy / cut / paste | `edit action=select_all/copy/cut/paste` | Accessibility text actions | ✅ emulator |
| Copy any text on screen | `edit action=copy id=` | Puts that element's text on the clipboard | 🟡 |
| Put text on the clipboard | `edit action=set_clipboard text=` | | ✅ emulator |
| Read the clipboard | `edit action=get_clipboard` | Brief invisible window (Android 10+ rule) | ✅ emulator |
| Hide the keyboard | `edit action=hide_keyboard` | Back only when the keyboard is open | ✅ emulator |

## Move around

| Human action | Button | How | Status |
|---|---|---|---|
| Back / Home / Recents | `press_key` | Global actions | ✅ |
| Go to the previous app | `press_key key=previous_app` | VAYU remembers the last app | ✅ emulator |
| Pull down notifications / quick settings | `press_key key=notifications/quick_settings` | | ✅ |
| Lock the phone | `press_key key=lock` | | 🟡 |
| Take a screenshot into the Gallery | `press_key key=save_screenshot` | | 🟡 |
| Power menu / split screen | `press_key key=power_menu/split_screen` | | 🟡 |
| Open an app | `open_app name=` | Fuzzy name → launcher intent | ✅ |
| Open a website / deep link | `open_link url=` | | ✅ |
| Search the web | `open_link search=` | Web search intent, else a Google results link | ✅ emulator |
| Open a Settings page | `open_link settings=wifi` | 40 named pages | ✅ emulator |

## Apps

| Human action | Button | How | Status |
|---|---|---|---|
| List apps | `apps action=list` | | ✅ (was list_apps) |
| What app is open | `apps action=current` | | ✅ emulator |
| App info | `apps action=info name=` | | ✅ emulator |
| Force stop / close an app | `apps action=force_stop name=` | App info → Force stop → confirm | ✅ emulator |
| Uninstall (hold icon → Uninstall) | `apps action=uninstall name=` | System uninstall dialog → confirm → verify gone | ✅ emulator |
| Clear cache / clear data | `apps action=clear_cache/clear_data name=` | App info → Storage → button → confirm | ✅ emulator |
| Install an APK (incl. updating VAYU itself) | `apps action=install path=/url=` | Package installer → Install; first time switches on "Install unknown apps" (Android 11 restarts VAYU) | ✅ emulator (other apps; self-update untested) |

## Device

| Human action | Button | How | Status |
|---|---|---|---|
| Wi-Fi, Bluetooth, flight mode, torch, location, hotspot, DND, data, rotation, power saving, dark mode on/off | `device action=toggle name= value=on/off` | Reads Android's own state first (no UI if already right); DND, rotation and Bluetooth switch directly when access allows; else finds the tile by name, taps, verifies, closes | ✅ emulator (DND direct; dark mode via Settings switch) |
| Volume up/down/set/mute | `device action=volume` | AudioManager, no UI | ✅ emulator |
| Brightness | `device action=brightness value=` | System setting (or the quick-settings slider) | ✅ emulator (quick-settings slider; system setting needs Modify system settings) |
| Play / pause / next / previous | `device action=media value=` | Media key | ✅ emulator |
| Torch | `device action=torch value=` | Camera torch API | 🟡 (the emulator has no flash) |
| Ring / vibrate / silent | `device action=ringer value=` | | ✅ emulator |
| Wake the screen | `device action=wake` | Turn-screen-on window | ✅ emulator |
| Unlock | `device action=unlock pin=` | Dismiss keyguard; types the PIN if one is set | 🟡 |
| Set an alarm | `device action=alarm value=7:30` | Clock intent, no UI | ✅ emulator |
| Start a timer | `device action=timer value=90s` | Clock intent, no UI | ✅ emulator |

## Talk to people

| Human action | Button | How | Status |
|---|---|---|---|
| Call a number | `call number=` | Direct call with the Phone permission, else dialer prefilled → Call button | ✅ emulator |
| Hang up | `call action=end` | Telecom end call, else the in-call End button | ✅ emulator |
| Send SMS / WhatsApp / email / Telegram | `message app= to= text= send=true` | Prefilled compose intent → Send button | ✅ emulator (SMS) |
| Share text to any app | `message app=<name> text=` | Share intent to that app | 🟡 |
| Open / reply to / dismiss a notification | `notifications action=open/reply/dismiss id=` | Notification actions, inline reply | ✅ emulator (real SMS answered from its notification) |
| Press a notification button (Mark as read…) | `notifications action=press id= button=` | | 🟡 |
| Clear all notifications | `notifications action=clear_all` | | 🟡 |

## Files

| Human action | Button | How | Status |
|---|---|---|---|
| Get a file from the AI onto the phone | `file action=send url=/data=` | Through the relay; lands in Gallery/pickers | ✅ emulator |
| Give a phone file to the AI | `file action=get latest=/path=` | Upload to relay → link | ✅ emulator |
| See newest files | `file action=list` | | ✅ emulator |
| Open a file in an app | `file action=open path= app=` | View intent | 🟡 |
| Share a file to an app (post to Instagram…) | `file action=share path=/latest= app=` | Share intent straight into the app | 🟡 |
| Delete a file | `file action=delete path=` | | ✅ emulator |

## Flow

| Human action | Button | How | Status |
|---|---|---|---|
| Wait a moment | `wait_for ms=` | | ✅ emulator |
| Wait until something appears / goes | `wait_for text=` | | ✅ |
| Do several known steps at once | `run_steps` | One call, stops at first failure | ✅ |
| Save a sequence as a new button | `routine action=save name= steps=` | Stored on the phone, `{{param}}` placeholders | ✅ emulator |
| Press a saved button | `routine action=run name= args=` | Zero model calls inside | ✅ emulator |
| Ask the human (OTP, CAPTCHA, payment) | `ask_user` | Pill on screen, waits for Done | ✅ |
| Tell the human something (no wait) | `ask_user wait=false` | | ✅ emulator |
