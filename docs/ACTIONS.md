# What a human does with a phone → which VAYU button does it

Every row is one thing a person does with their thumb. The AI presses **one button** (one MCP call)
instead of composing taps, reading screenshots or writing code. Status is filled from real runs
(emulator = Android 11 AOSP image; A30 = the real Galaxy A30, One UI, Android 11).

Legend: ✅ verified · 🟡 built, not yet verified on that device · ❌ not possible / not built

## See

| Human action | Button | How | Status |
|---|---|---|---|
| Look at the screen | `get_screen` | Accessibility tree → one line per element with an id | ✅ emulator ✅ A30 |
| Read text inside pictures / games / canvas | `get_screen` (auto OCR) | On-device OCR runs by itself when the tree is thin | planned |
| Look at a picture when text is not enough | `get_screen image=true` | Screenshot with numbered boxes on every element (ids match the text) | planned |
| Zoom into one thing | `get_screen image=true id=N` | Crop around element N | planned |
| Read a whole long page / chat | `get_screen scroll_all=true` | Scrolls to the end, returns every line once | planned |
| Read full long texts | `get_screen full=true` | No 80-char cut | planned |
| Find something on screen | `find` | Word search over labels, hints, ids | ✅ |
| Check battery, Wi-Fi, volume, time, lock | `device action=status` | System APIs, no screen | planned |
| Read notifications | `notifications action=list` | Notification listener | planned |

## Touch

| Human action | Button | How | Status |
|---|---|---|---|
| Tap a thing | `tap id=` / `tap text=` / `tap x= y=` | Gesture at the element centre | ✅ |
| Double tap (like, zoom) | `tap double=true` | Two strokes in one gesture | planned |
| Hold (long press: app menu, select text) | `long_press` | Hold gesture; returns the menu that opened | planned |
| Scroll / swipe | `swipe direction=` | Finger swipe in the screen or inside a list id | ✅ |
| Fling fast | `swipe fast=true` | Short-duration swipe | planned |
| Scroll to the very top / bottom | `swipe to_end=true` | Repeats until nothing moves | planned |
| Pull to refresh | `swipe direction=up` at the top of a list | | planned |
| Swipe an item away (archive, dismiss) | `swipe id= direction=left/right` | Swipe inside the item | ✅ |
| Scroll until something appears | `scroll_until text=` | Swipe + check, max 10 | ✅ |
| Drag and drop (move icon, reorder) | `drag from_id= to_id=` | Hold, then move (continued stroke) | planned |
| Pinch zoom in / out | `pinch direction=in/out` | Two-finger gesture | planned |
| Turn a switch on/off (only if needed) | `set_value id= value=on` | Reads state first; taps only if different | planned |
| Move a slider (brightness, volume, seek) | `set_value id= value=70%` | Accessibility set-progress | planned |
| Pick from a dropdown | `set_value id= value="Option"` | Opens it, taps the option | planned |

## Type

| Human action | Button | How | Status |
|---|---|---|---|
| Type into a field | `type_text` | Set text (paste fallback) | ✅ |
| Type and press Enter/Search/Send | `type_text submit=true` | IME action | ✅ |
| Add to existing text | `type_text append=true` | | ✅ |
| Clear a field | `edit action=clear` | | planned |
| Delete characters (backspace) | `edit action=backspace count=` | Removes before the cursor | planned |
| Select all / copy / cut / paste | `edit action=select_all/copy/cut/paste` | Accessibility text actions | planned |
| Copy any text on screen | `edit action=copy id=` | Puts that element's text on the clipboard | planned |
| Put text on the clipboard | `edit action=set_clipboard text=` | | planned |
| Read the clipboard | `edit action=get_clipboard` | Brief invisible window (Android 10+ rule) | planned |
| Hide the keyboard | `edit action=hide_keyboard` | Back only when the keyboard is open | planned |

## Move around

