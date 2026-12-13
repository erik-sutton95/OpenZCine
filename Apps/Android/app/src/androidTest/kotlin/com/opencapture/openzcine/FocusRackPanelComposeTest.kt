package com.opencapture.openzcine

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** SIMULATED controller replies. No camera driver or live session is required. */
@RunWith(AndroidJUnit4::class)
class FocusRackPanelComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val fixture = TimedPanelFixture()
    private fun mount(compact: Boolean = false) {
        compose.setContent {
            Box(Modifier.size(300.dp, if (compact) 112.dp else 360.dp)) { fixture.Panel(compact) }
        }
    }

    private fun control(key: String) = compose.onNodeWithTag("focusRack." + key)

    @Test fun markTapGoesToAnExistingMarkAndHoldReplacesItWithoutAlsoGoing() {
        compose.settleLandscape()
        mount()
        val mark = control("mark.A").performScrollTo().assertWidthIsAtLeast(44.dp).assertHeightIsAtLeast(44.dp)
        mark.performClick()
        compose.runOnIdle {
            assertEquals(listOf("save A"), fixture.commands)
            fixture.state = fixture.state.copy(marks = listOf(FocusRackMarkViewState("A", 0, 1, 1)), canGoToA = true)
        }
        mark.performClick()
        mark.performTouchInput { longClick() }
        compose.runOnIdle { assertEquals(listOf("save A", "go A", "save A"), fixture.commands) }
        compose.saveLandscapeEvidence("timed-mark-landscape")
    }

    @Test fun rampDialsSendOnlyTheChosenFieldAndLockDismissesTheEditor() {
        mount()
        control("ramp").performScrollTo().performClick()
        control("duration").performSemanticsAction(SemanticsActions.SetProgress) { it(4.5f) }
        control("delay").performSemanticsAction(SemanticsActions.SetProgress) { it(1.5f) }
        compose.runOnIdle {
            assertEquals(listOf(FocusRackTimingEdit(duration = "4.5", durationMode = "timed"),
                FocusRackTimingEdit(delay = "1.5")), fixture.edits)
            fixture.locked = true
        }
        control("delay").assertDoesNotExist()
        control("ramp").assertIsNotEnabled()
        control("mark.A").assertIsNotEnabled()
    }

    @Test fun nudgesRespectDirectionAndTheSharedLensReadiness() {
        mount()
        control("nudge.1").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Far").performScrollTo().performClick()
        control("nudge.10").performScrollTo().performClick()
        control("nudge.100").performScrollTo().performClick()
        control("calibrate").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf("near 1", "far 10", "far 100", "prepare"), fixture.commands)
            fixture.state = fixture.state.copy(afSettingsPending = true)
        }
        control("calibrate").assertIsNotEnabled()
        control("nudge.1").assertIsNotEnabled()
        control("pull.aToB").assertIsNotEnabled()
    }

    @Test fun predictedTimingIsShownOnceAndCompletionDoesNotEraseTheNextEstimate() {
        val forecast = "3 s target · ~13.88 s"
        fixture.state = fixture.state.copy(estimatedDuration = 13.88, playbackDetail = forecast,
            timingWarning = forecast, timingWarningIsEstimate = true)
        mount()
        compose.onAllNodesWithText(forecast).assertCountEquals(1)
        control("status").assertTextEquals(forecast)
        val actual = "Last move took 14 s"
        compose.runOnIdle {
            fixture.state = fixture.state.copy(timingWarning = actual, timingWarningIsEstimate = false)
        }
        control("status").assertTextEquals(actual)
        control("estimate").performScrollTo().assertTextEquals(forecast)
    }

    @Test fun timingTemplateLoadRequiresAcknowledgingLossOfMarks() {
        mount()
        control("options").performScrollTo().performClick()
        control("saveTemplate").performScrollTo().performClick()
        control("name").performTextReplacement("Close")
        control("confirm").performClick()
        control("template.0").performScrollTo().performClick()
        compose.onNodeWithText("Loading a template clears both marks.").assertIsDisplayed()
        control("cancel").performClick()
        compose.runOnIdle { assertEquals(listOf("save Close"), fixture.commands) }
        control("template.0").performScrollTo().performClick()
        control("confirm").performClick()
        control("delete.0").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("save Close", "load Wide", "delete Wide"), fixture.commands) }
    }

    @Test fun lockedMovingTransportOnlyAllowsPauseAndStopAndUnlockRequiresExplicitResume() {
        compose.settleLandscape()
        fixture.state = fixture.state.copy(active = true, phase = "moving", phaseTitle = "Moving",
            canPause = true, canStop = true, timingWarning = "This lens needs longer than the requested duration.")
        fixture.locked = true
        mount(compact = true)
        control("expand").assertDoesNotExist()
        control("pull.aToB").assertDoesNotExist()
        control("status").assertTextContains("This lens needs longer", substring = true)
        control("pause").assertHeightIsAtLeast(44.dp).assertIsDisplayed().performClick()
        compose.runOnIdle { fixture.state = fixture.state.copy(phase = "paused", phaseTitle = "Paused", canResume = true) }
        control("resume").assertIsNotEnabled()
        control("stop").assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(44.dp)
        compose.saveLandscapeEvidence("timed-locked")
        compose.runOnIdle { fixture.locked = false }
        control("resume").assertIsEnabled()
        compose.runOnIdle { assertEquals(listOf("pause"), fixture.commands) }
        control("resume").performClick()
        compose.runOnIdle { fixture.locked = true }
        control("stop").performClick()
        compose.runOnIdle { assertEquals(listOf("pause", "resume", "stop"), fixture.commands) }
    }

    @Test fun compactPortraitRetainsBothDirectionsAndTheSharedRecoveryMessage() {
        compose.settlePortrait()
        mount(compact = true)
        control("pull.aToB").assertIsDisplayed().performClick()
        control("pull.bToA").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf("aToB", "bToA"), fixture.commands)
            fixture.state = fixture.state.copy(reconnectRequired = true, recovery = "Reconnect the camera.")
        }
        control("status").assertIsDisplayed().assertTextEquals("Reconnect the camera.")
        control("pull.aToB").assertIsNotEnabled()
        compose.savePortraitEvidence("timed-recovery")
    }
}

