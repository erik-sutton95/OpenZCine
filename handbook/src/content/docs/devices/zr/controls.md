---
title: ZR focus drive and capture controls
description: AF area moves, tap focus styles, movie AF speed, AF and MF drives, the focus dial, focus pull between AF points, tracking release, Focus Punch, stabilization and still release on the Nikon ZR.
---

Part of the [Nikon ZR reference](../).
Read the overview for firmware, survey scope and evidence levels.

The ZR has no gimbal to drive, and zooms only with a power zoom lens or Hi-Res
Zoom. Its remote physical controls are the lens focus motor, a power zoom lens,
the AF point, stabilization and the shutter. All of them share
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

The table is the **Auto** tap focus style, the default. The FOCUS popup's AF
Mode tab offers two more, stored on the phone and never written to the body:

| Style | After the area move |
| --- | --- |
| Auto | The table above |
| Instant | `AfDrive` once in every AF mode, like a half-press |
| Cinematic | Video AF-C and AF-F never drive, so the body racks to the point at its movie AF speed; AF-S still drives once |

MF never drives in any style.

## Movie AF speed and tracking

Three custom-setting properties shape how continuous AF moves in video. The
Nikon MTP spec gives every Z body the same codes, types and ranges, so the app
offers fixed ladders instead of reading a descriptor:

| Property | Type | Values | App |
| --- | --- | --- | --- |
| `MovieAfSpeed` `0xD17C` | INT8 | `-5` slow to `+5` fast, default `0` | FOCUS popup, AF Speed tab |
| `MovieAfSpeedWhenToApply` `0xD17D` | UINT8 | `0` always, `1` only while recording | REC only switch under AF Speed |
| `MovieAfTrackingSensitivity` `0xD17E` | UINT8 | `1` high to `7` low, default `4` | FOCUS popup, Tracking tab |

The body refuses all three during video recording, so both tabs gray out for
the take. It also refuses them in product review mode, which the app does not
read; a refused write shows a notice and the readback stays. A body that does
not answer one of them leaves its tab on the spec default.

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

## Focus pull between AF points

The FOCUS popup's **Focus pull** switch puts the Focus Panel on the picture in
place of the focus dial. It is off by default. **Add points** turns taps on the
picture into numbered marks (up to six; a seventh drops the oldest), and a mark
can be dragged to a new spot. Each mark has a hold (0.5 to 8 s), and **NEW HOLD**
sets the hold a new mark takes. While a pull runs, taps do not move the AF
point and the marks cannot be edited.

| Mode | Run |
| --- | --- |
| PULL | Pulls to mark 1; each **Next** pulls to the next mark |
| SEQ | Pulls through every mark, holding each for its hold; **Next** cuts a hold short |

The last mark has no hold: the pull ends when focus lands there. **Stop** waits
for the command already sent, then ends the pull.

How a mark lands depends on the body's focus mode when Run is pressed:

| Focus mode | How each mark lands |
| --- | --- |
| Not read yet, or MF | Run is off; the panel says why |
| Video AF-C, AF-F | `ChangeAfArea` without a drive; the body racks at its movie AF speed |
| Video AF-S | Switches to AF-F for the pull, then puts AF-S back unless the mode was changed meanwhile |
| Photo, any AF mode | `ChangeAfArea`, then `AfDrive` |

