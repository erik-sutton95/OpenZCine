# Flow: Monitor — Live view, controls, scopes

Connected monitor session: PTP live-view activation through DISP modes, capture controls, assist
tools, scopes, and recording. Handoff from [camera-ap-join.md](./camera-ap-join.md) at LIVE-01.
Every box below has a node card with the detail; edit anything, Claude picks it up from the diff.

```mermaid
flowchart TD
  LIVE-01["LIVE-01\nEnter live view\n(post-connect or startup)"] --> LIVE-02["LIVE-02\nPreparing live view"]
  LIVE-02 --> LIVE-03["LIVE-03\nPTP StartLiveView\n+ frame loop"]
  LIVE-03 -->|first frame| LIVE-04["LIVE-04\nMonitor shell\n(MonitorExperience)"]
  LIVE-03 -->|never started ×3| LIVE-FAILED-01["LIVE-FAILED-01\nStart failure\n(reconnect / exit)"]
  LIVE-04 --> MONITOR-01["MONITOR-01\nDISP Live\n(full chrome + feed)"]
  MONITOR-01 -->|swipe down / DISP| MONITOR-02["MONITOR-02\nDISP Clean\n(slim deck, bars hidden)"]
  MONITOR-02 -->|swipe up / DISP| MONITOR-01
  MONITOR-01 -->|DISP cycle| MONITOR-03["MONITOR-03\nDISP Command\n(dashboard, feed paused)"]
  MONITOR-02 -->|DISP cycle| MONITOR-03
  MONITOR-03 -->|DISP cycle| MONITOR-01
  MONITOR-01 --> MONITOR-04["MONITOR-04\nRecord start/stop\n(confirm → safe point)"]
  MONITOR-04 -->|camera REC| MONITOR-12["MONITOR-12\nREC border tally"]
  MONITOR-01 --> MONITOR-05["MONITOR-05\nCapture pickers\n(ISO / shutter / iris / WB / focus)"]
  MONITOR-01 --> MONITOR-06["MONITOR-06\nAssist toolbar\n(tap toggle / long-press options)"]
  MONITOR-06 --> MONITOR-07["MONITOR-07\nFloating scopes\n(wave / parade / histo / lights)"]
  MONITOR-06 --> MONITOR-08["MONITOR-08\nFeed-aligned assists\n(peaking / zebra / LUT / framing)"]
  MONITOR-01 --> MONITOR-09["MONITOR-09\nFocus & AF boxes\n(tap / lock / reset)"]
  MONITOR-01 --> MONITOR-10["MONITOR-10\nInterface lock"]
  MONITOR-01 --> MONITOR-11["MONITOR-11\nFull-screen panels\n(Settings / Media / Tool Library)"]
  LIVE-04 --> LIVE-05["LIVE-05\nStream watchdog\n(stall → restart loop)"]
  LIVE-05 -->|×3 quick stalls| LIVE-FAILED-02["LIVE-FAILED-02\nFull reconnect"]
  LIVE-05 -->|recover| LIVE-03
  LIVE-FAILED-01 -->|retry| LIVE-02
  LIVE-FAILED-02 --> LIVE-02
```

## Node cards

### LIVE-01 — Enter live view

- **Status:** shipped
- **Screen:** Startup ready card “Live view”, or automatic entry immediately after PTP connect
  (no landing page when connect succeeds).
- **Code:** `NativeAppRoot.enterLiveView()`, `StartupReadyLiveViewPolicy.canEnterMonitor`,
  `NativeAppRoot.swift` (post-connect block calls `enterLiveView()`).
- **Detail:** Requires `connection == .connected`, an active `NativeCameraSession`, and not busy
  (pairing / reconnecting / preparing). Demo mode skips PTP and sets `isMonitorPresented` directly.
- 📝 Notes:

### LIVE-02 — Preparing live view

- **Status:** shipped
- **Screen:** Connection progress or inline status: “Opening live view…”.
- **Code:** `NativeAppRoot.enterLiveView()` → `startLiveView(session:)`.
- **Detail:** Sets `connection = .preparingLiveView`, `connectionPhase = .preparingLiveView`, then
  launches the outer `liveViewTask` restart loop.
