---
title: iOS app
description: SwiftUI iPhone and iPad shell with an Apple Watch companion. Physical device for camera Wi-Fi and USB-C. TestFlight is the public beta.
---

The production iOS app is a universal iPhone and iPad SwiftUI shell in
`ios/Runner/`, with an Apple Watch companion in `ios/OpenZCineWatch/`. It
consumes the portable Swift core in `Sources/OpenZCineCore/` directly. Open
`ios/Runner.xcodeproj`; the Simulator can run the demo session without a camera.
See [Setup](../../guides/setup/).

## Field Monitor interface

After connection, OpenZCine starts Nikon live view and opens the monitor when
the first readable frame arrives. The monitor is one view tree for landscape and
portrait. Rotation moves each module to its new place without rebuilding it.
iPhone works in both landscape directions: the picture and controls swap sides
so nothing hides behind the Dynamic Island.

| DISP mode | What it shows |
| --- | --- |
| **1 Live** | Picture, capture strip, View Assist toolbar, status readouts and system rail |
| **2 Clean** | The picture only, plus camera fault and thermal or card warnings, the recording tally, the record control while rolling, and the DISP key |
| **3 Command** | A camera dashboard without the picture. Live view keeps running at the smallest frame so the timecode stays live. |

Swipe the feed vertically to change DISP mode. Every monitor element is its own
switch, per DISP mode and separately for video and photo, under **Settings →
Display**. Clean view starts with the image, the rail, the focus box and the
batteries; any View Assist tool can be pinned back on per tool. Some controls
cannot be hidden from the inside: record returns while a take is rolling,
Settings returns when no enabled DISP mode carries it, and the lock key returns
whenever controls are locked.

The status deck shows timecode, REC state, codec, media, frame rate, battery,
storage, temperature and camera warnings when the camera reports them. Timecode
comes from the live-view frame header, so it is the camera's own clock.

Use the trailing record control to start or stop in-camera recording. Record
confirmation, haptics, keep-screen-awake and Bluetooth shutter or volume-button
triggers are under **Settings → Controls**. Lock the interface to prevent
accidental picker changes.

### Teleprompter

Open **Settings → Controls → Teleprompter** to paste text, choose a TXT or
Markdown file, or load a direct HTTPS text link. Review the preview before
**Use script** replaces the saved offline copy. Web pages and sign-in pages
are not supported script links.

On the live monitor, tap **PROMPT** in View Assist to show or hide the reader.
Hold PROMPT for text size, speed, mirroring, background opacity and live-preview
controls. The existing camera picture and recording controls stay in place;
teleprompter controls never start or stop recording. Without a camera, use
**Read** in the script manager. Opening the zoom ruler, hiding the reader
or leaving the app pauses playback. This version uses timed scrolling without speech tracking.

Pinch the live view to zoom anywhere in the frame; tap-to-focus follows the
zoom. Fit shows the whole 16:9 picture; in portrait, pinch switches between fit
and a center-cropped fill.

### Anamorphic Desqueeze

Desqueeze scales the picture itself, not only the guides, in live view and
playback. Presets include 1.6×, and a custom ratio runs from 1.00× to 2.00× in
0.01 steps. Photo mode has the same presets for live view, instant playback and
the still viewer. It is display only: the camera original and any export are
unchanged.

### Vertical camera mode

Turn the body on its side and the picture follows, in video and photo, with a
portrait layout built for it. **Settings → Controls → Auto-Rotate Feed** turns
the upright rotation off. The recording is never affected.

## Reference frame

Expand the View Assist tray in Live View and tap **REF** to open the Reference
options, then tap **Save live frame**. You can also pause a video in Media and
tap the reference button (**Use as reference**) in the header. A reference saved
from Media shows when you return to a compatible live picture. The app keeps one
reference on this phone after a restart or camera reconnect. Saving again asks
**Replace reference?** first.

With a saved reference that fits the live picture, tap **REF** to show or hide
it. Touch and hold **REF** to open the options. Choosing a **Mode** shows the
reference. **Blend** starts at 50% opacity. In **Split**, choose **Left** or
**Right** for the reference and drag the divider to change how much of each
image you see. Split starts at 100% opacity. Lower it to see the live picture
through the reference on the chosen side. Each mode keeps its own opacity.
If the framing differs, match the aspect and desqueeze or replace the
reference. The comparison appears in Live View only.

## Level

