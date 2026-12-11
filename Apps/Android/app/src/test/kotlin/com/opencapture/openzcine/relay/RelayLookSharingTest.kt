package com.opencapture.openzcine.relay

import com.opencapture.opencine.media.MonitorLUTCube
import com.opencapture.opencine.nikonwire.MonitorRelayWire
import com.opencapture.opencine.relay.RelayPeerHello
import com.opencapture.opencine.relay.RelayViewerLookChoice
import com.opencapture.openzcine.FeedLut
import com.opencapture.openzcine.FeedLutSelection
import com.opencapture.openzcine.lut.StoredLutSelection
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Twin of the Swift core `MonitorRelayLookSharingTests`: one rule for both shells. */
class RelayLookSharingTest {
    private val cube = MonitorLUTCube.fromRGB(2, FloatArray(24) { it / 23f })

    @Test fun deployedCodecStepsToRevisionOneAndCarriesItInTheHello() {
        val codec = DeployedMonitorRelayCodec()
        assertEquals(2, codec.profile.version)
        assertEquals(1, codec.profile.revision)
        assertTrue(codec.profile.isExtensionKind(MonitorRelayWire.Kind.LOOK))
        val hello = codec.decodeHello(codec.encodeHello(RelayPeerHello(2, "Host", revision = 1)))
        assertEquals(1, hello.revision)
        assertNull(codec.decodeHello(codec.encodeHello(RelayPeerHello(2, "Host"))).revision)
    }

    @Test fun hostSharesItsActiveLookOrOff() {
        assertEquals(MonitorRelayWire.Look.OFF, RelayLookSharing.hostLook(null, null, null))
        val builtIn = RelayLookSharing.hostLook(FeedLutSelection.BuiltIn(FeedLut.MONO), null, cube)
        assertEquals("Mono", builtIn.builtInId)
        assertEquals("Mono", builtIn.name)
        assertEquals(2, builtIn.cubeSize)
        assertContentEquals(cube.toRGB(), builtIn.cube)
        val stored = FeedLutSelection.Stored(storedSelection("Show LUT.cube"))
        val shared = RelayLookSharing.hostLook(stored, "Show LUT", cube)
        assertNull(shared.builtInId)
        assertEquals("Show LUT", shared.name)
        assertEquals("Show LUT", RelayLookSharing.hostLook(stored, null, cube).name)
    }

    @Test fun builtInIdsMatchTheSwiftLooks() {
        // The Swift core's `MonitorLUT` raw values: the id an iPhone host sends.
        assertEquals(listOf("Log3G10→709", "N-Log→709", "Mono", "R3D NE Monitor"), FeedLut.entries.map { it.label })
        assertEquals(FeedLut.NLOG_709, RelayLookSharing.builtIn(MonitorRelayWire.Look("N-Log→709", "N-Log→709", null, null)))
        val future = MonitorRelayWire.Look("Future Look", "Future Look", null, null)
        assertNull(RelayLookSharing.builtIn(future))
        assertFalse(RelayLookSharing.isUsable(future))
        assertTrue(RelayLookSharing.isUsable(MonitorRelayWire.Look("Future Look", "Future Look", 2, cube.toRGB())))
        assertTrue(RelayLookSharing.isUsable(MonitorRelayWire.Look.OFF))
    }

    @Test fun followHostRendersTheHostsLookAndKeepsOwnUntilItArrives() {
        val own = FeedLutSelection.BuiltIn(FeedLut.LOG3G10_709)
        fun resolve(choice: RelayViewerLookChoice = RelayViewerLookChoice.FOLLOW_HOST, revision: Int? = 1,
            look: MonitorRelayWire.Look? = null, ownLut: FeedLutSelection? = own): RelayViewerLut {
            var host = RelayHostLook.UNKNOWN.withRevision(revision)
            if (look != null) host = host.withLook(look)
            return RelayLookSharing.viewerLut(choice, host, ownLut)
        }
        assertEquals(RelayViewerLut(own, false), resolve())
        assertEquals(RelayViewerLut(own, false), resolve(revision = null))
        val mono = MonitorRelayWire.Look("Mono", "Mono", null, null)
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.MONO), resolve(look = mono).selection)
        assertEquals(RelayViewerLut(null, false), resolve(look = MonitorRelayWire.Look.OFF))
        val custom = resolve(look = MonitorRelayWire.Look(null, "Show LUT", 2, cube.toRGB())).selection
        assertIs<FeedLutSelection.SharedByHost>(custom)
        assertEquals("Show LUT", custom.name)
        assertContentEquals(cube.rgba, custom.cube.rgba)
        assertEquals(RelayViewerLut(own, true), resolve(revision = 0))
        assertEquals(RelayViewerLut(own, true), resolve(look = MonitorRelayWire.Look("X", "X", null, null)))
        assertNull(resolve(RelayViewerLookChoice.OFF, look = mono).selection)
        assertEquals(own, resolve(RelayViewerLookChoice.OWN, look = mono).selection)
        assertNull(resolve(RelayViewerLookChoice.OWN, look = mono, ownLut = null).selection)
    }

    @Test fun theHostsCubeIsConvertedOnceAndKeptAcrossARejoin() {
        val host = RelayHostLook.UNKNOWN.withRevision(1).withLook(MonitorRelayWire.Look(null, "Show LUT", 2, cube.toRGB()))
        val rejoined = host.withRevision(1)
        assertTrue(host.cube === rejoined.cube)
        val first = RelayLookSharing.viewerLut(RelayViewerLookChoice.FOLLOW_HOST, host, null)
        val second = RelayLookSharing.viewerLut(RelayViewerLookChoice.FOLLOW_HOST, rejoined, null)
        assertEquals(first, second)
    }

    @Test fun statusReadsLikeIos() {
        assertEquals(RelayHostLookStatus.Waiting, RelayHostLookStatus.of(RelayHostLook.UNKNOWN))
        assertEquals(RelayHostLookStatus.Older, RelayHostLookStatus.of(RelayHostLook.UNKNOWN.withRevision(0)))
        val current = RelayHostLook.UNKNOWN.withRevision(1)
        assertEquals(RelayHostLookStatus.Waiting, RelayHostLookStatus.of(current))
        assertEquals(RelayHostLookStatus.Off, RelayHostLookStatus.of(current.withLook(MonitorRelayWire.Look.OFF)))
        assertEquals(RelayHostLookStatus.Showing("Mono"),
            RelayHostLookStatus.of(current.withLook(MonitorRelayWire.Look("Mono", "Mono", null, null))))
        assertEquals(RelayHostLookStatus.Unusable("X"),
            RelayHostLookStatus.of(current.withLook(MonitorRelayWire.Look("X", "X", null, null))))
    }

    @Test fun storedChoiceValuesMatchIos() {
        assertEquals(listOf("followHost", "off", "own"), RelayViewerLookChoice.entries.map { it.storedValue })
        assertEquals(RelayViewerLookChoice.FOLLOW_HOST, RelayViewerLookChoice.fromStored(null))
    }

    private fun storedSelection(fileName: String): StoredLutSelection =
        requireNotNull(StoredLutSelection.of(com.opencapture.opencine.cameracontrols.MonitorLutCategory.CUSTOM, fileName))
}