- 📝 Notes:

### LIVE-03 — PTP StartLiveView + frame loop

- **Status:** shipped
- **Screen:** “WAITING FOR LIVE VIEW” overlay on the feed until the first decoded bitmap arrives
  (`LiveFeedWaitingOverlay`).
- **Code:** `NativeCameraSession.configureLiveView`, `startLiveView()`, `liveViewFrame()`,
  `NativeAppRoot.streamUntilStall`, `LiveFrameProcessor.swift`, `FrameDecoder`.
- **Detail:** Configures image size/compression from operator prefs, sends PTP `StartLiveView`,
  polls `DeviceReady` (≤40 × 50 ms), then pulls JPEG frames one at a time. Decode and assist
  baking run off the main actor; display publishes `liveFrameImage` ~24–30 Hz. Default feed path
  is `MetalLiveView` (GPU-native, no readback); `ZC_DEMO_CPU_FEED=1` forces `LiveFrameView` (`UIImageView`) +
  `MetalFeedFrameBaker`. Scope sampling meters the **clean** decoded frame (never the
  assist-composited display).
- 📝 Notes:

### LIVE-04 — Monitor shell

- **Status:** shipped
- **Screen:** Full-screen `MonitorExperience` replaces `LinkExperience` when
  `isMonitorPresented == true`.
- **Code:** `MonitorExperience.swift` (`LiveViewShell`), `NativeAppRoot.swift` (`isMonitorPresented`),
  `Sources/OpenZCineCore/MonitorLayoutPolicy.swift`.
- **Detail:** First good frame sets `isMonitorPresented = true`, dismisses connection progress,
  resets stall counters, publishes timecode/FPS/batteries. Layout resolves feed safe area, 16:9
  full-bleed frame, mirrored chrome for landscape-right (`MonitorHorizontalLayoutDirection`), and
  module positions from the shared `FieldMonitorLayout`.
- 📝 Notes:

### LIVE-FAILED-01 — Start failure

- **Status:** shipped
- **Detail:** `.neverStarted` outcome (unreadable first frame, StartLiveView rejected, etc.):
  exponential backoff (1 s → 8 s cap), then **full reconnect** via `connectToCamera()` — a wedged
  command channel needs a fresh socket, not an in-session retry. After 3 consecutive never-started
  attempts, gives up (`isMonitorPresented = false`, operator falls back to startup ready). Status
  shows `liveFPS = "RECOV"` / `"LINK"` while recovering.
- **Code:** `streamUntilStall` catch path, `startLiveView` outer loop.
- 📝 Notes:

### LIVE-RECORDING-01 - Link lost or app left while recording