The level reads the camera's own virtual-horizon angles from the live-view
frame header. The core drops angles the camera reports as unreliable instead
of drawing a guessed level.

## Scopes and exposure assists

Tap an assist to toggle it; long-press it to open its configuration. The bar
keeps your most used tools out and folds the rest behind its chevron.

- **Waveform, RGB parade, histogram and vectorscope** run live beside the
  picture. Waveform and parade brightness runs 0 to 200%.
- **False color** is codec-aware, **zebras** mark levels, and
  **Traffic Lights** is a RED-inspired per-channel meter that leans over or
  under from middle gray.
- Scope panels float in landscape and in portrait fit and fill, and can be
  dragged to any screen edge and resized; positions persist.
- In photo mode, scopes and false color read the stills preview (sRGB or HLG),
  and an EV meter follows the body's exposure indicator.

## Focus assists

- **Focus peaking** measures blur radius rather than edge contrast, so a
  defocused highlight no longer outranks sharp low-contrast detail. Sensitivity
  and color are adjustable.
- **Tap-to-focus** moves the camera's AF area. AF and subject-detection boxes
  from the camera are drawn over the feed.
- The **focus dial** is an on-feed focus-by-wire pull in video and photo. It is
  off by default; turn it on in the FOCUS popup. A release keeps the dialed
  focus.

## Framing and LUTs

Framing tools stack multiple aspect markers and masks, custom frames,
thirds/phi/diagonal grids, a crosshair and the level. **LUT preview** applies
built-in looks, downloaded RED LUTs or imported `.cube` files from 2³ to 64³.
Press and hold a downloaded or imported LUT to remove it; built-in looks stay
protected. RED LUTs are downloaded at runtime and never bundled.

## Feed processing

**Settings → Link → Processing** offers a Feed Upscaler (Off, Fast, Quality,
AI) and temporal Feed Noise Reduction. New installs start on Fast. AI infers
detail the camera never captured, so judge critical focus on Quality or Fast.
Link Health shows the rate the link is actually carrying.

## Camera control

Tap a readout to open its picker. Pickers mirror the connected body: its values,
in its order. ISO, shutter speed or angle, iris, white balance, exposure mode,
focus mode, AF area and subject detection, drive, metering, image quality,
picture control, resolution, frame rate and codec come from the camera's own
descriptors. A change counts once the camera reads it back.

- **Auto ISO** controls movie ISO auto for non-R3D codecs. R3D NE keeps its
  Low/High dual base and stays manual.
- **H.265** shows 8-bit / 10-bit buttons beside the codec row only when the
  body advertises both depths.
- **Camera clock sync** sets a body that has drifted more than five seconds to
  the phone's time on connect, never while recording.

Mode-dependent limits are listed under [ZR exposure and focus](../../devices/zr/settings/).

### Camera presets

With a Nikon connected, go to **Settings → Controls → Camera presets** and choose
**Save current settings** to save its exposure and white balance. Choose **Recall** beside a
saved preset to restore the settings the camera currently supports. Presets are saved per camera model.

### Voice control

On supported iPhones running iOS 26 or later, expand View Assist in the Field
Monitor. Tap **Voice**, the last tool, to start listening. Allow microphone
access when asked. Recognition runs on the iPhone after the English speech
model downloads.

Long-press **Voice** to open **Settings → Controls** at the **Voice control**
card, even when all three commands are off. Turn on at least one of Start
recording, Stop recording or Recall preset before tapping **Voice** to listen.

- “Camera, start” or “Camera, record” starts a clip.
- “Camera, stop” ends the current clip.
- “Camera, load three” recalls the saved **Preset 3** while the camera is idle.
  “Camera, preset three” also works. To use a number, save the preset as
  **Preset** followed by that number. Leaving the name blank when saving
  suggests the first unused preset number.
- “Camera, load next” and “Camera, load previous” follow the order shown in
  Settings. They move from the last successful recall on this camera, including
  a recall from Settings. In a fresh session, next starts at the first preset
  and previous starts at the last. Both stop at the end of the list.

Opening Settings pauses listening. Voice resumes only if it was already on, at
least one command is enabled and you return to the same camera and mode
without reconnecting. Locking the monitor, leaving the app or starting a live
stream turns listening off.

While Voice is armed, the mic stays visible when you collapse View Assist.
Tap **Voice** again to stop listening.

## Photography mode

