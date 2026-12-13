package com.opencapture.openzcine

import android.content.SharedPreferences
import android.graphics.Bitmap
import com.opencapture.opencine.appkit.MonitorControlModel
import com.opencapture.opencine.appkit.MonitorDisplayMode
import com.opencapture.opencine.appkit.MonitorOperatorSessionModel
import com.opencapture.opencine.core.SettingKey
import com.opencapture.opencine.nikon.LiveFocusInfo
import com.opencapture.opencine.nikon.CameraPropertySnapshot
import com.opencapture.openzcine.bridge.SwiftCore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong

/** Raw real-frame metadata only; Swift owns all focus eligibility decisions. */
internal fun focusRackFocusJSON(focus: LiveFocusInfo?): JSONObject? =
    focus?.takeUnless { it.isDebugFixture }?.let {
        JSONObject().put("trackingAFActive", it.trackingAFActive)
            .put("subjectDetectionActive", it.subjectDetectionActive)
            .put("boxCount", it.boxes.size)
            .put("selectedBoxIndex", it.selectedBoxIndex ?: JSONObject.NULL)
    }

/** Rechecks the exact prepared readback tuple at the existing serialized send boundary. */
internal fun focusAFSettingsReadbacksMatch(expected: JSONObject, actual: CameraPropertySnapshot): Boolean =
    actual.captureSelector == "video" && listOf("mode" to actual.focusMode,
        "area" to actual.focusArea, "subject" to actual.focusSubject).all { (key, value) ->
        value != null && !expected.isNull(key) && expected.optString(key) == value
    }

/** Native transport to a Swift runner; this boundary never exposes camera command actions. */
internal interface FocusRackWirePort {
    fun create(connectionOwner: Long, templates: String): String?
    fun step(owner: String, request: String): String?
    fun close(owner: String)
}
private object NativeFocusRackWire : FocusRackWirePort {
    override fun create(connectionOwner: Long, templates: String): String? =
        if (SwiftCore.isAvailable) SwiftCore.focusRackCreate(connectionOwner, templates) else null
    override fun step(owner: String, request: String): String? = SwiftCore.focusRackStep(owner, request)
    override fun close(owner: String) = SwiftCore.focusRackClose(owner)
}

/** The control and display models outlive individual camera owners. Bind each hook only at model creation. */
internal class FocusRackHooks {
    var current: FocusRackController? = null

    fun bind(control: MonitorControlModel) {
        control.onSettingQueued = { key ->
            if (key == SettingKey.FOCUS_MODE) current?.manualAFSetting("mode")
            if (key == SettingKey.FOCUS_MODE || key == SettingKey.FOCUS_POINT) current?.externalFocus()
        }
        control.onRecordingStopRequested = { current?.stop() }
    }

    fun bind(display: MonitorOperatorSessionModel) {
        display.onLockWillChange = { current?.interfaceLocked(it) }
        display.onModeWillChange = { if (it == MonitorDisplayMode.COMMAND) current?.interrupt() }
        display.onEditingWillBegin = { current?.interrupt() }
    }
}