A mark counts as landed when the live view header's focus driving byte (byte 41)
reads not driving after it read driving, or after 0.4 s with no drive reported.
A lens that never settles moves the pull on after 4 s. In photo mode on iOS an
`Out_of_Focus` answer to the readiness poll marks the mark as missed and the pull
continues; Android cannot report a miss yet. Movie AF speed (above) sets how
fast a continuous pull racks. Not yet tested on camera hardware
([OpenCine #437](https://github.com/erik-sutton95/OpenCine/issues/437)).

## Timed Rack between lens positions

In movie mode with recording stopped, enable **Focus pull**, tap **Edit** and choose
**TIMED**. Check the first subject and tap **A**. Move with **Near** or **Far** and the
step buttons, then save **B**. Tap a saved slot to go there or hold to replace it.

Use **RAMP** to set duration and start delay. Rehearse before recording and check both
subjects for sharpness. A slow lens can take longer than the target. During a move the
interface lock keeps **Pause** and **Stop** available. Unlock to resume. Leaving TIMED
clears its lens marks.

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

## Focus Punch

FOCUS has a Punch tab when the body lists `LiveViewZoomArea` (`0xD1BD`). Punch
drives the camera's own live view magnifier, so the enlarged picture is sensor
detail rather than an app crop of the live view frame.

| Fact | Behavior |
| --- | --- |
| Value | The zoom area's width in whole-size coordinates; `0` is the entire display |
| ZR steps | Monitor 2400, 1200, 600, 300 (50, 100, 200, 400%); the EVF widths map to the same steps |
| Tab | Off plus one step per magnification the descriptor lists; a body that lists none has no tab |
| Picture | The header's display area (offsets 20, 22) and centre (24, 26) place the AF boxes in the enlarged window; a tap maps back to whole-frame coordinates before `ChangeAfArea` |
| Badge | PUNCH and the step at the top of the picture; one tap returns to the whole picture |
| Recording | The tab grays out; REC first writes Off when the last header showed an enlarged frame, then retries the start once |

The body does not magnify the picture it sends during a take, and it refuses to
start recording while enlarged (`MovieRecProhibitionCondition` bit 12), which
is why REC clears Punch first. The guard reads the header, so it also clears a
magnifier engaged with the body's own zoom button.

**Not yet verified on hardware:** the ZR descriptor and readback, whether the
enlarged window follows an AF point moved in standby, and HDMI output in video
mode, where the spec says the picture is not magnified.

## Stabilization

| Property | Values | Evidence |
| --- | --- | --- |
| `MovieVibrationReduction` `0xD1F9` | `0` OFF, `1` ON, `2` SPORT | Code in libgphoto2; value table `[ZR-only · verify-on-HW]` |
| `ElectronicVR` `0xD314` | `0` Off, `1` On | `[verify-on-HW]` |
| `ElectronicFrontCurtainShutter` `0xD20D` | Off / On | Stills only; not polled |

The command monitor summarizes the first two as one stabilization readout.
Stabilization behavior also varies with lens, recording mode and firmware.

## Power zoom and Hi-Res Zoom

`LensTypeML` (`0xD0E7`, UINT64 bitfield) describes the mounted lens; bit 8 set
means a power zoom (PZ) lens. The monitor shows a W / T rocker only for such a
lens, on a camera this phone drives: never in the demo or for a relay watcher.

| Operation | Parameters | Use |
| --- | --- | --- |
| `PowerZoomDrive` `0x9464` | p1 `1` start / `0` stop, p2 `1` wide / `2` tele, p3 speed `0` to `10` | Hold to zoom |

The rocker's speed uses the body menu's steps, -5 to +5 (p3 minus 5), default 0.
Holding T or W starts the drive; the release sends the stop and then reads
`FocalLength` (`0x5008`) once. The body answers OK whenever a PZ lens is
mounted, whether or not the lens moved, so the focal length readout is the
evidence. `Access_Denied` means no PZ lens, or pixel shift shooting. The stored
position recall (p2 `3`) is not used.

`HiResZoom` (`0x0001D033`, UINT8 `0` Off / `1` On) zooms by cropping the
sensor's surplus resolution. The HI-RES switch beside the rocker appears when
the body reports the property, and switches in standby only. The body refuses
it for some video formats and frame sizes. While it is on, the body refuses
`MovieFocusMeteringMode` (`0xD1F8`, the AF-area mode) and `ElectronicVR`
(`0xD314`) writes; the app names Hi-Res Zoom as the reason. Source: Nikon MTP
spec.

`[verify-on-HW]`: rocker feel and stop latency on a PZ lens, and which formats
allow Hi-Res Zoom.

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
