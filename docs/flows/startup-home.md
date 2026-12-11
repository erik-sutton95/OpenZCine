# Flow: Startup Home — post-first-pair home, reconnect, link experience

The returning-operator journey after at least one camera is saved: launch → saved-camera home →
manual or automatic reconnect → live view. First-pair wizard steps live in
[camera-ap-join.md](./camera-ap-join.md) — this flow only references that path at the branch
points where code routes there.

```mermaid
flowchart TD
  START-00["START-00\nLaunch splash"] --> START-01["START-01\nprepareStartup\n(refresh saved cameras)"]
  START-01 -->|savedCameras empty| START-02["START-02\nFirst-pair wizard\n(→ camera-ap-join)"]
  START-01 -->|saved cameras exist| HOME-01["HOME-01\nYour cameras home\n(LinkExperience)"]
  HOME-01 --> HOME-03["HOME-03\nBackground rediscovery loop"]
  HOME-03 -->|hotspot camera unreachable| HOME-02["HOME-02\nHotspot recovery card"]
  HOME-03 -->|saved USB camera plugged, Auto USB Connect on| HOME-05["HOME-05\nAuto USB Connect"]
  HOME-01 -->|tap Connect| HOME-04["HOME-04\nConnect saved camera"]
  HOME-05 --> HOME-06
  HOME-04 --> HOME-06["HOME-06\nWi-Fi join if needed\n(progress sheet)"]
  HOME-06 -->|on camera AP / joined| HOME-07["HOME-07\nSilent PTP reconnect\n(savedProfile)"]
  HOME-06 -->|join failed| HOME-FAILED-01["HOME-FAILED-01\nFailure card + Close"]
  HOME-07 -->|session established| HOME-08["HOME-08\nPreparing live view"]
  HOME-07 -->|PTP failed| HOME-FAILED-01
  HOME-08 -->|first frame| HOME-09["HOME-09\nLive view monitor"]
  HOME-08 -->|live view failed| HOME-10["HOME-10\nInline failure\n(Back to cameras)"]
  HOME-FAILED-01 -->|retry| HOME-04
  HOME-09 -->|Disconnect| HOME-13["HOME-13\nBack to cameras home"]
  HOME-10 --> HOME-13
  HOME-13 --> HOME-01
  HOME-01 -->|Pair new camera| HOME-11["HOME-11\nFirst-pair wizard\n(→ camera-ap-join)"]
  HOME-01 -->|Media / Settings| HOME-12["HOME-12\nStandalone panels"]
  HOME-07 -->|post-pair confirm pending| HOME-14["HOME-14\nConfirm on camera +\nauto-reconnect watcher"]
  HOME-14 -->|camera returns| HOME-07
  HOME-01 -->|ellipsis / long-press card| HOME-15["HOME-15\nSaved camera options\n(rename / remove)"]
  HOME-15 --> HOME-01
```

## Node cards

### START-00 — Launch splash

- **Status:** shipped
- **Screen:** Branded splash overlay on cold launch; fades out after `LaunchSplashTiming`.
- **Code:** `NativeAppRoot.swift` (`LaunchSplashOverlay`, `showsLaunchSplash`).
- **Detail:** Underneath, `LinkExperience` mounts immediately; splash is visual only.
- 📝 Notes:

### START-01 — prepareStartup

- **Status:** shipped
- **Screen:** No dedicated screen — runs on `LinkExperience.onAppear`.
- **Code:** `LinkExperience.swift` (`onAppear`), `NativeAppModel.prepareStartup()`.
- **Detail:** One-shot: phone battery monitoring, `refreshSavedCameras()`, `applyStartupDestination()`
  (`CameraStartupPolicy.launchDestination`), optional first-pair wizard entry config, Wi‑Fi SSID cache
  refresh. Starts the background discovery loop when saved cameras exist (or wizard is already on
  discover-and-pair). First launch with an empty store skips the loop until the wizard reaches
  pairing.
- 📝 Notes:

### START-02 — First-pair wizard (no saved cameras)

- **Status:** shipped
- **Screen:** `StartupFirstPairWizardView` on OpenCine's shared pair page (SHELL-02): the wizard's
  steps in the rail, the current step in the pane.
- **Code:** `LinkExperience.swift` (`shouldShowFirstPairWizard`), `StartupDesign.swift`, OpenCine
  `PairScreen` + `IntegrationPairingFlow`.
