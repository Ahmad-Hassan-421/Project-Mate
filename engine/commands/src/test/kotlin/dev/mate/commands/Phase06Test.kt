package dev.mate.commands

import org.junit.Assert.*
import org.junit.Test

class Phase06Test {
    @Test fun gestureAxesStayIndependent() {
        val up = GestureDirection.Up.path(10, 100, 490, 1100, false)
        val down = GestureDirection.Down.path(10, 100, 490, 1100, false)
        val right = GestureDirection.Right.path(10, 100, 490, 1100, false)
        assertEquals(250f, up.startX, .01f)
        assertEquals(up.startX, up.endX, 0f)
        assertEquals(900f, up.startY, .01f)
        assertEquals(300f, up.endY, .01f)
        assertEquals(up.endY, down.startY, 0f)
        assertEquals(up.startY, down.endY, 0f)
        assertEquals(right.startY, right.endY, 0f)
        assertTrue(right.startX > right.endX)
    }

    @Test fun registeredPhrasesResolveToHandlers() {
        for (feature in CommandRegistry.features) for (phrase in feature.phrases) {
            assertFalse(phrase, AgentParser.parse(phrase) is AgentCommand.Unknown)
            feature.command?.let { assertEquals(phrase, it, AgentParser.parse(phrase)) }
        }
        assertEquals(AgentCommand.Scroll("up"), AgentParser.parse("Up"))
        assertEquals(AgentCommand.Scroll("down"), AgentParser.parse("Down"))
        assertEquals(AgentCommand.Facts(Command.SLEEP), AgentParser.parse("Sleep"))
        assertEquals(AgentCommand.Explore("names"), AgentParser.parse("Refresh names"))
        assertEquals(AgentCommand.Explore("hide names"), AgentParser.parse("Hide names"))
    }

    @Test fun outgoingTextIsLiteralAndCannotBeParsedAsAnotherAction() {
        val exact = "Wait, then open Settings and call X.  Thanks!"
        assertEquals(AgentCommand.Communicate(CommunicationKind.Message, "Fixture Contact", exact, CommunicationPolicy.whatsappPackage),
            AgentParser.parse("Send Fixture Contact a WhatsApp message saying $exact"))
        assertEquals(AgentCommand.Communicate(CommunicationKind.VoiceCall, "Fixture Contact"),
            AgentParser.parse("Open WhatsApp, select Fixture Contact and call"))
        assertTrue(AgentParser.parse("Someone wrote send a message") is AgentCommand.Unknown)
        assertTrue(AgentParser.parse("Send a message") is AgentCommand.Clarify)
    }

    @Test fun exactRecipientRejectsDuplicatesAndNearMatches() {
        assertEquals(listOf(1), CommunicationPolicy.exactRecipients("Test Contact", listOf("Test Contacts", "TEST  CONTACT")))
        assertEquals(listOf(0, 2), CommunicationPolicy.exactRecipients("Test Contact", listOf("Test Contact", "Other", "Test Contact")))
        assertTrue(CommunicationPolicy.exactRecipients("Tes Contact", listOf("Test Contact")).isEmpty())
        assertFalse(CommunicationPolicy.validRequest(AgentCommand.Communicate(CommunicationKind.Message, "all contacts", "Text")))
    }

    @Test fun simulatedAuthorizationAndDuplicateDispatch() {
        val request = AgentCommand.Communicate(CommunicationKind.Message, "Fixture Recipient", "Synthetic message")
        val guard = RecentOutgoingActions()
        var dispatches = 0
        fun simulate(optIn: Boolean, reviewed: Boolean, at: Long) {
            if (CommunicationPolicy.requiresConfirmation(request.kind, optIn) && !reviewed) return
            if (guard.reserve(request, at)) dispatches++
        }
        simulate(false, false, 100)
        assertEquals(0, dispatches)
        simulate(false, true, 200)
        simulate(true, false, 250)
        assertEquals(1, dispatches)
        simulate(true, false, 31_000)
        assertEquals(2, dispatches)
        assertTrue(CommunicationPolicy.requiresConfirmation(CommunicationKind.VoiceCall, false))
        assertFalse(CommunicationPolicy.requiresConfirmation(CommunicationKind.VoiceCall, true))
        assertNull(CommunicationPolicy.dialNumber("112"))
        assertNull(CommunicationPolicy.dialNumber("*123#"))
        assertEquals("+15550100", CommunicationPolicy.dialNumber("+1 555 0100"))
    }
}
