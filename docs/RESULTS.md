# Measured: one-call buttons vs primitives

Run: `node relay/scripts/measure.js <mcp-link>` on 2026-12-09 and 2026-12-10, Android 11 emulator (AOSP image, release
build of VAYU, local relay). Each task is done twice from the same starting state:

- **primitive**: only `get_screen`, `tap`, `swipe`, `type_text`, `press_key`, `open_app`, reading element ids
  from the replies the way a model does. This is what any AI does without the buttons.
- **button**: the one-call tool (`device`, `open_link`, `notifications`, `run_steps`).

Primitive flows are scripted with perfect choices: no wrong taps, no extra screen reads, no retries. A real
model does worse, so the primitive column is a lower bound and the savings below are conservative.

## Results

| Task | Calls (turns) | Reply chars | Wall time (emulator) | Cost, no cache | Cost, cached, first task | Cost, cached, mid-conversation |
|---|---|---|---|---|---|---|
| Turn on Do Not Disturb | 3 → 1 | 1,638 → 19 | 25.1 s → 0.3 s | 20,766 → 9,670 (−53%) | 9,617 → 7,217 (−25%) | 4,431 → 2,031 (−54%) |
| Set a 90 second timer | 6 → 1 | 1,265 → 27 | 53.2 s → 2.8 s | 36,468 → 9,650 (−74%) | 12,206 → 7,197 (−41%) | 7,020 → 2,011 (−71%) |
| Search the web | 4 → 1 | 611 → 267 | 18.7 s → 11.3 s | 25,329 → 9,717 (−62%) | 10,172 → 7,287 (−28%) | 4,986 → 2,101 (−58%) |
| Read the notifications | 3 → 1 | 2,045 → 299 | 15.2 s → 0.5 s | 20,948 → 9,713 (−54%) | 9,778 → 7,285 (−25%) | 4,592 → 2,099 (−54%) |
| Turn on dark theme | 4 → 1 | 1,835 → 22 | 31.6 s → 0.2 s | 26,185 → 9,681 (−63%) | 10,605 → 7,229 (−32%) | 5,419 → 2,043 (−62%) |
| Add a contact | 10 → 1 | 1,969 → 355 | 87.8 s → 71.7 s | 59,972 → 10,455 (−83%) | 16,346 → 8,075 (−51%) | 11,160 → 2,889 (−74%) |
| **All 6 tasks** | **30 → 6** (−80%) | **9,363 → 989** (−89%) | **232 s → 87 s** | **189,668 → 58,886** (−69%) | **68,724 → 44,290** (−36%) | **37,608 → 13,174** (−65%) |

- Turn on Do Not Disturb: primitive `swipe tap press_key`; button `device`
- Set a 90 second timer: primitive `open_app tap tap tap tap tap`; button `device`
- Search the web: primitive `open_app tap type_text press_key`; button `open_link`
- Read the notifications: primitive `swipe get_screen press_key`; button `notifications`
- Turn on dark theme: primitive `open_app tap tap press_key`; button `device`
- Add a contact: primitive `open_app tap tap type_text tap type_text tap type_text tap press_key`; button `run_steps`

"Add a contact" was measured in a second emulator session (after a restart), with the fixes below; the other
five come from the first run. Its button is `run_steps`: the same ten presses in one call, so it saves turns,
not phone time.

## Token model

Each call is one model turn, and each turn re-reads the whole context so far: tool schemas, system prompt and
request (~1.5k tokens assumed), then every earlier call and reply. Replies are converted at 3.6 characters
per token; each call costs ~60 output tokens plus its arguments. "Cost" is in input-token equivalents with
output at 5× input. "Cached" applies prompt caching (cached prefix 0.1×, newly written context 1.25×), which
Claude clients use by default. These are modeled from the measured calls and reply sizes, not read from a bill.

## What this says

**Turns are the bill.** Every call is a model turn that re-reads everything before it. The buttons cut 30
calls to 6 and the replies from 9,363 to 989 characters. Fewer turns is most of the saving; smaller replies
are the rest.

The "half the cost" claim, by case:

| Case | Without buttons | With buttons | Saved |
|---|---|---|---|
| No prompt caching | 189,668 | 58,886 | −69% |
| Caching, first task of a new conversation | 68,724 | 44,290 | −36% |
| Caching, any later task in the conversation | 37,608 | 13,174 | −65% |
| Worst case: no-button AI on a lean 15-tool list (5,170 chars), first task, cached | 51,257 | 44,290 | −14% |
| Same lean comparison, later tasks | 30,999 | 13,174 | −58% |

So: it holds (−58% to −69%) everywhere except a single short task in a brand-new cached conversation, where the
10 extra tool schemas (~1.6k tokens, written to the cache once per conversation) eat most of the gain. Real
conversations carry more history than this model assumes, which makes each removed turn worth more, not less.
`?tools=core` (6,998 chars) keeps `device`, `open_link` and `run_steps` for small-context models.

**Speed.** 232 s → 87 s on this emulator overall; the single-purpose buttons are 10–100× faster (Do Not
Disturb 25 s → 0.3 s) because they skip every intermediate screen. `run_steps` saves only the round trips
(88 s → 72 s for the contact). The model's own thinking time per turn is not in these numbers and is saved once
per removed turn on top. The "2× faster" claim is met; on a real phone both columns are much faster.

**Screen reading ("an ML screen reader").** `get_screen` already is one, without the ML: Android's
accessibility tree gives every element's text, role, state and position exactly. Measured on the emulator:
Settings home 607 characters (~170 tokens), Clock 256 characters (~70 tokens). One screenshot at the default
720×1480 is ~1,420 image tokens (width × height / 750), 8–20× more, and an on-phone vision model would only
re-derive, with errors, what the tree states for free. Where the tree is empty (games, canvas apps, some web
views), `get_screen` falls back to on-phone OCR, and `screenshot` draws numbered boxes on the elements so a
vision model can answer with an id instead of coordinates.

## Caveats

- Found while measuring and fixed: on a slow phone a tap could return before the next page drew, so the next
  tap by text failed ("No \"First name\" on screen"). Taps, presses and typing by text now wait up to 3 s for
  the text to appear; `home` waits for the launcher; `run_steps` re-reads the screen before its final report.

- The emulator runs without hardware acceleration (no KVM in this container), so every wall time is several
  times slower than a real phone. Compare the two columns with each other, not with a phone.
- Six tasks, one run each (the contact task in a second session). Timings on this emulator vary by ±30% between runs; call counts and reply sizes do not.
- Schema cost per conversation: full list 10,835 chars (~3.0k tokens), `?tools=core` 6,998 chars (~1.9k tokens).
  The 15-tool v2 list was 5,170 chars (~1.3k tokens).
