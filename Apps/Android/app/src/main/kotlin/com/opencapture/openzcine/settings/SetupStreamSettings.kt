package com.opencapture.openzcine.settings

import com.opencapture.opencine.nikon.SavedCameraTransport


/**
 * What one camera setup asks the camera to send, and what it starts at before anyone asks.
 *
 * Stream preset and quality bias were one global key per app. That reads fine until an operator
 * works two paths in a day: the camera's own access point is a genuinely narrower link than a
 * cable, so the bias they drop to survive it followed them onto USB-C the next morning and quietly
 * cost them detail on the path that had bandwidth to spare. The setting belongs to the setup,
 * because the constraint it answers to belongs to the path.
 *
 * A stored value is the operator's; `null` means they have never chosen one HERE, which is not the
 * same as choosing the default. Only the second case takes a default, and two paths get one that
 * differs: the access point starts Fast and USB-C starts at Quality.
 *
 * Twin of the shared core's `SetupStreamSettings`; both are tested against the same table so a path
 * can never mean one bias on iPhone and another on Android. Change one, change both.
 */
public object SetupStreamSettings {
    /**
     * The bias a setup runs at: the operator's own choice, or what this path should start at.
     *
     * The access point starts at [LiveViewQualityBias.LATENCY] (Fast). It is the one path whose
     * bandwidth is fixed by the camera's own radio rather than by the network someone built, and
     * it is where dropped frames and stalls actually get reported from.
     *
     * USB-C starts at [LiveViewQualityBias.DETAIL] (Quality, the Fine grade): a cable carries the
     * largest frame at the finest grade with room to spare. The seed does not apply there; it is
     * sized for the Wi-Fi paths. A body that refuses the quality-priority byte (the Z50) steps to
     * the same grade's size-priority byte in the shared core.
     *
     * Every other path (a router, a hotspot) starts from the seed, because nothing about it is
     * known to be narrow or wide.
     */
    public fun qualityBias(
        stored: LiveViewQualityBias?,
        transport: SavedCameraTransport?,
        seed: LiveViewQualityBias,
    ): LiveViewQualityBias {
        if (stored != null) return stored
        return when (transport) {
            SavedCameraTransport.CAMERA_ACCESS_POINT -> LiveViewQualityBias.LATENCY
            SavedCameraTransport.USB_C -> LiveViewQualityBias.DETAIL
            else -> seed
        }
    }

    /**
     * The preset a setup runs at: the operator's own choice, or the seed.
     *
     * No path override. The preset picks the frame SIZE, and the assists read that frame. The
     * smallest preset is ~320×240, too little for focus and exposure detectors to read anything
     * but compression structure. A narrow link is a reason to compress harder, not a reason to
     * hand every detector a picture it cannot measure.
     */
    public fun streamPreset(
        stored: LiveViewStreamPreset?,
        @Suppress("UNUSED_PARAMETER") transport: SavedCameraTransport?,
        seed: LiveViewStreamPreset,
    ): LiveViewStreamPreset = stored ?: seed
}