- **Status:** shipped (hardware behavior untested)
- **Detail:** A Nikon body that records refuses OpenSession with Access_Denied until the take
  ends (Nikon MTP spec (ZR), section 6.2). The shared recovery episode reads that refusal as the
  take still rolling: it holds without spending its budget and asks every 5 s, and the card says
  "Connection lost while recording. Camera still rolling. Reconnects when the take ends." A drop
  while the header reported recording shows the same copy. Backgrounding while the camera
  reports recording keeps the session and skips EndLiveView (field report: it can freeze the
  body's monitor); on return, the first record state says "ZR is still recording." when the take
  runs on. Closing the monitor mid-take leaves the same notice on the connect screen.
- **Code:** `NativeAppModel.enterBackground`, `recoveryObservation`, `disconnect`;
  Android `MonitorSessionRecoveryEffect` (`onCameraRecording`).
- 📝 Notes: confirm the refusal over PTP-IP and the background guard on a ZR.

### LIVE-05 — Stream watchdog

- **Status:** shipped
- **Detail:** `LiveViewWatchdog` declares stall on no good frame within the timeout window or a
  streak of unparsable JPEGs. Outer loop backs off and re-enters LIVE-03; healthy runs (>30 s)
  reset the stall counter. Command mode pauses frame pulls (250 ms safe-point cadence) — watchdog
  idle while dashboard is up.
- **Code:** `streamUntilStall`, `LiveViewWatchdog`, `startLiveView` restart loop.
- 📝 Notes:

### LIVE-FAILED-02 — Full reconnect

- **Status:** shipped
- **Detail:** Three quick back-to-back stalls escalate from stream restart to
  `connectToCamera()` — tears down the session and re-establishes from the saved profile.
- **Code:** `startLiveView` `.stalled` branch (`stallAttempt >= maxStallRestarts`).
- 📝 Notes:

### MONITOR-01 — DISP Live (full chrome)

- **Status:** shipped
- **Screen:** 16:9 feed, top status deck (REC chip, timecode, resolution, codec, media, FPS),
  bottom assist toolbar + capture-settings bar, side rails (lock, batteries, settings/media/record/DISP).
- **Code:** `MonitorExperience.swift` (`LiveViewChromeLayer`, `MonitorRailsLayer`,
  `TopInfoDeckModule`, `BottomAssistToolsModule`, `BottomCaptureSettingsModule`).
- **Detail:** Default `displayMode == .live`. AF/focus boxes drawn over the feed
  (`LiveFocusBoxOverlay`). Recording state from `cameraState.recordState` (also driven by camera
  events `0xC10A` / `0xC108`). Vertical swipe on feed: down → clean, up → live.
  The feed turns with the body's orientation byte (839) while Auto-Rotate Feed is on
  (`displayedFeedRotation`). The tool tray's TURN chip (shared `MonitorRotationOverride`, stored
  under `monitorDisplay.feedRotation.v1`) steps Auto, 0, 90, 180 and 270 degrees and holds the turn
  over the byte and the switch; the whole feed stack turns, so tap focus, pinch zoom and the AF
  boxes follow. Playback's shared ROT button turns a clip 90 degrees per tap for the session.
- 📝 Notes:

### MONITOR-02 — DISP Clean

- **Status:** shipped
- **Screen:** Full feed with slim top deck (REC + timecode + FPS only); full deck and bottom bars
  slide off-screen; side rails stay fixed. Framing guides + de-squeeze remain; grid / crosshair /
  level hidden (`FeedAlignedAssists(clean: true)`).
- **Code:** `LiveViewChromeLayer` (`isClean` animations), `DispMode.clean` in
  `Sources/OpenZCineCore/CameraDisplayState.swift`.
- **Detail:** Chrome layout reserves bottom-bar height even while bars are visually hidden so rails
  never shift during the transition.
- 📝 Notes:

### MONITOR-03 — DISP Command

- **Status:** shipped
- **Screen:** Full-screen black base + command dashboard (hero timecode, health strip, reorderable
  3×3 control grid, Image/Focus/Audio side column). Feed hidden; stream loop idles at safe points.
- **Code:** `MonitorPanels.swift` (`CommandMonitor`, `CommandPrimaryGrid`),
  `streamUntilStall` command-mode branch. Android: `CommandMonitor.kt` projects the Nikon tiles
  and draws them with OpenCine `MonitorCommandDashboard` (grid, drag reorder, health strip, side
  column); the order persists through OpenCine `MonitorCommandTileOrderPreferences`.
- **Detail:** Side rails (record, DISP, settings, media) remain in the same positions as live/clean.
  Property polls run every 250 ms instead of every 8 frames.
- 📝 Notes:

### MONITOR-04 — Record start/stop

- **Status:** shipped
- **Screen:** Right-rail record button (circle → rounded square while REC). Optional confirmation
  alert when `recordConfirmationEnabled`. Heavy haptic on toggle.
- **Code:** `RightRailControlsModule.recordButton`, `NativeAppRoot.toggleRecording`,
  `confirmRecordToggle`, `executeRecordToggle`, `runControlSafePoint` record branch,
  `NativeCameraSession.startRecording` / `stopRecording` (PTP `StartMovieRecInCard` / `EndMovieRec`).
- **Detail:** Optimistic UI flip immediately; actual PTP op queued to the next live-view safe point
  (after focus point, before property writes) so it never races `GetLiveViewImageEx`. Reverts on
  camera rejection. Requires live view active (`isMonitorPresented`).
- 📝 Notes:

### MONITOR-12 — REC border tally

- **Status:** shipped
- **Screen:** Red stroke border on the physical-screen layer (bezel to bezel), shadow glow and a
  slow pulse. Settings > Display > Panel > Recording Border turns it off (on by default).
- **Code:** OpenCine `MonitorRecordingBorder`, mounted by the shared `MonitorScreen` under
  `MonitorOperatorLiveSurface` (iOS and Android); the switch is the display owner's
  `recordingBorder`, stored under `monitorDisplay.recordingBorder.v1`.
- **Detail:** Follows the header's record state: the camera's report (including body-side record
  start), or what a relay viewer or the demo forwards.
- 📝 Notes:

### MONITOR-05 — Capture pickers

- **Status:** shipped
- **Screen:** Bottom capture bar: ISO, SHUTTER, IRIS, FOCUS, WB readouts. Tap opens drum picker
  rising from the bar; top-deck resolution/codec open downward. Active readout highlighted gold.
  Shutter long-press locks/unlocks camera TV control (`MovieTVLockSetting`).
- **Code:** `CaptureSettingButton`, `MonitorPanels.swift` (`PickerPanel`, `PanelHost`),
  `NativeAppRoot.showPicker`, `switchPicker`, `handleBackdropTap`, property write queue +
  `performNextPendingCameraWrite`.
- **Detail:** Writes queued for live-view safe points (same gate as record). ISO locked while
  recording in R3D NE (`ISOPickerPolicy`). Dual-base ISO tabs for R3D NE only. Interface lock
  blocks all picker opens.
- 📝 Notes:

### MONITOR-06 — Assist toolbar

- **Status:** shipped
- **Screen:** The shared assist palette (Pocket/Insta `MonitorAssistPalette`) in the Field
  Monitor assists slot, live and in playback: the most used tools stay out, the chevron reveals
  the rest. Tools are ranked by use (`MonitorToolUsage`, seeded with PLAY then EV for the photo
  toolset); there is no manual order. Tap toggles; long-press opens the shared inspector
  (`MonitorInspector`) when `hasConfiguration`.
- **Code:** `ios/Runner/NikonAssistInspector.swift` (`NikonAssistPalette`, `NikonAssistInspector`),
  `NativeAppRoot.toggleAssist`, `presentAssistOptions`, `ios/Runner/NikonAssists.swift`
  (`NikonAssistState`).
- **Detail:** On/off persisted per context (live vs playback) in the shared assist state. The
  photo toolset swaps in PLAY and the camera EV meter; playback drops the camera-fed tools.
- 📝 Notes:

### MONITOR-07 — Floating scopes

- **Status:** shipped
- **Screen:** The shared Pocket/Insta floating scope panels (`MonitorMovableScopePanel` in the
  `MonitorScopePanelPlate`): waveform, RGB parade, vectorscope, histogram and traffic lights. Drag
  to move, drag the corner to resize, hold for the tool's options. An unplaced panel starts at the
  canvas centre and a moved one keeps its place per orientation. The compact 264 × 52 pt
  false-colour **reference strip** and the audio meters stay on Nikon's `MovablePanel`.
