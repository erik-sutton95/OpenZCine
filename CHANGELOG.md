# Changelog

All notable changes to this project are documented here. The format is based on
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added: voice control

- On supported iPhones and Android phones, tap Voice in View Assist to listen for commands.
  Say “Camera, start” or “Camera, stop” to control recording. You can also recall a saved
  preset while the camera is idle. Long-press Voice to choose which commands to allow in
  Settings under Controls.

### Added: teleprompter

- iOS and Android: Settings, Controls, Teleprompter takes pasted text, a TXT or Markdown file or a
  direct HTTPS text link, with a preview before it is saved for offline use. PROMPT in View Assist
  shows the reader over the live picture; hold it for text size, speed, mirroring, background
  opacity and preview controls. It never starts or stops recording.

### Added: reference frame

- iOS and Android: REF in View Assist compares the live picture with a saved frame. Save the live
  frame, or pause a clip in Media and tap Use as reference. Blend lays it over the picture and Split
  shows it on one side of a divider you can drag; each keeps its own opacity. The app keeps one
  reference on the phone.

### Added: exposure compensation, Mode and the body's own ranges

- iOS and Android: an EV chip after IRIS sets exposure compensation in the body's own steps, in
  photo and, where the body reports it, in video (OpenCine #434).
- The Mode tile shows in every codec and locks during a take. In R3D NE, where ISO is manual in
  every program, it does not lead the strip (OpenCine #428).
- ISO offers the connected body's own list for the codec, low and Hi values included, instead of
  the ZR's list on every body (OpenCine #433).
- The format picker tells sizes of the same class apart (DCI 4K and UHD 4K) and names slow-motion
  formats. Wind and Atten switch with one tap, and Aperture is read-only, with the reason, where the
  camera sets it.
- PROFILE lists custom Picture Controls by their stored names. The tint pad has a visible Reset.

### Changed: exposure tools and LUTs follow the recording

- iOS and Android: false color, zebra, scopes and middle grey read SDR and HLG recordings on their
  own scale instead of as N-Log. When the camera reports no tone, N-Log is still assumed
  (OpenCine #425).
- Until you pick a look, the LUT follows the recording: Log3G10 or N-Log to Rec.709, and none for SDR
  or HLG. Auto in the LUT list returns to it (OpenCine #426).
- A fresh install starts with the LUT preview on, and the picture can be pulled or pushed by up to
  three stops before the LUT (OpenCine #448).
- False color and zebra take turns, the midtone zebra can stripe the recording curve's 18% grey (Mid
  grey), and LIGHTS shows lamps, posts or both (OpenCine #470).
- Peaking has a 0 to 100% sensitivity, a Mono background switch and Yellow (OpenCine #438).
- Scopes have an opacity setting, pinch to resize and double-tap to reset, and the histogram can
  shade crush, middle grey and clip (OpenCine #469).
- GUIDES add 3:2 and a custom ratio, frame scale, and opacity for the guides and the matte. GRID adds
  4x4 (OpenCine #465).

### Added: the monitor says why

- iOS and Android: a setting the camera refuses names the camera's reason, and tapping a greyed tile
  explains it. A body whose dials hold the values, such as a Zf or Z fc, offers Remote Mode for the
  session (OpenCine #432).
- The record button dims with the camera's reason while it reports one, and still sends a press. A
  take the camera stopped says when the card was too slow. Record problems show in red.

### Changed: a take survives a lost link

- iOS and Android: when the link drops during a take, the card says the camera is still rolling and
  the reconnect waits for the take to end. Leaving the app while the camera records no longer ends
  its live view (OpenCine #429).

### Added: monitor tray, border and rotation

- iOS and Android: the tool tray adds AF (tap to focus on or off), ROT (rotation lock) and TURN (turn
  the live picture). ROT in playback turns a clip a quarter per tap. The LUT split divider can be
  dragged (OpenCine #474).
- Settings, Display adds a Recording Border switch (on by default) and Device Battery. Battery saver
  slows only the scopes.
- The lens line shows the current focal length on a zoom. DISP 3 shows each card's free space and
  switches the video card with a tap, and the record time left comes from the camera while rolling.
- The level shows a bubble when the lens points nearly straight up or down (OpenCine #467).

### Added: Media review tools

- iOS and Android: the gallery filter adds this session or all media, Follow Latest (opens each new
  shot), and filters per shoot day, shape and rating.
- Swipe between photos, zoom to 8x and open the info panel for shooting data. Clip details show the
  codec and bit rate (OpenCine #462).
- 100p and 120p clips can also play at 48 to 60 fps, and Desqueeze adds 1.25x.

### Added: HDMI pill on iPad

- iPad: an HDMI pill switches between the camera's live view and a USB HDMI capture device. Settings
  adds HDMI Input, with more than one device attached, and Capture Format. A lost signal recovers by
  itself (OpenCine #443). Untested on hardware.

### Added: watchers follow the broadcaster's look

- iOS and Android: a device watching a shared feed shows the broadcaster's LUT by default. Look
  offers Follow Host, Off or This Device. Both devices need this version (OpenCine #471).

### Added: Language card

- iOS and Android: Settings, System has a Language card. English is the only language so far
  (OpenCine #475).

### Changed: older Z bodies

- Z 5, Z 6, Z 7 and Z 50: the photo AF area can be read and changed from the app.

### Added: focus pull between AF points

- A Focus pull switch in the FOCUS popup puts a Focus Panel on the picture in place of the focus
  dial, on iOS and Android. Place up to six numbered marks with Add points, drag them, and give
  each a hold. PULL moves to the next mark on each Next; SEQ runs through every mark with its hold.
  Video AF-C and AF-F rack at the camera's AF speed; video AF-S switches to AF-F for the pull and
  back after; photo mode focuses at each mark. Not yet tested on camera hardware (OpenCine #437).

### Added: movie AF speed, tracking and tap focus style

- The FOCUS popup gains AF Speed (-5 slow to +5 fast, with a REC only switch) and Tracking (1 high
  to 7 low) tabs on iOS and Android. Both gray out during a take, where the camera refuses them.
- The AF Mode tab adds a Tap focus row: Auto follows the AF mode, Instant focuses at once on every
  tap, Cinematic lets AF-C and AF-F rack to the point at the camera's AF speed. Not yet tested on
  camera hardware (OpenCine #436).

### Added: Focus Punch with the camera's magnifier

- iOS and Android: FOCUS has a Punch tab that drives the camera's own live view magnifier (50 to
  400% on the ZR). It shows only the steps the body lists. A PUNCH badge on the picture shows the
  step, and one tap returns to the whole picture. AF boxes and tap to focus follow the enlarged
  picture. Punch is unavailable during a take, and REC first returns the camera to the whole
  picture (OpenCine #435). Not yet verified on hardware.

### Added: Power zoom and Hi-Res Zoom

- iOS and Android: with a power zoom lens on the camera, a W / T rocker beside REC drives the zoom
  while held, at the body menu's speeds (-5 to +5). The release reads the focal length back. A
  HI-RES switch turns the camera's Hi-Res Zoom on and off in standby, and a refused AF-area or
  electronic VR change says when Hi-Res Zoom is the reason. Hardware untested.

### Fixed: removing a favourite keeps the star rating

- iOS: removing a favourite no longer erases a clip's star rating on the camera card. The heart is
  now a flag on the phone, as on Android: only the star control writes the rating, and a shot you
  star still shows under Favorites. A RAW+JPEG pair stays one card with one heart (OpenCine #430).

### Changed: the delete confirmation counts captures and files

- iOS and Android: the confirmation before deleting from the camera card states the exact number of
  captures and files, for example "Delete 12 captures (19 files) from the camera card?". A RAW+JPEG
  pair is one capture and two files; a proxy's hidden camera master and a backup copy on the other
  card count as files too. A single item names its file count when it removes more than one
  (OpenCine #442).

### Added: a size limit for the playback cache

- Settings > Storage > Cache Limit caps the clips and photos cached on the phone at 20, 30, 40 or
  50 GB (40 by default). When a download would pass it, the clips used longest ago are removed from
  the phone first; their thumbnails stay and they reopen from the camera. Clips playing, downloading
  or being exported are kept, the on-device library is never touched and the camera card is never
  changed. A lower limit applies at once (OpenCine #441).
- iOS: Clear Cache now says how much space it freed, as Android already did.
- Android: Wi-Fi media reads use 1 MiB requests, as on iOS, so live view keeps its deadline while a
  clip downloads.

### Added: N-RAW and R3D masters in the gallery

- A card shot in N-RAW without proxies is no longer empty: N-RAW and R3D masters list in All and
  Videos as cards. The phone cannot play them, and opening one says so (OpenCine #440).
- iOS: Settings > Storage > Show RAW Video (off by default) also lists masters whose proxy is on
  the card. Off, the proxy stands in for its master, as before.
- Android: a clip in a format the phone cannot decode, such as ProRes, now says so instead of
  showing a generic playback error.

### Added: card read speed and Test Link Speed

- Settings > Link > Link Speed shows how fast this link reads the camera card: the latest read,
  its class (USB 3, USB 2, or fast, typical or constrained Wi-Fi) and the session peak, for example
  "40 MB/s · USB 2 · peak 61 MB/s". Finished downloads update it; Test reads the start of the
  largest listed clip without keeping it. A USB 2 cable or weak Wi-Fi now shows by name
  (OpenCine #464).

### Changed: live view starts the way the Nikon MTP spec documents

- iOS and Android: the app no longer asks the camera for live view while the camera reports a
  reason it cannot start one. A capture still being processed is waited out for about 2 s; a flat
  battery, an overheated body or a lens or mount adapter problem ends the attempt with that
  reason, and the existing retry and reconnect follow as before. A readiness refusal ends the
  attempt at once instead of after 2 s of polling, and the record prohibition is read once live
  view runs, when the camera fixes it (iOS writes both to the connect trace). Untested on
  hardware (OpenCine #446).
- Docs: the Nikon MTP specifications are now a named reference for protocol facts, cited as
  `Nikon MTP spec (<body>)`. Nothing from them is committed; see `docs/nikon-sdk.md`.

### Changed: sharper USB-C picture and smoother Android router Wi-Fi

- A USB-C setup you have not tuned starts at the Quality bias (the camera's Fine live-view grade)
  instead of the app-wide default, because the cable has bandwidth to spare. The frame size stays
  the same on every path. A camera access point still starts at Fast, and a choice you made for a
  setup is kept (OpenCine #479).
- A Z50 accepts only the size-priority live-view grades, so when it refuses the Balanced or
  Quality byte the app asks for the same grade at size priority instead of leaving the camera on
  its previous grade (OpenCine #479).
- Android: the between-frames check for body-side shots and setting changes now spaces itself by
  what it costs on the current link, like the iOS app. On a slow router path it runs less often
  so the picture does not hitch every few frames; over a cable it runs more often (OpenCine #479).
- Untested on hardware: the Fine grade over USB-C and the Z50 fallback.

### Added: failed-connect reports, a camera capability scan and the Multiview log

- With Automatic error reports on (off by default), a connect attempt that fails now sends a short
  report: only its failure class (timeout, camera busy, camera silent and so on), never the error
  text or the connect trace, and at most one per class every 10 minutes. Like every automatic
  report it waits until the phone has left the camera Wi-Fi (OpenCine #480).
- Share Diagnostics adds a read-only capability scan of the connected camera: model, firmware, the
  operations and settings it lists, and each setting's type, range or choices and current value.
  It never changes a setting, never runs while the camera records, and never reads the serial
  number or any text setting (owner, copyright, network names). Over Wi-Fi it can take a few
  seconds (OpenCine #480).
- Multiview's own log lines (a member that could not be added, a stage that could not be saved)
  now go into the diagnostics journal, so Share Diagnostics and a Report a Problem with technical
  details carry them, as in OpenPocketCine (OpenCine #480).
- Untested on hardware: the scan's run time and reads on a real body, and live view during it.

### Added: Multiview tile tools

- iOS and Android: the Multiview toolbar has GUIDES, FALSE and AUDIO. GUIDES draws Live View's
  frame guides on every tile, following FIT or FILL; FALSE paints false color on every tile with
  Live View's scale, read with the curve of each camera's recording tone; AUDIO (on by default)
  shows each camera's left and right levels from its live-view header. Each tile's format line
  ends with the tone it records in (OpenCine #483). Untested on hardware.

### Added: Multiview layouts and tile order

- iOS and Android: the Multiview toolbar's LAYOUT button opens a layout picker with Center stage,
  Side by side (two cameras, each 16:9) and 2 × 2. It replaces the FOCUS and GRID label. Press,
  hold and drag a tile onto another to trade places; the letters follow the tiles, and the order
  is kept for the next Multiview (OpenCine #482). Untested on hardware.

### Added: Multiview keeps searching and reconnects the last cameras

- iOS and Android: the Multiview camera list keeps searching while a tile is empty, and a body no
  pass has seen for about 20 seconds leaves the list; saved setups stay listed. When the bodies of
  the last Multiview are seen again, the Add camera tile offers Reconnect last cameras, which
  opens each into its old tile through the normal add, with the same serial number check, and
  never takes a body another device holds. Multiview still opens empty (OpenCine #447).
  Untested on hardware.

### Added: Multiview timecode jam

- iOS and Android: Multiview's toolbar has a **TC** button that opens Timecode Jam. It sends one
  run mode (Free Run or Rec Run) and one start (the phone's time of day, 00:00:00:00,
  01:00:00:00, 10:00:00:00 or a typed HH:MM:SS:FF) to every ready camera at once, skips a camera
  that is recording, has Rec TC off or is in Live View, then reads each camera's running timecode
  back and shows whether it matches (OpenCine #454).

### Added: timecode settings

- iOS and Android: the command monitor (DISP 3) has a Timecode section with Rec TC (Off, On,
  On + HDMI), the run mode (Rec Run or Free Run), drop frame and the timecode origin
  (00:00:00:00, 01:00:00:00, 10:00:00:00 or the camera clock). Reset TC under the Origin tab sets
  the count back to 00:00:00:00. The tabs lock during a take, and all but Rec TC while Rec TC is
  off, because the camera refuses those changes (OpenCine #453).

### Added: interval sequences

- Photo mode: the Drive picker has an Interval tab. Set the gap (the drum), the shutter (the
  camera's speed, Bulb or Time, held open by the app for 0.1 s to 24 h), the finish (a shot count,
  a duration or until stopped), gap or interval spacing and a start delay, then Start. Pause,
  Resume and Stop sit beside the status and countdown; a shutter press stops it. The estimate gives
  the time and the clip length at 30 fps (erik-sutton95/OpenCine#459).
- Presets keep the settings under a name made from them. A badge at the top of the monitor shows
  the frames taken and the countdown, as the display options say, and how long a Bulb or Time
  exposure has been open. Red night display turns the monitor red. The phone stays awake while a
  sequence runs.
- On the ZR, Z9, Z8, Z6III, Zf, Z5II and Z50II the Interval tab can also start, resume and stop the
  camera's own interval timer, which uses the camera menu's settings.
- The SHUTTER picker offers Time where the body lists it, and a long shutter speed no longer times
  out the release.

### Added: focus stacking

- Photo mode: the Drive picker has a Stack tab. Set the frames (2 to 100), the step (1, 2, 4, 8,
  16 or 32) and the direction (Near or Infinity), then Start Stack: the app takes a frame, moves
  the lens one step and repeats, stopping at the frame count or at the end of the lens travel.
  Cancel Stack or a shutter press ends it; the frames taken stay on the card. Needs AF-S or AF-C
  (erik-sutton95/OpenCine#458).
- On the ZR, Z9, Z8, Z6III, Zf, Z5II and Z50II the Stack tab can also start and stop the camera's
  own focus shift, which uses the camera menu's shots, step width and interval.

### Added: monitor presets in Settings > Display

- iOS and Android: Save New Preset keeps the whole monitor setup under a name: view assists and
  their settings, the LUT, guides, scopes and peaking, the DISP layouts, the tool bar order and the
  panels' sizes and places. Tap a preset to put it back; long-press it to save over it, rename it
  or delete it. A preset never holds the recording format and applying one never writes to the
  camera (OpenCine #472).

### Added: Readouts and Layout in Settings > Display

- iOS and Android: a switch per camera value tile hides or shows it, kept apart for video and for
  photos. Kelvin and tint stay inside the WB tile. In photo mode Image Area and Photo Quality also
  hide the SIZE and QUAL chips at the top.
- iOS and Android: Camera Values Size scales the camera values along the bottom from 70 to 160 % in
  5 % steps. The record button, the side buttons and the status row keep their size.
- iOS and Android: Reset On-Screen Tool Positions puts every scope, the meters, the ND and traffic
  light panels and the false colour key back where they start, in both orientations.
- A monitor preset keeps these switches and the size (OpenCine #473).

### Added: the pairing code on the Confirm step

- iOS and Android: while the app waits for the Confirm on the camera after a first pairing, the
  card names the code the camera shows ("Check that Nikon ZR shows code 4821, then tap Confirm
  there"), so the operator can check the request on the body is this phone's when two phones pair
  on one set. The app still accepts the request itself; the Confirm on the camera stays the gate.
  Without a code the line is unchanged (OpenCine #444).

### Added: connect by camera address on Android, offered from the first search

- Android: a Wi-Fi network search now offers "Enter camera address": type the IP on the camera's
  network screen and Connect reaches it even when the venue Wi-Fi hides the camera from discovery
  (client isolation, mDNS filtering). The field takes an IPv4 address and says when it is not one
  (OpenCine #445).
- iOS and Android: the address entry shows from the first pass of a search on the set's Wi-Fi
  instead of after two empty passes, as a quiet link under the search. It stays hidden on the
  camera's own Wi-Fi, where the address is fixed, and while Local Network access is denied
  (OpenCine #445).

### Changed: Auto USB Connect is an opt-in setting on both platforms

- iOS and Android: Settings › Link has Auto USB Connect, off by default. On, a camera with a saved
  USB-C setup connects by itself when it is the only USB camera plugged in and the app is waiting on
  the cameras page, once per plug-in; a Disconnect with the cable still in stays disconnected. Off,
  a plugged-in camera is listed and you tap to connect (OpenCine #478).
- Android: plugging in a saved USB-C camera no longer connects it unless Auto USB Connect is on
  (it always did before), matching iOS.

### Fixed: iOS rejoins the camera's Wi-Fi after drifting away, and leaves it on Disconnect

- iOS: when the phone drifts off the camera's own Wi-Fi during a session (iOS settling on a
  preferred network), the reconnect now joins the camera's network again, once per reconnect, with
  the usual system Join prompt. Before, it re-applied a configuration iOS already had, which does
  not move the phone, so the session never came back. Cancel on the prompt still stops the asking
  (OpenCine #481).
- iOS: Disconnect from a session on the camera's own Wi-Fi hands the phone back to its usual
  network after the camera session closes, as Android already does. Joining the camera again shows
  the iOS Join prompt (OpenCine #481).

### Added: the Cameras page names what the phone sees, and pairing paths carry badges

- iOS and Android: one line under the Cameras page header says what the phone can reach: a camera
  on the cable, the Wi-Fi by name (Android needs the location permission for the name), the
  hotspot, "Cellular only" or "No Wi-Fi", and on iPhone "Local Network off". Its dot turns amber
  when nothing can reach a camera (OpenCine #477).
- iOS and Android: on the first-pair guide and in Add setup, USB-C is marked "Best". Android also
  marks Phone Hotspot "Suggested" when no camera is on the cable, and opens Cable Link with USB-C
  highlighted when one is. iPhone cannot see a camera on the cable before its camera prompt, so it
  shows "Best" on USB-C and leaves the choice open (OpenCine #477).

### Changed: a failed connect names its cause

- iOS and Android: the failure card on the Cameras page is headed by what went wrong instead of
  "Couldn't connect": "The camera refused the pairing", "Local Network access is off", "Camera in
  use", "The Wi-Fi password was refused", "Couldn't join the camera's Wi-Fi" and so on. A cable
  attempt names the cable: "The phone doesn't see the camera on USB", "USB camera access is off",
  "Couldn't open the camera over USB". The detail line below is unchanged (OpenCine #477).
- iOS: when the camera's USB access is off the card offers Open Settings first, then Try again.
  Android asks for USB access again (its prompt is not in Settings), so Try again connects once it
  is approved (OpenCine #477).
- iOS and Android: a cable that does not open adds a tip to turn off USB power delivery in the
  camera's setup menu, and the USB-C pairing steps ask for it up front: with it on, the phone powers
  the camera and drains fast (OpenCine #477).

### Added: Mac camera module for the OpenCine desktop app

- Mac: the module runs optimized for Mac, so text and controls show at normal Mac size instead of
  the whole window scaled to 77 %. In the dock the picture is centred below the status row with no
  dark band above it, a window stays at least 800 by 600, and the scroll wheel steps ISO, shutter,
  WB and the other dial settings while the pointer rests on one or its popup is open (a mouse
  detent is one step, a trackpad steps every short distance, down or right is the next value; a
  fast spin sends the latest value). The iOS and Android apps are unchanged (OpenCine #403).
- Mac: in the dock the camera window works like a desktop app. The title bar is a toolbar with
  the tabs, the take (STBY or REC and the timecode), and real Media and Settings buttons. One status
  row under it shows link, battery, card, format, log profile, mode and audio, and the picture starts
  below it. There is no interface lock on the Mac. Keys: ⌘R record, ⌘, settings, ⌘⇧M media,
  ⌘1 to ⌘9 a tab, ⌃⇥ and ⌃⇧⇥ the next and previous tab, D the display overlays. The iOS
  and Android apps are unchanged (OpenCine #403).
- Mac: OpenZCine builds for Mac Catalyst as the Nikon Z camera module of the OpenCine desktop app,
  with HDMI/UVC capture device and 1080p mode selection, a clean LUT-treated webcam output and live
  status to the dock (`just macos-build`, `macos/module.json`). Its window carries the dock's
  camera tabs in the title bar and moves like any Mac window (needs OpenCine 0.2.0). Local builds only; the iOS app is
  unchanged.

### Fixed: Android rotation with Operator Setup open

- Android: the app no longer closes when the phone rotates with Operator Setup open.

### Fixed: camera presets on older saved setups

- iOS and Android: saving and recalling camera presets now works on older saved setups. The
  preset list takes the model from the connected Nikon.

### USB-C and Media gallery fixes

- iOS: the Media gallery no longer hangs while a clip downloads on a large card. Each cell reads its
  clip's file once instead of on every redraw, and a download's progress redraws only that clip's
  cell (OPENZCINE-IOS-1W).
- iOS: a USB-C camera with a full CFexpress card connects again. The session open waits as long as
  the USB connection step allows (120 s instead of 30 s) for the card to be read, and a retry no
  longer restarts a card read that is still running (OPENZCINE-IOS-16).
- Android: tapping a USB-C camera no longer freezes the pairing screen while a slow body opens; the
  open runs off the main thread, and a reconnect that finds no ready camera says so in the
  diagnostics export (OPENZCINE-ANDROID-C, -D).
- Android: a USB-C session no longer ends about a second into live view on phones whose USB stack
  reports an idle event wait as an error; such a wait now counts as "no event yet"
  (OPENZCINE-ANDROID-B).
- Android: the diagnostics export now says when a USB-C camera's interface had to be reset, whether
  the reset settled, and the camera's USB status (OK, busy, other or unreadable), which went only
  to the system log before (OPENZCINE-ANDROID-C, -D).
- Android: asking for USB access to a camera is no longer logged as a failed connection; only an
  access the operator already denied is (OPENZCINE-ANDROID-D).

### Fixed: first-generation record state and large-card listing

- Z 5, Z 6, Z 7 and Z 50: the record button no longer flips back to standby during a take (their
  live-view header carries no record state), so the next press stops the take; their record state
  now comes from the camera's record events or its reply to the record command, and the monitor
  shows no timecode for them instead of a zero clock (OPENZCINE-IOS-1V; iOS and Android).
- iOS: listing a large card, or a card swapped for another, no longer freezes the app for seconds:
  removed objects are looked up in a set and the listing yields between pages
  (OPENZCINE-IOS-1S, OPENZCINE-IOS-17).

### Fixed: a clip shared without a LUT is the camera's own

- iOS: Share, Save to Photos and Frame.io without a LUT now deliver the camera's own clip. An MP4
  clip was converted to 8-bit H.264 on the way out while the popup said "Camera original". Picking
  MP4 for a MOV clip moves the picture and sound into an MP4 file without converting them; a clip
  that an MP4 file cannot hold, such as ProRes, stays the original MOV. Exports with a baked LUT are
  H.264, as before.

## [0.3.0] - 2026-11-22

Public beta, cumulative since the 2026-10-30 public beta (0.2.8). The operator-facing iOS and
Android lists are in the [0.3.0 release notes](handbook/src/content/docs/releases/0-3-0.md).
Live streaming and Multiview are new and have not been tested on camera hardware yet.

### Live streaming

- iOS: live streaming of the monitor's camera to Twitch, YouTube, Facebook, Instagram or a Custom
  server (plain `rtmp://` allowed there with a warning, for TikTok LIVE): Settings, Sharing, Live
  stream, then Go live on the monitor. The camera's own Wi-Fi blocks it; USB-C, HDMI capture, a
  shared Wi-Fi network or the phone's hotspot allows it. While the monitor is closed, a Live pill at
  the top shows the stream with Stop. Untested on hardware.
- Android: the same, streaming the monitored camera's clean picture (with the monitor LUT, without
  assists) and the phone's microphone, with the same Live pill. Untested on hardware.
- Go live sits under the timecode at the top right instead of over the middle of the picture. Idle,
  it is a glass pill; live, a red LIVE pill with the elapsed time, a stop glyph and one status line.
- When the camera picture is smaller than 1080p, the Live stream card's Quality row offers
  **1080p upscaled** (the picture scaled to 1920x1080 at about 6 Mbps, with the LUT) beside
  **Camera feed**, the default. The choice is remembered and locked while live.

### Multiview

- Multiview is now the shared OpenCapture Multiview, the same stage as OpenPocketCine's, on
  iPhone, iPad and Android. Open it from Your cameras with the grid icon; bodies already on a
  router or the phone's hotspot are added from a list, with no network setup step. Tiles show
  picture, battery, card space, timecode and recording state, with a settings popup for the Live
  View values. Auto LUT follows each body's recording tone, record starts every body or none
  (following Record confirmation), and a double tap lends a body to Live View without a new
  connection. See [Multiview](handbook/src/content/docs/guides/multiview.md). Untested on hardware.

### Camera presets

- Settings, Controls opens with a Camera presets card: save the connected camera's exposure and
  white balance as a named preset, recall it later (values the camera cannot take right now are
  reported as skipped) or delete it. Presets are kept per camera model. Hidden on a watcher and
  in the demo.

### Monitor rotation hold

- The monitor's lock button also holds the screen rotation, upside-down landscape
  included, so a phone mounted inverted no longer flips when it is levelled.

### Safe-area guides

- GUIDES options add Action safe and Title safe, each with its own size
  (default 90% and 80%), drawn inside every frame line on live view and playback.

### Zebra highlight above white

- In N-Log, the highlight zebra can be set above the camera's white (for example 245 in 0-255
  units, to match the camera) instead of stopping at 234, on iOS and Android. Midtone and the IRE
  scale are unchanged.

### Android USB-C connect

- Android: a USB-C connect whose first read from the camera fails early now clears the stalled
  connection once and retries, within the same connect time limit. Share Diagnostics records
  whether the read timed out or failed. Aimed at a Z 6III that failed every USB-C connect.

### Accessibility

- iOS: VoiceOver no longer reads the monitor's header readouts twice.

## [0.2.8] - 2026-10-30

Public beta, cumulative since the 2026-10-18 open beta (0.2.5). The operator-facing iOS and
Android lists are in the [0.2.8 release notes](handbook/src/content/docs/releases/0-2-8.md).

This beta is a parity and reliability update built on the shared OpenCine
foundation. Camera setup, monitor chrome, settings, View Assist, media and
playback share more components and behavior across the OpenCapture apps while
retaining Nikon's stills, video and Multicam controls.

### Parity and reliability update

- Shared setup, settings, assist and media components keep iOS and Android
  behavior aligned. Landscape groups colour with codec and puts the accent on
  codec; portrait keeps shots, storage and link indicators clear of the cutout.
- DISP 3 uses the live surface's REC chip, hero timecode and setting tiles, with
  tap-to-edit and hold-to-reorder controls. It is available in video mode.
- Instant review uses embedded RAW previews, appears sooner across exposure
  modes and turns RAW+JPEG previews sharp. A tap in continuous drive takes one
  frame; a hold starts the burst.
- Photo mode disables the video LUT and video mode restores it. Shots remaining
  and app-triggered captures follow the stills card.
- The GYRO pill does not cover the lock, logging starts only in video mode, and
  tap-to-focus during a focus drive no longer leaves the camera busy.
- iOS readouts and frame timecode survive warm Live View restarts and Quality
  Bias changes. Recovery preserves the camera's photo/video mode.
- Saved-camera connections can wake an unseen body. Take-over asks first,
  explicit Wi-Fi retries ask again, and abandoned setup work is cancelled.
- After a take-over, the phone that lost the camera stops for good: it no longer
  reconnects from its old live view, sends nothing more to the camera, stops
  saying it holds it and drops the contradictory "Reconnecting" pill.
- Media sharing keeps photo options separate from video export and completes
  pending copies before sharing. Playback stays paused after app return.
- Download from RED in the clip player opens over the clip at once instead of
  after the clip closes.
- iOS improves shutter VoiceOver wording, hides collapsed assist controls from
  accessibility and requests Local Network access at the setup permission step.
- Android restores pairing guards and can save the watcher passcode without a
  connected camera. Phone and Wear OS remain part of the same release train.
- A dozing body that drops off the network is woken and dialled once more on
  iOS and Android; a silent body still ends with the asleep-or-off-network copy.
- The iOS FPS chip uses the shared link words (LINK until the first picture,
  then the frame rate) and no longer shows READY or BUSY.
- Media on large cards no longer freezes iOS, playback stays paused after Share,
  and VoiceOver no longer reaches live controls under a covering screen.
- Android no longer freezes while the live picture rebuilds after rotating or
  returning to the app.
- Shared diagnostics distinguish transport, decoding and display incidents for
  investigating dropouts without claiming every dropout has been eliminated.

The final camera/device walkthrough, including stills review, continuous drive,
connection recovery and supported cable/capture paths, remains required before
the next external beta.

### Added

- DISP 3 (the command dashboard) returns in the shared live view's style on iOS and Android: the
  record chip heads it again, with the hero timecode (frames in the accent) when the body runs
  timecode, in the live view's type and with larger tiles. DISP stays 1, 2, 3 in video and 1, 2 in photo.

- Live View and Multicam preserve Nikon frame timecode when it is reported by
  the camera, including frame zero. Cameras without frame timecode keep their
  seconds display; no frame rate is guessed.

- **New app icon** (iOS + Android).
- **Multicam** (iOS + Android): the grid button on Your cameras opens a stage of four tiles;
  add up to four bodies over USB-C, a router or the phone's hotspot (a camera's own access point
  cannot join). Grid or Center stage, name, battery, timecode and record tally on every tile,
  ISO and white balance of the selected camera, and one Record for all. Each camera reports its
  own result ("2 of 3 rolling. C didn't start."), and nothing is stopped because another camera
  failed. A tile opens that camera's full Live View on its open link; Return to Multicam hands it
  back. Built on the shared OpenCine multicam engine and monitor UI.
- **Share This Feed** (iOS + Android): broadcast the monitor to other devices on set and watch
  another device's, with per-watcher scopes and LUTs, an optional passcode, and camera-control
  handoff — one holder at a time, requested on the broadcaster's own screen, and control now
  survives a brief network blink instead of dying with the socket. Hardware HEVC with automatic
  JPEG fallback for devices whose decoders refuse the stream.
- **One camera, many setups** (iOS + Android): each way of reaching a body — its own access
  point, a router (several, told apart by network), a phone hotspot, the cable — is a saved
  setup of its own, shown as tabs on the camera's row and individually renameable. Stream
  preset and quality bias are remembered per setup.
- **Both landscape orientations on iPhone**: the picture and controls swap sides on rotation so
  nothing hides behind the Dynamic Island, and the flip lands mid-session without any
  interaction. (iPad already had both; its second-landscape focus-recall button placement is
  fixed as part of the same work.)
- **Vertical camera mode** (iOS + Android): turn the body on its side and the picture follows,
  in video and photo, with a portrait layout built for it.
- **Auto-Rotate Feed switch** (iOS + Android): turn off upright rotation of the monitoring
  image when the camera is on its side. On by default, under Settings → Controls; the
  recording is never affected.
- **Pinch-to-zoom on the live view** (iOS + Android), replacing the fixed 2×/3×/4× magnifier;
  tap-to-focus follows the zoom.
- **Feed processing** (iOS): a Feed Upscaler (Off / Fast / Quality / AI) and temporal Feed Noise
  Reduction, plus a hardware JPEG decode for the live picture.
- **HDMI capture as a picture source** — iPadOS via USB capture devices, Android via CameraX —
  while camera control continues over the normal link.
- **Camera clock sync** (iOS + Android): a body whose clock has drifted more than five seconds
  is set to the phone's time on connect — automatically, never while recording, and never on an
  unreadable value.
- **Apple Watch photo mode**: shutter, image-area preview and shots-remaining on the wrist; the
  crown magnifies the preview and a drag pans it.
- **Clean view (DISP 2) tool set** (iOS + Android): the tools that make a clean picture —
  peaking, zebra, guides — ship enabled on the clean display mode.
- **Slow-motion conform preview** for high-frame-rate clips: pick the rate the edit will conform
  to and watch the clip at that speed, stated in full (`60 → 24 fps · 40%`). Real time stays the
  default, audio is muted while a conform runs, and the clip itself is never touched. Where the
  source cannot be trusted — unknown rate, variable frame rate — the control says why instead of
  showing a plausible wrong speed.
- **A visible clean-view button in playback**, hiding every non-essential control. The swipe-down
  gesture still works; the button makes it discoverable. A tap on the picture always brings the
  controls back.
- **Anamorphic de-squeeze in photo mode** — live view, instant playback and the media-page still
  viewer, with the same presets and custom 1.00–2.00× ratio the cinema path uses. Display only:
  the camera original and any export are unchanged.

- **Photography (stills) mode** (iOS + Android): dedicated stills chrome with a real shutter
  (hold-to-burst in continuous drives, tap-to-AF, bulb/time), built-in and app self-timers, and
  capture-bar pickers for mode (incl. U1–U3), ISO Auto, focus mode/area/subject, drive, white
  balance, size, quality (RAW + JPEG/HEIF), and picture profile (incl. downloaded cloud profiles).
  Portrait photography layout, an EV meter fed by the body's exposure indicator, and photo-mode
  scopes/false color that read the stills preview (sRGB or HLG).
- **Focus dial**: on-feed manual focus-by-wire pull in **photo and video** mode (iOS + Android) — a
  relative near↔infinity drum, toggled in the FOCUS popup, decoupled from the command tick so it
  tracks the finger. Off by default; an operator's explicit choice is preserved. The release
  preserves the dialed focus (no re-AF).
- **Burst series**: continuous-drive frames group into one stack that opens to a full-screen
  scrubbing pager with multi-select delete/share, spanning both cards.
- **Body-fired capture sync**: shots released on the camera body register in the app (shutter
  animation + instant playback), read via the camera's event poll rather than the PTP-IP event
  socket.
- **Instant playback** assist (iOS + Android): the last shot reviews full screen — thumb first,
  full image streaming in — with an optional focus point frozen at capture, capture info, and an
  in-place favorite star written to the card.
- **Keep a view-assist tool visible in clean view.** Every tool now carries a per-tool clean-view
  pin in Settings ▸ Display, so an operator who wants (say) the histogram or the delivery guides on
  the otherwise bare DISP 2 image can keep exactly that one. Off for every tool by default. Both
  platforms.
- Playback and live **desqueeze**: scales the picture (not only guides), with 1.6× and custom
  1.00–2.00× (0.01 steps) on iOS and Android.
- **Auto ISO** for non-R3D movie codecs (N-RAW / ProRes / H.26x): Auto On/Off controls movie ISO
  auto (not P/A/S/M). Live working ISO while Auto is on (e.g. A51200); manual / Auto Off only in
  exposure mode **M**. R3D NE keeps Low/High dual-base and stays manual in every exposure mode.
- USB-C tethered transport (iOS, via ImageCaptureCore): USB camera discovery, connection,
  auto-reconnect on plug-in, and a transport-aware first-pair wizard with real USB-C setup steps.
  Wi-Fi (PTP-IP) and USB-C now share one session layer behind a transaction-level
  `CameraTransport` boundary. Hardware verification on the ZR is pending.
- Third-party license notices (`THIRD-PARTY-NOTICES.md`) and an app privacy policy page
  (<https://opencapture.org/openzcine/privacy/>).
- Contributor guide for running the app without camera hardware (demo session).
- TestFlight CI: automated upload on merge to `main`, centralized iOS versioning, and maintainer setup
  docs (`docs/testflight-ci.md`).
- Repository foundation: governance docs, tooling (`just`, meta-checks), native CI, and agent
  configuration.

### Fixed

- Photo mode shows remaining shots as a picture glyph and the count (`20.2k` above four digits,
  never rounded up) instead of "SHOTS", and the portrait header keeps the signal indicator clear of
  the Dynamic Island or camera cutout (iOS + Android). VoiceOver and TalkBack read the full count.

- Completed cached clips open from a fresh offline media library on iOS and Android.

- Media gallery taps remain valid after the active source changes or reconnects.
- Apple progressive clip playback reads only transferred bytes, waits at a
  temporary end of data and resumes the requested speed when data arrives.
  An operator pause prevents a late refill from restarting playback, and transfer
  failures are reported without deleting the partial clip.
- Nikon media transfers keep 64-bit file sizes and resume offsets. Extended
  reads and full-size queries require the camera's advertised operations;
  unsupported or invalid transfers fail before appending data. Older local
  clips without size metadata keep their cached-media and export information.

- **Record confirmation runs the start or stop you confirmed** (iOS): answering "Start
  recording?" or "Stop recording?" used to recompute the toggle, so a take started or stopped on
  the body while the prompt was open was inverted. Every record entry point (button,
  confirmation, Apple Watch, Bluetooth remote, relay viewer) now resolves once to an explicit
  start or stop, and a target the camera already reports is not sent again.
- **A refused record puts the button back** (iOS): when the camera refuses a record (no card,
  card full), Record returns to the state the camera reports.
- **Android commands reach their own camera**: every session call is addressed to its connection
  owner, so a stale or unknown connection gets no session instead of falling through to the
  last-connected camera. Media browse, playback, transfer and delivery name that owner too.
- **Frame.io stays signed in across token refreshes** (iOS): when Adobe IMS refreshes an access
  token without returning a new refresh token, the app keeps the one it has instead of dropping
  it and asking for a new sign-in at the next expiry. A Frame.io account, folder or file ID with
  a path or query character is now refused before any request is sent. The Frame.io workflow is
  now the shared OpenCineFrameIO one; the saved sign-in (keychain item `OpenZCine.frameio`) is
  unchanged, so nobody has to log in again.
- **FPS readout after a stale frame** (iOS): an out-of-order or repeated frame timestamp no
  longer rewinds the frame-rate window, so the next frame cannot report a bogus interval (the
  sampler is now the shared OpenCineMedia one).
- **Android USB reconnect no longer fails the attempt that unwedged the pipe.** A
  dead first bulk-out (`USB wrote -1 of 12 bytes`, the GetDeviceInfo command) already
  issued a PTP Device Reset, but still returned failure so every reconnect showed
  the error. That write is now retried once on the same attempt. Android-only; iOS
  USB goes through ImageCaptureCore.
- **Z 6III USB product names are no longer treated as an original Z 6.** Nikon's USB
  iProduct `NIKON DSC Z6_3` (and `Z 6_2` / `Z5_2`) was compacted to `Z63` and matched
  generation 1, so a missed DeviceInfo probe skipped pairing and wrote the gen-1
  ApplicationMode property — the camera-side connection error in Discussion #12.
  Camera AP setups that cannot derive an SSID from a Z 6III name now prefix-join a
  Nikon camera network instead of skipping the join. Share Diagnostics includes a
  local-only connect-attempt trace (body family, DeviceInfo known/unknown, pairing
  decision) that never leaves the phone unless the operator shares the file.
- **Original Z 6 / Z 5 / Z 7 connect no longer sends pairing or ChangeApplicationMode when
  DeviceInfo is missing.** Those bodies have no pairing handshake; polling it is what put a
  wireless error on the camera and left the app connecting. The PTP-IP name or USB product name
  now selects the gen-1 app-mode property write instead. iOS USB also probes GetDeviceInfo
  before OpenSession, matching Android. Cable-pairing copy on iPad no longer says iPhone.
- **Aperture-priority (and other auto-exposure) shutter and ISO no longer sit stale.** Nikon
  often does not announce those camera-owned changes on `DevicePropChanged`, so after the first
  #268 fix a photo A-mode body could show 1/30 · ISO 1000 while the app still read 1/125 · A900.
  The shared core now re-reads the camera-owned ISO / shutter / iris set on a bounded cadence —
  one property per tick, skipped entirely in M + manual ISO — and both shells use it. Operator
  dials still jump the queue when the body does announce them.
- **Photo-mode FOCUS and tap-to-focus no longer borrow the movie AF mode.** The capture strip
  was reading the movie leftover, so it showed AF-F or an em dash while the Focus panel — which
  already used the stills setting — confirmed AF-S. A video tap could then fire the one-shot
  AF drive that AF-S needs against a body still in AF-F. Each chrome now reads and drives only
  its own side; a missing readout stays "—" instead of a synthetic AF-F. Both platforms.
- **A focus-dial pull that overruns the readiness poll no longer wedges tap-to-focus.** The poll
  ceiling used to count as success while a native Z STM lens was still moving, so the next
  AF-area change answered busy until a half-press on the body. The in-flight drive is now
  aborted and the channel is freed. Both platforms.
- Native Share and Save to Photos no longer fail with AVFoundation `Invalid sample cursor` on
  Nikon proxy clips. Export now strips the camera timecode track before the session, uses the
  stable export path, and restores timecode afterwards (iOS).
- LUT-baked Share, Save to Photos, and Frame.io finish a playable file when a Nikon proxy's
  media data is shorter than the header (iOS). Those clips still failed with `Invalid sample
  cursor` after #343 because the reader threw before `finishWriting`; export now treats that as
  end-of-readable-media, writes the `moov`, and the progress bar follows the readable duration.
- Save to Photos asks for library access before the long export, then shows “Saving to Photos…”
  with a spinner while Photos ingests the file (iOS). The bar used to freeze mid-percent through
  the permission prompt and the save, looking like a hang.
- Playback Share is available while the camera is connected. The delivery run caches the clip
  from the camera first; disconnecting and opening Operator Setup media is no longer required
  (iOS and Android).
- A stills-side focus-mode event no longer repaints the movie FOCUS readout or makes feed taps
  fire a one-shot AF drive on a body running continuous AF — the two modes were decoding into
  one field, last writer wins (both platforms).
- Android settings popups can always be closed — the X, tap-outside and Back no longer go dead
  while a slow camera write is in flight.
- An Android camera-access-point reconnect discovers the camera's address after joining instead
  of dialling the saved placeholder — which surfaced as "IPv4 address must be numeric" on
  bodies whose address was never learned.
- A watcher granted camera control can actually start and stop recording, and screen-recording
  on the broadcaster no longer walks the watcher's picture progressively behind live.
- Fixed a crash that could end a live session mid-take when the temporal noise filter handed
  the video pipeline fewer reference frames than it was configured for (M4 iPads).

- **Media filters match the tab you are on.** The filter popup offered the same chips everywhere,
  so the Photos tab advertised MOV, MP4, and HD/4K/5.4K/6K — none of which a still can ever be, and
  nothing that describes one. Chips are now derived from the listing in front of the operator:
  Photos offers **JPEG / HEIF / NEF** and an **L / M / S** size row, Videos keeps its containers and
  resolution buckets, and DATE gained **7 days** and **30 days** beside Today. A chip only appears
  when it matches something in the tab *and* excludes something, so no row ever advertises a value
  that would return an empty grid or filter nothing at all; stills whose dimensions the camera never
  reported get no size row rather than a dead one. Switching tabs clears any chip the new tab cannot
  offer, so a MOV filter carried onto Photos no longer empties the grid with nothing to explain it.
  Both platforms.

- **Nikon HEIF stills (`.HIF`) show up in the media browser.** The shared classifier knew `.heif`
  and `.heic` but not the extension a Z body actually writes, so every HEIF on the card was treated
  as an unsupported object and never listed at all. Both platforms.

- **A dropped camera no longer needs an app restart, and a stalled first connect no longer needs
  a cancel.** A failed connection attempt now disposes exactly as thoroughly as tapping Cancel —
  the single-flight latch is released with the attempt it belonged to, so an immediate retry is
  never silently swallowed while an abandoned attempt unwinds. Every machine-driven connection
  phase has a truthful bounded timeout (phases that wait on a person stay unbounded), and the
  failed connection card gained **Try again**. When an established session drops — USB cable
  knocked loose, camera powered off and on, wedged command channel — the operator now stays in
  live view on the last frame (clearly marked as held, not live) while a bounded, cancellable
  reconnect runs, then gets **Retry connection** / **Operator menu**. The retry rule lives in the
  shared core, so both shells retry, back off, and give up identically. Both platforms.

- **A change made on the camera reaches the app promptly, in every mode.** Field testing found the
  first fix incomplete in two ways. The Nikon event queue that carries `DevicePropChanged` was only
  polled in photography chrome — it had inherited the chrome test from the body-fired-stills
  consumer, which applies that test itself — so cinema mode had no fast path at all and fell back
  to a round-robin that revisits any one property roughly every 20 s. Over USB, where there is no
  event socket, nothing else could have covered it. Separately the read itself was gated to that
  same background cadence, so a change the app had already *heard about* still waited out a poll
  interval sized for idle work; a pending announcement now shortens the stride until it drains,
  bounded so a continuously-announcing body cannot turn the loop into a per-frame round trip.
  Both platforms.

- **A pulled USB-C cable ends the session it belongs to.** Only the device-level removal callback
  was wired to teardown, and on a cable pull it did not fire, so the event stream stayed open and
  nothing raised recovery — Wi-Fi worked only because a dead socket fails on its own. Two further
  faults made it wedge rather than merely go quiet: closing the transport never resumed the
  in-flight transaction, so the shutdown that reconnect waits on queued behind a completion that
  never came; and the stall counter measured wall clock spent in the attempt rather than time
  spent streaming, so against a dead link every attempt reset the streak and escalation was never
  reached. iOS; the Android host already had all three legs.

- **The H.265 picker no longer collapses 8-bit and 10-bit.** A body advertising both wore one
  "H.265" row backed by whichever value came first, so leaving H.265 and returning to it silently
  landed on 8-bit. The depth is now chosen with **8-bit / 10-bit buttons flanking the codec row**,
  the same idiom as white balance's −10 / +10, and only for codecs the connected body actually
  advertises at more than one depth — a single-variant codec keeps a plain row and no buttons. The
  exact advertised value is what gets written, and the lit depth comes from the camera's own
  readback, so it survives closing and reopening the picker. Both platforms.
- **Pickers mirror the connected body instead of a fixed list of Nikon Z values.** Exposure mode,
  drive, focus mode/area/subject, metering, flash, image quality, NEF compression and picture
  control now come from the camera's own descriptors — its values, in its order. A body without
  user modes is no longer offered U1/U2/U3, drive reads in the body's release order (Single, CL,
  CH, CH+), and reconnecting or swapping cameras rebuilds every list from the new body.
- **Focus-area and subject-detection names match the camera's.** 3D tracking and subject tracking
  are AF-area modes and are now named as such, so neither reads as the separate subject-detection
  control beside it.
- **Clean view (DISP 2) is genuinely clean.** Scopes, traffic lights, the status deck, the side
  rails, feed overlays and pop-ups all stayed up, because every surface decided for itself what
  clean meant. One shared rule now answers that question for both shells. Clean shows the image
  and nothing else — apart from four deliberate exceptions: camera fault and thermal/card warnings,
  the recording tally, the record control while a take is rolling, and the DISP key itself (the way
  back out). Any tool can be pinned back on per tool. Both platforms.
- **Every monitor element is its own switch, per DISP mode and per capture side.** The right rail
  was one preference, so record, Media, Settings and DISP — the things most operators want gone —
  had no control at all; the AF box and two status-bar cells had none either. All of them are
  configurable now, and **DISP 2 offers exactly the same list as DISP 1**, with different defaults:
  the image, the rail, the focus box and the batteries on, everything else off. Video and photo
  keep separate layouts, chosen with one switch at the top of the Display tab. Nothing can be
  locked from the inside: the record control returns while a take is rolling, the Settings key
  returns when no enabled DISP mode carries one, the lock key returns whenever controls are locked,
  and the feed swipe changes DISP mode with no key at all. Both platforms.
- **The top bar obeys the switches.** Clean hard-coded its deck down to timecode and FPS, so the
  Edit view showed CODEC and MEDIA badges, the operator switched them on, and closing the editor
  dropped them again. The portrait bar honoured none of the per-cell switches at all. Both read
  the same configuration as the landscape deck now. Both platforms.
- **Command view (DISP 3) no longer freezes the timecode.** It hid the image and ended live view to
  keep the camera cool — but timecode only exists in the live-view frame header, so the dashboard's
  hero clock stopped at whatever the last frame before the switch carried, which looks plausible
  and is wrong while the camera is rolling. Command now keeps the stream at the smallest frame the
  body offers and reads only its header, skipping decode, display and analysis. Wi-Fi and USB.
  Both platforms.
- **Focus peaking now tracks the focus plane.** It measured edge contrast, which scales with how
  bright an edge is as much as with how sharp it is — so a defocused specular highlight outranked
  genuinely sharp low-contrast detail, painting background bokeh while skipping the subject. It
  now measures blur radius (a two-scale gradient ratio), which is independent of contrast.
  Separately, peaking ran on a stretch that flattened the top of the range, so in-focus highlight
  detail could never register at all. Measured against a real focus sweep from the camera, a fully
  defocused frame now paints nothing at all.
- **Peaking behaves the same on iPhone and on Android, and the same in photo mode as in video.**
  The two platforms were running detectors that only resembled each other, each with its own
  thresholds, so "Med" did not mean the same thing on a phone as on an iPhone. There is now one
  detector definition that both render. And because the photography feed is a display-referred
  preview rather than log, the same scene used to read as sharper in photo mode than in video —
  a sensitivity step silently meant something stricter in one mode than the other. Both platforms
  now correct for the feed's encoding. One difference remains: Android does not yet smooth the
  finished overlay the way iOS does, so at the same setting it reads slightly grainier.
- Android: the media page no longer crawls after the first long-press — selecting one item used to
  make every later tap re-hash the whole library, and stale hit-test rectangles could send a tap to
  an off-screen item.
- Android: the shutter no longer re-focuses when focus was set with the focus dial, matching iOS.
- Android: star ratings write to the card as they always did — the star's tap target was far
  smaller than the minimum and gave no press feedback, so taps missed silently.
- Android USB-C: a camera error or unplug during a tethered session could crash the app instead of
  ending the session. The camera-event reader could re-arm a transfer the system still owned; it now
  hands each one back before starting the next, and an unrecoverable event channel closes the USB
  session cleanly.
- **Android: the Wi-Fi detail scanner no longer disables itself over one bad frame, and pairing
  always has a manual path.** The bundled text recogniser loads its model lazily on the first frame,
  so the client looks healthy and the *frames* fail; the analyser turned that very first failure
  into a permanent "recogniser unavailable" and "Try again" re-entered the same one-strike loop. It
  now tolerates a warm-up, distinguishes a permanent incompatibility from a temporary one, and keeps
  a privacy-safe failure category in local diagnostics instead of discarding the cause. Android also
  had **no manual SSID/key entry at all** — the first-pair wizard always opened the scanner, so a
  failed scan dead-ended pairing entirely; it now reuses the shared core's credential validation,
  the same one iOS has always had.
- **The focus dial no longer stalls or blocks tap-to-focus.** A refused focus drive retried by
  count, and each attempt could spend seconds polling the camera for readiness — so one drag could
  own the single camera command channel long enough that the body answered every AF-area change
  "busy", leaving both the dial and tap-to-focus dead until a shutter release. Refusals are now
  budgeted by wall clock, a tap or recenter pre-empts an in-flight drive, and an AF-area change
  retries a busy body instead of dropping the tap. Both platforms.
- Starting tap-to-focus no longer hitches the live view: the AF-confirmation poll ran inside the
  frame loop and stalled it for about half a second.

- Media: backup (two-card) shots appear under both slots and delete every copy; context-aware
  delete copy and companion handling (RAW+JPEG pairs; a video plus its R3D/NEV master); EXIF
  auto-rotation; and a batch-delete progress bar that refreshes the grid once at the end.
- Instant playback freezes the reviewed shot's focus box at capture time, so it no longer drifts if
  the AF point moves while the preview loads.

### Changed

- **New monitor interface** (iOS + Android): the live monitor, camera list,
  settings and media player use the shared OpenCine interface. Saved camera
  setups and display preferences retain their existing storage.
- **Assist toolbar** (iOS + Android): shared icons and short captions such as
  PEAK, FALSE and WAVE, with tap-to-toggle and hold-for-options interaction.
- **Grouped movie formats** (iOS + Android): image area where applicable,
  resolution and eligible frame rates come from the camera's advertised choices.
  FX/DX is shown for applicable Nikon formats; codec remains a separate control.
  No unsupported resolution and rate combinations are generated.
- **Focus recenter button** (iOS + Android): a circular-arrow icon returns the
  focus point to the center, retaining the camera's existing tracking rules.
- **Your cameras and pairing on the shared OpenCine pages** (iOS + Android): one card per camera
  with a chip per setup, connect progress, prompts and failures on the card (Try again, Take over
  a camera another device holds, Share diagnostics), and NEARBY cameras on this network. The
  pairing wizard and the app's own connects run on the shared pair page instead of a full-screen
  card. Saved setups, Wi-Fi keys and pairings carry over, and an older build still reads them.
- **ISO, white balance and record go through one camera session** (iOS + Android), shared with
  the other OpenCine apps. Requested and reported values are kept apart, each write is confirmed
  by reading the camera back, and record is an explicit start or stop that waits for the camera's
  report and times out without inventing state. A value the camera parked on (Auto ISO at 51200,
  for example) stays writable when leaving Auto.
- **Record from Apple Watch or a Bluetooth shutter is refused while a watcher holds camera
  control** (iOS). These presses used to go through.
- **HDMI capture on iPad** renders a frame only when the monitor takes it, off the main thread,
  and drops frames from a capture device that was unplugged or swapped. No visible change
  intended.
- The Nikon PTP wire, properties and session policy (OpenCineNikon), LUT parsing, the frame-rate
  sampler and the HDMI capture source now come from the shared OpenCine package. The Runner
  and Watch link the `OpenZCineCore` product instead of compiling its sources.
- A weak or congested wireless link now degrades the picture instead of dropping the session,
  on both platforms; the Android live path also sheds several per-frame costs (GPU re-uploads,
  redundant copies, background-priority decode) and holds Wi-Fi in low-latency mode during a
  wireless session.
- New installs start on the Fast feed upscaler rather than the heaviest available.

- The **star rating in playback** moved from a permanent band above the transport to a shade at the
  top of the picture: tap the star handle to reveal the stars, tap it again to put them away. They
  stay put until you do. The handle only appears when a camera is connected, since the rating is
  written to the card. Both platforms.

- The **Focus dial** is available in video mode as well as photo mode, and is now **off by default**
  on a new install. An operator who already switched it on (or off) keeps that choice.

- Google Play **internal** uploads automate like TestFlight: merge Android-relevant paths to `main`
  builds and uploads phone + Wear AABs when `PLAY_UPLOAD_ENABLED=true` (see
  `docs/android-distribution.md`). Manual dispatch and `android-v*` tags remain.
- Android control writes: facade owns encode + native confirm; shell no longer soft-fails after a
  successful apply (see `docs/android-control-writes.md`).
- TestFlight notes are now reviewed, tester-written copy with concrete test steps. CI rejects stale
  notes, commit titles, and common implementation jargon before an iOS build can ship.

### Security

- All GitHub Actions in CI are pinned to full commit SHAs, and Docker-based actions to image
  digests, to prevent tag-hijack supply-chain attacks.

### Public beta additions

- Media grid is staggered: portrait photos stand upright and every item fills the space above it.
- Caching and downloads show a live speed beside the percentage.
- Media selection leads with an Exit selection close; the bar keeps All, Share and Delete.
- Pinch-zoomed playback fills the screen past the clip's letterbox.
- Landscape Photo moves setup values to the status corner.
- iOS: connecting no longer freezes on Starting live view.
- Share finishes a clip whose cache the player left running or stopped.
- iOS: leaving the player no longer drops the camera on Wi-Fi, and Share names a camera that stopped responding.
- iOS: photo values and the movie focus mode press and slide like every readout.