| Human action | Button | How | Status |
|---|---|---|---|
| Back / Home / Recents | `press_key` | Global actions | ✅ |
| Go to the previous app | `press_key key=previous_app` | VAYU remembers the last app | planned |
| Pull down notifications / quick settings | `press_key key=notifications/quick_settings` | | ✅ |
| Lock the phone | `press_key key=lock` | | 🟡 |
| Take a screenshot into the Gallery | `press_key key=save_screenshot` | | planned |
| Power menu / split screen | `press_key key=power_menu/split_screen` | | planned |
| Open an app | `open_app name=` | Fuzzy name → launcher intent | ✅ |
| Open a website / deep link | `open_link url=` | | ✅ |
| Search the web | `open_link search=` | Web search intent | planned |
| Open a Settings page | `open_link settings=wifi` | 40 named pages | planned |

## Apps

| Human action | Button | How | Status |
|---|---|---|---|
| List apps | `apps action=list` | | ✅ (was list_apps) |
| What app is open | `apps action=current` | | planned |
| App info | `apps action=info name=` | | planned |
| Force stop / close an app | `apps action=force_stop name=` | App info → Force stop → confirm | planned |
| Uninstall (hold icon → Uninstall) | `apps action=uninstall name=` | System uninstall dialog → confirm → verify gone | planned |
| Clear cache / clear data | `apps action=clear_cache/clear_data name=` | App info → Storage → button → confirm | planned |
| Install an APK (incl. updating VAYU itself) | `apps action=install path=/url=` | Package installer → Install | planned |

## Device

| Human action | Button | How | Status |
|---|---|---|---|
| Wi-Fi, Bluetooth, flight mode, torch, location, hotspot, DND, data, rotation, power saving, dark mode on/off | `device action=toggle name= state=` | Opens quick settings, flips the tile only if needed, verifies, closes | planned |
| Volume up/down/set/mute | `device action=volume` | AudioManager, no UI | planned |
| Brightness | `device action=brightness level=` | System setting (or the quick-settings slider) | planned |
| Play / pause / next / previous | `device action=media key=` | Media key | planned |
| Torch | `device action=torch state=` | Camera torch API | planned |
| Ring / vibrate / silent | `device action=ringer mode=` | | planned |
| Wake the screen | `device action=wake` | Turn-screen-on window | planned |
| Unlock | `device action=unlock pin=` | Dismiss keyguard; types the PIN if one is set | planned |
| Set an alarm | `device action=alarm hour= minute=` | Clock intent, no UI | planned |
| Start a timer | `device action=timer seconds=` | Clock intent, no UI | planned |

## Talk to people

| Human action | Button | How | Status |
|---|---|---|---|
| Call a number | `call number=` | Dialer prefilled → Call button | planned |
| Hang up | `call action=end` | In-call End button | planned |
| Send SMS / WhatsApp / email / Telegram | `message app= to= text= send=true` | Prefilled compose intent → Send button | planned |
| Share text to any app | `message app=<name> text=` | Share intent to that app | planned |
| Open / reply to / dismiss a notification | `notifications action=open/reply/dismiss id=` | Notification actions, inline reply | planned |
| Press a notification button (Mark as read…) | `notifications action=press id= button=` | | planned |
| Clear all notifications | `notifications action=clear_all` | | planned |

## Files

| Human action | Button | How | Status |
|---|---|---|---|
| Get a file from the AI onto the phone | `file action=send url=/data=` | Through the relay; lands in Gallery/pickers | ✅ emulator |
| Give a phone file to the AI | `file action=get latest=/path=` | Upload to relay → link | ✅ emulator |
| See newest files | `file action=list` | | ✅ emulator |
| Open a file in an app | `file action=open path= app=` | View intent | planned |
| Share a file to an app (post to Instagram…) | `file action=share path=/latest= app=` | Share intent straight into the app | planned |
| Delete a file | `file action=delete path=` | | planned |

## Flow

| Human action | Button | How | Status |
|---|---|---|---|
| Wait a moment | `wait_for ms=` | | planned |
| Wait until something appears / goes | `wait_for text=` | | ✅ |
| Do several known steps at once | `run_steps` | One call, stops at first failure | ✅ |
| Save a sequence as a new button | `routine action=save name= steps=` | Stored on the phone, `{{param}}` placeholders | planned |
| Press a saved button | `routine action=run name= args=` | Zero model calls inside | planned |
| Ask the human (OTP, CAPTCHA, payment) | `ask_user` | Pill on screen, waits for Done | ✅ |
| Tell the human something (no wait) | `ask_user wait=false` | | planned |
