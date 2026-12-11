---
title: Original Z 5, Z 6, Z 7 and Z 50
description: Generation 1 Nikon Z bodies, their vendor surface, live-view header and field reports.
---

The original Z 5, Z 6, Z 7 and Z 50 share the generation 1 vendor surface. They
are untested on the landing page. Field reports from a Z 5, a Z 6 and a Z 7 have
shaped a separate connect sequence for them, and live view over USB-C is
confirmed on a Z 7. OpenZCine support is documented separately in the
[iOS](../../apps/ios/) and [Android](../../apps/android/) pages.

## Find a finding

| Reference | Contents |
| --- | --- |
| [Connection and reconnect](./connection/) | The generation 1 connect sequence, the name fallback when DeviceInfo is missing, USB ordering and the live-view configuration fix |

## Vendor surface

| Surface | Generation 1 | Generation 3 (ZR) |
| --- | --- | --- |
| App control | Write `1` to `ApplicationMode` (`0xD1F0`) | `ChangeApplicationMode` (`0x9435`) |
| Network pairing | None. Joining the camera's network is the trust boundary. | `GetPairingInfo` / `ConfirmPairing` |
| Vendor codes | `GetVendorPropCodes` (`0x90CA`, 2-byte codes) | `GetVendorCodes` (`0x9439`) |
| Extended property ops | Not implemented | `0x943A` to `0x943C` |
| Live-view header | 512 bytes before the JPEG | 1024 bytes |

When `GetDeviceInfo` does not arrive and the camera name is an original Z 5, Z 6,
Z 7 or Z 50, the app assumes this conservative operation set:

```text
0x90CA 0x90C2 0x9201 0x9202 0x9203 0x9428 0x90C7 0x941C 0x90C8
0x100E 0x9207 0x90C0 0x90CB 0x920C
0x920A 0x920B 0x90C1 0x9204 0x9205 0x9206
```

The last row is movie record start and end, AF drive, MF drive, `ChangeAfArea`
and AF drive cancel. All four generation 1 specifications list them (Nikon MTP
spec, Z 5, Z 6, Z 7, Z 50). Movie record over USB is allowed in movie live view
only, and only after the host has set `LiveViewSelector` (`0xD1A6`) to movie.
`[verify-on-HW]` on all four bodies.

It is not a model table for a live body: advertised operations still win. It
exists so a failed probe cannot fall through to the pairing and app-mode
operations these bodies never implemented.

### Live-view header

**Observed on a Z 7 over USB-C
([#368](https://github.com/erik-sutton95/OpenZCine/pull/368)):** the display-info
header before the JPEG is 512 bytes, not the 1024 confirmed on the ZR. The
parser caps the header at 512 bytes when the JPEG start marker sits there, so
no field is read from picture data.

A 512-byte header that declares version 1.0 (`0x0001` at offset 0) carries the
same monitor fields as the ZR, earlier in the header: it has 42 AF boxes instead
of 96 and no elapsed time (Nikon MTP spec, Z 6, LiveViewObject with version).
The Z 6II, Z 7II, Z 30 and Z fc send the same layout.

| Field | Version 1.0 offset | ZR offset |
| --- | --- | --- |
| Remaining movie time (BE `UINT32` ms, while recording) | 384 | 816 |
| Sound indicator, peak L/R then current L/R (0 to 14) | 388 to 391 | 824 to 827 |
| Record state (0 live view, 1 recording) | 392 | 828 |
| Timecode status, then hour, minute, second, frame | 395 to 399 | 831 to 835 |
| Rotation | 403 | 839 |
| Level roll, pitch, yaw (BE 16.16) | 404, 408, 412 | 840, 844, 848 |

The Z 50 has no timecode: its bytes are fixed at zero, so the timecode reads off.
A short header without a version keeps every one of these fields unknown, so
the record button never falls back to standby during a take
(OPENZCINE-IOS-1V). `[verify-on-HW]` for the version 1.0 offsets.

### AF area

The Z 5, Z 6, Z 7 and Z 50 keep the photo AF-area mode in the standard
`FocusMeteringMode` (`0x501C`), not `0xD05D`. The app reads, lists and writes
the photo AF area on whichever of the two the body reports. These bodies have one
dynamic-area size, so `0x0002` reads Dynamic. The Z 6II, Z 7II, Z 30 and Z fc use
`0xD05D` and add four values the app now names: Wide-L (people) `0x801A`,
Wide-L (animal) `0x801B`, Auto (people) `0x8020` and Auto (animal) `0x8021`.

## Field reports

| Report | Body | Finding | Status |
| --- | --- | --- | --- |
| [#292](https://github.com/erik-sutton95/OpenZCine/issues/292) | Z 5 | The camera showed a wireless error during connect: pairing and app-mode operations ran before DeviceInfo could gate them | Fixed; `[verify-on-HW]` Z 5 over the camera access point |
| [#348](https://github.com/erik-sutton95/OpenZCine/issues/348) | Z 6, firmware 3.80 | Neither USB nor Wi-Fi completed from an iPad | Name fallback and USB ordering fixed; awaiting a hardware matrix |
| [#368](https://github.com/erik-sutton95/OpenZCine/pull/368) | Z 7 | Live view never started over USB-C | Fixed and confirmed on a Z 7 over USB-C |

Keep the landing page status at untested for each body until USB and the
camera's connect-to-computer Wi-Fi both complete on real hardware
([investigation](https://github.com/erik-sutton95/OpenZCine/blob/main/docs/investigations/debug/z6-firmware-3.80-ipad-connect.md)).
