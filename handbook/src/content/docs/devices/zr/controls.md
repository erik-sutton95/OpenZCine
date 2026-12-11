---
title: ZR focus drive and capture controls
description: AF area moves, AF and MF drives, the focus dial, tracking release, stabilization and still release on the Nikon ZR.
---

Part of the [Nikon ZR reference](../).
Read the overview for firmware, survey scope and evidence levels.

The ZR has no zoom or gimbal to drive. Its remote physical controls are the
lens focus motor, the AF point, stabilization and the shutter. All of them share
the single serial PTP command channel with the live-view fetch, so every drive
below is bounded in wall-clock time.

## AF area and tap to focus

`ChangeAfArea` (`0x9205`) moves the live-view AF point: p1 `x`, p2 `y`, in the
live-view header's whole-size coordinate space (6048×3400 on the ZR). Moving
the point is not focusing. Whether a tap must also fire a one-shot AF drive
depends on the mode:

| Chrome | Focus mode | After the area move |
| --- | --- | --- |
| Video | AF-C, AF-F | Nothing; the body's continuous AF chases the new point |
| Video | AF-S | `AfDrive` (`0x90C1`) once, or the point moves and nothing focuses |
| Photo | Any AF mode | `AfDrive` once; stills live view does not run continuous AF until a half-press |
| Either | MF | Never drive; the body would refuse |

An unknown mode keeps the earlier photo-only behavior. Each chrome reads and
drives only its own focus mode: a stills-side focus event must not repaint the
movie FOCUS readout or trigger an AF-S drive against a body in AF-C.

## AF and MF drives

| Operation | Parameters | Use |
| --- | --- | --- |
| `AfDrive` `0x90C1` | none | One-shot autofocus at the current point |
| `AfDriveCancel` `0x9206` | none | Stop an in-flight drive and free the channel |
| `MfDrive` `0x9204` | p1 `1` toward near / `2` toward infinity, p2 pulses `1` to `32767` | Focus-by-wire pull |
| `DeviceReady` `0x90C8` | none | Readiness poll after a drive or release |

`MfDrive` completion is read from the readiness poll. `0xA00C` (step end) means
the lens hit the end of travel; `0xA00E` (step insufficiency) means the request
was below what the lens can move. `Device_Busy` (a stepping-motor lens still
initializing) and `Access_Denied` (AF still settling) are always transient.

### Focus dial