internal class TimedPanelFixture {
    val commands = mutableListOf<String>()
    val edits = mutableListOf<FocusRackTimingEdit>()
    var locked by mutableStateOf(false)
    var state by mutableStateOf(FocusRackViewState(
        canChangeFocusMode = true, phaseTitle = "Set marks", referenceValid = true, message = "SIMULATED",
        canCaptureA = true, canCaptureB = true, canNudge = true, canEdit = true, canReset = true,
        calibration = FocusRackActionViewState("Prepare lens", null, true),
        pullAToB = FocusRackActionViewState("Run A to B", null, true),
        pullBToA = FocusRackActionViewState("Run B to A", null, true),
    ))

    @Composable fun Panel(compact: Boolean, modes: List<String> = listOf("PULL", "SEQ", "TIMED"),
        select: (Int) -> Unit = {}, expand: (Boolean) -> Unit = {}) {
        FocusRackPanel(
            state, emptyMap(), listOf(FocusRackTimingViewState("Wide", "{}")), compact, modes, select,
            onExpanded = expand, onCapture = { commands += "save " + it },
            onNudge = { near, steps -> commands += (if (near) "near " else "far ") + steps },
            onTiming = { edits += it }, onPause = { commands += "pause" }, onResume = { commands += "resume" },
            onStop = { commands += "stop" }, onReset = { commands += "reset" },
            onSave = { commands += "save " + it }, onLoad = { commands += "load " + it.name },
            onDelete = { commands += "delete " + it.name }, setupEnabled = !locked,
            onGoTo = { commands += "go " + it }, onRun = { commands += it },
            onCalibrate = { commands += "prepare" }, onRetry = { commands += "retry" },
        )
    }
}