- **Detail:** `shouldShowFirstPairWizard` is true when `isPairingNewCamera`, **or** when
  `savedCameras.isEmpty` and the operator has not chosen the camera list (the wizard's "Open the
  camera list" row, for a watcher-only device). A fresh install therefore opens the same wizard as
  Pair a new camera, as `AppShell`'s pre-page over its pair route. Routes to
  [camera-ap-join.md](./camera-ap-join.md), not expanded here.
  Each path option carries OpenCine's route badge (`RouteBadges`, OpenCine #477): USB-C reads
  "Best"; the hotspot's "Suggested" needs the phone to know no camera is on the cable. iOS cannot
  know that before a path is chosen (ImageCaptureCore lists a camera only after the camera control
  prompt, which this guide never asks for up front, A2-09), so `FirstPairTransportMethod.cableSight`
  is `.unknown`: USB-C shows "Best", nothing else is badged and nothing is preselected. Android sees
  a camera on the cable without a prompt and highlights Cable Link > USB-C when one is attached.
- 📝 Notes:

### HOME-01 — Your cameras home

- **Status:** shipped
- **Screen:** OpenCine's shared cameras page (SHELL-02): "Your cameras", one card per body with a
  chip per setup, Add setup, rename and forget in the card menu, NEARBY "on this network" (unsaved
  cameras, broadcasts to watch, the filtered-network notice), Multicam, Media and Settings in the
  header, "Pair a new camera".
- **Code:** `LinkExperience.swift`, `NikonCamerasFlow.swift` (`NikonCamerasPage`, `NativeNikonPort`),
  OpenCine `CamerasScreen` / `CamerasModel` / `NikonIntegration`.
- **Detail:** Shown when `!shouldShowFirstPairWizard && !isConnected`. Saved setups are OpenCine's
  saved-camera document (`OpenZCine.Cameras`), mirrored to the app's records
  (`OpenZCine.PTPIP.SavedCameras`), which the connect funnel keeps writing; every write is merged
  at once. Discovery for this page is passive (`NikonDiscovery` `.passive`).
  Under the header one line names what the phone sees (`NativeAppModel.phoneLinks`, OpenCine
  `PhoneLinks`, #477): a camera on the cable (only one ImageCaptureCore already lists), the Wi-Fi by
  name where iOS gives it, the hotspot once a device has joined, "Cellular only" or "No Wi-Fi", and
  "Local Network off". The dot turns amber when Local Network is off or nothing connects. The line
  stays hidden until the first network path update, so launch never claims "No Wi-Fi".
- 📝 Notes:

### HOME-02 — Hotspot recovery card

- **Status:** shipped
- **Screen:** Accent-bordered card above the camera list: "iPhone Hotspot needed" or "iPhone
  Hotspot active", with step pills and instructions.
- **Code:** `StartupDesign.swift` (`StartupHotspotRecoveryCard`), core
  `CameraStartupPolicy.recoveryPrompt`.
- **Detail:** Appears when a saved camera last used Personal Hotspot, no saved camera is currently
  reachable, and discovery confirms none online. Two variants: prompt to enable hotspot, or wait
  while bridge is active (`NativePersonalHotspotDetector`). Affected row shows "Waiting for
  hotspot" + Reconnect outline button.
- 📝 Notes:

### HOME-03 — Background rediscovery loop

- **Status:** shipped
- **Screen:** No modal — status pill "Looking" and row pills update in place (Online / Offline /
  Connected).
- **Code:** `NativeAppRoot.swift` (`runDiscoveryLoop`, `applyDiscoveryResults`),
  `NativeCameraDiscovery.swift`, core `SavedCameraAvailabilityPolicy`.
- **Detail:** Bonjour + subnet probe on a loop; empty scans back off 0.85s → 4s cap. Resolves each
  saved row via host/name match. Updates `connectionMessage` for recovery copy when hotspot-related.
  Does **not** auto-connect Wi‑Fi saved cameras: the operator taps Connect. A saved USB-C camera
  connects by itself only with Auto USB Connect on (HOME-05, default off).
  USB is browsed only after an operator choice on the cable path (the wizard's Cable Link, a saved
  USB-C setup, an armed USB-C watch): starting ImageCaptureCore asks for camera control, which iOS
  shows as the Camera prompt (`discoveryBrowsesUSB`, A2-09).
- 📝 Notes:

### HOME-04 — Connect saved camera

- **Status:** shipped
- **Screen:** Card Connect / Reconnect, or a setup chip; the card shows the attempt's steps, its
  prompts and a typed failure (Try again, Take over, Share diagnostics).
- **Code:** `NikonCamerasFlow.swift` (`NativeNikonPort.connect`, `runSharedConnect`),
  `NativeAppModel.connectSavedCamera` / `connectToCamera`.
- **Detail:** `.available(discovered)` passes the live `DiscoveredCamera`; `.offline` connects by
  saved host only. Long-press / ⋯ menu: Rename, Remove (`forgetPairing`). Single-flights
  `connectToCamera` — impatient re-taps coalesce.
- 📝 Notes:

### HOME-05 — Auto USB Connect

- **Status:** shipped (opt-in, OpenCine #478)
- **Screen:** Settings › Link › Connection › Auto USB Connect (default off). On, the progress card
  runs as for a tapped Connect.
- **Code:** `NativeAppRoot.applyDiscoveryResults` (USB branch), `USBAutoConnectPolicy`,
  `PreferencesStore.loadAutoUSBConnectEnabled`; Android `usbAutoConnectCandidate` in
  `SavedCameraConnector.kt`, `OperatorSettings.autoUsbConnectEnabled`.
- **Detail:** Off, plugging in a camera only lists it. On, a body with a saved USB-C setup connects
  when it is the only USB camera attached and the app is idle (no session, attempt, armed watch,
  progress card, Multiview or cover). Once per attachment: a body dialled by any path stays handled
  while attached, so a deliberate Disconnect with the cable in does not reconnect it; unplugging
  re-arms it. An unsaved body is only listed.
- 📝 Notes:

### HOME-06 — Wi-Fi join if needed

- **Status:** shipped
- **Screen:** The card's "Joining the camera's Wi-Fi" step ("Tap Join when iOS asks to switch
  networks."); a join the app starts itself shows on the shared pair page.
- **Code:** `NikonCamerasFlow.swift` (`NikonConnectFlow`), `NativeAppRoot.performWiFiJoinIfNeeded`,
  `WiFiJoinCoordinator.swift`, core `CameraWiFiJoinPolicy.joinTargetIfNeeded`.
- **Detail:** Runs inside `connectToCamera` when the phone is off the camera AP subnet and the saved
  record resolves an SSID (keychain password). Skipped when already on the camera AP, transport is
  USB, **or the camera is on the iPhone's Personal Hotspot** — there the phone HOSTS and the camera
  joins, so there's no phone-side join (fixed 2026-07-05: `joinTargetIfNeeded` now returns nil for a
  hotspot camera, identified by a hotspot transport label or a `172.20.10.x` host, via
  `CameraStartupPolicy.usesIPhoneHotspot`; previously it wrongly showed "Tap Join when iOS asks…" and
  could attempt a spurious join). Uses `NEHotspotConfiguration` with the same transparent retry
  behavior as first-pair join. Also used when `endInternetHop()` rejoins after a RED LUT download.
- 📝 Notes:

### HOME-07 — Silent PTP reconnect

- **Status:** shipped
- **Screen:** The card's steps `Connecting` → `Starting live view`.
- **Code:** `NativeAppRoot.establishStartupSession`, core `CameraStartupPolicy.connectionStrategy`
  (`.savedProfile`), `ConnectionProgress.swift`.
- **Detail:** Saved host → `requestPairing: false` silent reconnect. Stale saved profile falls back
  to first-time pairing (`forgetKnownPairing` + handshake). On success: upsert saved camera,
  `markFirstPairWizardCompleted`, then `enterLiveView()`. Progress sheet stays up until first live
  frame or failure.
- 📝 Notes:

### HOME-FAILED-01 — Failure card

- **Status:** shipped
- **Screen:** The card's failure (or the pair page's error box): pinned `connectionFailureDetail`
  (discovery loop must not overwrite failure copy). Close / Cancel returns to home; discovery restarts.
- **Code:** `NikonCamerasFlow.swift` (`NativeNikonPort.failure`, `NikonConnectFlow`),
  `NativeAppRoot.cancelConnectionAttempt`,
  `surfaceCameraWiFiJoinFailure`.
- **Detail:** Wi‑Fi join errors, discovery timeout after join, PTP handshake failures, and rejected
  initiator all land here. Cancel also disarms `pendingPairedReconnectHost` so background reconnect
  does not race a dismissed attempt.
- 📝 Notes:

### HOME-08 — Preparing live view

- **Status:** shipped
- **Screen:** No separate page. A shared attempt keeps its card or pair-page progress until the
  first picture; an app-owned connection (no shared attempt) shows the shared pair page in its
  `preparingLiveView` phase. See [connect-presentation.md](../connect-presentation.md).
- **Code:** `LinkExperience.prePageKind`, `NikonConnectScreen` / `NikonConnectFlow.phase`,
  `NativeAppModel.enterLiveView`, `startLiveView`.
- **Detail:** Skips the old full-screen "Camera ready" landing — drives straight into the monitor.
  `enterLiveView` sets `connection = .preparingLiveView` (home actions lock). First decoded frame
  sets `isMonitorPresented = true` and dismisses the sheet.
- 📝 Notes:

### HOME-09 — Live view monitor

- **Status:** shipped
- **Screen:** Full-screen `MonitorExperience` replaces `LinkExperience`.
- **Code:** `NativeAppRoot.swift` (`isMonitorPresented`, `streamUntilStall` first-frame path).
- **Detail:** Live-view watchdog handles stall recovery (stream restart, then full reconnect after
  repeated failures). Disconnect from monitor menu or startup "Back to cameras" returns to HOME-13.
- 📝 Notes:

### HOME-10 — Inline live-view failure

- **Status:** shipped
- **Screen:** The shared pair page with the error copy and its Back action (always available,
  including when a session exists but live view never started; Back disconnects it).
- **Code:** `NikonConnectFlow.flow` (`onBack`), `startLiveView` `.neverStarted` /
  stall-escalate paths.
- **Detail:** After max stall/never-started retries, `isMonitorPresented` stays false and the
  operator can `disconnect()` back to the list. Background reconnect may also re-trigger
  `connectToCamera` with "Live view didn't start — reconnecting…" copy.
- 📝 Notes:

### HOME-11 — Pair new camera

- **Status:** shipped
- **Screen:** Wizard replaces home — same surface as START-02.
- **Code:** `NativeAppModel.startFirstPairWizard()`, "Pair a new camera" on the shared cameras
  page (a NEARBY camera's Pair opens the shared pair page with it chosen).
- **Detail:** Stops discovery, sets `isPairingNewCamera = true`, resets wizard to permissions
  (or transport if permissions already granted). Completing pair saves the camera and returns to
  saved-camera mode. See [camera-ap-join.md](./camera-ap-join.md).
- 📝 Notes:

### HOME-12 — Standalone Media / Settings

- **Status:** shipped
- **Screen:** Full-screen Media browser or Operator Setup — no camera session required.
- **Code:** `StartupDesign.swift` (`StartupMediaLibraryButton`), `NativeAppRoot.swift`
  (`isStandaloneMediaLibraryPresented`, `isStandaloneSettingsPresented`, root `fullScreenCover`s).
- **Detail:** Frame.io sign-in and media cache management available before a shoot. Does not start
  discovery or connection.
- 📝 Notes:

### HOME-13 — Back to cameras home

- **Status:** shipped
- **Screen:** Returns to HOME-01 layout; monitor and session torn down.
- **Code:** `NativeAppModel.disconnect()`, the connect pair page's Back action,
  monitor disconnect affordances.
- **Detail:** Clears session, resets connection to `.disconnected`, restarts discovery loop
  (`resetResults: false`) so row availability refreshes.
- 📝 Notes:

### HOME-14 — Confirm on camera + auto-reconnect watcher

- **Status:** shipped
- **Screen:** Progress sheet phase `confirmOnCamera` after in-app pairing completes; home discovery
  continues underneath with status copy.
- **Code:** `NativeAppRoot.transitionToSavedCameraNetworkCheck`, `applyDiscoveryResults`
  (`pendingPairedReconnectHost`), `attemptPairedReconnectRejoin`.
- **Detail:** Relevant when adding a camera from HOME-11 or when a saved profile re-pairs. Waits for
  the camera to drop off the network after body confirmation, throttled Wi‑Fi re-apply (5s), then
  silent reconnect on rediscovery. Stays armed through flaky Init timeouts until success or Cancel.
  Overlaps RECON-01 in [camera-ap-join.md](./camera-ap-join.md) — same mechanism, entered from home
  after "Pair new camera."
- 📝 Notes:

### HOME-15 — Saved camera options (rename / remove)

- **Status:** shipped
- **Screen:** Each saved-camera card exposes Rename and Remove twice: an ellipsis `Menu` button
  and a long-press `.contextMenu` (same `menuActions`). Rename opens an alert with a TextField;
  Remove opens a destructive confirm alert.
- **Code:** `StartupDesign.swift` saved-camera card (`optionsMenu`, `menuActions`,
  `commitRename`), `NativeAppModel.updateSavedCameraPresentation`, `forgetPairing(host:)`.
- **Detail:** Rename persists via `updateSavedCameraPresentation` (empty string clears back to
  the camera-provided name); Remove calls `forgetPairing(host:)` after confirmation. Known
  wart: first-ever open of the menu in a session pays UIKit menu warm-up (noticeable delay),
  and benign console noise appears (`updateVisibleMenuWithBlock` from menu re-evaluation while
  closed, keyboard frame notifications from the alert TextField session).
- 📝 Notes:
