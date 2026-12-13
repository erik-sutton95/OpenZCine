package com.opencapture.openzcine

import com.opencapture.opencine.appkit.MonitorControlModel
import com.opencapture.opencine.core.SettingKey
import com.opencapture.opencine.nikon.LiveFocusBox
import com.opencapture.opencine.nikon.CameraPropertySnapshot
import com.opencapture.opencine.nikon.LiveFocusInfo
import com.opencapture.opencine.nikon.LiveFocusResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.*

/** Boundary tests: Kotlin renders shared policy and never receives or executes native movement. */
class FocusRackControllerTest {
    @Test
    fun `focus wire preserves independent raw fields and excludes synthetic metadata`() {
        val point = LiveFocusBox(50, 50, 10, 10)
        val focus = LiveFocusInfo(100, 100, LiveFocusResult.FOCUSED,
            subjectDetectionActive = true, trackingAFActive = false, selectedBoxIndex = null, boxes = listOf(point))
        val raw = requireNotNull(focusRackFocusJSON(focus))
        assertFalse(raw.getBoolean("trackingAFActive"))
        assertTrue(raw.getBoolean("subjectDetectionActive"))
        assertEquals(1, raw.getInt("boxCount"))
        assertTrue(raw.isNull("selectedBoxIndex"))

        val selected = requireNotNull(focusRackFocusJSON(focus.copy(
            trackingAFActive = true, subjectDetectionActive = false, selectedBoxIndex = 1, boxes = listOf(point, point))))
        assertTrue(selected.getBoolean("trackingAFActive"))
        assertFalse(selected.getBoolean("subjectDetectionActive"))
        assertEquals(2, selected.getInt("boxCount"))
        assertEquals(1, selected.getInt("selectedBoxIndex"))
        assertNull(focusRackFocusJSON(null))
        assertNull(focusRackFocusJSON(focus.copy(isDebugFixture = true)))
    }

    @Test fun `prepared setting receipt rejects live property drift before the serialized send`() {
        val expected = JSONObject().put("mode", "AF-S").put("area", "Auto").put("subject", "Off")
        val reported = CameraPropertySnapshot(focusMode = "AF-S", focusArea = "Auto",
            focusSubject = "Off", captureSelector = "video")
        assertTrue(focusAFSettingsReadbacksMatch(expected, reported))
        assertTrue(focusAFSettingsReadbacksMatch(expected, reported.copy(stillFocusMode = "AF-F")))
        assertFalse(focusAFSettingsReadbacksMatch(expected, reported.copy(focusMode = "AF-F")))
        assertFalse(focusAFSettingsReadbacksMatch(expected, reported.copy(focusArea = "Wide-L")))
        assertFalse(focusAFSettingsReadbacksMatch(expected, reported.copy(focusSubject = "People")))
        assertFalse(focusAFSettingsReadbacksMatch(expected, reported.copy(captureSelector = "photo")))
        assertFalse(focusAFSettingsReadbacksMatch(expected, reported.copy(focusArea = null)))
    }

    private class Wire : FocusRackWirePort {
        val requests = mutableListOf<JSONObject>()
        var closed = false
        var busy = true
        var phase = "moving"
        var durationMode = "timed"
        var templates = "[]"
        var createdTemplates: String? = null
        var calibrationJSON: String? = null
        var nudgeProgress: JSONObject? = null
        var calibration: JSONObject? = null
        var preparationRecommended: Boolean? = null
        var preparingLens: Boolean? = null
        var unavailable = false
        var mutateReply: (JSONObject) -> Unit = {}
        var canChangeFocusMode = true
        var afSettingsChange: JSONObject? = null
        var afSettingsPending = false
        var afSettingsRestoring = false
        var afSettingsFailure: String? = null
        var afAdmission = true
        var timingWarning: String? = null
        var timingWarningIsEstimate: Boolean? = null
        var expectedConnectionOwner = 42L
        override fun create(connectionOwner: Long, templates: String): String {
            assertEquals(expectedConnectionOwner, connectionOwner)
            createdTemplates = templates
            return "rack-owner"
        }
        override fun close(owner: String) { closed = true }
        override fun step(owner: String, request: String): String {
            requests += JSONObject(request)
            if (unavailable) return "invalid JSON"
            if (JSONObject(request).optString("kind") == "afSettingsAdmission")
                return JSONObject().put("allowed", afAdmission).toString()
            if (JSONObject(request).optString("kind") == "manualAFSetting") afAdmission = false
            val caps = JSONObject().put("canCaptureA", false).put("canCaptureB", false)
                .put("canNudge", false).put("canEditTiming", !busy).put("canReset", !busy)
                .put("canAutofocus", !busy)
                .put("canPause", busy).put("canStop", busy)
            val transition = JSONObject().put("fromMark", "A").put("toMark", "B")
                .put("duration", 24).put("delay", 2).put("easing", "linear").put("durationMode", durationMode)
            val state = JSONObject().put("phase", phase).put("message", "From shared Swift")
                .put("program", JSONObject().put("marks", JSONArray())).put("captures", JSONArray())
                .put("transition", transition).put("stepPosition", JSONObject.NULL)
                .put("completedSteps", 4).put("totalSteps", 94).put("busy", busy)
                .put("capabilities", caps).put("primary", JSONObject().put("title", "Pause")
                    .put("enabled", busy))
            nudgeProgress?.let { state.put("nudgeProgress", it) }
            timingWarning?.let { state.put("timingWarning", it) }
            timingWarningIsEstimate?.let { state.put("timingWarningIsEstimate", it) }
            calibration?.let { state.put("calibration", it) }
            preparationRecommended?.let { state.put("preparationRecommended", it) }
            preparingLens?.let { state.put("preparingLens", it) }
            val reply = JSONObject().put("state", state).put("templates", JSONArray(templates))
                .put("templatesJSON", templates)
                .put("calibrationJSON", calibrationJSON)
                .put("canChangeFocusMode", canChangeFocusMode)
                .put("afSettingsChange", afSettingsChange).put("afSettingsPending", afSettingsPending)
                .put("afSettingsRestoring", afSettingsRestoring)
                .put("afSettingsFailure", afSettingsFailure)
            mutateReply(reply)
            return reply.toString()
        }
    }

