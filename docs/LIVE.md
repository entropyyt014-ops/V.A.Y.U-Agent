# Live mode (v2.5, opt-in): plan, design, limits

Status: **released in v2.5.0 as a beta.** On a Xiaomi tablet (Android 16), live on, a frame after each action,
`frame after=` and back to text all pass. Not yet tested: pausing during Take over, STOP and `ask_user`,
and performance on 4 GB phones.

## What the request was

- Keep the text-and-screenshot VAYU as the default.
- Add a live mode that streams the phone screen to the AI, so it can watch and act on what is on screen now.
- When an AI first checks in, VAYU tells it two things: whether the phone is online, and that it can pick
  text mode or live mode.
- Ship a guide (a "skill.md") with the MCP connection, so any AI gets VAYU's full context without exploring.

## The hard limit

**MCP cannot carry video into a model.** Claude, ChatGPT and Claude Code see only what a tool call returns.
None of them watches a stream between calls. So for every MCP client, "live" means this:

- the phone pushes a frame about once a second to the relay;
- every action returns the newest frame taken after it settled;
- `vayu action=frame` returns the current frame instantly, or waits for the next one.

That saves the separate `screenshot` call and its 1 to 2 s capture wait. **It does not make the AI 10x or
100x faster.** The AI still thinks for one model turn per step, typically 3 to 10 s, and that is the bottleneck.
It also costs more: a 540 px frame is about 800 to 1,000 tokens, while a text screen is 70 to 170.
Live mode is for screens text cannot describe, such as games, video, maps, camera and canvas apps.

True continuous video only works with a realtime model API (Gemini Live, OpenAI Realtime and similar). Those
take a video stream and call functions in one session. VAYU now has the socket such a bridge needs:
`wss://<relay>/live/<key>` streams frames out and takes tool calls in. The bridge itself is not built:

- On the relay, it would need your API key for that model.
- That puts an API-key LLM inside VAYU's infrastructure.
- It reverses the 2026-12-10 decision, "no API-key LLM", so it waits for your call.

## Design

```
AI ──MCP── relay ──ws──> phone            phone ──binary frames──> relay ──> MCP replies (image)
              │                                                       └──> /live/<key> viewers / bridges
              └── vayu tool (answered by the relay, works while the phone is offline)
```

### The `vayu` tool (relay-only, call first)
| action | does |
|---|---|
| `status` (default) | Online or offline, device, current mode, available modes, and the full guide (`relay/shared/SKILL.md`) |
| `text` | Back to the default mode; stops the stream |
| `live` | Starts the stream, returns the first frame |
| `frame` | Current frame; `after=<seq>` waits up to `wait_ms` (max 10 s) for a newer one |

The tool lives in `relay/shared/relay-tools.json`, not `tools.json`. The phone's 25-button contract and
its schema budget are unchanged. The extra standing cost is 529 chars in every tool list.

### The guide (skill.md)
One file, `relay/shared/SKILL.md` (about 1,000 tokens), reaches the AI five ways:
- MCP `initialize` instructions tell the AI to call `vayu` first. Claude puts these instructions in its system prompt.
- `vayu` status returns the whole guide.
- MCP resource `vayu://skill`.
- MCP prompt `vayu`.
- `GET <relay>/skill.md` for anything else.

### Phone side (`app/.../live/LiveStream.kt`)
- Capture is the accessibility screenshot API: no new permission, no consent dialog, Android 11+ only.
  Android allows one capture a second, so frames come at about 1 fps. The `screenshot` tool shares the same lock.
- Frames are 540 px wide JPEG at quality 55, about 30 to 60 KB each. A frame identical to the last one is
  not resent (except once every 5 s). A frame is sent right after every tool call.
- The stream pauses, sending no frames at all, while the user has control, after STOP, and during `ask_user`
  (OTPs, passwords, payments). Kill and disconnect stop it.
- Aurora is hidden for a frame only while it is on screen, so an idle stream never blinks. The pill stays in the frame.
- The user always sees it: the Home chip says **● Live: AI sees screen**, and the pill says **● Live · …**.
- The relay stops the stream 2 minutes after the AI's last call. Viewers on `/live/<key>` keep it on (max 3).
- If the uplink backs up (OkHttp queue > 512 KB), frames are dropped, never queued.

### Watching in a browser
`https://<relay>/live/<key>` shows the stream. `/live/<key>/frame.jpg` returns the newest frame.
The key is the same secret as the MCP link.

## Not done / risks

1. **A30 performance is unmeasured.** Each frame costs a full-screen ARGB copy (about 10 MB), a scale and a JPEG
   encode, about once a second. On a 4 GB Exynos 7904 that is real GC pressure on top of the lag
   that was never profiled. Profile it with Perfetto before release.
2. **Frame rate is capped at about 1 fps** by Android's accessibility screenshot limit. Smoother video needs
   MediaProjection. That brings a foreground service, a consent dialog each session and more CPU.
   This is phase 2, only if 1 fps proves too slow.
3. **Taps by position** use frame pixels times `scale`, given with every frame. Ids from `get_screen` remain
   the reliable way.
4. **Relays deployed with the button do not auto-update** (`autoDeployTrigger: off`). Each user must redeploy
   their relay to get live mode. An old relay with the new app works as before, with no live mode.
5. Realtime-model bridge: decision needed (see above).

## Test plan before release (needs the phone)
Redeploy your relay first (Render › vayu-relay › Manual Deploy). Then checks 1 to 3 run in one command
from a computer with Node 18 or newer:
`node relay/scripts/e2e.js <your MCP link> vayu`

1. `vayu` from Claude: shows online, the modes and the guide.
2. `vayu action=live`, then 5 taps in Settings: each reply has a frame showing the new state.
3. Open a game or a video: `vayu action=frame after=<seq>` returns changing frames.
4. `ask_user`, Take over, STOP: no frames while they are active, and replies say `paused`.
5. Leave it 2 minutes: the stream stops, the chip goes back to Ready.
6. Perfetto trace on the A30 for 60 s of live mode: frame time, GC, and the CPU share of the capture loop.
