package com.opencapture.openzcine

import com.opencapture.opencine.appkit.MonitorReviewOptions
import com.opencapture.opencine.appkit.MonitorReviewDuration
import com.opencapture.monitorui.MonitorAssistTool
import com.opencapture.monitorui.MonitorAssistUsage
import com.opencapture.monitorui.MonitorFalseColorSelection
import com.opencapture.monitorui.MonitorGuideFamily
import com.opencapture.monitorui.MonitorParadeMode
import com.opencapture.monitorui.MonitorScopeGuides
import com.opencapture.monitorui.MonitorVectorscopeZoom
import com.opencapture.monitorui.MonitorWaveformMode
import com.opencapture.monitorui.MonitorGuideAspect
import com.opencapture.monitorui.MonitorToolUsageState
import com.opencapture.monitorui.MonitorZebraUnit
import com.opencapture.opencine.media.MonitorCrushClipCompensation
import com.opencapture.opencine.media.MonitorDesqueezeDirection
import com.opencapture.opencine.media.MonitorDesqueezePreset
import com.opencapture.opencine.media.MonitorPeakingColor
import com.opencapture.opencine.media.MonitorPeakingSense
import com.opencapture.opencine.media.MonitorZebraPaint
import com.opencapture.opencine.media.MonitorTransfer
import com.opencapture.opencine.media.MonitorZebraMidtoneTarget
import com.opencapture.opencine.media.ScopeDisplayScale
import com.opencapture.opencine.appkit.MonitorAssistState
import com.opencapture.opencine.appkit.MonitorDisplayMode
import com.opencapture.openzcine.lut.StoredLutCategory
import com.opencapture.openzcine.lut.StoredLutSelection
import com.opencapture.openzcine.lut.fromPersisted
import com.opencapture.monitorui.MonitorLevelStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NikonAssistsTest {
    private val assist = TestSharedPreferences()
    private val operator = TestSharedPreferences()
    private val playback = TestSharedPreferences()

    private fun restore(
        debugEffects: FeedEffects? = null,
        debugScopes: List<ScopeKind>? = null,
        availableStoredLut: (StoredLutSelection) -> Boolean = { true },
    ) = restoreNikonAssists(assist, operator, playback, debugEffects, debugScopes, availableStoredLut)

    private val NikonAssists.live: FeedEffects get() = feedEffects(shared::isOn)

    /** S13-015 / S13-023: every strip kind maps to an offered readout tile, in the strips' order, and the
     * switches hide only the tiles they name. iOS mirror: RunnerTests readout switch coverage. SIMULATED. */
    @Test fun `readout switches cover both strips and hide only their own tile`() {
        assertEquals(NIKON_VIDEO_READOUT_TILES, listOf(MonitorPickerKind.ISO, MonitorPickerKind.SHUTTER,
            MonitorPickerKind.IRIS, MonitorPickerKind.EV, MonitorPickerKind.WHITE_BALANCE, MonitorPickerKind.FOCUS)
            .map { it.readoutTile })
        for (kind in MonitorPickerKind.entries) {
            val tile = kind.readoutTile ?: continue
            assertTrue(tile in NIKON_PHOTO_READOUT_TILES || tile in NIKON_VIDEO_READOUT_TILES, kind.name)
        }
        assertNull(MonitorPickerKind.RESOLUTION.readoutTile)
        val layout = com.opencapture.opencine.appkit.MonitorInterfaceLayoutModel(
            com.opencapture.opencine.appkit.MonitorInterfaceLayoutStore(assist, "SIMULATED.interface"),
            NIKON_VIDEO_READOUT_TILES, NIKON_PHOTO_READOUT_TILES)
        layout.toggle(com.opencapture.opencine.appkit.MonitorReadoutTile.RELEASE_MODE, photo = true)
        val photoKinds = listOf(MonitorPickerKind.MODE, MonitorPickerKind.ISO, MonitorPickerKind.DRIVE,
            MonitorPickerKind.WHITE_BALANCE)
        assertEquals(listOf(MonitorPickerKind.MODE, MonitorPickerKind.ISO, MonitorPickerKind.WHITE_BALANCE),
            layout.shown(photoKinds, photo = true) { it.readoutTile })
        assertEquals(photoKinds, layout.shown(photoKinds, photo = false) { it.readoutTile })
    }

    /** S11-061: a monitor preset carries the look, instant review's options and the level style, and
     * putting the look back leaves LUT's on or off to the preset's shared assist part. */
    @Test fun `monitor preset parts put the look review options and level style back`() {
        val assists = restore()
        val settings = com.opencapture.openzcine.settings.OperatorSettings(TestSharedPreferences())
        val stored = StoredLutSelection.fromPersisted(StoredLutCategory.CUSTOM.name, "operator-look-a1b2c3d4e5f6.cube")!!
        assists.selectLut(FeedLutSelection.Stored(stored))
        assists.updateReviewOptions(MonitorReviewOptions(MonitorReviewDuration.SEVEN_SECONDS, false, true))
        settings.levelStyle = MonitorLevelStyle.GAUGE
        val parts = nikonPresetParts(assists, settings)
        val saved = parts.associate { it.key to it.capture()!! }

        assists.selectLut(FeedLutSelection.BuiltIn(FeedLut.MONO))
        assists.shared.toggle(MonitorAssistTool.LUT)
        assists.updateReviewOptions(MonitorReviewOptions())
        settings.levelStyle = MonitorLevelStyle.HORIZON
        parts.forEach { part -> saved[part.key]?.let(part.apply) }

        assertEquals(FeedLutSelection.Stored(stored), assists.lut)
        assertEquals(FeedLutSelection.Stored(stored), restore().lut, "The look is stored, not only shown")
        assertFalse(assists.shared.lutOn, "Putting the look back does not arm LUT")
        assertEquals(MonitorReviewOptions(MonitorReviewDuration.SEVEN_SECONDS, false, true), assists.reviewOptions)
        assertEquals(MonitorLevelStyle.GAUGE, settings.levelStyle)
        parts.first { it.key == "openzcine.look" }.apply("builtIn:nlog")
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.NLOG_709), assists.lut)
        parts.first { it.key == "openzcine.look" }.apply("unknown")
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.NLOG_709), assists.lut, "Unreadable saved text changes nothing")
    }

    @Test fun `review duration focus and capture info survive restoring the operator preferences`() {
        val options = MonitorReviewOptions(MonitorReviewDuration.SEVEN_SECONDS, false, false)
        restore().updateReviewOptions(options)
        assertEquals(options, restore().reviewOptions)
        val held = options.copy(duration = MonitorReviewDuration.UNTIL_DISMISSED)
        restore().updateReviewOptions(held)
        assertEquals(held, restore().reviewOptions)
        assertNull(restore().reviewOptions.duration.automaticDismissMillis)
    }

    @Test
    fun `canonical false color choices reach distinct native scales and retain read mode`() {
        assertEquals(listOf("CineStop", "Video", "IRE", "Limits"), nikonFalseColorScales.map { it.menuLabel })
        assertEquals(listOf(FeedFalseColorScale.STOPS, FeedFalseColorScale.VIDEO,
            FeedFalseColorScale.IRE, FeedFalseColorScale.LIMITS), nikonFalseColorScales.map { it.feedScale })
        val state = restore()
        assertFalse(state.shared.falseColorRec709)
        for (scale in nikonFalseColorScales) {
            state.shared.setFalseColor(scale)
            state.shared.setFalseColorRead(true)
            val restored = restore()
            assertEquals(scale, restored.shared.falseColorScale)
            assertEquals(scale.feedScale, restored.live.falseColor)
            assertTrue(restored.live.falseColorRec709)
        }
    }

    @Test
    fun `mirror axes persist and live and playback visibility remain independent`() {
        val state = restore()
        assertTrue(MonitorAssistTool.MIRROR.nikonHasOptions)
        assertTrue(state.shared.mirrorHorizontal)
        assertFalse(state.shared.mirrorVertical)
        state.shared.setMirrorAxes(horizontal = false, vertical = true)
        state.shared.toggle(MonitorAssistTool.MIRROR)
        val restored = restore()
        val framing = restored.shared.framing(restored.shared::isVisible, MonitorLevelStyle.HORIZON)
        assertFalse(framing.mirrorsHorizontally)
        assertTrue(framing.flipsVertically)
        assertFalse(restored.shared.isPlaybackVisible(MonitorAssistTool.MIRROR))
    }

    @Test
    fun `lut toggles on with the recording's own look and off again`() {
        val state = restore()
        // #448: the preview starts on. #426: a fresh install follows the recording, N-Log until
        // the body reports otherwise.
        assertTrue(state.shared.isOn(MonitorAssistTool.LUT))
        assertTrue(state.followsRecording)
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.NLOG_709), state.live.lut)
        state.shared.toggle(MonitorAssistTool.LUT)
        assertNull(state.live.lut)
        assertTrue(state.live.isIdentity)
        state.shared.toggle(MonitorAssistTool.LUT)
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.NLOG_709), state.live.lut)
    }

    /** #426. iOS `testMonitoringLUTFollowsTheReportedRecording`. */
    @Test
    fun `a following lut reads the recording and a pick holds on every recording`() {
        val state = restore()
        val red = requireNotNull(StoredLutSelection.fromPersisted("RED", "red-000000000002.cube"))
        for ((tone, expected) in listOf(
            "SDR" to null, "HLG" to null, "N-Log" to FeedLutSelection.BuiltIn(FeedLut.NLOG_709),
            "Log3G10" to FeedLutSelection.Stored(red),
        )) {
            state.updateRecording(RecordingLutSource(tone, "H.265", red))
            assertEquals(expected, state.live.lut, tone)
        }
        state.updateRecording(RecordingLutSource(null, "R3D NE", null))
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.LOG3G10_709), state.live.lut)
        state.selectLut(FeedLutSelection.BuiltIn(FeedLut.MONO))
        state.updateRecording(RecordingLutSource("SDR", "H.265", null))
        assertFalse(state.followsRecording)
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.MONO), state.live.lut)
        assertFalse(restore().followsRecording)
        state.followRecording()
        assertNull(state.live.lut)
        assertTrue(restore().followsRecording)
    }

    /** #426: the untouched Log3G10 default of older builds follows; a real pick stays the pick. */
    @Test
    fun `older saved looks migrate to following only when they were the old default`() {
        assist.edit().putString("lut", FeedLut.LOG3G10_709.id).apply()
        assertTrue(restore().followsRecording)
        assist.edit().putString("lut", FeedLut.MONO.id).apply()
        assertFalse(restore().followsRecording)
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.MONO), restore().lut)
    }

    @Test
    fun `stops false colour takes render precedence but preserves lut activation`() {
        val state = restore()
        state.selectLut(FeedLutSelection.BuiltIn(FeedLut.MONO))
        state.shared.toggle(MonitorAssistTool.FALSE)
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.MONO), state.live.lut)
        assertEquals(FeedFalseColorScale.STOPS, state.live.falseColor)
        state.shared.toggle(MonitorAssistTool.FALSE)
        assertNull(state.live.falseColor)
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.MONO), state.live.lut)
    }

    @Test
    fun `limits to stops keeps the active lut and false off resumes it`() {
        val mono = FeedLutSelection.BuiltIn(FeedLut.MONO)
        val state = restore()
        state.selectLut(mono)

        // Choosing a scale shows it (shared behavior: the reference key is on by default).
        state.shared.setFalseColor(MonitorFalseColorSelection.LIMITS)
        assertEquals(FeedFalseColorScale.LIMITS, state.live.falseColor)
        assertEquals(mono, state.live.lut)

        state.shared.setFalseColor(MonitorFalseColorSelection.SCENE_STOPS)
        assertEquals(FeedFalseColorScale.STOPS, state.live.falseColor)
        assertEquals(mono, state.live.lut)

        state.shared.toggle(MonitorAssistTool.FALSE)
        assertNull(state.live.falseColor)
        assertEquals(mono, state.live.lut)
    }

    @Test
    fun `scopes are independently active`() {
        val state = restore().shared
        state.toggle(MonitorAssistTool.WAVE)
        state.toggle(MonitorAssistTool.VECTOR)
        assertEquals(setOf(ScopeKind.WAVEFORM, ScopeKind.VECTORSCOPE), scopesShown(state::isOn))
        state.toggle(MonitorAssistTool.WAVE)
        assertFalse(state.isOn(MonitorAssistTool.WAVE))
        state.toggle(MonitorAssistTool.WAVE)
        assertEquals(setOf(ScopeKind.WAVEFORM, ScopeKind.VECTORSCOPE), scopesShown(state::isOn))
    }

    @Test
    fun `effects state feeds the engine input`() {
        val state = restore()
        state.shared.toggle(MonitorAssistTool.PEAK)
        state.shared.toggle(MonitorAssistTool.ZEBRA)
        assertTrue(state.live.peaking)
        assertTrue(state.live.zebra)
    }

    /** OpenCine #438: the percent, Yellow and the mono background reach the renderer and persist. */
    @Test
    fun `peaking percent colour and mono background reach the renderer and persist`() {
        val state = restore()
        state.shared.updatePeakingSensitivity(62)
        state.shared.setPeaking(color = MonitorPeakingColor.YELLOW)
        state.shared.updatePeakingMonoBackground(true)
        val configuration = state.shared.feedEffectsConfiguration
        assertEquals(62, configuration.peakingSensitivityPercent)
        assertEquals(MonitorPeakingColor.YELLOW, configuration.peakingColor)
        assertTrue(configuration.peakingMonoBackground)
        val restored = restore().shared
        assertEquals(62, restored.peakingSensitivityPercent)
        assertEquals(MonitorPeakingColor.YELLOW, restored.peakingColor)
        assertTrue(restored.peakingMonoBackground)
    }

    @Test
    fun `audio meter toggle persists independently of image assists and scopes`() {
        val state = restore()
        assertFalse(state.shared.isOn(MonitorAssistTool.AUDIO))
        state.shared.toggle(MonitorAssistTool.LUT) // the fresh LUT preview off, so only audio is on
        state.shared.toggle(MonitorAssistTool.AUDIO)
        val restored = restore()
        assertTrue(restored.shared.isOn(MonitorAssistTool.AUDIO))
        assertTrue(restored.live.isIdentity)
        assertTrue(scopesShown(restored.shared::isOn).isEmpty())
    }

    @Test
    fun `every toggle persists across a reconnect`() {
        val firstSession = restore()
        firstSession.shared.toggle(MonitorAssistTool.LUT)
        firstSession.shared.toggle(MonitorAssistTool.PEAK)
        firstSession.shared.toggle(MonitorAssistTool.HISTO)
        firstSession.shared.toggle(MonitorAssistTool.WAVE)

        val reconnected = restore()
        assertEquals(firstSession.live, reconnected.live)
        assertEquals(setOf(ScopeKind.WAVEFORM, ScopeKind.HISTOGRAM), scopesShown(reconnected.shared::isOn))
    }

    @Test
    fun `changing a stored look persists and arms the look`() {
        val state = restore()
        state.selectLut(FeedLutSelection.BuiltIn(FeedLut.NLOG_709))
        state.shared.setFalseColor(MonitorFalseColorSelection.IRE)
        state.shared.toggle(MonitorAssistTool.FALSE)

        val restored = restore()
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.NLOG_709), restored.lut)
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.NLOG_709), restored.live.lut)
        assertNull(restored.live.falseColor)
        restored.shared.toggle(MonitorAssistTool.FALSE)
        assertEquals(FeedFalseColorScale.IRE, restored.live.falseColor)
    }

    @Test
    fun `validated app private stored selection survives restart and missing files fall back safely`() {
        val selection =
            requireNotNull(
                StoredLutSelection.fromPersisted(StoredLutCategory.CUSTOM.name, "operator-look-a1b2c3d4e5f6.cube"),
            )
        restore().selectLut(FeedLutSelection.Stored(selection))

        val restored = restore(availableStoredLut = { it == selection })
        assertEquals(FeedLutSelection.Stored(selection), restored.lut)
        assertEquals(FeedLutSelection.Stored(selection), restored.live.lut)
        assertEquals(StoredLutCategory.CUSTOM.name, assist.getString("lut.selection.category.v1", null))
        assertEquals(selection.fileName, assist.getString("lut.selection.file.v1", null))
        assertFalse(
            assist.all.keys.any { key ->
                key.contains("uri", ignoreCase = true) || key.contains("path", ignoreCase = true)
            },
        )

        // A pick whose file is gone follows the recording again (#426).
        val unavailable = restore(availableStoredLut = { false })
        assertTrue(unavailable.followsRecording)
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.NLOG_709), unavailable.live.lut)
    }

    @Test
    fun `explicit empty debug effect override stays distinct from a normal restore and is not saved`() {
        assist.edit().putString("tokens", "zebra").putString("scopes", "wave").apply()
        restore()

        val overridden = restore(debugEffects = FeedEffects.NONE)
        assertTrue(overridden.live.isIdentity)
        assertTrue(scopesShown(overridden.shared::isOn).isEmpty())

        val normal = restore()
        assertTrue(normal.live.zebra)
        assertEquals(setOf(ScopeKind.WAVEFORM), scopesShown(normal.shared::isOn))
    }

    @Test
    fun `multiview false color reads the scale live view saved and an unmigrated store's older key`() {
        assertEquals(FeedFalseColorScale.STOPS, persistedFalseColorScale(assist), "an empty store reads the Nikon default")
        assist.edit().putString("fcScale", FeedFalseColorScale.IRE.id).apply()
        assertEquals(FeedFalseColorScale.IRE, persistedFalseColorScale(assist), "before Live View migrates the store")
        val state = restore()
        state.shared.setFalseColor(nikonFalseColorScales.first { it.feedScale == FeedFalseColorScale.LIMITS })
        assertEquals(FeedFalseColorScale.LIMITS, persistedFalseColorScale(assist))
    }

    @Test
    fun `legacy image-assist selections migrate once and become active choices`() {
        assist.edit()
            .putString("tokens", "zebra")
            .putString("lut", FeedLut.MONO.id)
            .putString("fcScale", FeedFalseColorScale.IRE.id)
            .apply()

        val state = restore()
        assertTrue(state.live.zebra)
        assertFalse(state.shared.isOn(MonitorAssistTool.LUT))
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.MONO), state.lut)
        state.shared.toggle(MonitorAssistTool.LUT)
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.MONO), state.live.lut)
        state.shared.toggle(MonitorAssistTool.FALSE)
        assertEquals(FeedFalseColorScale.IRE, state.live.falseColor)

        // The shared record now owns the state: legacy keys are not read again.
        assist.edit().putString("tokens", "peaking").apply()
        assertFalse(restore().live.peaking)
    }

    @Test
    fun `legacy single scope migrates`() {
        assist.edit().putString("scope", "vector").apply()
        val state = restore().shared
        assertEquals(setOf(ScopeKind.VECTORSCOPE), scopesShown(state::isOn))
    }

    @Test
    fun `legacy multi scope selection keeps all selections`() {
        assist.edit()
            .putString("scopes", "wave,parade,histo,lights")
            .putString("scopeActivationOrder", "wave,parade,histo,lights")
            .apply()

        val state = restore().shared
        assertEquals(
            setOf(ScopeKind.WAVEFORM, ScopeKind.PARADE, ScopeKind.HISTOGRAM, ScopeKind.TRAFFIC_LIGHTS),
            scopesShown(state::isOn),
        )
        state.toggle(MonitorAssistTool.WAVE)
        assertEquals(
            setOf(ScopeKind.PARADE, ScopeKind.HISTOGRAM, ScopeKind.TRAFFIC_LIGHTS),
            scopesShown(restore().shared::isOn),
        )
    }

    @Test
    fun `migrated operators keep their zebra crush framing and pins, and the toolbar order is dropped`() {
        operator.edit()
            .putString("display.assistToolbar.order.v1", "PEAK,LUT,ZEBRA")
            .putStringSet("display.assistToolbar.visible.v1", setOf("PEAK"))
            .putBoolean("display.assistToolbar.audioMeters.visibility.migrated.v1", true)
            .putStringSet("display.assistToolbar.cleanViewPinned.v1", setOf("ZEBRA", "GRID"))
            .putString("assist.zebra.unit.v1", "NATIVE")
            .putFloat("assist.zebra.highlight.ire.v1", 95f)
            .putInt("assist.scopes.crushClipCompensation.v1", 5)
            .putBoolean("assist.local.grid.visible.v2", true)
            .putBoolean("assist.local.phiGrid.v1", true)
            .putStringSet("assist.local.guides.ratios.v2", setOf("RATIO_239"))
            .putString("assist.local.desqueeze.ratio.v2", "X150")
            .putString("assist.local.desqueeze.orientation.v2", "HORIZONTAL")
            .apply()
        playback.edit().putStringSet("framingTools.v1", setOf("GUIDES")).apply()

        val state = restore().shared
        assertEquals(MonitorZebraUnit.NATIVE, state.zebraUnit)
        assertEquals(95.0, state.zebraHighlightIRE)
        assertEquals(MonitorCrushClipCompensation.HALF, state.crushClipCompensation)
        assertTrue(state.isOn(MonitorAssistTool.GRID))
        assertTrue(state.gridPhi)
        assertEquals(setOf(MonitorGuideAspect.CINEMA), state.selectedGuides)
        assertEquals(MonitorDesqueezePreset.X150, state.desqueezePreset)
        // Nikon's "horizontal" narrowed the picture; the shared direction names the squeeze axis.
        assertEquals(MonitorDesqueezeDirection.VERTICAL, state.desqueezeDirection)
        assertEquals(setOf(MonitorAssistTool.ZEBRA, MonitorAssistTool.GRID), state.pinned)
        assertTrue(state.isPlaybackVisible(MonitorAssistTool.GUIDES))
        assertFalse(state.isOn(MonitorAssistTool.GUIDES))
        assertFalse(operator.contains("display.assistToolbar.order.v1"))
        assertFalse(operator.contains("display.assistToolbar.visible.v1"))
        assertFalse(operator.contains("display.assistToolbar.audioMeters.visibility.migrated.v1"))
    }

    @Test
    fun `fresh installs take the Nikon zebra and compensation defaults with the look on`() {
        // ZAA-227 / ZAA-228: Z shipped 100 IRE highlight zebras and a quarter stop of crush/clip
        // tolerance on both platforms; the shared 99 / 0 are Pocket's.
        val state = restore().shared
        assertEquals(100.0, state.zebraHighlightIRE)
        assertEquals(MonitorCrushClipCompensation.QUARTER, state.crushClipCompensation)
        assertTrue(state.isOn(MonitorAssistTool.LUT))
    }

    @Test
    fun `a fresh install starts with the LUT preview on and an operator's off survives`() {
        // S02-001 (#448; iOS testAFreshInstallStartsWithTheLUTPreviewOn): a log body's first
        // picture is graded. The preview is phone side only.
        val state = restore().shared
        assertEquals(setOf(MonitorAssistTool.LUT), MonitorAssistTool.entries.filter(state::isOn).toSet())
        state.toggle(MonitorAssistTool.LUT)
        assertFalse(restore().shared.isOn(MonitorAssistTool.LUT))
    }

    @Test
    fun `an old install's saved effect list keeps its LUT off`() {
        assist.edit().putString("tokens", "peaking").apply()
        val state = restore().shared
        assertTrue(state.isOn(MonitorAssistTool.PEAK))
        assertFalse(state.isOn(MonitorAssistTool.LUT))
    }

    @Test
    fun `Match Exposure rides the look it pulls and nothing else`() {
        // S02-015 (#448; iOS testMatchExposureReachesEveryLookInTheRecordingCurve).
        val state = restore()
        assertEquals(0.0, state.live.lutExposureStops)
        state.shared.updateLutExposure(-1.0)
        assertEquals(-1.0, state.live.lutExposureStops)
        state.shared.togglePlayback(MonitorAssistTool.LUT)
        assertEquals(-1.0, state.feedEffects(state.shared::isPlaybackVisible).lutExposureStops)
        state.shared.toggle(MonitorAssistTool.LUT)
        assertNull(state.live.lut)
        assertEquals(0.0, state.live.lutExposureStops, "no LUT, nothing to pull")
        assertEquals(-1.0, restore().shared.lutExposureStops)
    }

    @Test
    fun `mid grey zebra stripes the recording curve's grey and the level stays the operator's`() {
        // #470 (iOS testMidGreyZebraStripesTheCurvesGrey).
        val state = restore().shared
        state.setZebraMidtone(ire = 70.0)
        assertEquals(70f, state.feedEffectsConfiguration.midtoneMonitorIre(MonitorTransfer.NLOG))
        state.updateZebraMidtoneTarget(MonitorZebraMidtoneTarget.MIDDLE_GRAY)
        val grey = state.feedEffectsConfiguration
        assertEquals(MonitorZebraMidtoneTarget.MIDDLE_GRAY, grey.zebraMidtoneTarget)
        for (transfer in listOf(MonitorTransfer.NLOG, MonitorTransfer.LOG3G10)) {
            assertEquals(
                MonitorZebraMidtoneTarget.middleGrayIRE(transfer).toFloat(), grey.midtoneMonitorIre(transfer),
                transfer.name,
            )
        }
        assertTrue(grey.midtoneMonitorIre(MonitorTransfer.NLOG) != grey.midtoneMonitorIre(MonitorTransfer.LOG3G10))
        assertEquals(70.0, restore().shared.zebraMidtoneIRE, "the level waits for a switch back")
        assertEquals(MonitorZebraMidtoneTarget.MIDDLE_GRAY, restore().shared.zebraMidtoneTarget)
    }

    @Test
    fun `false colour and zebra take turns on the live and playback pictures`() {
        // #470 (iOS testFalseColourAndZebraTakeTurns): both repaint the picture.
        val state = restore().shared
        state.toggle(MonitorAssistTool.FALSE)
        state.toggle(MonitorAssistTool.ZEBRA)
        assertFalse(state.isOn(MonitorAssistTool.FALSE))
        assertTrue(state.isOn(MonitorAssistTool.ZEBRA))
        state.togglePlayback(MonitorAssistTool.ZEBRA)
        state.togglePlayback(MonitorAssistTool.FALSE)
        assertTrue(state.isPlaybackVisible(MonitorAssistTool.FALSE))
        assertFalse(state.isPlaybackVisible(MonitorAssistTool.ZEBRA))
    }

    @Test
    fun `playback visibility persists without replacing live state`() {
        val state = restore().shared
        state.togglePlayback(MonitorAssistTool.LUT)
        state.togglePlayback(MonitorAssistTool.WAVE)
        state.togglePlayback(MonitorAssistTool.AUDIO)
        state.togglePlayback(MonitorAssistTool.GUIDES)

        val restored = restore().shared
        for (tool in listOf(MonitorAssistTool.LUT, MonitorAssistTool.WAVE, MonitorAssistTool.AUDIO, MonitorAssistTool.GUIDES)) {
            assertTrue(restored.isPlaybackVisible(tool), tool.name)
            // Live keeps its own set: only the fresh LUT preview (#448).
            assertEquals(tool == MonitorAssistTool.LUT, restored.isOn(tool), tool.name)
        }
    }

    @Test
    fun `playback framing changes visibility but retains configured values`() {
        val state = restore().shared
        state.selectedGuides = setOf(MonitorGuideAspect.CINEMA)
        state.selectDesqueezePreset(MonitorDesqueezePreset.X160)
        state.updateDesqueezeDirection(MonitorDesqueezeDirection.VERTICAL)
        state.toggle(MonitorAssistTool.GUIDES)
        state.toggle(MonitorAssistTool.CROSS)
        state.togglePlayback(MonitorAssistTool.GRID)
        state.togglePlayback(MonitorAssistTool.DESQ)

        val framing = state.framing(state::isPlaybackVisible, MonitorLevelStyle.HORIZON)
        assertFalse(framing.guidesVisible)
        assertTrue(framing.gridVisible)
        assertFalse(framing.centerCrosshairEnabled)
        assertTrue(framing.desqueezeEnabled)
        assertEquals(setOf(MonitorGuideAspect.CINEMA), framing.selectedGuideRatios)
        assertEquals(1.6f, framing.desqueezeFactor)
        assertEquals(MonitorDesqueezeDirection.VERTICAL, framing.desqueezeDirection)
    }

    @Test
    fun `playback visibility uses the live look and false colour configuration`() {
        val state = restore()
        state.selectLut(FeedLutSelection.BuiltIn(FeedLut.NLOG_709))
        state.shared.setFalseColor(MonitorFalseColorSelection.IRE)
        state.shared.toggle(MonitorAssistTool.LUT)
        state.shared.togglePlayback(MonitorAssistTool.LUT)
        state.shared.togglePlayback(MonitorAssistTool.FALSE)

        val playback = state.feedEffects(state.shared::isPlaybackVisible)
        assertEquals(FeedLutSelection.BuiltIn(FeedLut.NLOG_709), playback.lut)
        assertEquals(FeedFalseColorScale.IRE, playback.falseColor)
        assertNull(state.live.lut)
    }

    @Test
    fun `playback option tools match the shared long press contract`() {
        val tools = nikonPlaybackAssistTools(imageEffects = true)
        assertFalse(MonitorAssistTool.LEVEL in tools)
        assertFalse(MonitorAssistTool.EV in tools)
        assertFalse(MonitorAssistTool.ND in tools)
        assertTrue(MonitorAssistTool.AUDIO in tools)
        assertEquals(
            tools.toSet() - setOf(MonitorAssistTool.AUDIO),
            tools.filter { it.nikonHasOptions }.toSet(),
        )
        assertTrue(MonitorAssistTool.MIRROR.nikonHasOptions)
        assertTrue(MonitorAssistTool.CROSS.nikonHasOptions)
        assertTrue(MonitorAssistTool.LEVEL.nikonHasOptions)
        assertFalse(MonitorAssistTool.EV.nikonHasOptions)
        assertEquals(
            tools.filterNot { it.isImageEffect },
            nikonPlaybackAssistTools(imageEffects = false),
        )
    }

    @Test
    fun `photography leads with instant playback then the EV meter`() {
        val photo = nikonLiveAssistChips(photography = true, imageEffects = true)
        val ranked = MonitorAssistUsage.ranked(photo, { it.id }, MonitorToolUsageState(), nikonUsageSeed)
        assertEquals(listOf("PLAY", "EV"), ranked.take(2).map { it.id })
        assertTrue(photo.all { it !is NikonAssistChip.Tool || it.tool.appliesToPhotography })

        val video = nikonLiveAssistChips(photography = false, imageEffects = true)
        assertFalse(video.any { it == NikonAssistChip.InstantReview })
        assertFalse(NikonAssistChip.Tool(MonitorAssistTool.EV) in video)
    }

    /** Restores from a fresh set of stores holding only [operatorValues] (an old install). */
    private fun migrate(vararg operatorValues: Pair<String, Any>): MonitorAssistState {
        val legacy = TestSharedPreferences()
        val edit = legacy.edit()
        operatorValues.forEach { (key, value) ->
            when (value) {
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value)
                is Float -> edit.putFloat(key, value)
                is String -> edit.putString(key, value)
                is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        edit.apply()
        return restoreNikonAssists(TestSharedPreferences(), legacy, TestSharedPreferences()).shared
    }

    /** Spelled out rather than read from the source: a test that reads it asserts nothing. */
    private val stockPins =
        setOf(MonitorAssistTool.LUT, MonitorAssistTool.PEAK, MonitorAssistTool.DESQ, MonitorAssistTool.MIRROR)

    @Test
    fun `clean view ships with the tools that make it a picture`() {
        val state = restore().shared
        assertEquals(stockPins, state.pinned)
        assertEquals(stockPins, restore().shared.pinned)
    }

    @Test
    fun `an operator who pinned nothing keeps nothing pinned`() {
        // An explicitly empty pin set means "chose nothing" and must survive a reload untouched.
        restore().shared.apply { stockPins.forEach(::togglePin) }
        assertEquals(emptySet(), restore().shared.pinned)
    }

    @Test
    fun `fresh installs start from the shared assist defaults`() {
        val state = restore().shared
        for (tool in MonitorAssistTool.entries - MonitorAssistTool.LUT) assertFalse(state.isOn(tool), tool.name)
        assertTrue(state.gridThirds)
        assertFalse(state.gridPhi)
        assertFalse(state.gridDiagonal)
        assertTrue(state.falseColorReference)
        assertEquals(MonitorFalseColorSelection.SCENE_STOPS, state.falseColorScale)
        assertEquals(MonitorPeakingSense.MED, state.peakingSensitivity)
        assertEquals(MonitorPeakingColor.RED, state.peakingColor)
        assertEquals(MonitorZebraUnit.IRE, state.zebraUnit)
        assertEquals(55.0, state.zebraMidtoneIRE)
        assertEquals(MonitorWaveformMode.RGB, state.waveMode)
        assertEquals(MonitorParadeMode.RGB, state.paradeMode)
        assertEquals(MonitorVectorscopeZoom.X1, state.vectorZoom)
        assertEquals(100, state.vectorBrightness)
        assertTrue(state.histoTrafficLights)
        assertEquals(setOf(MonitorGuideAspect.CINEMA), state.selectedGuides)
        assertEquals(MonitorDesqueezeDirection.HORIZONTAL, state.desqueezeDirection)
    }

    @Test
    fun `local framing selections persist apart from camera grid state`() {
        restore().shared.apply {
            updateGuideFamily(MonitorGuideFamily.SOCIAL)
            selectedGuides = emptySet()
            toggleGuide(MonitorGuideAspect.VERTICAL)
            toggleGuide(MonitorGuideAspect.SQUARE)
            updateGuideMask(true)
            toggle(MonitorAssistTool.GRID)
            setGridOption(thirds = true, phi = true, diagonal = true)
            toggle(MonitorAssistTool.CROSS)
            toggle(MonitorAssistTool.LEVEL)
            toggle(MonitorAssistTool.DESQ)
            updateDesqueezeFactor(1.65)
            updateDesqueezeDirection(MonitorDesqueezeDirection.VERTICAL)
        }

        val restored = restore().shared
        assertEquals(MonitorGuideFamily.SOCIAL, restored.guideFamily)
        assertEquals(setOf(MonitorGuideAspect.VERTICAL, MonitorGuideAspect.SQUARE), restored.selectedGuides)
        assertTrue(restored.isOn(MonitorAssistTool.GUIDES))
        assertTrue(restored.guideMask)
        assertTrue(restored.isOn(MonitorAssistTool.GRID))
        assertTrue(restored.gridThirds && restored.gridPhi && restored.gridDiagonal)
        assertTrue(restored.isOn(MonitorAssistTool.CROSS))
        assertTrue(restored.isOn(MonitorAssistTool.LEVEL))
        assertTrue(restored.isOn(MonitorAssistTool.DESQ))
        assertEquals(1.65, restored.desqueezeFactor, absoluteTolerance = 0.001)
        assertEquals(MonitorDesqueezeDirection.VERTICAL, restored.desqueezeDirection)
    }

    @Test
    fun `framing toolbar actions toggle presentation only and keep the chosen frames`() {
        val state = restore().shared
        state.toggle(MonitorAssistTool.GUIDES)
        assertTrue(state.framing(state::isOn, MonitorLevelStyle.HORIZON).drawsGuides)
        assertEquals(setOf(MonitorGuideAspect.CINEMA), state.selectedGuides)

        state.toggle(MonitorAssistTool.GRID)
        assertTrue(state.framing(state::isOn, MonitorLevelStyle.HORIZON).drawsGrid)

        state.toggle(MonitorAssistTool.GUIDES)
        assertFalse(state.framing(state::isOn, MonitorLevelStyle.HORIZON).drawsGuides)
        assertEquals(setOf(MonitorGuideAspect.CINEMA), state.selectedGuides)
        assertTrue(restore().shared.isOn(MonitorAssistTool.GRID))
    }

    @Test
    fun `scope compensation round trips every step`() {
        val state = restore().shared
        MonitorCrushClipCompensation.entries.forEach { compensation ->
            state.setCompensation(compensation)
            assertEquals(compensation, restore().shared.crushClipCompensation)
        }
        state.setHistogram(traffic = false)
        assertFalse(restore().shared.histoTrafficLights)
    }

    @Test
    fun `exposure assists persist and clamp out of range values`() {
        restore().shared.apply {
            setFalseColor(reference = false)
            setPeaking(MonitorPeakingColor.BLUE, MonitorPeakingSense.HIGH)
            updateZebraUnit(MonitorZebraUnit.NATIVE)
            // Above code 255's percentage: a highlight may pass 100 (#393) but not the headroom.
            setZebraHighlight(false, 120.0, MonitorZebraPaint.CYAN)
            setZebraMidtone(false, -5.0, MonitorZebraPaint.GREEN)
            setWaveform(MonitorWaveformMode.LUMA, 250, MonitorScopeGuides(clip = false, crush = true, middle = false), 2.0)
            setParade(MonitorParadeMode.YRGB, -1, MonitorScopeGuides(clip = true, crush = false, middle = false), 0.0)
            setVectorscope(MonitorVectorscopeZoom.X4, 150, 1.2)
            setScale(MonitorAssistTool.HISTO, 0.8)
            setScale(MonitorAssistTool.LIGHTS, 1.6)
        }

        val restored = restore().shared
        assertFalse(restored.falseColorReference)
        assertEquals(MonitorPeakingSense.HIGH, restored.peakingSensitivity)
        assertEquals(MonitorPeakingColor.BLUE, restored.peakingColor)
        assertEquals(MonitorZebraUnit.NATIVE, restored.zebraUnit)
        assertFalse(restored.zebraHighlight)
        assertEquals(ScopeDisplayScale.ZEBRA_HIGHLIGHT_CEILING_PERCENT, restored.zebraHighlightIRE)
        assertEquals(MonitorZebraPaint.CYAN, restored.zebraHighlightColor)
        assertFalse(restored.zebraMidtone)
        assertEquals(0.0, restored.zebraMidtoneIRE)
        assertEquals(MonitorZebraPaint.GREEN, restored.zebraMidtoneColor)
        assertEquals(1.6, restored.waveScale)
        assertEquals(MonitorWaveformMode.LUMA, restored.waveMode)
        assertEquals(MonitorScopeGuides(clip = false, crush = true, middle = false), restored.waveGuides)
        assertEquals(200, restored.waveBrightness)
        assertEquals(0.6, restored.paradeScale)
        assertEquals(MonitorParadeMode.YRGB, restored.paradeMode)
        assertEquals(0, restored.paradeBrightness)
        assertEquals(MonitorVectorscopeZoom.X4, restored.vectorZoom)
        assertEquals(150, restored.vectorBrightness)
        assertEquals(0.8, restored.histoScale)
        assertEquals(1.6, restored.lightsScale)
    }

    @Test
    fun `legacy waveform and parade brightness migrates once and repairs wrong typed values`() {
        val versionKey = "assist.scopes.waveformParade.brightnessCalibrationVersion.v1"
        val waveformKey = "assist.scopes.waveform.brightness.v1"
        val paradeKey = "assist.scopes.parade.brightness.v1"
        val vectorKey = "assist.scopes.vector.brightness.v1"

        val absent = migrate()
        assertEquals(100, absent.waveBrightness)
        assertEquals(100, absent.paradeBrightness)

        val legacy = migrate(waveformKey to 25, paradeKey to 50, vectorKey to 25)
        assertEquals(100, legacy.waveBrightness)
        assertEquals(200, legacy.paradeBrightness)
        assertEquals(25, legacy.vectorBrightness)

        val current = migrate(versionKey to 2, waveformKey to 25, paradeKey to 50)
        assertEquals(25, current.waveBrightness)
        assertEquals(50, current.paradeBrightness)

        val corrupt = migrate(versionKey to "not-a-version", waveformKey to "not-a-brightness", paradeKey to Int.MAX_VALUE)
        assertEquals(100, corrupt.waveBrightness)
        assertEquals(200, corrupt.paradeBrightness)

        val overflow = migrate(waveformKey to Int.MAX_VALUE, paradeKey to Int.MIN_VALUE)
        assertEquals(200, overflow.waveBrightness)
        assertEquals(0, overflow.paradeBrightness)
    }

    @Test
    fun `nonfinite legacy exposure and scope values recover to defaults`() {
        val state =
            migrate(
                "assist.zebra.highlight.ire.v1" to Float.NaN,
                "assist.zebra.midtone.ire.v1" to Float.POSITIVE_INFINITY,
                "assist.scopes.waveform.scale.v1" to Float.NaN,
                "assist.scopes.vector.scale.v1" to Float.NEGATIVE_INFINITY,
            )
        assertEquals(100.0, state.zebraHighlightIRE)
        assertEquals(55.0, state.zebraMidtoneIRE)
        assertEquals(1.0, state.waveScale)
        assertEquals(1.0, state.vectorScale)
    }

    @Test
    fun `legacy compensation values migrate with clamps`() {
        assertEquals(MonitorCrushClipCompensation.QUARTER, migrate().crushClipCompensation)
        assertEquals(MonitorCrushClipCompensation.HALF, migrate("assist.scopes.crushClipCompensation.v1" to 5).crushClipCompensation)
        assertEquals(MonitorCrushClipCompensation.ONE, migrate("assist.scopes.crushClipCompensation.v1" to 15).crushClipCompensation)
        assertEquals(MonitorCrushClipCompensation.ZERO, migrate("assist.scopes.crushClipCompensation.v1" to -1).crushClipCompensation)
        // The newer key wins over the older one.
        assertEquals(
            MonitorCrushClipCompensation.QUARTER,
            migrate("scope-meter-v1" to 2, "assist.scopes.crushClipCompensation.v1" to 10).crushClipCompensation,
        )
    }

    @Test
    fun `legacy single framing selections migrate without changing camera grid state`() {
        val state =
            migrate(
                "assist.local.ruleOfThirds" to true,
                "assist.local.framingGuide.v1" to "CINEMA_239",
                "assist.local.desqueezePresentation.v1" to "X165",
            )
        assertTrue(state.isOn(MonitorAssistTool.GRID))
        assertTrue(state.isOn(MonitorAssistTool.GUIDES))
        assertEquals(setOf(MonitorGuideAspect.CINEMA), state.selectedGuides)
        assertTrue(state.isOn(MonitorAssistTool.DESQ))
        assertEquals(1.65, state.desqueezeFactor, absoluteTolerance = 0.001)
        // Nikon's unset axis narrowed the picture, which the shared model calls vertical.
        assertEquals(MonitorDesqueezeDirection.VERTICAL, state.desqueezeDirection)

        assertEquals(setOf(MonitorGuideAspect.HD), migrate("assist.local.framingGuide.v1" to "WIDESCREEN_16_9").selectedGuides)
    }

    @Test
    fun `malformed legacy framing selections safely fall back to inactive defaults`() {
        val state =
            migrate(
                "assist.local.guides.ratios.v2" to setOf("NOT_A_GUIDE"),
                "assist.local.desqueeze.ratio.v2" to "NOT_A_PRESENTATION",
                "assist.local.desqueeze.orientation.v2" to "NOT_AN_AXIS",
                "assist.peaking.color.v1" to "NOT_A_COLOR",
                "assist.scopes.waveform.mode.v1" to "NOT_A_MODE",
            )
        assertTrue(state.selectedGuides.isEmpty())
        assertFalse(state.isOn(MonitorAssistTool.DESQ))
        assertEquals(MonitorDesqueezePreset.X133.factor, state.desqueezeFactor)
        assertEquals(MonitorDesqueezeDirection.VERTICAL, state.desqueezeDirection)
        assertEquals(MonitorPeakingColor.RED, state.peakingColor)
        assertEquals(MonitorWaveformMode.RGB, state.waveMode)
    }

    @Test
    fun `per tool resets restore the shared defaults without moving scope panels`() {
        val state = restore().shared
        state.setFalseColor(MonitorFalseColorSelection.LIMITS, reference = false)
        state.setPeaking(MonitorPeakingColor.BLUE, MonitorPeakingSense.HIGH)
        state.updateZebraUnit(MonitorZebraUnit.NATIVE)
        state.setZebraHighlight(false, 42.0, MonitorZebraPaint.CYAN)
        state.setZebraMidtone(false, 12.0, MonitorZebraPaint.GREEN)
        state.setWaveform(MonitorWaveformMode.LUMA, 180, MonitorScopeGuides(false, false, false), 1.4)
        state.setParade(MonitorParadeMode.YRGB, 170, MonitorScopeGuides(false, false, false), 1.3)
        state.setVectorscope(MonitorVectorscopeZoom.X4, 160, 1.2)
        state.setHistogram(false, MonitorCrushClipCompensation.ONE, 0.8)
        state.setScale(MonitorAssistTool.LIGHTS, 1.5)

        MonitorAssistTool.entries.forEach(state::resetSettings)
        val restored = restore().shared

        assertEquals(MonitorFalseColorSelection.SCENE_STOPS, restored.falseColorScale)
        assertTrue(restored.falseColorReference)
        assertEquals(MonitorPeakingColor.RED, restored.peakingColor)
        assertEquals(MonitorPeakingSense.MED, restored.peakingSensitivity)
        assertEquals(MonitorZebraUnit.IRE, restored.zebraUnit)
        assertTrue(restored.zebraHighlight)
        assertEquals(100.0, restored.zebraHighlightIRE)
        assertEquals(MonitorZebraPaint.WHITE, restored.zebraHighlightColor)
        assertTrue(restored.zebraMidtone)
        assertEquals(55.0, restored.zebraMidtoneIRE)
        assertEquals(MonitorZebraPaint.AMBER, restored.zebraMidtoneColor)
        assertEquals(MonitorWaveformMode.RGB, restored.waveMode)
        assertEquals(MonitorScopeGuides(), restored.waveGuides)
        assertEquals(100, restored.waveBrightness)
        assertEquals(1.4, restored.waveScale)
        assertEquals(MonitorParadeMode.RGB, restored.paradeMode)
        assertEquals(1.3, restored.paradeScale)
        assertEquals(MonitorVectorscopeZoom.X1, restored.vectorZoom)
        assertEquals(100, restored.vectorBrightness)
        assertEquals(1.2, restored.vectorScale)
        assertTrue(restored.histoTrafficLights)
        assertEquals(MonitorCrushClipCompensation.QUARTER, restored.crushClipCompensation)
        assertEquals(0.8, restored.histoScale)
        assertEquals(1.5, restored.lightsScale)
    }

    /** iOS twin: testNikonDeclaresItsOwnAssistsOnTheSharedList. */
    @Test
    fun `nikon declares its own assists on the shared list`() {
        assertEquals(setOf(MonitorAssistTool.EV), nikonAssistCapabilities.photographyOnly)
        assertEquals(listOf(MonitorLevelStyle.HORIZON, MonitorLevelStyle.GAUGE), nikonAssistCapabilities.levelStyles)
        assertTrue(MonitorAssistTool.ND in nikonAssistCapabilities.unavailable)
        val cinema = nikonLiveAssistChips(photography = false, imageEffects = true)
        val stills = nikonLiveAssistChips(photography = true, imageEffects = true)
        assertFalse(NikonAssistChip.Tool(MonitorAssistTool.EV) in cinema)
        assertTrue(NikonAssistChip.Tool(MonitorAssistTool.EV) in stills)
        assertTrue(NikonAssistChip.Tool(MonitorAssistTool.LEVEL) in cinema)
        assertFalse(cinema.any { it == NikonAssistChip.Tool(MonitorAssistTool.ND) })
    }

    /** ZAA-227 / ZAA-228: an operator who never moved a value keeps the Nikon default; a stored one wins. */
    @Test
    fun `migrated operators who never moved zebra or compensation keep the Nikon defaults`() {
        val untouched = migrate("assist.zebra.highlight.enabled.v1" to true)
        assertEquals(100.0, untouched.zebraHighlightIRE)
        assertEquals(MonitorCrushClipCompensation.QUARTER, untouched.crushClipCompensation)
        val configured = migrate("assist.zebra.highlight.ire.v1" to 95f, "scope-meter-v1" to 0)
        assertEquals(95.0, configured.zebraHighlightIRE)
        assertEquals(MonitorCrushClipCompensation.ZERO, configured.crushClipCompensation)
    }

    /** ZIA-010..013 twin: the cinema analysis tools and the LUT are video only, on both platforms. */
    @Test
    fun `photo hides the LUT scopes traffic lights and audio meters and video restores them`() {
        val videoOnly = setOf(
            MonitorAssistTool.LUT, MonitorAssistTool.WAVE, MonitorAssistTool.PARADE,
            MonitorAssistTool.VECTOR, MonitorAssistTool.LIGHTS, MonitorAssistTool.AUDIO,
        )
        assertEquals(videoOnly, nikonAssistCapabilities.videoOnly)
        val state = restore().shared
        videoOnly.forEach { if (!state.isOn(it)) state.toggle(it) }
        for (tool in videoOnly) {
            assertFalse(state.rendersLive(tool, MonitorDisplayMode.LIVE, photography = true), tool.name)
            assertTrue(state.rendersLive(tool, MonitorDisplayMode.LIVE, photography = false), tool.name)
            assertTrue(state.isOn(tool), "the saved switch stays on")
        }
        val stills = nikonLiveAssistChips(photography = true, imageEffects = true)
        for (tool in videoOnly) assertFalse(NikonAssistChip.Tool(tool) in stills, tool.name)
    }
}
