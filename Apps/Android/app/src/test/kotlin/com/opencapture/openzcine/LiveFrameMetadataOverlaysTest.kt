package com.opencapture.openzcine

import com.opencapture.monitorui.MonitorDeviceTilt
import com.opencapture.monitorui.MonitorLevelDisplay
import com.opencapture.monitorui.MonitorLevelGeometry
import com.opencapture.monitorui.MonitorScopeRect
import com.opencapture.monitorui.MonitorTiltSource
import com.opencapture.opencine.motion.LevelMode
import com.opencapture.opencine.motion.LevelReading
import com.opencapture.opencine.nikon.LiveCameraLevel
import com.opencapture.opencine.nikon.LiveFocusBox
import com.opencapture.opencine.nikon.LiveFocusInfo
import com.opencapture.opencine.nikon.LiveFocusResult
import com.opencapture.monitorui.MonitorLevelStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.opencapture.opencine.runtime.nativeFeedContentRect

class LiveFrameMetadataOverlaysTest {
    @Test
    fun `nikon AF boxes normalize to the shared focus layer with the result as its colour`() {
        val focus =
            LiveFocusInfo(
                coordinateWidth = 1_920,
                coordinateHeight = 1_080,
                result = LiveFocusResult.NOT_FOCUSED,
                subjectDetectionActive = false,
                trackingAFActive = false,
                selectedBoxIndex = null,
                boxes = listOf(
                    LiveFocusBox(centerX = 960, centerY = 540, width = 192, height = 108),
                    LiveFocusBox(centerX = 480, centerY = 270, width = 96, height = 54),
                ),
            )

        val areas = assertNotNull(nikonFocusAreas(focus))

        val primary = assertNotNull(areas.primary)
        assertEquals(0.45, primary.x, absoluteTolerance = 0.0001)
        assertEquals(0.45, primary.y, absoluteTolerance = 0.0001)
        assertEquals(0.1, primary.width, absoluteTolerance = 0.0001)
        assertEquals(0.225, areas.others.single().x, absoluteTolerance = 0.0001)
        assertEquals(false, areas.confirmed)
        assertTrue(assertNotNull(nikonFocusAreas(focus.copy(trackingAFActive = true))).confirmed)
        assertTrue(assertNotNull(nikonFocusAreas(focus.copy(result = LiveFocusResult.FOCUSED))).confirmed)
        assertEquals(null, nikonFocusAreas(focus.copy(coordinateWidth = 0)))
        val secondaryOnly = assertNotNull(nikonFocusAreas(focus.copy(boxes = listOf(
            focus.boxes.first().copy(width = 0, height = 0), focus.boxes.last(),
        ))))
        assertEquals(null, secondaryOnly.primary)
        assertEquals(areas.others, secondaryOnly.others)
    }

    @Test
    fun `original camera AF projection keeps its mirror and subject centres`() {
        val focus = LiveFocusInfo(
            coordinateWidth = 1_000, coordinateHeight = 500,
            result = LiveFocusResult.FOCUSED, subjectDetectionActive = true,
            trackingAFActive = false, selectedBoxIndex = 0,
            boxes = listOf(
                LiveFocusBox(centerX = 250, centerY = 250, width = 100, height = 50),
                LiveFocusBox(centerX = 500, centerY = 100, width = 200, height = 100),
            ),
        )
        val areas = assertNotNull(nikonFocusAreas(focus))
        val primary = assertNotNull(areas.primary).flipped(true, false)
        assertEquals(0.75, primary.centerX, absoluteTolerance = 0.0001)
        assertEquals(0.5, primary.centerY, absoluteTolerance = 0.0001)
        assertEquals(0.1, primary.width, absoluteTolerance = 0.0001)
        assertEquals(0.1, primary.height, absoluteTolerance = 0.0001)
        val secondary = areas.others.single().flipped(true, false)
        assertEquals(0.5, secondary.centerX, absoluteTolerance = 0.0001)
        assertEquals(0.2, secondary.centerY, absoluteTolerance = 0.0001)
    }

    @Test
    fun `landscape gauge sits within the visible feed and above bottom chrome`() {
        val feed = MonitorScopeRect(0f, 0f, 1_280f, 720f)
        val chromeTop = 586f
        val bounds =
            levelGaugeBounds(
                visibleBounds = LiveOverlayRect(left = 0f, top = 0f, width = 1_280f, height = 720f),
                bottomChromeInset = 720f - chromeTop,
                density = 1f,
            )

        val frames = MonitorLevelGeometry.frames(feed, bounds, portrait = false)

        assertEquals(MonitorScopeRect(0f, 0f, 1_280f, chromeTop), bounds)
        assertTrue(frames.roll.maxY < chromeTop)
        assertTrue(frames.tilt.minY >= 0f && frames.tilt.maxY <= chromeTop)
    }