- **Code:** `ios/Runner/NikonScopes.swift` (`NikonScopePanels` over the shared
  `MonitorScopePanelStore`s, `NikonScopeOverlay`, `NikonScopePlot` on the camera's exposure axis),
  `MonitorOverlays.swift` (`FeedAssistOverlayModule`, `PlaybackAssistOverlayModule`,
  `FalseColorReference`), `GPUScopeSampler.swift`, `LiveFrameProcessor.refreshScopes`,
  `ScopeAssistSampling`. Android: `ScopeView.kt` (`FloatingScopePanels` on the shared
  `MonitorMovableScopePanel`, centres and sizes in the shared `MonitorAssistState`).
- **Detail:** CPU path: `ScopeSampler` downsamples clean frame → bins/points at thermally throttled
  intervals. Low Power Mode (iOS) and battery saver (Android, `rememberAndroidPowerSave`) slow the
  scopes like a serious thermal state; the picture keeps its rate and the link tier is untouched. Opt-in `ZC_GPU_SCOPES=1`: GPU atomic histogram (`GPUScopeSampler`); waveform/parade
  scatter from `scopeScatterFrame` via Metal (`ScopeScatterView`). Traffic lights derived from
  shared sample bundle. The first launch on the shared stores copies the Nikon scope options, sizes
  and landscape positions once; Android moves its saved scope centres into the shared assist state
  the same way. The shared panel has no recenter action.
  The reference key places IRE and Limits zones proportionally on the full 0–100 ruler with
  progressively lighter neutral-grey gaps; ZC Stops places sparse reference landmarks on its
  scene-stop ruler through the camera-aware maximum.
- 📝 Notes:

### MONITOR-08 — Feed-aligned assists

- **Status:** shipped
- **Screen:** Overlays registered pixel-exact on the feed: aspect guides, grid, crosshair, horizon
  level; peaking, zebra, false-colour tint, LUT, and de-squeeze applied in the feed render path.
- **Code:** `FeedAlignedAssists` (`MonitorOverlays.swift`), `LiveFrameFeedLayer` /
  `MetalLiveView` + `LiveImageEffects` (`LiveFrameProcessor.swift`, `FalseColorMap`, `MonitorLUT`),
  `MetalFeedFrameBaker.swift`.
- **Detail:** Framing aids drawn in SwiftUI on the feed rect; exposure assists baked via Core Image
  (UIImageView path) or GPU (Metal path). ZC Stops uses scene-linear landmarks at minimum, −3, 18%
  grey, skin, +2, and three camera-relative maximum warnings, leaving other tones greyscale. IRE
  uses RED Video Mode-style categories after Log3G10/N-Log-aware display mapping.
  De-squeeze scales the raster and bounds guide overlays.
  Level reads camera PTP horizon (`AngleLevelYawing` / `AngleLevelPitching`) with CoreMotion
  fallback.
- 📝 Notes:

### MONITOR-09 — Focus & AF boxes

- **Status:** shipped
- **Screen:** White AF box (box 0), green face/eye boxes (1+). Tap feed to move focus; 0.3 s
  long-press locks focus point (accent outline + lock badge). Recenter button when off-centre.
- **Code:** `LiveFeedModule` gestures, `LiveFocusBoxOverlay`, `NativeAppRoot.setFocusPoint`,
  `toggleFocusPointLock`, `resetFocusPoint`, `session.changeAfArea` at safe point.
- **Detail:** Focus commands queued to safe point like record. Lock is app-only (visual); camera
  still drives AF boxes from live-view header metadata. The tool tray's AF chip (shared Touch AF
  switch, stored under `monitorDisplay.touchFocus.v1`, on by default) turns tap and hold focus on
  the picture off; swipes still change DISP. iOS passes it as `MonitorPictureFocusInteraction.touch`,
  Android folds it into `FocusFeedGestureContext.focusAvailable`.
- 📝 Notes:

### MONITOR-10 — Interface lock

- **Status:** shipped
- **Screen:** Top-leading lock button; when locked, bottom bars dim to 40 % opacity, DISP/assist/
  picker interactions blocked.
- **Code:** `LockButtonModule`, `NativeAppRoot.toggleInterfaceLock`, guards on
  `cycleDisplayMode`, `showPicker`, `toggleAssist`, etc.
- **Detail:** Side-rail settings/media/record remain reachable (record still works). Focus lock
  gesture independent of interface lock.
- 📝 Notes:

### MONITOR-11 — Full-screen panels

- **Status:** shipped
- **Screen:** Operator Setup, Media browser, Tool Library — edge-to-edge over the monitor; chrome
  rails hidden while open. Floating picker/assist popups keep rails visible.
- **Code:** `PanelHost`, `OperatorSettingsPanel`, `MediaBrowserView`, `AssistLibraryPanel`,
  `NativeAppModel.ActivePanel.coversFullScreen`.
- **Detail:** Full-screen panels render on the physical-screen layer (bezel-to-bezel), clearing
  Dynamic Island on the occupied side only. Backdrop tap on floating panels blends/dismisses via
  `handleBackdropTap`.
- 📝 Notes:
