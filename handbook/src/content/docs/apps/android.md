---
title: Android app
description: Jetpack Compose phone shell on the shared Swift core, with a Wear OS companion. Google Play public beta and a sideload APK. arm64 only.
---

The Android app lives in `Apps/Android/`. It is a Jetpack Compose phone shell
whose monitor is a port of the iOS chrome, laid out by the shared core's zone
map in both orientations. No layout math or protocol packing lives in Kotlin.
The public beta is on
[Google Play](https://play.google.com/store/apps/details?id=com.opencapture.openzcine).
Devices without Google Play install the sideload APK from
[GitHub Releases](https://github.com/erik-sutton95/OpenZCine/releases). arm64
phones and tablets, Android 10 or newer.

If pairing or live view fails, use **Operator Setup → System → Report a
Problem** or **Settings → Share Diagnostics**
([Troubleshooting](../../guides/troubleshooting/)).

## Before pairing

The app opens on the first-pair wizard: permissions, choose path, prepare the
camera, network, then find and pair. There are separate paths:

| Path | What happens |
| --- | --- |
| **Camera Wi-Fi** | The phone joins the camera's own network. The key is entered once and remembered in Keystore-encrypted storage after a successful join. |
| **Router** | Phone and camera share a network; the app discovers the camera there. |
| **Phone hotspot** | The camera joins this phone's hotspot. The phone hosts and waits for the camera; it never scans or joins. |
| **USB-C** | Android USB Host finds the camera's PTP interface and asks for consent per device. |

On the Camera Wi-Fi step, the scanner reads the network name and key from the
camera's Connection screen with the rear camera and on-device text recognition.
The shared Swift parser validates the result and you review it before joining.
No frame, recognized text or key is logged or kept until a join succeeds. If the
scanner cannot read the screen, type the name and key; the same validation
applies.

## Phone gyro logging

Rigidly mount this phone to the camera to record motion logs for Gyroflow.
See [Gyro logging for Gyroflow](../../guides/gyro-logging/) for mount
calibration, foreground recording, sharing logs, and the Resolve workflow.

## Permissions

| Permission | Why |
| --- | --- |
| **Nearby Wi-Fi devices** or **Location** | See and join Wi-Fi networks, and read which network the phone is on |
| **Camera** | Only for the Wi-Fi scanner, and for HDMI capture devices |
| **Microphone** | Only when you arm Voice in the monitor or confirm a live stream |
| USB device consent | Asked per camera when you connect over USB-C |

The app asks for no Bluetooth or storage permission for the camera link.
Saved USB profiles use a local reconnect key, never the raw USB serial or a
network address.

## Field Monitor interface

The monitor matches the [iOS app](../ios/#field-monitor-interface): DISP 1 Live,
2 Clean and 3 Command, per-element switches per DISP mode and per capture side,
the capture strip, the View Assist toolbar and the system rail. A portrait pinch
snaps between fit 16:9 and fill at the same thresholds as iOS. DISP 3 shows the
camera property snapshot and opens typed pickers for ISO, shutter, iris, white
balance, exposure mode, focus and supported audio settings.

Readouts are authoritative: timecode comes only from the camera frame accepted
for display, and camera values from the property snapshot. A missing or
unsupported value shows as unavailable, never as a demo value.

### Voice control

On Android 12 or later with an on-device English recognizer, expand View
Assist in the Field Monitor. Tap **Voice**, the last tool, to start listening.
Allow microphone access when asked. If the phone needs the English (US) speech
model, install it in Android's speech settings first.

Long-press **Voice** to open **Settings → Controls** at the **Voice control**
card, even when all three commands are off. Turn on at least one of Start
recording, Stop recording or Recall preset before tapping **Voice** to listen.

- “Camera, start” or “Camera, record” starts a clip.
- “Camera, stop” ends the current clip.
- While the camera is idle, say “Camera, load three” to recall **Preset 3**,
  or say “Camera, load next” or “Camera, load previous” to step through the saved
  presets in the order shown in Settings.

Opening Settings pauses listening. Voice resumes only if it was already on, at
least one command is enabled and you return to the same camera and mode
without reconnecting. Locking the monitor, leaving the app or starting a live
stream turns listening off. If the speech service ends a listening session,
tap **Voice** again.

While Voice is armed, the mic stays visible when you collapse View Assist.
Tap **Voice** again to stop listening.

### Anamorphic Desqueeze

Horizontal and vertical desqueeze scale the picture in live view and playback,
with 1.6× and a custom 1.00× to 2.00× ratio in 0.01 steps. Display only.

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

## Teleprompter

Open **Settings → Controls → Teleprompter** to paste text, choose a TXT or
Markdown file, or load a direct HTTPS text link. Review the preview before
**Use script** replaces the saved offline copy. Web pages and sign-in pages
are not supported script links.

The app stays on camera Wi-Fi. If the camera network has no internet, link
imports and refreshes need another connection, such as mobile data. Without
one, use **Paste** or **Import file**. Your saved script still works offline.

On the live monitor, tap **PROMPT** in View Assist to show or hide the reader.
Hold PROMPT for text size, speed, mirroring, background opacity and live-preview
controls. The existing camera picture and recording controls stay in place;
teleprompter controls never start or stop recording. Without a camera, use
**Read** in the script manager. Opening the zoom ruler, hiding the reader
or leaving the app pauses playback. This version uses timed scrolling without speech tracking.

## Level

The LEVEL overlay prefers the camera's virtual-horizon angles, in Horizon or
Gauge style. When a frame has no reliable camera level, it falls back to the
phone's tilt sensor and labels that fallback clearly.

## Scopes and assists

Waveform, parade, histogram, vectorscope, false color, zebras, Traffic Lights,
focus peaking and LUTs follow the iOS definitions. On API 33 and newer the
effects run in an AGSL renderer; API 29 to 32 use a GLES path fed by the same
shared Swift plan. Scope panels and the false-color reference drag like iOS.

Peaking uses the same detector as iOS. One difference remains: Android does not
yet smooth the finished overlay, so at the same setting it reads slightly
grainier.

Custom `.cube` LUTs are strictly parsed by the shared core and copied into
app-private storage. The RED LUT download stays off on Android until an
authorized endpoint and terms flow exist.

## How Swift reaches Android

Business logic stays in `OpenZCineCore`. Android does not duplicate protocol
logic:

1. Portable Swift core (no SwiftUI, UIKit or Android imports).
2. OpenCine `OpenCineNikonAndroid` (linked into `OpenZCineAndroidFacade`):
   Swift-owned PTP-IP and USB session serialization, response validation, event
   draining, and a narrow JNI boundary (Kotlin `NikonNative`).
3. The Swift SDK for Android cross-compiles the core for arm64-v8a. Toolchain
   pin: Swift **6.3.3**.
4. OpenCine's Kotlin `:nikon` module defines the typed session boundary. Kotlin
   never packs PTP commands or invents camera property values.

Control writes: the facade encodes and confirms natively; Kotlin does not
second-guess success after a successful apply. See
[`docs/android-control-writes.md`](https://github.com/erik-sutton95/OpenZCine/blob/main/docs/android-control-writes.md).
Build recipes: [Setup](../../guides/setup/#android). Architecture:
[Architecture](../architecture/).

## Operator surface

- **Camera control and photography mode** match iOS: pickers from the body's
  own descriptors, the focus dial (off by default), photo chrome, instant
  playback and burst stacks.
- **Camera presets** in **Settings → Controls** save and recall exposure and white balance
  for the connected Nikon model.
- **Media** browses every card, pages newest first across slots, plays
  progressive proxies with assists, and filters by the tab you are on.
- **Delivery**: native Share, Save to Gallery and Frame.io use only finalized
  cached files, with an optional LUT bake to MOV or MP4. The camera original is
  never changed. Frame.io remembers confirmed uploads and skips them by default.
- **Share This Feed**: broadcast or watch, as on iOS
  ([Share This Feed](../../guides/share-feed/)).
- **HDMI capture**: the picture can come from a capture device through CameraX
  while camera control stays on the normal link.
- **Bluetooth shutter**: generic volume-button remotes and headset controls
  trigger recording while the live monitor is armed.

## Wear OS

The Wear OS companion is a foreground-only wrist monitor, relayed through the
phone. It receives a display-baked preview with the phone's LUT and assists,
camera timecode, measured frame rate and monitor state, and can toggle
recording through the same guarded phone path. It has no camera, network,
Bluetooth or storage permission of its own. Resolution and JPEG quality adapt to
the watch link. A physical watch pass is still pending.

## Device requirements

Android **10** (API 29) or newer, **arm64-v8a** only. The phone and Wear bundles
share the package `com.opencapture.openzcine`. UI changes are checked in
portrait and landscape on the Android hardware floor.

## Releases

Public beta:
[Google Play](https://play.google.com/store/apps/details?id=com.opencapture.openzcine).
A merge to `main` that touches Android-relevant paths uploads signed phone and
Wear bundles to Play internal testing. Pull requests that can trigger that
upload refresh
[`Apps/Android/distribution/whatsnew/whatsnew-en-US`](https://github.com/erik-sutton95/OpenZCine/blob/main/Apps/Android/distribution/whatsnew/whatsnew-en-US)
with plain-language tester notes. Maintainer setup:
[`docs/android-distribution.md`](https://github.com/erik-sutton95/OpenZCine/blob/main/docs/android-distribution.md).

**Sideload APK:** for devices without the Play Store, one arm64 APK for Android
10 and newer is attached to
[GitHub Releases](https://github.com/erik-sutton95/OpenZCine/releases). Remove a
copy installed from Play or an APK mirror first. That copy is signed by Google
and cannot be updated by the APK. Release window: [0.3.0](../../releases/0-3-0/).