/** Main-thread shell adapter: forwards observations/intents, thumbnails and timing-template bytes. */
internal class FocusRackController(private val connectionOwner: Long, private val preferences: SharedPreferences,
    private val scope: CoroutineScope, private val wire: FocusRackWirePort = NativeFocusRackWire,
    private val observationNanos: () -> Long = System::nanoTime,
) {
    private var owner: String? = null
    private val mutableState = MutableStateFlow(FocusRackViewState())
    val state: StateFlow<FocusRackViewState> = mutableState
    private val mutableThumbnails = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val thumbnails: StateFlow<Map<String, Bitmap>> = mutableThumbnails
    private val mutableTemplates = MutableStateFlow<List<FocusRackTimingViewState>>(emptyList())
    val templates: StateFlow<List<FocusRackTimingViewState>> = mutableTemplates
    private var observation: JSONObject? = null
    @Volatile private var closed = false
    private var poller: Job? = null
    private var persistedTemplates: String? = null
    private var persistedCalibration: String? = null
    private var pendingCapture: Triple<String, Long, Bitmap>? = null
    private var captures: Map<String, Long> = emptyMap()
    private var stopPending = false
    @Volatile private var locked = false
    private val afInput = AtomicReference<String?>(null)
    private val afInputAt = AtomicLong(0)
    @Volatile private var afSuspended = false
    private var afWriter: (suspend (JSONObject, () -> Boolean) -> JSONObject?)? = null
    private var afWriteJob: Job? = null
    private var afEffectID: Long? = null
    /** A null readback means admission expired before dispatch. Camera errors must throw. */
    fun configureAFSettings(writer: suspend (JSONObject, () -> Boolean) -> JSONObject?) { afWriter = writer }

    /** Manual intent retires ownership before even a same-value picker write can be queued. */
    fun manualAFSetting(property: String) {
        send("manualAFSetting", JSONObject().put("afProperty", property))
    }

    fun interfaceLocked(value: Boolean) {
        locked = value
        send(if (value) "lockInterface" else "unlockInterface")
    }

    fun openPanel(): Boolean {
        if (closed || locked) return false
        afSuspended = false
        activate()
        if (owner == null) return false
        send("openPanel")
        return true
    }
    /** Returning to an eligible monitor resumes settings service without replaying interrupted work. */
    fun resumeAFSettings(eligible: Boolean = true) {
        if (!eligible || !afSuspended) return
        afSuspended = false
        send("resumeAFSettings")
    }

    /** Allocates the inert native owner only when the operator first opens Focus Rack. */
    fun activate() {
        if (closed) return
        if (owner == null) {
            owner = runCatching { wire.create(connectionOwner,
                preferences.getString(TEMPLATES_KEY, "[]") ?: "[]") }.getOrNull()
            if (owner != null) preferences.getString(CALIBRATION_KEY, null)?.let {
                persistedCalibration = it
                send("loadCalibration", JSONObject().put("calibrationJSON", it))
            }
        }
        if (owner == null) {
            mutableState.value = state.value.copy(error = "Focus Rack is unavailable in this build.")
            return
        }
        if (poller?.isActive != true) poller = scope.launch {
            while (!closed) { send("poll"); delay(100) }
        }
    }

    fun observe(value: JSONObject) {
        observation = value
        afInput.set(value.optJSONObject("afSettings")?.toString())
        afInputAt.set(observationNanos())
        send("observe")
    }
    fun capture(id: String, candidate: Pair<Long, Bitmap>?) {
        if (candidate == null) return
        pendingCapture = Triple(id, candidate.first, candidate.second)
        send("capture", JSONObject().put("markID", id).put("expectedFrameSequence", candidate.first))
    }
    fun nudge(near: Boolean, steps: Int) = send("nudge", JSONObject().put("towardNear", near).put("steps", steps))
    fun pause() = send("pause")
    fun resume() = send("resume")
    fun primary() = send("primary")
    fun run(direction: String) = send("run", JSONObject().put("direction", direction))
    fun goTo(mark: String) = send("goTo", JSONObject().put("markID", mark))
    fun calibrate() = send("calibrate")
    fun stop() {
        stopPending = state.value.active
        if (stopPending) mutableState.value = state.value.copy(phase = "stopping", primaryEnabled = false)
        send("stop")
    }
    fun reset() = send("reset")
    fun externalFocus() = send("externalFocus")
    fun interrupt() {
        afSuspended = true
        observation?.put("foregroundOwner", false)
        observation?.optJSONObject("afSettings")?.let {
            it.put("foreground", false)
            afInput.set(it.toString())
            afInputAt.set(observationNanos())
        }
        send("interrupt")
    }
    fun closePanel(): Boolean {
        observation?.put("foregroundOwner", false)
        pendingCapture = null
        send("closePanel")
        mutableThumbnails.value = emptyMap()
        return true
    }
    fun timing(edit: FocusRackTimingEdit) {
        val update = JSONObject()
        for ((name, value) in listOf("duration" to edit.duration, "delay" to edit.delay)) {
            if (value != null) {
                val seconds = value.toDoubleOrNull()
                if (seconds == null || !seconds.isFinite()) {
                    mutableState.value = state.value.copy(error = "Enter a number for duration and delay.")
                    return
                }
                update.put(name, seconds)
            }
        }
        edit.easing?.let { update.put("easing", it) }
        edit.durationMode?.let { update.put("durationMode", it) }
        edit.reverse?.let { update.put("direction", if (it) "bToA" else "aToB") }
        send("updateTiming", JSONObject().put("timingUpdate", update))
    }
    fun saveTemplate(name: String) = send("saveTemplate", JSONObject().put("name", name))
    fun loadTemplate(template: FocusRackTimingViewState) = send("loadTemplate", JSONObject().put("template", JSONObject(template.json)))
    fun deleteTemplate(template: FocusRackTimingViewState) = send("deleteTemplate", JSONObject().put("name", template.name))

    fun close() {
        if (closed) return
        closed = true
        poller?.cancel()
        afWriteJob?.cancel()
        afInput.set(null)
        owner?.let(wire::close)
        pendingCapture = null
        mutableThumbnails.value = emptyMap()
    }

    private fun send(kind: String, request: JSONObject = JSONObject()) {
        if (closed) return
        if (locked && kind in setOf("openPanel", "capture", "nudge", "goTo", "run", "calibrate", "primary", "resume",
            "reset", "updateTiming", "loadTemplate", "saveTemplate", "deleteTemplate")) return
        val handle = owner ?: return
        request.put("kind", kind)
        observation?.let {
            request.put("observation", it)
            if (!request.has("afSettings")) it.optJSONObject("afSettings")?.let { input -> request.put("afSettings", input) }
        }
        val reply = runCatching {
            wire.step(handle, request.toString())?.let { decodeReply(JSONObject(it)) }
        }.getOrNull()
        if (reply == null) {
            unavailableReply(handle)
            return
        }
        reply.state?.let { state ->
            val validCaptures = state.marks.associate { it.id to it.revision }
            mutableThumbnails.value = mutableThumbnails.value.filterKeys { validCaptures[it] == captures[it] }
            pendingCapture?.let { (id, sequence, image) ->
                state.marks.firstOrNull { it.id == id && it.frameSequence == sequence && captures[id] != it.revision }?.let {
                    mutableThumbnails.value = mutableThumbnails.value + (id to image)
                    pendingCapture = null
                }
            }
            captures = validCaptures
            stopPending = reply.stopPending
            mutableState.value = state
        }
        reply.afChange?.let(::executeAFSetting)
        reply.savedTemplates?.let { saved ->
            if (saved != persistedTemplates) {
                // Swift validates and emits this timing-only schema; store its bytes verbatim.
                preferences.edit().putString(TEMPLATES_KEY, saved).apply()
                persistedTemplates = saved
            }
        }
        reply.calibration?.let { checkpoint ->
            if (checkpoint != persistedCalibration) {
                preferences.edit().putString(CALIBRATION_KEY, checkpoint).apply()
                persistedCalibration = checkpoint
            }
        }
        reply.templates?.let { mutableTemplates.value = it }
    }

    private data class DecodedReply(val state: FocusRackViewState?, val stopPending: Boolean,
        val afChange: JSONObject?, val savedTemplates: String?, val calibration: String?,
        val templates: List<FocusRackTimingViewState>?)

    // A malformed late field must not accept partial state, persist settings or queue a writer.
    private fun decodeReply(reply: JSONObject): DecodedReply {
        var nextStopPending = stopPending
        val state = reply.optJSONObject("state")?.let { snapshot ->
            val caps = snapshot.getJSONObject("capabilities")
            val primary = snapshot.getJSONObject("primary")
            val transition = snapshot.getJSONObject("transition")
            val programMarks = snapshot.getJSONObject("program").getJSONArray("marks")
            val markPositions = (0 until programMarks.length()).associate { index ->
                programMarks.getJSONObject(index).let { it.getString("id") to it.getInt("stepPosition") }
            }
            val identities = snapshot.getJSONArray("captures")
            val marks = (0 until identities.length()).mapNotNull { index ->
                val mark = identities.getJSONObject(index)
                val id = mark.getString("markID")
                markPositions[id]?.let { position -> FocusRackMarkViewState(id, position,
                    mark.getLong("revision"), mark.getLong("frameSequence")) }
            }
            val sharedBusy = snapshot.getBoolean("busy")
            nextStopPending = stopPending && sharedBusy
            FocusRackViewState(
                canChangeFocusMode = reply.optBoolean("canChangeFocusMode") && !nextStopPending,
                reconnectRequired = snapshot.optBoolean("reconnectRequired"),
                modeSwitchPending = reply.optBoolean("modeSwitchPending"),
                afSettingsPending = reply.optBoolean("afSettingsPending"),
                afSettingsRestoring = reply.optBoolean("afSettingsRestoring"),
                canYieldToPhotoFocus = reply.optBoolean("canYieldToPhotoFocus"),
                afSettingsFailure = reply.nullableString("afSettingsFailure"),
                phase = if (nextStopPending) "stopping" else snapshot.getString("phase"),
                phaseTitle = reply.optString("phaseTitle", ""), playbackDetail = reply.nullableString("playbackDetail"),
                canResume = caps.optBoolean("canResume"), referenceValid = snapshot.optBoolean("referenceValid"),
                message = snapshot.getString("message"), recovery = snapshot.nullableString("recoveryInstruction"),
                admissionMessage = snapshot.nullableString("admissionMessage"),
                error = reply.nullableString("error") ?: snapshot.nullableString("admissionMessage"),
                position = if (snapshot.isNull("stepPosition")) null else snapshot.getInt("stepPosition"), marks = marks,
                fromMark = transition.getString("fromMark"), toMark = transition.getString("toMark"),
                duration = transition.getDouble("duration"), delay = transition.getDouble("delay"), easing = transition.getString("easing"),
                recording = observation?.opt("recording") as? Boolean,
                durationMode = transition.optString("durationMode", "timed"),
                estimatedDuration = if (snapshot.isNull("estimatedDuration")) null else snapshot.getDouble("estimatedDuration"),
                timingWarning = snapshot.nullableString("timingWarning"),
                timingWarningIsEstimate = snapshot.optBoolean("timingWarningIsEstimate"),
                primaryTitle = primary.getString("title"), primaryDetail = primary.nullableString("detail"),
                pullAToB = snapshot.optJSONObject("pullAToB")?.action(nextStopPending),
                pullBToA = snapshot.optJSONObject("pullBToA")?.action(nextStopPending),
                calibration = snapshot.optJSONObject("calibration")?.action(nextStopPending),
                preparationRecommended = snapshot.optBoolean("preparationRecommended"),
                preparingLens = snapshot.optBoolean("preparingLens"),
                playbackInstruction = snapshot.nullableString("playbackInstruction"),
                canGoToA = caps.optBoolean("canGoToA"), canGoToB = caps.optBoolean("canGoToB"), primaryEnabled = primary.getBoolean("enabled") && !nextStopPending,
                canCaptureA = caps.getBoolean("canCaptureA"), canCaptureB = caps.getBoolean("canCaptureB"),
                canNudge = caps.getBoolean("canNudge"), canEdit = caps.getBoolean("canEditTiming"),
                canReset = caps.getBoolean("canReset"), canAutofocus = caps.optBoolean("canAutofocus"), canPause = caps.getBoolean("canPause"), canStop = caps.getBoolean("canStop"), active = snapshot.getBoolean("busy"),
                completed = snapshot.getInt("completedSteps"), total = snapshot.getInt("totalSteps"),
                remainingDelay = snapshot.optDouble("remainingDelay", 0.0),
                nudgeProgress = snapshot.optJSONObject("nudgeProgress")?.let {
                    FocusRackNudgeProgressViewState(it.getBoolean("towardNear"), it.getInt("steps"), it.getInt("percent"))
                })
        }
        val afChange = reply.optJSONObject("afSettingsChange")?.also { change ->
            change.getLong("id")
            reply.optJSONObject("afSettingsExpectedValues")?.let { change.put("expectedValues", it) }
        }
        val templates = reply.optJSONArray("templates")?.let { values ->
            (0 until values.length()).map { index ->
                values.getJSONObject(index).let { FocusRackTimingViewState(it.getString("name"), it.toString()) }
            }
        }
        return DecodedReply(state, nextStopPending, afChange,
            reply.optString("templatesJSON").takeIf { it.isNotEmpty() && it != "null" },
            reply.nullableString("calibrationJSON"), templates)
    }

    private fun unavailableReply(handle: String) {
        // Fresh observations can restore reply admission; lifecycle suspension remains separate.
        afInput.set(null)
        // Stop stays synchronous even when the reply cannot be decoded.
        runCatching { wire.step(handle, "{\"kind\":\"stop\"}") }
        mutableState.value = state.value.copy(error = "Focus Rack is unavailable; stop requested.",
            primaryEnabled = false, canChangeFocusMode = false, canAutofocus = false,
            canCaptureA = false, canCaptureB = false,
            canNudge = false, canEdit = false, canReset = false, canGoToA = false,
            canGoToB = false, canPause = false, canResume = false, canStop = true,
            pullAToB = state.value.pullAToB?.copy(enabled = false),
            pullBToA = state.value.pullBToA?.copy(enabled = false),
            calibration = state.value.calibration?.copy(enabled = false))
    }
    private fun executeAFSetting(change: JSONObject) {
        val id = change.getLong("id")
        if (afEffectID == id || afWriteJob?.isActive == true) return
        val handle = owner ?: return
        val writer = afWriter ?: return
        afEffectID = id
        val changeJSON = change.toString()
        val admitted = {
            val input = afInput.get()
            val age = observationNanos() - afInputAt.get()
            !closed && !locked && !afSuspended && input != null && age in 0..500_000_000L && runCatching {
                val request = JSONObject().put("kind", "afSettingsAdmission")
                    .put("afChange", JSONObject(changeJSON)).put("afSettings", JSONObject(input))
                wire.step(handle, request.toString())?.let(::JSONObject)?.optBoolean("allowed") == true
            }.getOrDefault(false)
        }
        afWriteJob = scope.launch {
            try {
                val confirmed = if (admitted()) writer(change, admitted) else null
                if (confirmed == null) {
                    send("afSettingsDeferred", JSONObject().put("afChange", change))
                } else {
                    afInput.set(confirmed.toString())
                    afInputAt.set(observationNanos())
                    observation?.put("afSettings", confirmed)
                    send("afSettingsComplete", JSONObject().put("afChange", change).put("afSettings", confirmed))
                }
            } catch (cancelled: CancellationException) {
                // The camera may have changed already; retire the effect without claiming a readback.
                send("afSettingsComplete", JSONObject().put("afChange", change)
                    .put("afFailure", "AF setting change was cancelled before confirmation."))
                throw cancelled
            } catch (error: Exception) {
                send("afSettingsComplete", JSONObject().put("afChange", change)
                    .put("afFailure", error.message ?: "The camera did not confirm the AF setting."))
            } finally {
                afWriteJob = null
            }
        }
    }

    private fun JSONObject.action(stopping: Boolean): FocusRackActionViewState = FocusRackActionViewState(
        getString("title"), nullableString("detail"), getBoolean("enabled") && !stopping,
        nullableString("disabledReason"))
    private fun JSONObject.nullableString(key: String): String? = if (!has(key) || isNull(key)) null else getString(key)
    private companion object {
        const val TEMPLATES_KEY = "focusRack.timingTemplates.v1"
        const val CALIBRATION_KEY = "focusRack.calibration.v1"
    }
}