    @Test
    fun `portrait fill gauge stays on the on screen part of the desqueezed feed`() {
        val density = 2f
        val feed = MonitorScopeRect(125f / density, 0f, 750f / density, 560f / density)
        val bounds =
            levelGaugeBounds(
                visibleBounds = LiveOverlayRect(left = 299f, top = 0f, width = 402f, height = 560f),
                bottomChromeInset = 64f,
                density = density,
            )

        val frames = MonitorLevelGeometry.frames(feed, bounds, portrait = true)

        assertEquals(MonitorScopeRect(149.5f, 0f, 201f, 248f), bounds)
        assertTrue(frames.roll.minX >= bounds.minX && frames.roll.maxX <= bounds.maxX)
        assertTrue(frames.roll.maxY <= bounds.maxY)
        assertTrue(frames.tilt.maxX <= bounds.maxX)
    }

    @Test
    fun `gauge bounds never go negative when chrome covers the whole feed`() {
        val bounds =
            levelGaugeBounds(
                visibleBounds = LiveOverlayRect(left = 0f, top = 0f, width = 100f, height = 50f),
                bottomChromeInset = 80f,
                density = 1f,
            )
        assertEquals(0f, bounds.height)
    }

    @Test
    fun `focus coordinates map into exact aspect-fit content rather than monitor zone`() {
        val content = nativeFeedContentRect(1_000f, 1_000f, 1_920, 1_080)
        assertNotNull(content)
        assertEquals(0, content.left)
        assertEquals(219, content.top)
        assertEquals(1_000, content.width)
        assertEquals(563, content.height)

        val feed = liveOverlayFeedRect(content, horizontalPresentationScale = 0.5f)
        assertNotNull(feed)
        assertEquals(250f, feed.left)
        assertEquals(500f, feed.width)

        val focus =
            LiveFocusInfo(
                coordinateWidth = 1_920,
                coordinateHeight = 1_080,
                result = LiveFocusResult.FOCUSED,
                subjectDetectionActive = false,
                trackingAFActive = false,
                selectedBoxIndex = null,
                boxes = listOf(LiveFocusBox(centerX = 960, centerY = 540, width = 384, height = 216)),
            )
        val rect = liveFocusBoxRect(focus, focus.boxes.single(), feed)

        assertNotNull(rect)
        assertEquals(450f, rect.left)
        assertEquals(444.2f, rect.top, absoluteTolerance = 0.01f)
        assertEquals(100f, rect.width)
        assertEquals(112.6f, rect.height, absoluteTolerance = 0.01f)
    }

    @Test
    fun `mirrored focus boxes fold across the feed the way the picture does`() {
        val content = requireNotNull(nativeFeedContentRect(1_000f, 1_000f, 1_920, 1_080))
        val feed = requireNotNull(liveOverlayFeedRect(content, horizontalPresentationScale = 1f))
        val focus =
            LiveFocusInfo(
                coordinateWidth = 1_920,
                coordinateHeight = 1_080,
                result = LiveFocusResult.FOCUSED,
                subjectDetectionActive = false,
                trackingAFActive = false,
                selectedBoxIndex = null,
                boxes = listOf(LiveFocusBox(centerX = 480, centerY = 270, width = 384, height = 216)),
            )
        val box = focus.boxes.single()
        val plain = requireNotNull(liveFocusBoxRect(focus, box, feed))
        val mirrored = requireNotNull(liveFocusBoxRect(focus, box, feed, mirrored = true))

        // A box a quarter in from the camera's left lands a quarter in from the operator's right.
        assertEquals(feed.right - plain.right, mirrored.left - feed.left, absoluteTolerance = 0.01f)
        // Size and vertical placement are untouched — the fold is horizontal only.
        assertEquals(plain.width, mirrored.width, absoluteTolerance = 0.01f)
        assertEquals(plain.top, mirrored.top, absoluteTolerance = 0.01f)
        assertEquals(plain.height, mirrored.height, absoluteTolerance = 0.01f)
    }

    @Test
    fun `vertical desqueeze keeps focus and level geometry centred in the rendered feed`() {
        val content = nativeFeedContentRect(1_000f, 1_000f, 1_920, 1_080)
        assertNotNull(content)

        val feed =
            liveOverlayFeedRect(
                content = content,
                horizontalPresentationScale = 1f,
                verticalPresentationScale = 0.5f,
            )

        assertNotNull(feed)
        assertEquals(0f, feed.left)
        assertEquals(359.75f, feed.top)
        assertEquals(1_000f, feed.width)
        assertEquals(281.5f, feed.height)
    }