Dedicated stills chrome with a real shutter (hold to burst in continuous
drives, tap-to-AF, bulb and time), built-in and app self-timers, and pickers for
mode (including U1 to U3 where the body has them), ISO Auto, focus, drive, white
balance, size, quality (RAW plus JPEG or HEIF) and picture profile. Shots fired
on the camera body appear in the app. **Instant playback** reviews the last shot
with an optional focus point frozen at capture and a favorite star written to
the card. Continuous-drive frames group into one burst stack.

## Media and delivery

Open **Media** from the home screen or the monitor to browse the camera's cards
while clips cache progressively.

- Grid or list, thumbnail size, and filters derived from the tab you are on
  (container, resolution or JPEG/HEIF/NEF and L/M/S size, date, card slot).
- Play, scrub, jump 15 seconds, mute, zoom and pan, with scopes, markers and the
  selected LUT during review. A clean-view button hides everything but the
  picture.
- **Slow-motion conform preview** plays a high-frame-rate clip at the edit rate
  (for example `60 → 24 fps · 40%`). The clip is never modified.
- **Share** and **Save to Photos** hand over the camera's own clip, or an H.264
  MOV or MP4 with the selected LUT baked in. They work while the camera is
  connected.
- **Frame.io** upload (iOS 17.4 or newer, only in builds configured with
  credentials): sign in under **Settings → Storage**, choose or create a
  project, and upload. On camera Wi-Fi, the app can hop to the internet,
  deliver, then rejoin the camera.

## Apple Watch

The watch mirrors the live feed with its LUT, camera status and timecode, and
rolls or cuts recording. Photo mode adds a shutter and a shots-remaining
readout; the crown magnifies the preview and a drag pans it.

## USB-C and HDMI capture

USB-C tethering uses ImageCaptureCore: discovery, connection, reconnect on
plug-in and after a loose cable, and a transport-aware first-pair wizard. On
iPad, the picture can come from the camera's HDMI output through a USB video
capture device while exposure, focus, record and media stay on the camera link.

- The **HDMI pill** on the monitor reads OFF, STARTING or ON while a capture
  device is attached. Tap it to switch between the camera's live view and HDMI;
  long-press it to open the Link settings.
- **Capture Format** (Settings, Link) is Automatic by default: the device's best
  16:9 mode, run at the camera's own frame rate when the device offers it, so
  each camera frame arrives once. Pick a mode to override it; the choice is
  remembered per capture device. With more than one device attached, **HDMI
  Input** chooses which one feeds the picture.
- When the camera's HDMI drops (opening a menu, changing the format), the
  monitor says the signal was lost and capture restarts by itself until the
  picture returns. No replug needed.

## Share This Feed

Broadcast the monitor to other phones and iPads on set, with per-watcher assists
and a control handoff. See [Share This Feed](../../guides/share-feed/).

## Phone gyro logging

Rigidly mount this phone to the camera to record motion logs for Gyroflow.
See [Gyro logging for Gyroflow](../../guides/gyro-logging/) for mount
calibration, foreground recording, sharing logs, and the Resolve workflow.

## Device requirements

iOS and iPadOS **17.0** or newer; Frame.io needs **17.4**. watchOS **10** or
newer for the companion. Camera discovery needs **Local Network** access; the
camera is used only to scan the Wi-Fi name and key from the camera screen, and
on iPad to read a USB capture device. Photos access is requested only for Save
to Photos.

The Simulator cannot reach a camera. Protocol tests (`just test`) do not need
hardware. Wire notes for iOS: [iOS protocol notes](../../protocol/ios/).

## Releases

Public beta: [TestFlight](https://testflight.apple.com/join/xu4d6UK8). A merge to
`main` that changes native iOS code uploads a TestFlight build. Pull requests
that change `Sources/`, `Tests/`, `ios/`, `Package.swift`, `scripts/` or the
`justfile` must replace
[`ios/TestFlight/WhatToTest.en-US.txt`](https://github.com/erik-sutton95/OpenZCine/blob/main/ios/TestFlight/WhatToTest.en-US.txt)
with plain-language tester notes; CI rejects stale or developer-centric copy.
Maintainer setup: [`docs/testflight-ci.md`](https://github.com/erik-sutton95/OpenZCine/blob/main/docs/testflight-ci.md).
Release window: [0.3.0](../../releases/0-3-0/).

If something fails, use **Operator Setup → System → Report a Problem** or
**Settings → Share Diagnostics** ([Troubleshooting](../../guides/troubleshooting/)).
