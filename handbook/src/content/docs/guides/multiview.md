---
title: Multiview
description: Monitor and record up to four Nikon Z bodies on one phone, on iPhone, iPad and Android.
---

**Beta feature. Nikon Multiview has not been tested on camera hardware yet.**
Every camera behavior on this page is untested on Z bodies until the hardware
pass is done. Multiview is on iPhone, iPad and Android phones.

OpenZCine's Multiview is the same Multiview as OpenPocketCine's: the same
stage, toolbar, Add camera list, tiles, record lamp, settings popup, Live View
hand-off, Auto LUT and close. It differs only where a Z body cannot do what a
Pocket does; those differences are listed in
[What is different for Nikon](#what-is-different-for-nikon).

From **Your cameras**, tap the grid icon at the top-right of the camera list.
Center stage opens with space for four cameras. There is no network setup step:
the bodies are already on the network the phone is on.

## Before you start

The app cannot move a Z body onto a network. Put each body on the same network
as the phone from the camera's own menu first:

- **A router or venue Wi-Fi**: on the camera, use the network menu's connection
  to a router (Connect to computer, then the router network you saved), and
  join the phone to the same network.
- **This phone's hotspot**: turn on the phone's hotspot, then join each body to
  it from the camera's network menu. On iPhone, enable **Allow Others to Join**
  and **Maximize Compatibility**.

Pair each body with OpenZCine once from **Your cameras** first (the camera shows
its pairing code on the first connection). Multiview opens paired bodies; it does
not show a pairing code itself.

USB-C and the camera's own Wi-Fi (its access point) cannot share a network with
other bodies, so they do not join Multiview.

## Add a camera

Tap an empty tile's **Add camera**. The list shows bodies the phone sees on its
network and the router and hotspot setups saved in **Your cameras**, with the
camera-menu steps under it. Listing never connects to a camera: only the body you
pick is opened, and its serial number is checked before its picture shows. A body
already in Multiview, or in use on another phone or tablet, is not listed; a body
the other device releases appears on the next pass. Adding a camera never takes a
body from another device.

The search keeps running while Multiview is open and a tile is empty, a pass
every few seconds. A body no pass has seen for about 20 seconds (switched off,
or gone from the network) leaves the list, so a row is not a camera that is no
longer there. Saved setups stay listed. The search stops while every tile holds
a camera.

### Reconnect last cameras

Multiview opens empty, as in OpenPocketCine. When the bodies of the last
Multiview are seen on the network again, the **Add camera** tile also shows
**Reconnect last cameras**. One tap opens each of them through the same add as
the list, into the tile it had (or the next free one), with its Auto LUT choice:
its serial number must match the body that was there last time, and a body
another device holds is not listed, so it is never taken. A body not seen yet
can be reconnected later with the same button, or added from the list.

When a camera cannot be added the tile says why: **In use on** the other device,
**not paired with this phone** (pair it in **Your cameras**), **Another camera
answered at this address**, or that the camera could not be found on the network.
**Reconnect** opens the same body again: a different body at that address is
refused, never shown in the tile.

While Multiview is open the app's own camera search and connects stop, so nothing
else dials the bodies. After Multiview closes, the first single-camera connection
waits until every body's session has closed and 1.2 seconds have passed.

Bodies that another OpenZCine device holds are left alone: connecting to a Z body
from a second device ends the first device's session.

Multiview writes its own log lines (a member that could not be added, a stage
that could not be saved, the screen going inactive) to the diagnostics journal.
**Share Diagnostics** and a **Report a Problem** with technical details carry
them, so a Multiview problem report needs no separate log.

## Tiles, layout and tools

**LAYOUT**, **FIT/FILL**, the collapsible toolbar, DISP and Record sit where
they are in Live View, as in OpenPocketCine. Each tile
shows the camera's name and model, its battery, its free card space, its timecode
(**HH:MM:SS**, from the camera's live-view header), its format line (the
resolution, frame rate and codec, ending with the tone it records in, such as
**N-Log**) and its recording state. A Z
body reports no take length, so a recording tile reads **REC** without a running
time (OpenPocketCine shows the camera's own). The selected camera's ISO, shutter,
white balance and focus mode read along the bottom. Unknown values show a dash;
nothing is guessed.

### Layouts and tile order

**LAYOUT** opens the layout picker: **Center stage** (one large picture and the
others in a strip), **Side by side** (two cameras, each 16:9; stacked in
portrait) and **2 × 2** (one column of four in portrait). The current layout is
checked. A layout with fewer tiles than the cameras on the stage is shown but
cannot be chosen. Choosing Side by side with two cameras moves them onto its two
tiles. If Reconnect last cameras brings back more cameras than the layout shows,
Multiview changes to 2 × 2 so every camera stays on screen.

To put cameras in A, B, C order, press and hold a tile, then drag it onto another
tile: the two trade places. The letters follow the tiles, so the camera dragged
onto the second tile becomes B. Under Center stage, dragging a camera onto the
large picture makes it the main camera. With VoiceOver or TalkBack, a tile's
**Move earlier** and **Move later** actions do the same. The order is kept for the
next Multiview, and Add camera fills the first empty tile in that order.

The 3 × 2 and 4 × 2 grids are in OpenCine for stages with six or eight cameras.
Multiview on Z stays at four cameras until four bodies are qualified on
hardware, so the picker does not offer them yet.

**Camera settings** opens the floating settings popup with one tab per camera:
ISO, shutter, exposure compensation, white balance, focus mode, aperture (where
the lens reports one) and Format, with the same drums as Live View. A change goes
to that camera only and the camera's own read-back decides what is shown; a change
the camera refuses is explained in the popup. **Format** shows the resolution,
frame rate, codec and tone the camera records in; change them on the camera.
Nikon has no mode, color or audio control in the popup.

**Auto LUT starts on for each camera.** It follows the tone the camera records
in: N-Log uses the N-Log look and Log3G10 (R3D NE) the Log3G10 look; SDR and HLG
need none. The toolbar's LUT button toggles it for all cameras and a tile's
camera options toggle it for one. The LUT affects monitoring only. Whether a
body's live-view picture carries its log curve is untested.

### Tile tools

**GUIDES**, **FALSE** and **AUDIO** in the toolbar act on every tile at once, and
Multiview keeps them for the next time. They stay on screen with DISP clean.

- **GUIDES** draws frame guides on each tile's own picture, following FIT or
  FILL. Press and hold GUIDES to choose the ratios (2.39:1 first, several at
  once), the family and the mask, as in Live View.
- **FALSE** paints false color on every tile with the scale chosen in Live View
  (CineStop, Video, IRE or Limits). Each tile is read with the curve of the tone
  its camera records in: N-Log, Log3G10 (R3D NE), SDR or HLG. A tile whose tone
  is not read yet shows its normal picture rather than a guess. FALSE is offered
  where the phone can render tile looks (Android 13 and later on Android).
- **AUDIO** starts on. Each tile shows its camera's left and right levels from
  the live-view header, on the same scale as Live View's meter. A body that does
  not report levels shows no meter.

## Recording

The record lamp starts every camera at once, or stops them all when any camera
records. It is strict, as in OpenPocketCine: it is offered only while every
camera's recording state is current, and each camera confirms its own result;
partial failures stay visible on their tiles. A tile's camera options start or
stop that camera alone. Both follow the **Record confirmation** preference in
Settings. This is a shared command, not frame-accurate synchronized recording.

Commands go out between two live-view frames on that camera's own session.

## Timecode jam

The toolbar's **TC** button (after LUT) opens **Timecode Jam**. Pick the run mode
(**Free Run** keeps counting between takes, **Rec Run** counts only while
recording) and a start: **Current Time** (the phone's time of day),
**00:00:00:00**, **01:00:00:00**, **10:00:00:00** or a value typed as
**HH:MM:SS:FF**. **Jam** sends the run mode and the start to every ready camera at
once. Current Time is read on the phone the moment the writes go out; the cameras'
own clocks are not changed.

A camera that is recording, has Rec TC off or is in Live View is skipped and says
why. After a short settle each camera's running timecode, from its live-view
header, is checked against what was sent: **Verified, on time** or **+1 frame**,
the frames it is off by, or what it shows instead. A camera the panel cannot read
back says the value was set but not seen. The summary under Jam says how many
cameras took it and how far apart they are. Under Free Run the check allows up
to a second, because the moment each camera starts counting after the write is
not known; how close real bodies land is untested. Drop frame is left as set in
the camera's Timecode settings.

## Live View

Double-tap a connected tile to open the normal Live View for that camera, on the
session the tile already holds (no new connection). The other cameras keep
streaming. The grid button returns to the stage, and the tile resumes on the same
session.

## Recovery

When a tile's picture stops (three missed frames), Multiview first restarts live
view on the same session; the restart counts only when a new picture arrives,
otherwise the same body is reopened at its address. A connection that dropped
(the session closed) is reopened directly, without the restart. Every reopen
waits at least 1.2 seconds after the last connection to that body closed, and
reopens are at least five seconds apart. Each automatic attempt counts
against the tile's small recovery budget; thirty seconds of healthy picture
restore it. When the budget is spent the tile shows **Could not restore preview.
Tap Reconnect to try again.** If another device took the body meanwhile, the tile
says which device and waits for you: Multiview never takes the camera back on its
own. If the phone leaves the network for more than 45 seconds, tiles show that
the shared network is unavailable.

All of this is untested on Z bodies.

## Close

Closing Multiview ends each camera's session: it stops live view and closes the
session, and sends no record command. Cameras stay on their network and keep
recording, and they are not moved back anywhere. Use a tile's recording action
first if you want to stop a take.

The stage's layout, tile order, selection and Fit/Fill are kept from the previous
Multiview.
Cameras are not reconnected when Multiview opens again until you tap
**Reconnect last cameras** (see [Add a camera](#add-a-camera)).

## What is different for Nikon

| OpenPocketCine | OpenZCine |
| --- | --- |
| The network wizard picks a router network or the phone's hotspot. | No wizard: the bodies are put on the network from their own menus. |
| Add camera lists nearby cameras over Bluetooth and moves the picked camera onto the network. | Add camera lists bodies already on the phone's network and saved router and hotspot setups; nothing is moved. |
| Discovery probes the network for the picked camera. | Nothing is probed: a camera is opened only at the address it was seen or saved at. |
| Closing returns cameras to their own Wi-Fi. | Closing returns nothing: the bodies stay on the network. |
| Settings popup includes mode, color and audio. | Mode, color and audio are not in the popup. |
| Format sets resolution, frame rate and codec. | Format shows them; they change on the camera. |
| A recording tile shows the camera's take time. | A recording tile reads REC: a Z body reports no take length. |
| The stage's video plays behind the glass controls, and the settings preview is live. | No video behind the controls and a still settings preview: a Z body's live view is a series of JPEG pictures, not a video stream. |
| Hardware validated on Pocket 3, Pocket 4 Pro and Nano. | Untested on Z bodies. |