    @Test fun `preparation metadata projects shared values and defaults older payloads to false`() = runTest {
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        try {
            rack.observe(JSONObject())
            assertFalse(rack.state.value.preparationRecommended)
            assertFalse(rack.state.value.preparingLens)
            assertFalse(rack.state.value.timingWarningIsEstimate)
            wire.preparationRecommended = true
            wire.preparingLens = true
            wire.timingWarningIsEstimate = true
            rack.observe(JSONObject())
            assertTrue(rack.state.value.preparationRecommended)
            assertTrue(rack.state.value.preparingLens)
            assertTrue(rack.state.value.timingWarningIsEstimate)
            assertFalse(rack.state.value.primaryEnabled)
            wire.preparationRecommended = false
            wire.preparingLens = false
            wire.timingWarningIsEstimate = false
            rack.observe(JSONObject())
            assertFalse(rack.state.value.preparationRecommended)
            assertFalse(rack.state.value.preparingLens)
            assertFalse(rack.state.value.timingWarningIsEstimate)
            assertFalse(wire.requests.any { it.getString("kind") in setOf("run", "goTo", "calibrate", "nudge") })
        } finally { rack.close() }
    }

    @Test fun `timing warnings project independently without disabling admitted actions`() = runTest {
        val wire = Wire().apply { timingWarning = "Camera cadence is slower; the pull will finish late." }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        try {
            rack.observe(JSONObject())
            assertEquals(wire.timingWarning, rack.state.value.timingWarning)
            assertTrue(rack.state.value.primaryEnabled)
            assertNull(rack.state.value.admissionMessage)
            wire.timingWarning = null
            rack.observe(JSONObject())
            assertNull(rack.state.value.timingWarning)
        } finally { rack.close() }
    }

    @Test fun `lock is distinct from interruption and never resumes movement on unlock`() = runTest {
        val wire = Wire()
        val rack = FocusRackController(42, TestSharedPreferences(), backgroundScope, wire)
        try {
            rack.openPanel()
            rack.observe(JSONObject().put("foregroundOwner", true).put("recording", JSONObject.NULL))
            rack.interfaceLocked(true)
            assertEquals("lockInterface", wire.requests.last().getString("kind"))
            assertTrue(wire.requests.last().getJSONObject("observation").getBoolean("foregroundOwner"))
            assertNull(rack.state.value.recording)
            rack.pause()
            assertEquals("pause", wire.requests.last().getString("kind"))
            rack.resume()
            rack.run("aToB")
            rack.goTo("A")
            rack.nudge(true, 1)
            rack.timing(FocusRackTimingEdit(delay = "1.5"))
            rack.reset()
            assertFalse(wire.requests.any { it.getString("kind") in setOf(
                "resume", "run", "goTo", "nudge", "updateTiming", "reset") })
            rack.stop()
            assertEquals("stop", wire.requests.last().getString("kind"))
            rack.interfaceLocked(false)
            assertEquals("unlockInterface", wire.requests.last().getString("kind"))
        } finally { rack.close() }
    }

