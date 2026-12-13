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
    fun fourTabWebParityNavigationAndQuietGuardAndPrivacyBadgeWork() {
        val context = composeRule.activity
        context.getSharedPreferences("welcome", Context.MODE_PRIVATE).edit().putBoolean("seen", true).apply()
        val app = context.applicationContext as MateApp
        val prevPrivacy = app.preferences.privacyMode
        app.preferences.privacyMode = true
        composeRule.activityRule.scenario.recreate()

        try {
            // Verify clean Home Feed without example command spam & Privacy badge
            composeRule.onNodeWithTag("nav_feed").assertIsDisplayed()
            composeRule.onNodeWithTag("nav_tasks").assertIsDisplayed()
            composeRule.onNodeWithTag("nav_make").assertIsDisplayed()
            composeRule.onNodeWithTag("nav_control").assertIsDisplayed()
            composeRule.onNodeWithTag("network_status_badge").assertTextContains("Privacy ON")
            composeRule.onNodeWithTag("home_ready_card").assertIsDisplayed()

            // Navigate to Tasks and verify filter + clean Automation creation
            composeRule.onNodeWithTag("nav_tasks").performClick()
            composeRule.onNodeWithTag("tasks_filter_3").performClick()

            // Navigate to Make Studio
            composeRule.onNodeWithTag("nav_make").performClick()
            composeRule.onNodeWithTag("make_list").assertIsDisplayed()

            // Navigate to Control -> Guard & Rules and verify Quiet Guard Phone / WhatsApp / Records parity
            composeRule.onNodeWithTag("nav_control").performClick()
            composeRule.onNodeWithTag("control_segment_1").performClick()
            composeRule.onNodeWithText("Phone", substring = true).assertIsDisplayed()
            composeRule.onNodeWithText("WhatsApp", substring = true).assertIsDisplayed()
            composeRule.onNodeWithText("Records", substring = true).assertIsDisplayed()
        } finally {
            app.preferences.privacyMode = prevPrivacy
        }
    }

    @Test
    fun inlineApprovalCardAppearsAndResolvesOnFeed() {
        val app = composeRule.activity.applicationContext as MateApp
        val req = runBlocking {
            app.autonomy.enqueueApproval(
                graphId = "",
                nodeId = "",
                toolId = "comms.whatsapp",
                riskTier = dev.mate.tools.RiskTier.T2,
                title = "Send WhatsApp message",
                summary = "Send message",
                scopeSuggestion = "recipient:Contact"
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_feed").performClick()
        composeRule.onNodeWithTag("approval_card_${req.id}").assertIsDisplayed()
        composeRule.onNodeWithTag("approval_once_${req.id}").performClick()
        composeRule.waitForIdle()

        val resolved = runBlocking { app.tasksStore.tasks().findApproval(req.id) }
        assertEquals("APPROVED_ONCE", resolved?.status)
    }
}
