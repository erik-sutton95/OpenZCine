# Vendor SDKs (not included, not required)

This project is **not** affiliated with or endorsed by Nikon. It does not include, bundle, or
depend on any Nikon SDK, header, documentation, or other proprietary material — and none is
needed to build, run, or contribute.

The app communicates with the camera using the standard PTP/MTP protocol over USB and PTP-IP over
Wi-Fi. The protocol implementation is based on these sources, in order:

1. **PIMA 15740 / ISO 15740** (PTP: operations, containers, datasets) and **CIPA DC-005**
   (PTP-IP: handshake, packet framing).
2. **The Nikon MTP specifications**, per body, used as a reference: operation and property codes,
   value encodings and command rules, written in our own words and cited as
   `Nikon MTP spec (<body>)`, for example `Nikon MTP spec (ZR)`. What Nikon material is used,
   and the rule that none of it is ever committed or redistributed, is stated once in OpenCine
   [`docs/nikon/README.md`](https://github.com/erik-sutton95/OpenCine/blob/main/docs/nikon/README.md#nikon-reference-material). The specifications cover USB only; the Wi-Fi handshake and
   pairing stay sourced from CIPA DC-005 and hardware.
3. **[libgphoto2](https://github.com/gphoto/libgphoto2)** (LGPL), the long-standing public catalog
   of Nikon vendor operation and property codes (`camlibs/ptp2/ptp.h`). Case names mirror its
   symbols.
4. **Observed interoperability behavior**: values and sequences confirmed against real hardware.

The `vendor/` and `ref/` directories are gitignored; anything placed there stays local and is
never committed.
