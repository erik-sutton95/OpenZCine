# PTP / PTP-IP protocol maintenance

How the camera protocol layer in this repo is sourced, verified, and extended.

## Sources of truth

1. **Public standards.** PIMA 15740 / ISO 15740 (PTP) for operations, response codes, containers,
   and dataset encodings; CIPA DC-005 (PTP-IP) for the Wi-Fi transport handshake and packet
   framing.
2. **Nikon MTP specifications.** The per-body USB MTP specifications document vendor operation
   and property codes, value encodings, the operations a body refuses during video recording,
   and command sequences such as entering live view. Cite them as `Nikon MTP spec (<body>)`,
   state facts in our own words, and never commit the specifications or long passages from them
   (OpenCine [`docs/nikon/README.md`](https://github.com/erik-sutton95/OpenCine/blob/main/docs/nikon/README.md#nikon-reference-material)). They cover USB only; the Wi-Fi handshake and
   pairing are not in them.
3. **libgphoto2.** The LGPL [libgphoto2](https://github.com/gphoto/libgphoto2) project
   (`camlibs/ptp2/ptp.h` and `ptpip.c`) is the public catalog of Nikon vendor operation and
   property codes. When adding a new opcode or property, check whether it is already cataloged
   there and note the symbol name in a comment.
4. **Observed interoperability behavior.** Anything not covered by the above (Wi-Fi sequencing,
   timing constraints, per-transport differences) is established by observing how the camera
   actually behaves and is verified on hardware before being relied on in code.

## Rules for protocol changes

- Do not add codes or dataset layouts you cannot attribute to one of the sources above.
- Mark hardware-verified behavior that lacks a written source as observed behavior in the
  comment; do not invent citations.
- Protocol constants live in OpenCine `Sources/OpenCineNikon/PTPOperation.swift`,
  `PTPCameraProperties.swift`, and `PTPEvent.swift`; keep new codes alongside their peers with the
  same commenting style.
- Anything unconfirmed on a real camera gets a `[VERIFY-ON-HW]` marker until it is exercised on
  hardware, even when the Nikon MTP spec documents it: the spec is written for USB, and the apps
  mostly run over Wi-Fi.

See also `docs/nikon-sdk.md` for the source list and what is never committed.
