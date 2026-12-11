package com.opencapture.openzcine

import com.opencapture.opencine.nikon.WhiteBalanceTint
import com.opencapture.opencine.nikon.CameraControl
import com.opencapture.opencine.nikon.CameraControlCapabilities
import com.opencapture.opencine.nikon.CameraControlException
import com.opencapture.opencine.nikon.CameraIdentity
import com.opencapture.opencine.nikon.CameraPropertyRefreshFailure
import com.opencapture.opencine.nikon.CameraPropertyRefreshStatus
import com.opencapture.opencine.nikon.CameraPropertySnapshot
import com.opencapture.opencine.nikon.CameraSessionState
import com.opencapture.opencine.nikon.CameraShutterMode
import com.opencapture.opencine.nikon.CameraStorageSlotStatus
import com.opencapture.opencine.nikon.CameraStorageStatus
import com.opencapture.opencine.nikon.NikonCardSlots
import com.opencapture.opencine.nikon.CameraTemperatureStatus
import com.opencapture.opencine.vocabulary.ControlRefusal
import com.opencapture.opencine.vocabulary.ControlUnavailability
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommandMonitorTest {
    @Test
    fun `a Zf in PC camera mode greys its dial tiles and offers Remote Mode`() {
        fun presentation(remoteModeHeld: Boolean) =
            commandDashboardPresentation(
                snapshot =
                    CameraPropertySnapshot(
                        iso = 800,
                        exposureMode = "M",
                        shutterMode = CameraShutterMode.SPEED,
                        shutterLocked = false,
                        shutterSpeed = "1/50",
                        codec = "H.265 10-bit",
                        codecSelection = "H.265 10-bit",
                    ),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "Nikon Z f", model = "Z f", serialNumber = "ZF-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
                remoteModeHeld = remoteModeHeld,
            )
        val dialKinds = listOf(CommandTileKind.MODE, CommandTileKind.ISO, CommandTileKind.SHUTTER)

        val pcMode = presentation(remoteModeHeld = false)
        val titles = pcMode.tiles.map { it.title }
        for (kind in dialKinds) {
            val tile = pcMode.tiles.first { it.kind == kind }
            assertNull(tile.request, "$kind is set on the dial")
            val reason = assertNotNull(tile.unavailableReason)
            assertEquals(ControlUnavailability.SET_ON_CAMERA_DIAL.notice(tile.title), reason)
            assertEquals(tile.title, commandTileExplanation(reason, titles).remoteModeSetting)
        }
        // Remote Mode hands them to the app until disconnect.
        val remote = presentation(remoteModeHeld = true)
        for (kind in dialKinds) assertNotNull(remote.tiles.first { it.kind == kind }.request, "$kind")
        // Any other greyed reason explains itself without the offer.
        assertNull(commandTileExplanation("ISO: Locked while recording.", titles).remoteModeSetting)
    }

    @Test
    fun `only a dial refusal offers Remote Mode`() {
        val dial = assertNotNull(
            commandDialRefusalExplanation("ISO", CameraControlException.Refused(ControlRefusal.SET_ON_CAMERA_DIAL)))
        assertEquals("ISO: Set on the camera dial.", dial.message)
        assertEquals("ISO", dial.remoteModeSetting)
        assertNull(commandDialRefusalExplanation("ISO", CameraControlException.Refused(ControlRefusal.CAMERA_BUSY)))
        assertNull(commandDialRefusalExplanation("ISO", IllegalStateException("x")))
    }

    @Test
    fun `timecode section appears with the body's settings and locks where the body refuses`() {
        val connected =
            CameraSessionState.Connected(CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"))
        fun timecode(snapshot: CameraPropertySnapshot, recording: Boolean = false) =
            commandDashboardPresentation(
                snapshot = snapshot,
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState = connected,
                tileOrder = CommandTileKind.entries.toList(),
                recording = recording,
            ).sideSections.firstOrNull { it.kind == CommandSideSectionKind.TIMECODE }

        // A body that never reports Rec TC (the Z50) shows no section.
        assertNull(timecode(CameraPropertySnapshot()))

        val on =
            CameraPropertySnapshot(
                recordTimecode = "On",
                timecodeCountUp = "Free Run",
                timecodeDropFrame = "On",
                timecodeOrigin = "02:30:00:05",
            )
        val section = assertNotNull(timecode(on))
        assertEquals("Timecode", section.title)
        assertEquals(listOf("Rec TC", "Run", "Drop Frame", "Origin"), section.cells.map { it.title })
        assertEquals(listOf("On", "Free Run", "On", "02:30:00:05"), section.cells.map { it.value })
        assertEquals(
            listOf(
                CameraControl.RECORD_TIMECODE,
                CameraControl.TIMECODE_COUNT_UP,
                CameraControl.TIMECODE_DROP_FRAME,
                CameraControl.TIMECODE_ORIGIN,
            ),
            section.cells.map { assertNotNull(it.request).control },
        )
        // The origin drum keeps the body's manual value beside the presets.
        assertContains(assertNotNull(section.cells[3].request).options, "02:30:00:05")

        // Rec TC off: only Rec TC stays writable.
        val off = assertNotNull(timecode(on.copy(recordTimecode = "Off")))
        assertNotNull(off.cells[0].request)
        assertTrue(off.cells.drop(1).all { it.request == null && it.unavailableReason != null })

        // A take locks every tab.
        val rolling = assertNotNull(timecode(on, recording = true))
        assertTrue(rolling.cells.all { it.request == null && it.unavailableReason != null })
    }

    @Test
    fun `an origin write is always sent while the other timecode settings confirm by readback`() {
        val snapshot = CameraPropertySnapshot(recordTimecode = "On", timecodeOrigin = "00:00:00:00")
        assertTrue(cameraPropertyConfirmsSelection(snapshot, CameraControl.RECORD_TIMECODE, "On"))
        assertFalse(cameraPropertyConfirmsSelection(snapshot, CameraControl.RECORD_TIMECODE, "Off"))
        // A reset when the origin already reads 00:00:00:00 still restarts the count.
        assertFalse(cameraPropertyConfirmsSelection(snapshot, CameraControl.TIMECODE_ORIGIN, "00:00:00:00"))
    }

    @Test
    fun `the monitor section shows each card and switches the video slot`() {
        val connected =
            CameraSessionState.Connected(
                CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
            )
        val cards =
            listOf(
                CameraStorageSlotStatus(0x0001_0001, 1, 128_000_000_000, 64_000_000_000),
                CameraStorageSlotStatus(0x0002_0001, 2, 512_000_000_000, 111_000_000_000),
            )
        fun monitor(
            slot: String? = "Slot 1",
            slots: List<CameraStorageSlotStatus> = cards,
            selector: String = "video",
            recording: Boolean = false,
            settable: List<String> = listOf("Slot 1", "Slot 2"),
        ) =
            commandDashboardPresentation(
                    snapshot =
                        CameraPropertySnapshot(
                            captureSelector = selector,
                            movieRecordSlot = slot,
                            storageSlots = slots,
                            controlCapabilities =
                                CameraControlCapabilities(movieRecordSlots = settable),
                        ),
                    refreshStatus = CameraPropertyRefreshStatus.Ready,
                    sessionState = connected,
                    tileOrder = CommandTileKind.entries.toList(),
                    recording = recording,
                )
                .sideSections
                .single { it.kind == CommandSideSectionKind.MONITOR }
                .cells

        val cells = monitor()
        assertEquals(listOf("Grid", "Slot 1", "Slot 2"), cells.map { it.title })
        val free = NikonCardSlots(cards.map { NikonCardSlots.Card(it.slotNumber, it.freeSpaceBytes) }, 1)
        assertEquals(free.entries.map { it.free }, cells.drop(1).map { it.value })
        assertTrue(cells[1].amber)
        assertNull(cells[1].request)
        assertEquals("The camera records video to this card.", cells[1].unavailableReason)
        assertFalse(cells[2].amber)
        assertEquals(
            CommandControlRequest("Slot 2", CameraControl.MOVIE_RECORD_SLOT, "Slot 1", listOf("Slot 2")),
            cells[2].request,
        )
        assertTrue(cameraPropertyConfirmsSelection(
            CameraPropertySnapshot(movieRecordSlot = "Slot 2"), CameraControl.MOVIE_RECORD_SLOT, "Slot 2"))

        // The body has not said which card it records to: both cards show, neither switches.
        assertTrue(monitor(slot = null).drop(1).all { it.request == null && !it.amber })
        // While rolling the body refuses the slot, so no cell offers it.
        val rolling = monitor(recording = true)
        assertTrue(rolling.drop(1).all { it.request == null })
        assertEquals(
            "Switch card slots while the camera is not recording.",
            rolling[2].unavailableReason,
        )
        // No descriptor (Z fc has no MovieRecordDestination): read-only.
        assertNull(monitor(settable = emptyList())[2].request)
        // One card: nothing to switch to. Photo: the slot cells leave.
        assertEquals(listOf("Grid", "Slot 1"), monitor(slots = cards.take(1)).map { it.title })
        assertNull(monitor(slots = cards.take(1))[1].request)
        assertEquals(listOf("Grid"), monitor(selector = "photo").map { it.title })
    }

    @Test
    fun `the picture profile cell reads the video picture control in SDR only`() {
        fun cell(snapshot: CameraPropertySnapshot) = pictureProfileCell(snapshot, testPhoneStrings)

        val unknown = cell(CameraPropertySnapshot())
        assertEquals("Picture Profile", unknown.title)
        assertEquals("\u2014", unknown.value)
        assertTrue(unknown.muted)

        // Swift already names custom slots ("FILM" is Custom 5) before the wire.
        val named = cell(CameraPropertySnapshot(moviePictureControl = "FILM"))
        assertEquals("FILM", named.value)
        assertFalse(named.muted)
        assertNull(named.request)
        assertEquals("Set the Picture Control in the camera's video menu.", named.unavailableReason)
        assertEquals(
            "FILM",
            cell(CameraPropertySnapshot(moviePictureControl = "FILM", movieTone = "SDR")).value,
        )

        // N-Log, HLG and R3D record without one; a value read before the tone change is stale.
        for (snapshot in listOf(
            CameraPropertySnapshot(moviePictureControl = "FILM", movieTone = "N-Log"),
            CameraPropertySnapshot(moviePictureControl = "FILM", movieTone = "HLG"),
            CameraPropertySnapshot(moviePictureControl = "FILM", tone = "Log3G10"),
        )) {
            val hidden = cell(snapshot)
            assertEquals("\u2014", hidden.value)
            assertTrue(hidden.muted)
            assertEquals("Picture Controls apply only to SDR recording.", hidden.unavailableReason)
        }
    }

    @Test
    fun `dashboard preserves raw frame size image area labels`() {
        val presentation =
            commandDashboardPresentation(
                snapshot =
                    CameraPropertySnapshot(
                        resolutionFrameRate = "[DX] 4K · 100p",
                        controlCapabilities =
                            CameraControlCapabilities(
                                resolutionFrameRates =
                                    listOf(
                                        "[FX] 6K · 25p",
                                        "[FX] 4K · 50p",
                                        "[DX] 4K · 100p",
                                    ),
                            ),
                    ),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "NIKON ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )

        val resolution =
            presentation.tiles.first { it.kind == CommandTileKind.RESOLUTION_FRAMERATE }
        assertEquals("[DX] 4K · 100p", resolution.value)
        assertEquals(
            listOf("[FX] 6K · 25p", "[FX] 4K · 50p", "[DX] 4K · 100p"),
            assertNotNull(resolution.request).options,
        )
    }

    @Test
    fun `dashboard maps real snapshot values and only exposes safe control intents`() {
        val presentation =
            commandDashboardPresentation(
                snapshot =
                    CameraPropertySnapshot(
                        iso = 800,
                        exposureMode = "M",
                        shutterMode = CameraShutterMode.ANGLE,
                        shutterLocked = false,
                        shutterAngle = "180°",
                        iris = "f/2.8",
                        whiteBalanceKelvin = 5600,
                        resolution = "6K",
                        frameRate = 25,
                        codec = "R3D NE",
                        tone = "Log3G10",
                        resolutionFrameRate = "6K · 25p",
                        codecSelection = "R3D NE",
                        temperatureStatus = CameraTemperatureStatus.NORMAL,
                        storage =
                            CameraStorageStatus(
                                totalCapacityBytes = 1_000_000_000_000L,
                                freeSpaceBytes = 470_000_000_000L,
                            ),
                        lens = "NIKKOR Z 24-70mm f/2.8",
                        vibrationReduction = "ON",
                        electronicVr = "OFF",
                        cameraGrid = "ON",
                        focusMode = "AF-C",
                        focusArea = "Wide-L",
                        focusSubject = "People",
                        audioSensitivity = "Auto",
                        audioInput = "Microphone",
                        windFilter = "OFF",
                        inputAttenuator = "ON",
                        audio32BitFloat = "ON",
                        controlCapabilities =
                            CameraControlCapabilities(
                                isoValues = listOf("800", "1600", "25600"),
                                shutterValues = listOf("90°", "180°"),
                                irisValues = listOf("f/2.8", "f/4"),
                                whiteBalanceValues =
                                    listOf("Natural auto", "Sunny", "5600K"),
                                focusModes = listOf("AF-S", "AF-C", "MF"),
                                focusAreas = listOf("Wide-L", "Subject tracking"),
                                focusSubjects = listOf("People", "Airplane"),
                                audioSensitivities = listOf("Auto", "12", "20"),
                                audioInputs = listOf("Microphone", "Line"),
                                windFilters = listOf("OFF", "ON"),
                                attenuators = listOf("OFF", "ON"),
                                audio32BitFloat = listOf("OFF", "ON"),
                                resolutionFrameRates = listOf("4K · 60p", "6K · 25p"),
                                codecs = listOf("H.265", "R3D NE"),
                                vibrationReduction = listOf("OFF", "ON"),
                                electronicVr = listOf("OFF", "ON"),
                            ),
                    ),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "NIKON ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )

        val iso = assertNotNull(presentation.tiles.first { it.kind == CommandTileKind.ISO }.request)
        assertEquals(CameraControl.ISO, iso.control)
        assertEquals("800", iso.currentValue)
        assertContains(iso.options, "25600")
        val isoSheet = commandControlOptions(iso, pendingControl = null)
        assertTrue(isoSheet.first { it.label == "800" }.selected)
        assertTrue(isoSheet.all { it.enabled })
        // In-flight apply no longer greys the drum — settles coalesce instead.
        assertTrue(commandControlOptions(iso, CameraControl.ISO).all { it.enabled })
        assertFalse(commandControlOptions(iso, pendingControl = null, controlsEnabled = false).any {
            it.enabled
        })

        val whiteBalance =
            assertNotNull(
                presentation.tiles.first { it.kind == CommandTileKind.WHITE_BALANCE }.request,
            )
        assertEquals(CameraControl.WHITE_BALANCE, whiteBalance.control)
        assertEquals("5600K", whiteBalance.currentValue)
        assertContains(whiteBalance.options, "Natural auto")

        val mode = assertNotNull(presentation.tiles.first { it.kind == CommandTileKind.MODE }.request)
        assertEquals(CameraControl.EXPOSURE_MODE, mode.control)
        // This snapshot advertises no `ExposureProgramMode` enum, so the drum gets the
        // conservative ladder — and a body that never said it has user banks is never offered
        // them (#274; the reported Zf).
        assertEquals(listOf("Auto", "P", "A", "S", "M"), mode.options)

        val codec = presentation.tiles.first { it.kind == CommandTileKind.CODEC }
        assertEquals("R3D NE", codec.value)
        assertEquals(
            listOf("H.265", "R3D NE"),
            assertNotNull(codec.request).options,
        )

        val resolution = presentation.tiles.first {
            it.kind == CommandTileKind.RESOLUTION_FRAMERATE
        }
        assertEquals("6K · 25p", resolution.value)
        assertEquals(
            listOf("4K · 60p", "6K · 25p"),
            assertNotNull(resolution.request).options,
        )

        assertEquals("OK", presentation.health.temperature)
        assertTrue(presentation.health.temperatureOk)
        assertEquals("470 GB · 47%", presentation.health.storage)
        assertEquals("25", presentation.frameRate, "A5-09: the shared label never invents decimals")
        assertEquals("NIKON ZR", presentation.health.camera)
        assertEquals(
            "Log3G10",
            presentation.sideSections.first { it.title == "Image" }.cells.first {
                it.title == "Tone"
            }.value,
        )
        assertEquals("ON / OFF", presentation.tiles.first {
            it.kind == CommandTileKind.STABILIZATION
        }.value)
    }

    @Test
    fun `unreported properties stay neutral and explain a degraded refresh`() {
        val presentation =
            commandDashboardPresentation(
                snapshot = CameraPropertySnapshot(),
                refreshStatus =
                    CameraPropertyRefreshStatus.Degraded(
                        CameraPropertyRefreshFailure.UNSUPPORTED_PROPERTY,
                    ),
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )

        val iso = presentation.tiles.first { it.kind == CommandTileKind.ISO }
        assertEquals("—", iso.value)
        assertEquals(null, iso.request)
        assertContains(iso.unavailableReason.orEmpty(), "Limited by camera")
        assertEquals("Limited by camera", presentation.refreshSummary)
    }

    @Test
    fun `malformed command values are unavailable and never expose writes`() {
        val presentation =
            commandDashboardPresentation(
                snapshot =
                    CameraPropertySnapshot(
                        iso = 0,
                        exposureMode = " ",
                        shutterSpeed = "",
                        iris = "\t",
                        whiteBalanceMode = " ",
                        whiteBalanceKelvin = 0,
                        resolution = " ",
                        frameRate = -1,
                        codec = "",
                        storage = CameraStorageStatus(100, 101),
                        lens = "\n",
                        focusMode = " ",
                        focusArea = "",
                        focusSubject = "\t",
                        microphoneSensitivity = " ",
                        audioSensitivity = "",
                        audioInput = " ",
                        windFilter = "",
                        inputAttenuator = "\t",
                        audio32BitFloat = " ",
                        vibrationReduction = "",
                        electronicVr = " ",
                        cameraGrid = "\t",
                    ),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = " ", model = "", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )

        // Without camera-advertised enums, resolution/codec must not offer static
        // fallback ladders (those always fail apply). All tiles stay write-blocked.
        assertTrue(presentation.tiles.all { it.request == null })
        val resolution =
            presentation.tiles.first { it.kind == CommandTileKind.RESOLUTION_FRAMERATE }
        assertEquals("—", resolution.value)
        assertNotNull(resolution.unavailableReason)
        val codec = presentation.tiles.first { it.kind == CommandTileKind.CODEC }
        assertEquals("—", codec.value)
        assertNotNull(codec.unavailableReason)
        assertTrue(
            presentation.sideSections
                .flatMap(CommandSideSectionPresentation::cells)
                .all { it.value == "—" && it.request == null },
        )
        assertEquals(UNAVAILABLE_MONITOR_VALUE, presentation.health.storage)
        assertEquals(UNAVAILABLE_MONITOR_VALUE, presentation.health.camera)
        assertEquals(UNAVAILABLE_MONITOR_VALUE, presentation.health.lens)
        assertFalse(presentation.health.temperatureOk)
        assertEquals("—", presentation.frameRate)
    }

    @Test
    fun `camera shutter lock keeps the current value visible but blocks writes`() {
        val presentation =
            commandDashboardPresentation(
                snapshot =
                    CameraPropertySnapshot(
                        shutterMode = CameraShutterMode.SPEED,
                        shutterSpeed = "1/50",
                        shutterLocked = true,
                    ),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )

        val shutter = presentation.tiles.first { it.kind == CommandTileKind.SHUTTER }
        assertEquals("1/50", shutter.value)
        assertEquals(null, shutter.request)
        assertContains(shutter.unavailableReason.orEmpty(), "locked")
    }

    @Test
    fun `shutter writes require a known unlocked active circuit`() {
        fun presentation(snapshot: CameraPropertySnapshot) =
            commandDashboardPresentation(
                snapshot = snapshot,
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )

        // Unknown TV-lock still exposes a write domain so capture-bar Angle/Speed
        // can encode via the shared core (iOS does not wait forever on lock state).
        val unknownLock =
            presentation(
                CameraPropertySnapshot(
                    shutterMode = CameraShutterMode.ANGLE,
                    shutterAngle = "180°",
                ),
            ).tiles.first { it.kind == CommandTileKind.SHUTTER }
        assertNotNull(unknownLock.request)
        assertContains(unknownLock.request!!.options, "180°")

        val angle =
            assertNotNull(
                presentation(
                    CameraPropertySnapshot(
                        shutterMode = CameraShutterMode.ANGLE,
                        shutterAngle = "180°",
                        shutterLocked = false,
                        controlCapabilities =
                            CameraControlCapabilities(shutterValues = listOf("90°", "180°")),
                    ),
                ).tiles.first { it.kind == CommandTileKind.SHUTTER }.request,
            )
        assertContains(angle.options, "180°")
        assertFalse(angle.options.contains("1/50"))

        val speed =
            assertNotNull(
                presentation(
                    CameraPropertySnapshot(
                        shutterMode = CameraShutterMode.SPEED,
                        shutterSpeed = "1/50",
                        shutterLocked = false,
                        controlCapabilities =
                            CameraControlCapabilities(shutterValues = listOf("1/25", "1/50")),
                    ),
                ).tiles.first { it.kind == CommandTileKind.SHUTTER }.request,
            )
        assertContains(speed.options, "1/50")
        assertFalse(speed.options.contains("180°"))
    }

    @Test
    fun `resolution confirm prefers live D0A0 label over lagging fps property`() {
        // All 6K packs share WxH; a stale frameRate of 24 must not make 24p look
        // already-selected while the body is still on 25p.
        val snapshot =
            CameraPropertySnapshot(
                resolution = "6048x3402",
                frameRate = 24,
                resolutionFrameRate = "[FX] 6K · 25p",
            )
        assertTrue(
            cameraPropertyConfirmsSelection(
                snapshot,
                CameraControl.RESOLUTION_FRAMERATE,
                "[FX] 6K · 25p",
            ),
        )
        assertFalse(
            cameraPropertyConfirmsSelection(
                snapshot,
                CameraControl.RESOLUTION_FRAMERATE,
                "[FX] 6K · 24p",
            ),
        )
    }

    @Test
    fun `movie AF writes confirm against their own readback`() {
        val snapshot =
            CameraPropertySnapshot(
                movieAfSpeed = "-2",
                movieAfSpeedApply = "REC only",
                movieAfTrackingSensitivity = "6",
            )
        assertTrue(cameraPropertyConfirmsSelection(snapshot, CameraControl.MOVIE_AF_SPEED, "-2"))
        assertFalse(cameraPropertyConfirmsSelection(snapshot, CameraControl.MOVIE_AF_SPEED, "+2"))
        assertTrue(cameraPropertyConfirmsSelection(snapshot, CameraControl.MOVIE_AF_SPEED_APPLY, "REC only"))
        assertTrue(cameraPropertyConfirmsSelection(snapshot, CameraControl.MOVIE_AF_TRACKING_SENSITIVITY, "6"))
        assertFalse(
            cameraPropertyConfirmsSelection(CameraPropertySnapshot(), CameraControl.MOVIE_AF_SPEED, "0"),
        )
    }

    @Test
    fun `white balance mode outranks retained Kelvin readback`() {
        val snapshot =
            CameraPropertySnapshot(
                whiteBalanceMode = "Sunny",
                whiteBalanceKelvin = 5600,
                controlCapabilities =
                    CameraControlCapabilities(whiteBalanceValues = listOf("Sunny", "5600K")),
            )
        val presentation =
            commandDashboardPresentation(
                snapshot = snapshot,
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )

        val whiteBalance = presentation.tiles.first { it.kind == CommandTileKind.WHITE_BALANCE }
        assertEquals("Sunny", whiteBalance.value)
        assertEquals("Sunny", assertNotNull(whiteBalance.request).currentValue)
        assertFalse(
            cameraPropertyConfirmsSelection(snapshot, CameraControl.WHITE_BALANCE, "5600K"),
        )
        assertTrue(cameraPropertyConfirmsSelection(snapshot, CameraControl.WHITE_BALANCE, "Sunny"))
    }

    @Test
    fun `R3D recording keeps the current ISO visible but blocks its write`() {
        val presentation =
            commandDashboardPresentation(
                snapshot = CameraPropertySnapshot(iso = 800, codec = "R3D NE"),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
                recording = true,
            )

        val iso = presentation.tiles.first { it.kind == CommandTileKind.ISO }
        assertEquals("800", iso.value)
        assertEquals(null, iso.request)
        assertContains(iso.unavailableReason.orEmpty(), "R3D NE")
    }

    /** OpenCine #428: a take locks the program, and R3D NE in Auto leaves no ISO to set. */
    @Test
    fun `a take locks Mode and R3D NE in Auto leaves no ISO`() {
        fun tiles(codec: String, mode: String, bank: String? = null, recording: Boolean = false) =
            commandDashboardPresentation(
                snapshot =
                    CameraPropertySnapshot(
                        iso = 800,
                        codec = codec,
                        exposureMode = mode,
                        userModeProgram = bank,
                        controlCapabilities =
                            CameraControlCapabilities(
                                isoValues = listOf("800", "1600"),
                                exposureModes = listOf("P", "A", "S", "M", "Auto"),
                            ),
                    ),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
                recording = recording,
            ).tiles.associateBy { it.kind }

        val takeMode = tiles("H.265", "M", recording = true).getValue(CommandTileKind.MODE)
        assertEquals(null, takeMode.request)
        assertContains(takeMode.unavailableReason.orEmpty(), ": Locked while recording.")
        assertEquals(CameraControl.EXPOSURE_MODE, tiles("R3D NE", "M").getValue(CommandTileKind.MODE).request?.control)

        val r3dAuto = tiles("R3D NE", "Auto").getValue(CommandTileKind.ISO)
        assertEquals(null, r3dAuto.request)
        assertContains(r3dAuto.unavailableReason.orEmpty(), ": Read-only in the camera's current mode.")
        assertEquals(null, tiles("R3D NE", "U2", bank = "Auto").getValue(CommandTileKind.ISO).request)
        assertEquals(CameraControl.ISO, tiles("R3D NE", "M").getValue(CommandTileKind.ISO).request?.control)
    }

    @Test
    fun `recording locks ISO until codec readback proves a non R3D format`() {
        fun presentation(codec: String?) =
            commandDashboardPresentation(
                snapshot =
                    CameraPropertySnapshot(
                        iso = 800,
                        codec = codec,
                        controlCapabilities =
                            CameraControlCapabilities(isoValues = listOf("800", "1600")),
                    ),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
                recording = true,
            )

        val unknownCodec = presentation(null).tiles.first { it.kind == CommandTileKind.ISO }
        assertEquals(null, unknownCodec.request)
        assertContains(unknownCodec.unavailableReason.orEmpty(), "codec readback")

        val nonR3d = presentation("H.265").tiles.first { it.kind == CommandTileKind.ISO }
        assertEquals(CameraControl.ISO, assertNotNull(nonR3d.request).control)
    }

    @Test
    fun `focus and audio cells keep their distinct validated control selectors`() {
        val presentation =
            commandDashboardPresentation(
                snapshot =
                    CameraPropertySnapshot(
                        focusMode = "AF-C",
                        focusArea = "Subject tracking",
                        focusSubject = "People",
                        audioSensitivity = "12",
                        audioInput = "Line",
                        windFilter = "ON",
                        inputAttenuator = "OFF",
                        audio32BitFloat = "ON",
                        controlCapabilities =
                            CameraControlCapabilities(
                                focusModes = listOf("AF-S", "AF-C", "MF"),
                                focusAreas = listOf("Wide-L", "Subject tracking"),
                                focusSubjects = listOf("People", "Airplane"),
                                audioSensitivities = listOf("Auto", "12", "20"),
                                audioInputs = listOf("Microphone", "Line"),
                                windFilters = listOf("OFF", "ON"),
                                attenuators = listOf("OFF", "ON"),
                                audio32BitFloat = listOf("OFF", "ON"),
                            ),
                    ),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )

        // iOS CommandSideColumn: Image / Focus / Audio / Monitor (no Exposure).
        assertEquals(
            listOf("Image", "Focus", "Audio", "Monitor"),
            presentation.sideSections.map { it.title },
        )
        val image = presentation.sideSections.first { it.title == "Image" }.cells
        assertEquals(2, image.size)
        assertEquals("Tone", image[0].title)
        assertEquals("Picture Profile", image[1].title)
        assertTrue(image[1].muted)
        val focus = presentation.sideSections.first { it.title == "Focus" }.cells
        assertEquals(CameraControl.FOCUS_MODE, assertNotNull(focus[0].request).control)
        assertEquals(CameraControl.FOCUS_AREA, assertNotNull(focus[1].request).control)
        assertEquals(CameraControl.FOCUS_SUBJECT, assertNotNull(focus[2].request).control)
        assertContains(assertNotNull(focus[2].request).options, "Airplane")

        // iOS Audio order: Sens, 32-bit Float, Input, Wind, Atten
        val audio = presentation.sideSections.first { it.title == "Audio" }.cells
        assertEquals(CameraControl.AUDIO_SENSITIVITY, assertNotNull(audio[0].request).control)
        assertEquals(CameraControl.AUDIO_32_BIT_FLOAT, assertNotNull(audio[1].request).control)
        assertEquals(CameraControl.AUDIO_INPUT, assertNotNull(audio[2].request).control)
        assertEquals(CameraControl.WIND_FILTER, assertNotNull(audio[3].request).control)
        assertEquals(CameraControl.ATTENUATOR, assertNotNull(audio[4].request).control)
        assertContains(assertNotNull(audio[0].request).options, "20")
        assertContains(assertNotNull(audio[2].request).options, "Microphone")
        assertEquals(
            "Grid",
            presentation.sideSections.first { it.title == "Monitor" }.cells.single().title,
        )
        // Capture-bar helpers stay available off the side column.
        assertEquals(4, presentation.captureExposureCells.size)
    }

    @Test
    fun `dynamic controls expose only Swift advertised values`() {
        val presentation =
            commandDashboardPresentation(
                snapshot =
                    CameraPropertySnapshot(
                        iso = 1_600,
                        codec = "R3D NE",
                        baseIso = "High",
                        iris = "f/4",
                        whiteBalanceMode = "Sunny",
                        focusMode = "AF-C",
                        audioInput = "Line",
                        controlCapabilities =
                            CameraControlCapabilities(
                                isoValues = listOf("1600", "3200"),
                                irisValues = listOf("f/4", "f/5.6"),
                                whiteBalanceValues = listOf("Sunny", "5600K"),
                                focusModes = listOf("AF-C", "MF"),
                                audioInputs = listOf("Line"),
                            ),
                    ),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )

        val iso = assertNotNull(presentation.tiles.first { it.kind == CommandTileKind.ISO }.request)
        assertEquals(listOf("1600", "3200"), iso.options)
        assertFalse("800" in iso.options)
        assertEquals(
            listOf("f/4", "f/5.6"),
            assertNotNull(presentation.tiles.first { it.kind == CommandTileKind.IRIS }.request).options,
        )
        assertEquals(
            listOf("Sunny", "5600K"),
            assertNotNull(
                presentation.tiles.first { it.kind == CommandTileKind.WHITE_BALANCE }.request,
            ).options,
        )
        assertEquals(
            listOf("AF-C", "MF"),
            assertNotNull(
                presentation.sideSections.first { it.title == "Focus" }.cells.first().request,
            ).options,
        )
        // Audio order is Sens, 32-bit, Input — Input is index 2.
        assertEquals(
            listOf("Line"),
            assertNotNull(
                presentation.sideSections.first { it.title == "Audio" }.cells[2].request,
            ).options,
        )
    }

    @Test
    fun `wind and attenuator toggle once their value is known and the iris follows the mode`() {
        fun presentation(exposureMode: String, windFilter: String?, userModeProgram: String? = null) =
            commandDashboardPresentation(
                snapshot =
                    CameraPropertySnapshot(
                        exposureMode = exposureMode,
                        userModeProgram = userModeProgram,
                        iris = "f/2.8",
                        windFilter = windFilter,
                        inputAttenuator = "ON",
                        controlCapabilities =
                            CameraControlCapabilities(
                                irisValues = listOf("f/2.8", "f/4"),
                                windFilters = listOf("OFF", "ON"),
                                attenuators = listOf("OFF", "ON"),
                            ),
                    ),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )

        // Audio order is Sens, 32-bit, Input, Wind, Atten.
        fun CommandDashboardPresentation.audio(index: Int) =
            assertNotNull(sideSections.firstOrNull { it.title == "Audio" }, "audio section").cells[index]
        fun CommandDashboardPresentation.iris() =
            assertNotNull(tiles.firstOrNull { it.kind == CommandTileKind.IRIS }, "iris tile")

        val manual = presentation("M", windFilter = "OFF")
        // A tap writes the other value; the readback, not the tap, moves the tile.
        assertEquals("ON", assertNotNull(manual.audio(3).request, "wind").toggle)
        assertEquals("OFF", assertNotNull(manual.audio(4).request, "atten").toggle)
        // An unknown value opens the picker instead of guessing.
        assertNull(presentation("M", windFilter = null).audio(3).request?.toggle)
        // The movie aperture is writable in A and M only; elsewhere the body sets it.
        assertNotNull(manual.iris().request, "iris in M")
        val program = presentation("P", windFilter = "OFF").iris()
        assertNull(program.request)
        assertEquals("f/2.8", program.value)
        assertEquals("The camera sets the aperture in this mode.", program.unavailableReason)
        // A user bank follows the program it stores.
        assertNotNull(presentation("U1", "OFF", userModeProgram = "A").iris().request, "U1 as A")
        assertNull(presentation("U2", "OFF", userModeProgram = "S").iris().request)
    }

    @Test
    fun `missing dynamic capability keeps current value visible and read only`() {
        val presentation =
            commandDashboardPresentation(
                snapshot = CameraPropertySnapshot(iris = "f/2.8"),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )

        val iris = presentation.tiles.first { it.kind == CommandTileKind.IRIS }
        assertEquals("f/2.8", iris.value)
        // A3-20: no advertised f-number enum means no invented ladder. The facade supplies the
        // lens ladder itself where the body accepts that write.
        assertNull(iris.request)
        assertNotNull(iris.unavailableReason)
    }

    @Test
    fun `live ISO and white balance stay tappable when the body has not advertised enums`() {
        val presentation =
            commandDashboardPresentation(
                snapshot = CameraPropertySnapshot(iso = 800, whiteBalanceKelvin = 4700),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )

        val iso = assertNotNull(presentation.tiles.first { it.kind == CommandTileKind.ISO }.request)
        assertEquals("800", iso.currentValue)
        assertContains(iso.options, "800")
        val whiteBalance =
            assertNotNull(
                presentation.tiles.first { it.kind == CommandTileKind.WHITE_BALANCE }.request,
            )
        assertEquals(CameraControl.WHITE_BALANCE, whiteBalance.control)
        assertContains(whiteBalance.options, "4700K")
    }

    @Test
    fun `electronic VR is only on the primary VR tile not the side column`() {
        // iOS removed Assist/DISP/Guides and side-column VR/e-VR — VR lives on the
        // primary grid as "VR / e-VR". Side Image is Tone + Picture Profile only.
        val presentation =
            commandDashboardPresentation(
                snapshot =
                    CameraPropertySnapshot(
                        codec = "N-RAW",
                        electronicVr = "OFF",
                        vibrationReduction = "ON",
                        controlCapabilities =
                            CameraControlCapabilities(
                                vibrationReduction = listOf("OFF", "ON"),
                                electronicVr = listOf("OFF", "ON"),
                            ),
                    ),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )
        assertEquals(
            listOf("Tone", "Picture Profile"),
            presentation.sideSections.first { it.title == "Image" }.cells.map { it.title },
        )
        val vr = presentation.tiles.first { it.kind == CommandTileKind.STABILIZATION }
        assertEquals("ON / OFF", vr.value)
        assertNotNull(vr.request)
        assertEquals(CameraControl.VIBRATION_REDUCTION, vr.request!!.control)
    }

    @Test
    fun `only a codec proven non-RAW unlocks electronic VR`() {
        // iOS gates its e-VR row on MonitorTextFormat.isRawCodec
        // (ios/Runner/MonitorPanels.swift:1566-1568) — the ZR refuses e-VR on a RAW stream.
        assertTrue(electronicVRAllowsCodec("H.265 10-bit"))
        assertTrue(electronicVRAllowsCodec("ProRes 422 HQ"))
        assertFalse(electronicVRAllowsCodec("N-RAW"))
        assertFalse(electronicVRAllowsCodec("ProRes RAW HQ"))
        // Both the body's verbatim string and the shortened label classify the same.
        assertFalse(electronicVRAllowsCodec("R3D NE 10-bit R3D"))
        assertFalse(electronicVRAllowsCodec("R3D NE"))
        // A codec not read back yet is not proof of a non-RAW stream: fail closed, like the
        // facade does with the enum itself (PTPIPClientSession.swift:439-442).
        assertFalse(electronicVRAllowsCodec(null))
        assertFalse(electronicVRAllowsCodec(" "))
    }

    @Test
    fun `grouped electronic VR retains its independent request and RAW refusal`() {
        fun evrRow(codec: String) =
            commandDashboardPresentation(
                snapshot =
                    CameraPropertySnapshot(
                        codec = codec,
                        electronicVr = "OFF",
                        vibrationReduction = "ON",
                        controlCapabilities =
                            CameraControlCapabilities(
                                vibrationReduction = listOf("OFF", "ON"),
                                electronicVr = listOf("OFF", "ON"),
                            ),
                    ),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = CommandTileKind.entries.toList(),
            )
                .stabilization.rows.single { it.id == CameraControl.ELECTRONIC_VR }

        val writable = evrRow("H.265")
        assertEquals("OFF", writable.current)
        val request = assertNotNull(writable.request)
        assertEquals(CameraControl.ELECTRONIC_VR, request.control)
        assertEquals(listOf("OFF", "ON"), request.options)
        assertNull(writable.unavailableReason)

        // RAW keeps the readout and drops the write, like iOS's greyed row.
        val blocked = evrRow("N-RAW")
        assertEquals("OFF", blocked.current)
        assertNull(blocked.request)
        assertEquals(
            "Electronic VR is unavailable for this camera or active codec.",
            blocked.unavailableReason,
        )
    }

    @Test
    fun `tile order keeps the stored key and comma format existing installs hold`() {
        val preferences = TestSharedPreferences()
        preferences.edit().putString("display.commandGrid.order.v1", "CODEC,ISO,ISO,RETIRED").apply()
        val restored = commandTileOrderStore(preferences).load()
        assertEquals(listOf(CommandTileKind.CODEC, CommandTileKind.ISO), restored.take(2))
        assertEquals(CommandTileKind.entries.toSet(), restored.toSet())
        assertEquals(CommandTileKind.entries.size, restored.size)

        val moved = moveCommandTile(restored, CommandTileKind.CODEC, targetIndex = 3)
        assertEquals(CommandTileKind.CODEC, moved[3])
        commandTileOrderStore(preferences).save(moved)
        assertEquals(
            moved.joinToString(",") { it.name },
            preferences.getString("display.commandGrid.order.v1", null),
        )
        assertEquals(moved, commandTileOrderStore(preferences).load())
    }

    @Test
    fun `dashboard tiles and side sections map from a fixture snapshot in the stored order`() {
        val order = listOf(CommandTileKind.CODEC, CommandTileKind.ISO, CommandTileKind.ISO)
        val presentation =
            commandDashboardPresentation(
                snapshot =
                    CameraPropertySnapshot(
                        iso = 800,
                        codec = "R3D NE",
                        codecSelection = "R3D NE",
                        tone = "Log3G10",
                        temperatureStatus = CameraTemperatureStatus.WARNING,
                        lens = "NIKKOR Z 24-70mm f/2.8",
                        cameraGrid = "ON",
                        controlCapabilities =
                            CameraControlCapabilities(
                                isoValues = listOf("800", "1600"),
                                codecs = listOf("H.265", "R3D NE"),
                            ),
                    ),
                refreshStatus = CameraPropertyRefreshStatus.Ready,
                sessionState =
                    CameraSessionState.Connected(
                        CameraIdentity(name = "NIKON ZR", model = "ZR", serialNumber = "ZR-01"),
                    ),
                tileOrder = order,
            )

        // Every Nikon tile once, the stored order first, the rest in declared order.
        assertEquals(normalizeCommandTileOrder(order).filter { it != CommandTileKind.ELECTRONIC_VR }, presentation.tiles.map { it.kind })
        assertEquals(CommandTileKind.entries.size - 1, presentation.tiles.size)
        val iso = presentation.tiles[1]
        assertEquals("800", iso.value)
        assertEquals(CameraControl.ISO, assertNotNull(iso.request).control)
        assertEquals(CameraControl.CODEC, assertNotNull(presentation.tiles[0].request).control)

        // The shared dashboard draws the side column from the same cells, in order.
        assertEquals(listOf("Image", "Focus", "Audio", "Monitor"), presentation.sections.map { it.title })
        assertEquals(presentation.sideSections.map { it.cells }, presentation.sections.map { it.cells })
        assertEquals("Log3G10", presentation.sections[0].cells[0].value)
        assertEquals("ON", presentation.sections[3].cells[0].value)
        assertTrue(presentation.sections.flatMap { it.cells }.all { it.kind == null })

        // Health is only good for a NORMAL body; the lens and camera come from the snapshot.
        assertFalse(presentation.health.temperatureOk)
        assertEquals("NIKON ZR", presentation.health.camera)
        assertEquals("NIKKOR Z 24-70mm f/2.8", presentation.health.lens)
    }

    @Test
    fun `a command tile is one ladder tab and tint uses the shared pad`() {
        val iso = commandLadderPresentation(
            CommandControlRequest(
                title = "ISO",
                control = CameraControl.ISO,
                currentValue = "800",
                options = listOf("400", "800"),
            ),
            subtitle = "Current: 800",
        )
        assertEquals("ISO", iso.title)
        assertEquals("Current: 800", iso.subtitle)
        val tab = iso.tabs.single()
        assertEquals(CameraControl.ISO, tab.key)
        assertEquals(listOf("400", "800"), tab.ladder.values)
        assertFalse(tab.applyOnActivate)
        assertNull(tab.tint)

        val tint = commandLadderPresentation(
            CommandControlRequest(
                title = "TINT",
                control = CameraControl.WHITE_BALANCE_TINT,
                currentValue = "Neutral",
                options = listOf("Neutral"),
            ),
        )
        assertEquals(WhiteBalanceTint.cellRange, tint.tabs.single().tint?.range)
    }
}