    @Test fun `one set of control hooks follows owner replacement without replaying camera intents`() = runTest {
        val control = MonitorControlModel(backgroundScope)
        val hooks = FocusRackHooks().apply { bind(control) }
        val original = Wire()
        val replacement = Wire().apply { expectedConnectionOwner = 43 }
        val first = FocusRackController(42, TestSharedPreferences(), backgroundScope, original)
        val next = FocusRackController(43, TestSharedPreferences(), backgroundScope, replacement)
        hooks.current = first
        first.openPanel()
        control.onSettingQueued(SettingKey.FOCUS_MODE)
        assertTrue(original.requests.any { it.optString("afProperty") == "mode" })
        assertEquals("externalFocus", original.requests.last().getString("kind"))
        first.close()
        hooks.current = next
        try {
            control.onRecordingStopRequested()
            assertTrue(original.closed)
            assertTrue(replacement.requests.isEmpty())
            next.openPanel()
            control.onRecordingStopRequested()
            assertEquals("stop", replacement.requests.last().getString("kind"))
            assertFalse(original.requests.any { it.getString("kind") == "stop" })
        } finally { next.close() }
    }

    @Test fun `other focus stays blocked during handoff even if no AF settings need restoration`() = runTest {
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, TestSharedPreferences(), backgroundScope, wire)
        try {
            rack.observe(JSONObject().put("recording", true))
            rack.openPanel()
            wire.mutateReply = { it.put("modeSwitchPending", true) }
            rack.closePanel()
            assertEquals(true, rack.state.value.recording)
            assertTrue(rack.state.value.blocksOtherFocus())
            wire.mutateReply = {}
            rack.observe(JSONObject().put("recording", false))
            assertEquals(false, rack.state.value.recording)
            assertFalse(rack.state.value.blocksOtherFocus())
        } finally { rack.close() }
    }

    @Test fun `only an idle deferred movie restore can yield to confirmed photo focus`() = runTest {
        val wire = Wire().apply { busy = false; afSettingsRestoring = true; afSettingsPending = true }
        val rack = FocusRackController(42, TestSharedPreferences(), backgroundScope, wire)
        try {
            rack.activate()
            rack.observe(JSONObject())
            assertTrue(rack.state.value.blocksOtherFocus(confirmedPhoto = true))
            wire.mutateReply = { it.put("canYieldToPhotoFocus", true) }
            rack.observe(JSONObject())
            val parked = rack.state.value
            assertTrue(parked.afSettingsPending)
            assertFalse(parked.blocksOtherFocus(confirmedPhoto = true))
            assertTrue(parked.blocksOtherFocus(confirmedPhoto = false))
            assertTrue(parked.copy(active = true).blocksOtherFocus(confirmedPhoto = true))
            assertTrue(parked.copy(modeSwitchPending = true).blocksOtherFocus(confirmedPhoto = true))
            assertTrue(parked.copy(reconnectRequired = true).blocksOtherFocus(confirmedPhoto = true))
        } finally { rack.close() }
    }

    @Test fun `unconfirmed stop prevents other focus paths until the owner changes`() = runTest {
        val wire = Wire().apply {
            busy = false
            mutateReply = { it.getJSONObject("state").put("reconnectRequired", true) }
        }
        val rack = FocusRackController(42, TestSharedPreferences(), backgroundScope, wire)
        rack.openPanel()
        rack.observe(JSONObject())
        assertTrue(rack.state.value.blocksOtherFocus())
        rack.closePanel()
        assertTrue(rack.state.value.blocksOtherFocus())
        rack.close()
        val replacement = FocusRackController(43, TestSharedPreferences(), backgroundScope, Wire())
        assertFalse(replacement.state.value.blocksOtherFocus())
        replacement.close()
    }

    @Test fun `saved calibration loads once before observations and survives owner replacement`() = runTest {
        val saved = """{"version":1,"key":{"cameraID":"fixture-body"},"commandDurations":{"128":0.08}}"""
        val updated = """{"version":1,"key":{"cameraID":"fixture-body"},"commandDurations":{"128":0.11}}"""
        val preferences = TestSharedPreferences()
        preferences.edit().putString("focusRack.calibration.v1", saved).apply()
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, preferences,
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        assertEquals("loadCalibration", wire.requests.single().getString("kind"))
        assertEquals(saved, wire.requests.single().getString("calibrationJSON"))
        assertFalse(wire.requests.single().has("observation"))
        rack.activate()
        assertEquals(1, wire.requests.count { it.getString("kind") == "loadCalibration" })
        wire.calibrationJSON = updated
        rack.observe(JSONObject().put("cameraID", "fixture-body").put("transport", "usb"))
        assertEquals(updated, preferences.getString("focusRack.calibration.v1", null))
        val raw = wire.requests.last().getJSONObject("observation")
        assertEquals("fixture-body", raw.getString("cameraID"))
        assertEquals("usb", raw.getString("transport"))
        rack.close()

        val replacementWire = Wire().apply { busy = false }
        val replacement = FocusRackController(42, preferences,
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), replacementWire)
        replacement.activate()
        assertEquals(updated, replacementWire.requests.single().getString("calibrationJSON"))
        assertFalse(replacementWire.requests.any { it.getString("kind") in setOf("run", "goTo", "calibrate", "nudge") })
        replacement.close()
    }

    @Test fun `lens preparation renders shared action and forwards only the semantic intent`() = runTest {
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        rack.observe(JSONObject())
        assertNull(rack.state.value.calibration) // Older shared payloads omit the action.
        wire.calibration = JSONObject().put("kind", "calibrate").put("title", "Prepare lens")
            .put("detail", "One pass A→B · recording stopped").put("enabled", true).put("markID", "B")
        rack.observe(JSONObject())
        assertEquals(FocusRackActionViewState("Prepare lens", "One pass A→B · recording stopped", true),
            rack.state.value.calibration)
        val before = wire.requests.size
        rack.calibrate()
        assertEquals(before + 1, wire.requests.size)
        assertEquals("calibrate", wire.requests.last().getString("kind"))
        assertFalse(wire.requests.last().has("markID"))
        assertFalse(wire.requests.last().has("timingUpdate"))
        wire.busy = true
        rack.observe(JSONObject())
        rack.stop()
        assertFalse(requireNotNull(rack.state.value.calibration).enabled)
        wire.busy = false
        wire.calibration = JSONObject().put("title", "Calibration complete")
            .put("detail", "Fine timing measured").put("enabled", false)
        rack.observe(JSONObject())
        assertEquals(FocusRackActionViewState("Calibration complete", "Fine timing measured", false),
            rack.state.value.calibration)
        wire.calibration?.put("enabled", true)
        rack.observe(JSONObject())
        wire.unavailable = true
        rack.calibrate()
        assertFalse(requireNotNull(rack.state.value.calibration).enabled)
        assertEquals("stop", wire.requests.last().getString("kind"))
        wire.unavailable = false
        wire.calibration = null
        rack.observe(JSONObject())
        assertNull(rack.state.value.calibration)
        rack.close()
    }

    @Test fun `interrupt keeps cached ownership suspended until a new observation`() = runTest {
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        rack.observe(JSONObject().put("foregroundOwner", true))
        rack.interrupt()
        assertFalse(wire.requests.last().getJSONObject("observation").getBoolean("foregroundOwner"))
        testScheduler.runCurrent()
        val poll = wire.requests.last { it.getString("kind") == "poll" }
        assertFalse(poll.getJSONObject("observation").getBoolean("foregroundOwner"))
        rack.observe(JSONObject().put("foregroundOwner", true))
        assertTrue(wire.requests.last().getJSONObject("observation").getBoolean("foregroundOwner"))
        rack.close()
    }

    @Test fun `movement completion updates state without submitting another intent`() = runTest {
        val wire = Wire()
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        rack.observe(JSONObject())
        assertTrue(rack.state.value.active)
        val requestsBeforeCompletion = wire.requests.size
        wire.busy = false
        rack.observe(JSONObject())
        assertFalse(rack.state.value.active)
        assertEquals(listOf("observe"), wire.requests.drop(requestsBeforeCompletion).map { it.getString("kind") })
        rack.close()
    }

    @Test fun `mode and subsequent timing edits preserve shared mode and timed values`() = runTest {
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        rack.observe(JSONObject())
        rack.timing(FocusRackTimingEdit(durationMode = "fastest"))
        var transition = wire.requests.last().getJSONObject("timingUpdate")
        assertEquals("fastest", transition.getString("durationMode"))
        assertEquals(setOf("durationMode"), transition.keys().asSequence().toSet())
        assertEquals("timed", rack.state.value.durationMode) // Deliberately stale native snapshot.
        rack.timing(FocusRackTimingEdit(delay = "3", reverse = true))
        transition = wire.requests.last().getJSONObject("timingUpdate")
        assertFalse(transition.has("durationMode"))
        assertFalse(transition.has("duration"))
        assertEquals("bToA", transition.getString("direction"))
        assertEquals(3.0, transition.getDouble("delay"))
        rack.timing(FocusRackTimingEdit(durationMode = "timed"))
        assertEquals("timed", wire.requests.last().getJSONObject("timingUpdate").getString("durationMode"))
        rack.close()
    }

    @Test fun `stop acknowledges immediately while stale moving snapshots cannot clear it`() = runTest {
        val wire = Wire()
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        rack.observe(JSONObject().put("frameSequence", 18).put("frameAgeSeconds", .1))
        assertEquals("moving", rack.state.value.phase)
        rack.stop()
        assertEquals("stop", wire.requests.last().getString("kind"))
        assertEquals("stopping", rack.state.value.phase)
        assertFalse(rack.state.value.primaryEnabled)
        wire.busy = false; wire.phase = "uncertain"
        rack.observe(JSONObject())
        assertEquals("uncertain", rack.state.value.phase)
        rack.close()
        assertTrue(wire.closed)
    }

    @Test fun `nudge progress uses shared percent and survives pending stop until settlement`() = runTest {
        val wire = Wire()
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        rack.observe(JSONObject())
        assertNull(rack.state.value.nudgeProgress) // Older shared payloads omit the field.
        for (near in listOf(true, false)) {
            wire.nudgeProgress = JSONObject().put("towardNear", near).put("steps", 10).put("percent", 37)
            rack.observe(JSONObject())
            assertEquals(FocusRackNudgeProgressViewState(near, 10, 37), rack.state.value.nudgeProgress)
        }
        rack.stop()
        assertEquals("stopping", rack.state.value.phase)
        assertEquals(FocusRackNudgeProgressViewState(false, 10, 37), rack.state.value.nudgeProgress)
        wire.busy = false
        wire.phase = "stopped"
        wire.nudgeProgress = null
        rack.observe(JSONObject())
        assertNull(rack.state.value.nudgeProgress)
        assertFalse(rack.state.value.active)
        rack.close()
    }

    @Test fun `only validated timing bytes are persisted and restored`() = runTest {
        val prefs = TestSharedPreferences()
        val wire = Wire().apply {
            busy = false
            templates = """[{"name":"Slow","transition":{"fromMark":"A","toMark":"B","duration":24,"delay":2,"easing":"linear"}}]"""
        }
        val rack = FocusRackController(42, prefs,
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        rack.observe(JSONObject())
        assertEquals(setOf("focusRack.timingTemplates.v1"), prefs.all.keys)
        val saved = prefs.getString("focusRack.timingTemplates.v1", null)!!
        assertEquals(wire.templates, saved)
        assertFalse(saved.contains("stepPosition"))
        assertFalse(saved.contains("captures"))
        assertFalse(saved.contains("phase"))
        rack.loadTemplate(rack.templates.value.single())
        assertEquals("loadTemplate", wire.requests.last().getString("kind"))
        assertEquals("Slow", wire.requests.last().getJSONObject("template").getString("name"))
        rack.close()
        val restoredWire = Wire()
        val restored = FocusRackController(42, prefs,
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), restoredWire)
        restored.activate()
        assertEquals(saved, restoredWire.createdTemplates)
        restored.close()
    }

    @Test fun `typed intent forwarding preserves timing and raw frame identity without platform timestamps`() = runTest {
        val wire = Wire()
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        rack.observe(JSONObject().put("frameSequence", 19).put("frameAgeSeconds", .02))
        rack.timing(FocusRackTimingEdit(duration = "16.5", delay = "2.25", easing = "easeInOut", reverse = true))
        val request = wire.requests.last()
        val transition = request.getJSONObject("timingUpdate")
        assertEquals("bToA", transition.getString("direction"))
        assertEquals(16.5, transition.getDouble("duration"))
        assertEquals(2.25, transition.getDouble("delay"))
        assertEquals(19, request.getJSONObject("observation").getInt("frameSequence"))
        assertFalse(request.has("timestamp"))
        rack.nudge(true, 10)
        assertEquals(10, wire.requests.last().getInt("steps"))
        assertTrue(wire.requests.last().getBoolean("towardNear"))
        rack.primary()
        assertEquals(listOf("nudge", "primary"), wire.requests.takeLast(2).map { it.getString("kind") })
        rack.close()
        val count = wire.requests.size
        rack.primary()
        assertEquals(count, wire.requests.size)
    }
    @Test fun `explicit positioning uses its own shared intent after a timing edit`() = runTest {
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        rack.observe(JSONObject())
        rack.timing(FocusRackTimingEdit(duration = "10"))
        rack.goTo("B")
        val request = wire.requests.last()
        assertEquals("goTo", request.getString("kind"))
        assertEquals("B", request.getString("markID"))
        assertFalse(request.has("timingUpdate"))
        rack.close()
    }

    @Test fun `direct pull sends one atomic direction request`() = runTest {
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        val before = wire.requests.size
        rack.run("bToA")
        assertEquals(before + 1, wire.requests.size)
        assertEquals("run", wire.requests.last().getString("kind"))
        assertEquals("bToA", wire.requests.last().getString("direction"))
        assertFalse(wire.requests.last().has("timingUpdate"))
        rack.close()
    }

    @Test fun `AF effects use the admitted existing writer once and preserve reported confirmations`() = runTest {
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        var writes = 0
        val reported = JSONObject().put("sessionID", "camera-owner")
            .put("values", JSONObject().put("mode", "AF-S").put("area", "Auto").put("subject", "Off"))
            .put("focusIdle", true).put("focusResult", "UNKNOWN")
        rack.configureAFSettings { change, admitted ->
            assertTrue(admitted())
            assertEquals("mode", change.getString("property"))
            assertEquals("AF-F", change.getString("value"))
            writes += 1
            JSONObject(reported.toString()).put("values",
                JSONObject().put("mode", "AF-F").put("area", "Auto").put("subject", "Off"))
        }
        rack.activate()
        rack.observe(JSONObject().put("afSettings", reported))
        rack.openPanel()
        wire.afSettingsPending = true
        wire.afSettingsChange = JSONObject().put("id", 1).put("sessionID", "camera-owner")
            .put("property", "mode").put("expectedValue", "AF-S").put("value", "AF-F").put("restoring", false)
        rack.observe(JSONObject().put("afSettings", reported))
        rack.observe(JSONObject().put("afSettings", reported))
        testScheduler.runCurrent()
        assertEquals(1, writes)
        val complete = wire.requests.last { it.optString("kind") == "afSettingsComplete" }
        assertEquals("AF-F", complete.getJSONObject("afSettings").getJSONObject("values").getString("mode"))
        assertTrue(complete.getJSONObject("afSettings").getBoolean("focusIdle"))
        assertEquals("UNKNOWN", complete.getJSONObject("afSettings").getString("focusResult"))
        assertFalse(complete.has("afFailure"))
        assertTrue(rack.state.value.afSettingsPending)
        assertTrue(rack.closePanel())
        rack.observe(JSONObject().put("afSettings", reported))
        assertTrue(wire.requests.any { it.optString("kind") == "observe" })
        rack.close()
    }

    @Test fun `an unsent restore defers but a camera refusal ends the attempt`() = runTest {
        for (unsent in listOf(true, false)) {
            val wire = Wire().apply { busy = false }
            val rack = FocusRackController(42, TestSharedPreferences(), backgroundScope, wire)
            try {
                rack.configureAFSettings { _, _ ->
                    if (unsent) null else throw com.opencapture.opencine.nikon.CameraControlException.CommandRejected
                }
                rack.activate()
                wire.afSettingsChange = JSONObject().put("id", 1).put("restoring", true)
                rack.observe(JSONObject().put("afSettings", JSONObject().put("movie", true)))
                testScheduler.runCurrent()
                assertEquals(unsent, wire.requests.any { it.optString("kind") == "afSettingsDeferred" })
                assertEquals(!unsent, wire.requests.any { it.optString("kind") == "afSettingsComplete" && it.has("afFailure") })
            } finally { rack.close() }
        }
    }

    @Test fun `suspended AF writers propagate cancellation and complete with an unconfirmed outcome`() = runTest {
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        val result = CompletableDeferred<Unit>()
        lateinit var writerJob: Job
        val reported = JSONObject().put("sessionID", "camera-owner")
        rack.configureAFSettings { _, _ ->
            writerJob = requireNotNull(currentCoroutineContext()[Job])
            result.await()
            reported
        }
        rack.activate()
        wire.afSettingsChange = JSONObject().put("id", 1).put("sessionID", "camera-owner")
            .put("property", "mode").put("expectedValue", "AF-S").put("value", "AF-F")
            .put("restoring", false)
        try {
            rack.observe(JSONObject().put("afSettings", reported))
            testScheduler.runCurrent()
            assertFalse(writerJob.isCompleted)
            // Cancel the suspended operation without cancelling the controller's parent scope.
            result.cancel(CancellationException("Transport operation cancelled"))
            testScheduler.runCurrent()
            assertTrue(writerJob.isCancelled, "Cancellation must not become a normally completed write")
            val completion = wire.requests.single { it.optString("kind") == "afSettingsComplete" }
            assertEquals("AF setting change was cancelled before confirmation.", completion.getString("afFailure"))
            assertFalse(wire.requests.any { it.optString("kind") == "afSettingsDeferred" },
                "A cancelled writer may already have changed the camera")
        } finally {
            rack.close()
        }
    }

    @Test fun `closing during a suspended AF write sends no completion to the retired owner`() = runTest {
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        val result = CompletableDeferred<Unit>()
        var writerStopped = false
        rack.configureAFSettings { _, _ ->
            try { result.await(); JSONObject() } finally { writerStopped = true }
        }
        rack.activate()
        wire.afSettingsChange = JSONObject().put("id", 1)
        rack.observe(JSONObject().put("afSettings", JSONObject()))
        testScheduler.runCurrent()
        val before = wire.requests.size
        rack.close()
        testScheduler.runCurrent()
        assertTrue(writerStopped)
        assertTrue(wire.closed)
        assertEquals(before, wire.requests.size)
    }

    @Test fun `same value manual AF choice revokes an unsent automatic effect`() = runTest {
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        var writes = 0
        rack.configureAFSettings { _, _ -> writes += 1; JSONObject() }
        rack.activate()
        val input = JSONObject().put("afSettings", JSONObject().put("sessionID", "camera-owner"))
        rack.observe(input)
        wire.afSettingsPending = true
        wire.afSettingsChange = JSONObject().put("id", 1).put("sessionID", "camera-owner")
            .put("property", "mode").put("expectedValue", "AF-S").put("value", "AF-F").put("restoring", false)
        rack.observe(input)
        rack.manualAFSetting("mode")
        testScheduler.runCurrent()
        assertEquals(0, writes)
        assertTrue(wire.requests.any { it.optString("kind") == "afSettingsDeferred" })
        assertFalse(wire.requests.any { it.optString("kind") == "afSettingsComplete" })
        rack.close()
    }


    @Test fun `stale producer observations cannot admit an automatic AF write`() = runTest {
        val wire = Wire().apply { busy = false }
        var now = 1L
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire,
            observationNanos = { now })
        var writes = 0
        rack.configureAFSettings { _, _ -> writes += 1; JSONObject() }
        rack.activate()
        wire.afSettingsChange = JSONObject().put("id", 1).put("sessionID", "camera-owner")
            .put("property", "mode").put("expectedValue", "AF-S").put("value", "AF-F").put("restoring", false)
        rack.observe(JSONObject().put("afSettings", JSONObject().put("sessionID", "camera-owner")))
        now += 600_000_000
        testScheduler.runCurrent()
        assertEquals(0, writes)
        assertTrue(wire.requests.any { it.optString("kind") == "afSettingsDeferred" })
        rack.close()
    }


    @Test fun `interruption synchronously revokes automatic settings before the next coroutine hop`() = runTest {
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        var writes = 0
        rack.configureAFSettings { _, _ -> writes += 1; JSONObject() }
        rack.activate()
        wire.afSettingsChange = JSONObject().put("id", 1).put("sessionID", "camera-owner")
            .put("property", "mode").put("expectedValue", "AF-S").put("value", "AF-F").put("restoring", false)
        rack.observe(JSONObject().put("afSettings", JSONObject().put("foreground", true)))
        rack.interrupt()
        assertFalse(wire.requests.last().getJSONObject("afSettings").getBoolean("foreground"))
        testScheduler.runCurrent()
        assertEquals(0, writes)
        assertTrue(wire.requests.any { it.optString("kind") == "afSettingsDeferred" })
        rack.resumeAFSettings()
        assertEquals("resumeAFSettings", wire.requests.last().getString("kind"))
        rack.close()
    }

    @Test fun `fresh monitor return resumes service once without resuming under a cover`() = runTest {
        val wire = Wire().apply { busy = false }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        var writes = 0
        rack.configureAFSettings { _, _ -> writes += 1; JSONObject() }
        rack.activate()
        rack.observe(JSONObject().put("afSettings", JSONObject().put("foreground", true)))
        rack.interrupt()
        rack.observe(JSONObject().put("afSettings", JSONObject().put("foreground", false)))
        rack.resumeAFSettings(eligible = false)
        assertFalse(wire.requests.any { it.optString("kind") == "resumeAFSettings" })

        rack.observe(JSONObject().put("afSettings", JSONObject().put("foreground", true)))
        wire.afSettingsChange = JSONObject().put("id", 2).put("sessionID", "camera-owner")
            .put("property", "mode").put("expectedValue", "AF-S").put("value", "AF-F").put("restoring", false)
        rack.resumeAFSettings(eligible = true)
        rack.resumeAFSettings(eligible = true)
        testScheduler.runCurrent()
        assertEquals(1, wire.requests.count { it.optString("kind") == "resumeAFSettings" })
        val resume = wire.requests.first { it.optString("kind") == "resumeAFSettings" }
        assertTrue(resume.getJSONObject("afSettings").getBoolean("foreground"))
        assertEquals(1, writes)
        rack.close()
    }

    @Test fun `malformed snapshots stop safely without committing partial capabilities`() = runTest {
        for (field in listOf("canPause", "totalSteps")) {
            val wire = Wire()
            val rack = FocusRackController(42, TestSharedPreferences(),
                CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
            rack.activate()
            try {
                rack.observe(JSONObject())
                wire.mutateReply = { reply ->
                    val snapshot = reply.getJSONObject("state")
                    if (field == "canPause") snapshot.getJSONObject("capabilities").remove(field)
                    else snapshot.remove(field)
                }
                rack.observe(JSONObject())
                assertEquals("stop", wire.requests.last().getString("kind"))
                assertNotNull(rack.state.value.error)
                assertFalse(rack.state.value.canPause)
                assertFalse(rack.state.value.canNudge)
                assertFalse(rack.state.value.canCaptureA)
                assertFalse(rack.state.value.canCaptureB)
                assertFalse(rack.state.value.canGoToA)
                assertFalse(rack.state.value.canGoToB)
                assertFalse(rack.state.value.canEdit)
                assertFalse(rack.state.value.canReset)
                assertTrue(rack.state.value.canStop)
            } finally { rack.close() }
        }
    }

    @Test fun `a malformed AF effect ID aborts the write`() = runTest {
        val wire = Wire()
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        var writes = 0
        rack.configureAFSettings { _, _ -> writes += 1; JSONObject() }
        rack.activate()
        try {
            wire.mutateReply = { reply ->
                reply.put("afSettingsChange", JSONObject().put("id", "invalid"))
            }
            rack.observe(JSONObject().put("afSettings", JSONObject()))
            testScheduler.runCurrent()
            assertEquals(0, writes)
            assertEquals("stop", wire.requests.last().getString("kind"))
            assertNotNull(rack.state.value.error)
        } finally { rack.close() }
    }

    @Test fun `late malformed templates preserve stored settings`() = runTest {
        val prefs = TestSharedPreferences()
        prefs.edit().putString("focusRack.timingTemplates.v1", "[]")
            .putString("focusRack.calibration.v1", "original").apply()
        val wire = Wire()
        val rack = FocusRackController(42, prefs,
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        var writes = 0
        rack.configureAFSettings { _, _ -> writes += 1; JSONObject() }
        rack.activate()
        try {
            wire.mutateReply = { reply ->
                reply.put("templatesJSON", "replacement")
                    .put("calibrationJSON", "replacement")
                    .put("afSettingsChange", JSONObject().put("id", 1))
                    .put("templates", JSONArray().put(JSONObject()))
            }
            rack.observe(JSONObject().put("afSettings", JSONObject()))
            testScheduler.runCurrent()
            assertEquals(0, writes)
            assertEquals("[]", prefs.getString("focusRack.timingTemplates.v1", null))
            assertEquals("original", prefs.getString("focusRack.calibration.v1", null))
            assertEquals("stop", wire.requests.last().getString("kind"))
        } finally { rack.close() }
    }

    @Test fun `an optional absent snapshot still accepts ancillary template data`() = runTest {
        val wire = Wire().apply {
            mutateReply = { reply -> reply.put("state", JSONObject.NULL)
                .put("templates", JSONArray().put(JSONObject().put("name", "Slow"))) }
        }
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        rack.activate()
        try {
            rack.observe(JSONObject())
            assertEquals("Slow", rack.templates.value.single().name)
            assertNull(rack.state.value.error)
            assertFalse(wire.requests.any { it.optString("kind") == "stop" })
        } finally { rack.close() }
    }

    @Test fun `fresh valid observations recover reply failures without releasing lifecycle suspension`() = runTest {
        val wire = Wire()
        val rack = FocusRackController(42, TestSharedPreferences(),
            CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)), wire)
        var writes = 0
        rack.configureAFSettings { _, _ -> writes += 1; JSONObject() }
        rack.activate()
        try {
            wire.unavailable = true
            rack.observe(JSONObject())
            assertNotNull(rack.state.value.error)
            wire.unavailable = false
            wire.mutateReply = { it.put("afSettingsChange", JSONObject().put("id", 1)) }
            rack.observe(JSONObject().put("afSettings", JSONObject()))
            testScheduler.runCurrent()
            assertEquals(1, writes)
            rack.interrupt()
            wire.mutateReply = { it.put("afSettingsChange", JSONObject().put("id", 2)) }
            rack.observe(JSONObject().put("afSettings", JSONObject()))
            testScheduler.runCurrent()
            assertEquals(1, writes)
        } finally { rack.close() }
    }

}