The on-feed focus dial drives `MfDrive` in video and photo. Eligibility is one
shared rule
([`PTPOperation.swift`](https://github.com/erik-sutton95/OpenZCine/blob/main/Sources/OpenZCineCore/PTPOperation.swift)):

| Body focus mode | Dial |
| --- | --- |
| Not read yet, or MF | Not offered; the lens ring owns focus |
| AF-F | Shown inert; full-time servo overrides every pull |
| AF-S, AF-C | Drivable; focus holds between acquisitions |

The channel budget is wall clock, not a retry count: at most 12 readiness polls
at 0.12 s inside one drive, and at most 1.2 s of refusal retries at 0.08 s. An
AF tap pre-empts an in-flight drive rather than queueing behind it.

**Observed (field report on a Z 6III,
[#272](https://github.com/erik-sutton95/OpenZCine/issues/272)):** when a drive
overran the readiness poll on a native Z-mount STM lens, the body answered busy
to `ChangeAfArea` until a half-press. The app now sends `AfDriveCancel` when the
poll ceiling is reached, so tap-to-focus is not wedged. The still release that
follows a dial pull uses the no-AF form so the pull is kept (see
[still release](#still-release)).

## Tracking release

A focus reset that must recenter while subject tracking is engaged runs a
release sequence before `ChangeAfArea`:

1. `EndTracking` (`0x9425`, `[ZR-only · verify-on-HW]`), then `AfDriveCancel`.
2. Temporarily set subject detection to Off and the AF area from Subject
   tracking to Single, only where they were active.
3. Wait for the live-view header to show the tracking lock cleared, within a
   frame budget.
4. `ChangeAfArea` to the center.
5. Repeat `EndTracking` and `AfDriveCancel`. **Observed:** `ChangeAfArea` can
   re-latch target tracking on ZR hardware.
6. Restore the saved AF area and subject detection unless the operator changed
   them during the reset. Restoration writes mode settings only; it never starts
   tracking.

The decision reads the live-view header as well as the polled properties,
because polled values can lag while tracking is already engaged.

`ChangeAELock` (`0x9426`) is cataloged but not used by either app.

## Stabilization

| Property | Values | Evidence |
| --- | --- | --- |
| `MovieVibrationReduction` `0xD1F9` | `0` OFF, `1` ON, `2` SPORT | Code in libgphoto2; value table `[ZR-only · verify-on-HW]` |
| `ElectronicVR` `0xD314` | `0` Off, `1` On | `[verify-on-HW]` |
| `ElectronicFrontCurtainShutter` `0xD20D` | Off / On | Stills only; not polled |

The command monitor summarizes the first two as one stabilization readout.
Stabilization behavior also varies with lens, recording mode and firmware.

## Still release

`InitiateCaptureRecInMedia` (`0x9207`) is preferred wherever advertised, with
`InitiateCapture` (`0x100E`) as the fallback. Its first parameter selects the
release:

| p1 | Release |
| --- | --- |
| `0xFFFFFFFE` | AF drive, then release: a half-press then fire, like the body's shutter button |
| `0xFFFFFFFF` | Plain release with no AF step; keeps a focus-dial pull |

`[verify-on-HW]`: that `0xFFFFFFFF` skips AF while the body is in an AF focus
mode.

In the continuous release modes a remote release latches until
`TerminateCapture` (`0x920C`), so the shutter control ends the burst on finger
up (`[verify-on-HW]` per body). The stills shutter property `0xD100` also
carries the open-shutter sentinels `0xFFFFFFFF` Bulb, `0xFFFFFFFD` Time and
`0xFFFFFFFE` X-sync. Busy answers during a release include `0xA200` (bulb
release busy), `0xA201` (silent release busy) and `0xA202` (movie frame release
busy); `DeviceReady` is classified while a release is in flight.

Shots released on the body itself register in the app from the event poll
(`ObjectAdded`, `CaptureComplete`), not from the PTP-IP event socket.

## Focus stacking

The Drive picker's **Stack** tab takes a focus stack from the app: a frame,
a lens step, another frame, and so on. Its drum sets the frames (2 to 100,
default 5); the footer sets the **Step** (1, 2, 4, 8, 16 or 32, default 4)
and the **Direction** (Near or Infinity, default Infinity) and holds **Start
Stack**. While a stack runs the footer counts frames and **Cancel Stack**
(or a shutter press) ends it after the frame or step in flight; frames taken
stay on the card.

- The lens moves with `MfDrive` (`0x9204`, p1 `1` toward near, `2` toward
  infinity), 10 pulses per step unit, so step 4 is 40 pulses
  `[verify-on-HW]`. The body accepts it in AF-S and AF-C only, so the stack
  asks for one of those; MF hands focus to the lens ring and AF-F refocuses
  between frames.
- Every frame is the plain release (`0xFFFFFFFF`, no AF step), so it keeps
  the focus the drive set.
- When `DeviceReady` answers `MfDrive_Step_End` (`0xA00C`) the lens has
  reached the end of its travel: the stack takes one frame there and stops.
  A refused drive is tried three times, half a second apart, before the stack
  stops.
- Only the last frame goes to instant review.

On bodies with the open capture operations (ZR, Z9, Z8, Z6III, Zf, Z5II,
Z50II) the tab also offers the **camera focus shift**: the body's own run,
started with `InitiateOpenCaptureV` (`0x9445`, CaptureSort `2`) and stopped
with `TerminateOpenCaptureV` (`0x9446`). The body uses its menu settings for
shots, step width and interval; no property sets them remotely. The app reads
the shot count with `GetOpenCaptureInfo` (`0x9447`) and announces the end from
`OpenCaptureComplete` (`0xC10F`, with the card or buffer full as the reason
when that stopped it). The camera refuses it in video mode, at Bulb or Time,
and with HDR, bracketing, pixel shift or high-speed frame capture on
`[verify-on-HW]`.

## Interval sequences

The Drive picker's **Interval** tab runs an interval sequence timed by the
app: a frame, a wait, another frame, and so on. Its drum sets the gap (0 s to
24 h, default 2 s). The footer holds **Start**, then **Pause** or **Resume**
and **Stop** with the status ("Next frame in 0:04"), and the settings:

- **Shutter**: Camera (the shutter speed set on the body), Bulb or Time. Bulb
  and Time need M; Start puts the body on that speed and the app holds each
  frame open for the **Open** time (0.1 s to 24 h, default 3 min), then closes
  it. Time is offered only where the body lists it `[verify-on-HW]`.
- **Finish**: after a number of **Shots** (1 to 1,000,000, default 20), after a
  **Duration** (0.1 s to 7 days, default 1 h; no frame starts later than that
  after the first, and paused time does not count), or Until stopped.
- **Spacing**: Gap measures from the end of one frame to the start of the
  next; Interval from start to start, and a frame that runs over starts the
  next one at once.
- **Start delay**: 0 to 24 h before the first frame.
- The estimate under Start gives the time the sequence takes and the clip it
  makes at 30 fps.

Pause waits for the frame in flight; Stop ends at once while waiting, closes an
open Bulb or Time frame, or waits for a plain release; a shutter press stops it
too. A failed release is told and tried again at the next frame time; three in
a row end the sequence. Frames taken stay on the card, and only the last one
goes to instant review. The phone stays awake while a sequence runs.

**Presets** keep the settings under a name made from them ("Bulb 3 min, 50
frames, 2 s gap"). The display options choose what the badge at the top of the
monitor shows (the frames taken, the countdown, or both), and **Red night
display** turns the monitor red for eyes adapted to the dark (on Android a feed
drawn on the GPU path stays in colour `[verify-on-HW]`). Outside a sequence the
same badge shows how long a Bulb or Time exposure has been open.

The body's own interval timer cannot be set over MTP (no property sets the
interval, shot count or start time), and it refuses Bulb and Time, which is
why the app times its own sequence. On bodies with the open capture operations
the tab also offers the **camera interval timer**: `InitiateOpenCaptureV`
(`0x9445`, CaptureSort `1`) starts it, or resumes a paused one, with the
camera's menu settings, and `TerminateOpenCaptureV` stops it. The app reads its
shots and time with `GetOpenCaptureInfo`, says when the body skips frames
(`CaptureSkip`, `0xC103`) and announces the end from `OpenCaptureComplete`
`[verify-on-HW]`.
