---
title: Connection spine
description: PTP-IP over Wi-Fi or PTP over USB-C. Order of operations from discovery to live view and media.
---

OpenZCine speaks standard PTP to Nikon Z bodies: PTP-IP over Wi-Fi, or PTP over
the USB-C cable. There is no Bluetooth step and no vendor library. Every control,
live-view frame and media byte rides the same serialized PTP session. Order of
operations on Wi-Fi:

```text
discover → TCP :15740 Init_Command → Init_Event → OpenSession → GetDeviceInfo → pair (first time) → app-control mode → live view → media
```

1. **[Reach the camera](../wifi/).** Join the camera's own access point, share a
   router with it, or let it join the phone's hotspot. Discovery browses
   Bonjour `_ptp._tcp` and probes the local subnet.
2. **[Init handshake](../ptpip-transport/).** Command socket first
   (`Init_Command_Request` / `Init_Command_Ack`), then the event socket with the
   connection number the camera assigned. Both on TCP port **15740**.
3. **[OpenSession](../commands/).** Transaction ID 0, then `GetDeviceInfo`. The
   operations the body advertises decide every later step, not the model name.
4. **Pairing (first time only).** Gen-3 bodies show a four-digit code; the
   operator confirms it on both screens (`GetPairingInfo`, `ConfirmPairing`).
   USB-C and original Z 5 / Z 6 / Z 7 / Z 50 bodies have no pairing step: the
   cable, or joining the camera's own network, is the trust boundary.
5. **App-control mode.** `ChangeApplicationMode` on Gen-2 and Gen-3 bodies, a
   write of `ApplicationMode` (`0xD1F0`) on Gen 1. Over USB the ZR also needs
   `ChangeCameraMode` remote mode.
6. **Vendor discovery.** `GetVendorCodes` (or `GetVendorPropCodes` on older
   bodies) lists the vendor properties the body can report, which gates polling.
7. **[Live view](../live-view/)** and **[media](../media/)** run as ordinary
   transactions on the same command channel.

A saved camera skips pairing: the app runs a quiet profile probe, and if the
app-control switch answers OK the session continues. A refusal or a hangup is
treated as the camera's word, and the app falls back to one fresh pairing.

## What the Nikon MTP spec confirms

The Nikon MTP specifications (USB only; see OpenCine
[`docs/nikon/README.md`](https://github.com/erik-sutton95/OpenCine/blob/main/docs/nikon/README.md#nikon-reference-material) for how they are used) document the command
rules of this sequence, though not the Wi-Fi handshake or pairing, which stay
sourced from CIPA DC-005 and hardware. Our sequence follows them:

- `GetDeviceInfo` (`0x1001`) is the only operation valid outside a session.
  `OpenSession` (`0x1002`) needs a non-zero session ID (the app sends 1), and
  `Session_Already_Open` is a defined answer that the app treats as success.
- `OpenSession`, `ChangeCameraMode` and `ChangeApplicationMode` are refused with
  `Access_Denied` while the body records video, so a connect into a rolling
  camera stops at `OpenSession`.
- App control is `ChangeApplicationMode` with parameter 1 on Z 6II and later, or
  a UINT8 write of 1 to `ApplicationMode` (`0xD1F0`) on Z 5, Z 6, Z 7 and Z 50.
- Vendor properties are listed only by `GetVendorCodes` (`0x9439`, parameter
  `0x0D`) or `GetVendorPropCodes` (`0x90CA`); DeviceInfo lists standard codes only.
- `CloseSession` returns the body to its defaults: camera live view, PC camera
  mode, application mode off. The event queue exists only while a session is
  open. Every reconnect therefore redoes app control and the live-view size and
  compression, and re-reads state rather than trusting queued events.
- Over USB, `ChangeCameraMode` remote mode (parameter 1) is the fallback when
  application mode is refused. Remote mode locks most dials and buttons on the
  body, and leaving it returns host-set values to the dial positions.
  [verify-on-HW: recording over USB in remote mode]

Live view has its own entry rules: see [Live view](../live-view/).

Disconnects send `CloseSession` before closing the sockets, and a reconnect
waits a short settle so the camera can release its single session slot. A body
that never sees the old session end can refuse or wedge on a fast re-Init.

:::caution[Do not publish captures]
Packet captures and connect logs can carry Wi-Fi keys, pairing codes and camera
identifiers. Keep them local and out of issues. Share Diagnostics in the app
produces a privacy-filtered trace instead.
:::

Implementation lives in `Sources/OpenZCineCore/` (packets, handshake, policies)
and the platform transports (OpenCine `Sources/OpenCineNikon/PTPIPTransport.swift`
and `USBCameraTransport.swift` for iOS, OpenCine `Sources/OpenCineNikonAndroid/` for Android).
Platform shells own sockets, permissions and the Wi-Fi join. Body generations
and per-model differences are in [Nikon Z Devices](../../devices/).
