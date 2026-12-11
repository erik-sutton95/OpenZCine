---
title: Live view
description: StartLiveView, GetLiveViewImageEx frames as JPEG plus a display-info header, stream presets, poll pacing, the watchdog and camera load management.
---

Nikon live view over PTP is **pulled, not streamed**. The host asks for one
frame at a time with `GetLiveViewImageEx` on the ordinary command channel. The
parser is `Sources/OpenZCineCore/PTPLiveViewObject.swift`. Confirmed on the ZR;
Gen-1 layout confirmed on a Z 7.

## Start and stop

1. Read `LiveViewProhibitionCondition` (`0xD1A4`, UINT32 bits). `StartLiveView`
   is sent only while it reads 0. A capture still being processed (bit 15) is
   read again for up to about 2 s; any other factor refuses at once and names
   it: sequence error (bit 2), battery exhausted (bit 8), too warm (bit 17),
   lens or mount adapter (bit 28). An unsupported or failed read never blocks
   live view.
2. `StartLiveView` (`0x9201`).
3. Poll `DeviceReady` (`0x90C8`) about 50 ms apart while it answers
   `Device_Busy`. OK means frames can be read; any other answer means the body
   ended live view, so the attempt fails at once instead of polling on.
4. On the first entry of a session, read `MovieRecProhibitionCondition`
   (`0xD0A4`) for diagnostics. Before live view runs its value is not fixed, so
   it is no longer read at connect.
5. Loop `GetLiveViewImageEx` (`0x9428`) as fast as each transaction completes.
   There is no target frame rate and no pacing sleep.
6. `EndLiveView` (`0x9202`) whenever the feed is completely hidden: Command
   mode or a full-screen panel. It resumes when the operator can see the feed.

Steps 1, 3 and 4 follow the Nikon MTP spec (ZR, Z 9, Z 6); both apps run them
through OpenCine `NikonLiveViewEntry`. The first frame has a 10 s deadline and
later frames 6 s.

## Frame layout

Each LiveViewObject is a **display-info header followed by a JPEG**.

| Body | Header | Notes |
| --- | --- | --- |
| Gen 3 (ZR, Z 8, Z 9, Z 6III and peers) | 1024 bytes | Confirmed on ZR |
| Gen 1 (Z 5, Z 6, Z 7, Z 50) | 512 bytes | Confirmed on Z 7. No sound, record, rotation or level fields |

The JPEG starts at the header length (`FF D8 FF`); an unknown body falls back
to a bounded scan for the JPEG start. The header is **big-endian**, unlike the
little-endian PTP containers around it.

| Offset | Field | Notes |
| --- | --- | --- |
| 12 | JPEG length | `u32` |
| 16 / 18 | Whole width / height | `u16`, the AF coordinate space (6048×3400 on the ZR) |
| 42 | Focus result | 2 focused, 1 not focused |
| 43 | Subject detection active | 1 when subject detection drives AF |
| 44 / 45 | Box count / selected box | |
| 46 | Tracking active | 1 during target tracking |
| 48 | AF boxes | `[w, h, cx, cy]` `u16` each, 8 bytes per box. Box 0 is the AF area; with subject detection, then face and eye |
| 824–827 | Sound indicator | Peak L, peak R, current L, current R, `0…14` segments |
| 828 | Recording | 0 live view, 1 recording. Catches a take started on the body |
| 831–835 | Timecode | On flag, then hours, minutes, seconds, frames |
| 839 | Rotation | 0 landscape, 1 grip up, 2 grip down, 3 upside down [verify-on-HW polarity] |
| 840 / 844 / 848 | Roll / pitch / yaw | Signed 16.16 fixed point, degrees = value / 65536. `FFFFFFFF` means unreliable |

The feed is the camera's monitoring JPEG, not the recorded image. OpenZCine
treats header state as authoritative for recording, timecode and level, which
is why these are not polled separately during a take.

The sound indicator is **metering only**. PTP live view carries no program
audio, and the body advertises no PTP streaming operations
([feasibility note](https://github.com/erik-sutton95/OpenZCine/blob/main/docs/live-audio-monitoring.md)).
Use the camera's headphone jack.

## Stream presets

Two camera-side bytes shape the stream. Both are remembered per
[setup](../wifi/). A setup nobody has tuned starts from the app-wide default,
except two paths: the camera access point starts on a Fast quality bias, and
USB-C starts on Quality, because the cable has bandwidth to spare. The frame
size is the same on every path.

| Setting | Property | Fast | Balanced | Quality |
| --- | --- | --- | --- | --- |
| Stream Preset (frame size) | `LiveViewImageSize` `0xD1AC` | `1`, up to about 320×240 | `2`, up to about 640×480 | `3`, up to about 1024×768 |
| Quality Bias (compression) | `LiveViewImageCompression` `0xD1BC` | `0` Basic, size priority | `3` Normal, quality priority | `5` Fine, quality priority [verify-on-HW] |

Nikon MTP spec (Z50): the Z50's `LiveViewImageCompression` takes only `0`,
`2` and `4`. When a body refuses `3` or `5`, the app writes the same grade at
size priority (`2` or `4`) once. Both bytes lock while recording, so the app
sets them at connect, before a take.

The app asks for a smaller frame, never a larger one than the preset, while
recording (capped to VGA), when the phone is thermally stressed, or when the
camera reports a warning. Command mode and HDMI capture only need the header,
so they request the smallest size.

## Polls between frames

Every property read and every `GetEventEx` is a round trip the next frame
queues behind. `LiveViewPollPacing` scales the poll stride by the measured
round trip, so a slow router path does not turn a fixed cadence into a
periodic hitch: one `GetEventEx` every 4 frames on a quick link, up to every
20 when one poll costs two frame slots or more. iOS measures the session's
command round trip; Android measures the poll itself against the gap between
delivered frames. Body-announced changes (`DevicePropChanged`) keep a fast
cadence; the background round-robin spreads out. During a take only battery,
power and warning status are polled, storage every 15 s, and lens and mode
descriptors every 60 s outside a take.

## Watchdog and heat

`LiveViewWatchdog` declares a stall after 6 s without a good frame, a streak of
unparsable frames, or the **same JPEG repeating** for 4 s. A wedged body can
keep answering with one cached frame, and a live sensor never produces the same
bytes twice. A stall restarts the stream through [session recovery](../ptpip-transport/#recovery).

Under serious or critical phone thermal state the app slows only its own feed
display and scope sampling (×1.5 and ×2). It never changes the camera's
recording resolution, codec or take.

## One camera, many screens

A body serves one PTP-IP initiator. Other screens get the picture from the
phone that holds the camera: Share This Feed re-encodes the monitor as HEVC
(JPEG fallback) and advertises Bonjour `_openzcine-mon._tcp`. Control is
proxied by the broadcaster, never transferred. See
[Share This Feed](../../guides/share-feed/) and the
[streaming architecture](https://github.com/erik-sutton95/OpenZCine/blob/main/docs/streaming-architecture.md).