    @Test
    fun `camera horizon always wins over device gravity fallback`() {
        val reading =
            resolveLiveLevel(
                camera = LiveCameraLevel(rollDegrees = -0.5, pitchDegrees = 1.0, yawDegrees = 0.0),
                deviceGravity = MonitorDeviceTilt(12.0, 5.0, MonitorTiltSource.GRAVITY_SENSOR),
            )

        assertNotNull(reading)
        assertEquals(LiveLevelSource.CAMERA, reading.source)
        assertEquals(-0.5, reading.rollDegrees)
        assertEquals(1.0, reading.pitchDegrees)
    }

    @Test
    fun `gravity is explicitly secondary when camera level is absent`() {
        val reading =
            resolveLiveLevel(
                camera = null,
                deviceGravity = MonitorDeviceTilt(2.0, -1.0, MonitorTiltSource.ACCELEROMETER_LOW_PASS),
            )

        assertNotNull(reading)
        assertEquals(LiveLevelSource.DEVICE_GRAVITY, reading.source)
        assertEquals(MonitorTiltSource.ACCELEROMETER_LOW_PASS, reading.deviceTiltProvenance)
    }

    @Test
    fun `debug level accessibility never claims fixture data is a camera horizon`() {
        val description =
            liveLevelAccessibilityDescription(
                reading =
                    LiveLevelReading(
                        rollDegrees = 0.0,
                        pitchDegrees = 0.0,
                        source = LiveLevelSource.CAMERA,
                        isDebugFixture = true,
                    ),
                style = MonitorLevelStyle.HORIZON,
            )

        assertEquals("Debug fixture level, not camera metadata, horizon", description)
    }

    @Test
    fun `a level camera keeps the chosen horizon or gauge`() {
        val bubble = cameraLevelBubble(LevelReading(), LiveCameraLevel(0.5, 1.0, 0.0), now = 0.0)

        assertNull(bubble)
        val reading = cameraReading(roll = 0.5, pitch = 1.0)
        assertEquals(MonitorLevelDisplay.Horizon(0.5), liveLevelDisplay(reading, MonitorLevelStyle.HORIZON, bubble))
        assertEquals(MonitorLevelDisplay.Gauges(0.5, 1.0), liveLevelDisplay(reading, MonitorLevelStyle.GAUGE, bubble))
    }

    @Test
    fun `a lens pointing down shows core's bubble in both styles`() {
        val bubble = cameraLevelBubble(LevelReading(), LiveCameraLevel(0.0, -80.0, 0.0), now = 0.0)

        assertNotNull(bubble)
        assertEquals(0.0, bubble.xDeg, 1e-9)
        assertEquals(10.0, bubble.yDeg, 1e-9)
        val reading = cameraReading(roll = 0.0, pitch = -80.0)
        for (style in MonitorLevelStyle.entries) {
            val display = assertIs<MonitorLevelDisplay.Bubble>(liveLevelDisplay(reading, style, bubble))
            assertEquals(10.0, display.yDeg, 1e-9)
        }
        assertEquals(
            "Camera virtual horizon, bubble",
            liveLevelAccessibilityDescription(reading, MonitorLevelStyle.HORIZON, showsBubble = true),
        )
    }

    @Test
    fun `the phone's tilt fallback never shows the bubble`() {
        val reading =
            resolveLiveLevel(camera = null, deviceGravity = MonitorDeviceTilt(0.0, -85.0, MonitorTiltSource.GRAVITY_SENSOR))

        assertNotNull(reading)
        assertEquals(
            MonitorLevelDisplay.Horizon(0.0),
            liveLevelDisplay(reading, MonitorLevelStyle.HORIZON, LevelMode.Bubble(0.0, 5.0)),
        )
    }

    @Test
    fun `the bubble lapses once the camera stops reporting its level`() {
        val world = LevelReading()
        assertNotNull(cameraLevelBubble(world, LiveCameraLevel(0.0, -80.0, 0.0), now = 0.0))

        assertNotNull(cameraLevelBubble(world, level = null, now = 0.5))
        assertNull(cameraLevelBubble(world, level = null, now = 5.0))
    }

    private fun cameraReading(roll: Double, pitch: Double) =
        LiveLevelReading(rollDegrees = roll, pitchDegrees = pitch, source = LiveLevelSource.CAMERA, isDebugFixture = false)

    @Test
    fun `debug focus accessibility never claims fixture data is camera focus`() {
        val description =
            LiveFocusInfo(
                coordinateWidth = 1_920,
                coordinateHeight = 1_080,
                result = LiveFocusResult.FOCUSED,
                subjectDetectionActive = true,
                trackingAFActive = true,
                selectedBoxIndex = 0,
                boxes = listOf(LiveFocusBox(centerX = 960, centerY = 540, width = 200, height = 200)),
                isDebugFixture = true,
            ).accessibilityDescription()

        assertTrue(description.startsWith("Debug focus fixture, not camera focus data."))
    }
}
