package dev.mate.assistant

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DotExperienceUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun threeDestinationNavigationAndQuietGuardAndPrivacyBadgeWork() {
        val context = composeRule.activity
        context.getSharedPreferences("welcome", Context.MODE_PRIVATE).edit().putBoolean("seen", true).apply()
        val app = context.applicationContext as MateApp
        val prevPrivacy = app.preferences.privacyMode
        app.preferences.privacyMode = true
        composeRule.activityRule.scenario.recreate()

        try {
            // Verify Pulse home & Privacy Mode badge
            composeRule.onNodeWithTag("nav_pulse").assertIsDisplayed()
            composeRule.onNodeWithTag("nav_missions").assertIsDisplayed()
            composeRule.onNodeWithTag("nav_mind").assertIsDisplayed()
            composeRule.onNodeWithTag("network_status_badge").assertTextContains("Privacy ON")

            // Navigate to Missions and verify Schedule + Standing Missions tabs
            composeRule.onNodeWithTag("nav_missions").performClick()
            composeRule.onNodeWithTag("schedule_input").assertIsDisplayed()
            composeRule.onNodeWithTag("missions_tab_1").performClick()
            composeRule.onNodeWithTag("mission_title_input").assertIsDisplayed()

            // Navigate to Mind -> Quiet Guard and verify Phone / WhatsApp / Records parity
            composeRule.onNodeWithTag("nav_mind").performClick()
            composeRule.onNodeWithTag("mind_segment_1").performClick()
            composeRule.onNodeWithText("Phone", substring = true).assertIsDisplayed()
            composeRule.onNodeWithText("WhatsApp", substring = true).assertIsDisplayed()
            composeRule.onNodeWithText("Records", substring = true).assertIsDisplayed()
        } finally {
            app.preferences.privacyMode = prevPrivacy
        }
    }

    @Test
    fun inlineApprovalCardAppearsAndResolvesOnPulse() {
        val app = composeRule.activity.applicationContext as MateApp
        val req = runBlocking {
            app.autonomy.enqueueApproval(
                graphId = "",
                nodeId = "",
                toolId = "comms.whatsapp",
                riskTier = dev.mate.tools.RiskTier.T2,
                title = "Send WhatsApp to Mama",
                summary = "Send 'On my way' to Mama",
                scopeSuggestion = "recipient:Mama"
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_pulse").performClick()
        composeRule.onNodeWithTag("approval_card_${req.id}").assertIsDisplayed()
        composeRule.onNodeWithTag("approval_once_${req.id}").performClick()
        composeRule.waitForIdle()

        val resolved = runBlocking { app.tasksStore.tasks().findApproval(req.id) }
        assertEquals("APPROVED_ONCE", resolved?.status)
    }
}
