package com.opencapture.openzcine.relay

import com.opencapture.opencine.media.MonitorLUTCube
import com.opencapture.opencine.nikonwire.MonitorRelayWire
import com.opencapture.opencine.relay.RelayViewerLookChoice
import com.opencapture.opencine.relay.RelayViewerLookPolicy
import com.opencapture.opencine.relay.RelayViewerLookSource
import com.opencapture.openzcine.FeedLut
import com.opencapture.openzcine.FeedLutSelection

/** The LUT a relay viewer renders, and whether Follow Host could not be honoured by this host. */
data class RelayViewerLut(val selection: FeedLutSelection?, val hostLookUnavailable: Boolean)

/**
 * The host's look as this viewer holds it: [revision] from the host's hello (null before it),
 * [look] once one arrived, and [cube], its cube converted once for the renderer.
 */
class RelayHostLook private constructor(val revision: Int?, val look: MonitorRelayWire.Look?, val cube: MonitorLUTCube?) {
    /** The same look under the revision of a later hello. */
    fun withRevision(revision: Int?): RelayHostLook = RelayHostLook(revision, look, cube)

    /** A newly received [look]; its cube is converted here, once. */
    fun withLook(look: MonitorRelayWire.Look): RelayHostLook =
        RelayHostLook(revision, look, look.cube?.let { MonitorLUTCube.fromRGB(requireNotNull(look.cubeSize), it) })

    companion object {
        /** Before any hello: nothing known about the host. */
        val UNKNOWN: RelayHostLook = RelayHostLook(null, null, null)
    }
}

/**
 * How OpenZCine shares a monitoring look over the relay (wire revision 1), twin of the Swift
 * core `MonitorRelayLookSharing`, so an iPhone and an Android viewer of one host show the same
 * picture.
 */
object RelayLookSharing {
    /**
     * The look a host shares: [active] is its rendered LUT (null when the LUT tool is off),
     * [name] the operator's name for an imported look and [cube] the cube it renders, sent so a
     * viewer without that look can still show it.
     */
    fun hostLook(active: FeedLutSelection?, name: String?, cube: MonitorLUTCube?): MonitorRelayWire.Look {
        val rgb = cube?.let { it.size to it.toRGB() }
        return when (active) {
            null -> MonitorRelayWire.Look.OFF
            is FeedLutSelection.BuiltIn ->
                MonitorRelayWire.Look(active.value.label, active.value.label, rgb?.first, rgb?.second)
            is FeedLutSelection.Stored ->
                MonitorRelayWire.Look(null, name ?: active.value.fileName.substringBeforeLast('.'), rgb?.first, rgb?.second)
            is FeedLutSelection.SharedByHost -> MonitorRelayWire.Look(null, active.name, rgb?.first, rgb?.second)
        }
    }

    /** The built-in look this build has for the host's look, matched by its identifier. */
    fun builtIn(look: MonitorRelayWire.Look): FeedLut? =
        look.builtInId?.let { id -> FeedLut.entries.firstOrNull { it.label == id } }

    /** Whether this viewer can render the host's look: off, a built-in it knows, or a cube. */
    fun isUsable(look: MonitorRelayWire.Look): Boolean = look.isOff || builtIn(look) != null || look.cube != null

    /** The LUT a viewer renders; [own] is this device's own active LUT (its LUT tool and pick). */
    fun viewerLut(choice: RelayViewerLookChoice, host: RelayHostLook, own: FeedLutSelection?): RelayViewerLut {
        val look = host.look
        val availability = RelayViewerLookPolicy.availability(
            hostRevision = host.revision, requiredRevision = MonitorRelayWire.LOOK_REVISION,
            hasLook = look != null, lookIsUsable = look?.let(::isUsable) ?: false)
        val decision = RelayViewerLookPolicy.decide(choice, availability)
        return when (decision.source) {
            RelayViewerLookSource.NONE -> RelayViewerLut(null, false)
            RelayViewerLookSource.OWN -> RelayViewerLut(own, decision.hostLookUnavailable)
            RelayViewerLookSource.HOST -> {
                val name = look?.name ?: return RelayViewerLut(null, false)
                val builtIn = builtIn(look)
                val cube = host.cube
                when {
                    builtIn != null -> RelayViewerLut(FeedLutSelection.BuiltIn(builtIn), false)
                    cube != null -> RelayViewerLut(FeedLutSelection.SharedByHost(name, cube), false)
                    else -> RelayViewerLut(own, true)
                }
            }
        }
    }
}

/** What a watcher's settings report about the broadcaster's look (iOS `relayHostLookStatus`). */
sealed interface RelayHostLookStatus {
    /** The broadcaster's build predates shared looks. */
    data object Older : RelayHostLookStatus
    /** No look has arrived yet. */
    data object Waiting : RelayHostLookStatus
    /** The broadcaster has its LUT off. */
    data object Off : RelayHostLookStatus
    /** The broadcaster's look, which this device shows under Follow Host. */
    data class Showing(val name: String) : RelayHostLookStatus
    /** The broadcaster's look, which this device cannot render. */
    data class Unusable(val name: String) : RelayHostLookStatus

    companion object {
        fun of(host: RelayHostLook): RelayHostLookStatus {
            val revision = host.revision
            if (revision != null && revision < MonitorRelayWire.LOOK_REVISION) return Older
            val look = host.look ?: return Waiting
            val name = look.name ?: return Off
            return if (RelayLookSharing.isUsable(look)) Showing(name) else Unusable(name)
        }
    }
}
