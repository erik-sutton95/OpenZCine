package com.opencapture.openzcine

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opencapture.opencine.nikon.NikonFocusPullMode
import com.opencapture.openzcine.bridge.SwiftCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** SIMULATED live accessory with the real AF panel and a command-recording Timed owner. */
@RunWith(AndroidJUnit4::class)
class FocusRackEntrySmokeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun stagedSwiftCoreRejectsUnboundAndRetiredRackOwners() {
        assertTrue(SwiftCore.isAvailable)
        assertNull(SwiftCore.focusRackCreate(0L, "[]"))
        SwiftCore.focusRackClose("retired")
        assertNull(SwiftCore.focusRackStep("retired", """{"kind":"poll"}"""))
    }

    @Test fun singleFocusPanelKeepsAfMarksAndOpensTheTimedLeaseOnlyOnExplicitSelection() {
        compose.settlePortrait()
        val host = FocusPullHost().apply { add(0.25, 0.75) }
        val afMarks = host.points
        val fixture = TimedPanelFixture()
        compose.setContent {
            val accessory = host.accessory(unavailable = null, locked = { fixture.locked },
                switchTimed = {
                    fixture.commands += if (it) "open" else "close"
                    true
                }, timedActive = fixture.state.active,
                timedContent = { compact, modes, select ->
                    fixture.Panel(compact, modes, select) { host.expanded = it }
                }, run = { fixture.commands += "run AF" })
            Box(Modifier.size(300.dp, if (accessory.isExpanded) 420.dp else 112.dp)) {
                if (accessory.isExpanded) accessory.expanded(420f) else accessory.compact()
            }
        }
        compose.onNodeWithTag("focusPull.edit").performClick()
        compose.onNodeWithContentDescription("SEQ").assertIsSelected()
        compose.onNodeWithContentDescription("PULL").performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), fixture.commands) }
        compose.onNodeWithContentDescription("TIMED").performClick()
        compose.onNodeWithTag("focusRack.expanded").assertIsDisplayed()
        compose.savePortraitEvidence("timed-panel-portrait")
        compose.onNodeWithTag("focusRack.expand").performClick()
        compose.onNodeWithTag("focusRack.compact").assertIsDisplayed()
        compose.onNodeWithTag("focusRack.expand").performClick()
        compose.runOnIdle { assertEquals(listOf("open"), fixture.commands) }
        compose.onNodeWithContentDescription("SEQ").performClick()
        compose.onNodeWithTag("focusPull.done").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf("open", "close"), fixture.commands)
            assertEquals(afMarks, host.points)
            assertEquals(NikonFocusPullMode.SEQUENCE, host.mode)
        }
    }
}
