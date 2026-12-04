package dev.mate.commands

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class AutonAndSchedulingTest {
    @Test fun scheduledChainParsesOrderedStepsAndTime() {
        val cmd = AgentParser.parse("Open whatsapp and message Mama helo at 3:00 pm")
        assertTrue(cmd is AgentCommand.ScheduledChain)
        val chain = cmd as AgentCommand.ScheduledChain
        assertEquals("at 3:00 pm", chain.timeSpec)
        assertEquals(listOf("Open whatsapp", "message Mama helo"), chain.stepsRaw)
        assertEquals(AgentCommand.Open("whatsapp"), AgentParser.parse(chain.stepsRaw[0]))
        assertEquals(
            AgentCommand.Communicate(CommunicationKind.Message, "Mama", "helo"),
            AgentParser.parse(chain.stepsRaw[1])
        )
    }

    @Test fun leadingScheduleAndLiteralSayingMessageStayAccurate() {
        val leading = AgentParser.parse("At 3:00 pm open WhatsApp and send Mama a WhatsApp message saying hello")
        assertTrue(leading is AgentCommand.ScheduledChain)
        val chain = leading as AgentCommand.ScheduledChain
        assertEquals("At 3:00 pm", chain.timeSpec)
        assertEquals(2, chain.stepsRaw.size)

        val singleSaying = AgentParser.parse("Send Alice a WhatsApp message saying meet at 3:00 pm")
        assertEquals(
            AgentCommand.Communicate(CommunicationKind.Message, "Alice", "meet at 3:00 pm", CommunicationPolicy.whatsappPackage),
            singleSaying
        )
    }

    @Test fun chainAcceptsMoreThanFiveOrderedSteps() {
        val chain = AgentParser.parse("Open Spotify, scroll up, scroll up, click Search, type 505, enter, back")
        assertTrue(chain is AgentCommand.Compound)
        assertEquals(7, (chain as AgentCommand.Compound).actions.size)
    }

    @Test fun autonReasonerAppliesLearnedPhraseFixAndAvoidsRepeatedFailures() {
        val memory = SessionMemory()
        val lessons = listOf(
            AutonLesson(
                kind = AutonReasoner.KIND_PHRASE_FIX,
                patternKey = "check juice",
                contextPkg = "",
                resolution = "check battery",
                failureReason = "",
                failCount = 0,
                successCount = 2,
                updatedAt = 1000L
            ),
            AutonLesson(
                kind = AutonReasoner.KIND_STRATEGY_AVOID,
                patternKey = "select:logout",
                contextPkg = "com.example.app",
                resolution = "ADAPTIVE_FALLBACK",
                failureReason = "No accessible element",
                failCount = 1,
                successCount = 0,
                updatedAt = 1000L
            )
        )

        val fixed = AutonReasoner.plan("check juice", "", memory, lessons, true, 0.75, 0.10)
        assertEquals(AgentCommand.Facts(Command.BATTERY), fixed.command)
        assertNotNull(fixed.thought.appliedLesson)

        val adapted = AutonReasoner.plan("click Logout", "com.example.app", memory, lessons, true, 0.75, 0.10)
        assertTrue(adapted.command is AgentCommand.Goal)
        assertEquals("ADAPTIVE_SCROLL_AND_OCR", adapted.thought.strategy)
        assertTrue(adapted.thought.appliedLesson!!.contains("Avoided repeated direct-click failure"))
    }

    @Test fun banCommandsParsePhoneWhatsappAndRecords() {
        assertEquals(AgentCommand.Ban("add", "phone", "03001234567"), AgentParser.parse("Ban phone 03001234567"))
        assertEquals(AgentCommand.Ban("add", "whatsapp", "Spam User"), AgentParser.parse("Ban whatsapp Spam User"))
        assertEquals(AgentCommand.Ban("remove", "whatsapp", "Spam User"), AgentParser.parse("Unban whatsapp Spam User"))
        assertEquals(AgentCommand.Ban("list", "all"), AgentParser.parse("Show banned people"))
        assertEquals(AgentCommand.Ban("records", "all"), AgentParser.parse("Show banned calls"))
    }

    @Test fun phoneAndWhatsAppKeyNormalization() {
        assertEquals("3001234567", CommunicationPolicy.normalizePhoneKey("+92 300-123-4567"))
        assertEquals("3001234567", CommunicationPolicy.normalizePhoneKey("03001234567"))
        assertEquals("mama", CommunicationPolicy.normalizeWhatsAppKey("  MAMA  "))
        assertEquals("3001234567", CommunicationPolicy.normalizeWhatsAppKey("+92 300 1234567"))
    }

    @Test fun timeSpecParsesRelativeAndClockTimes() {
        val zone = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 12, 4, 14, 0, 0, 0, zone).toInstant().toEpochMilli()

        val in15 = TimeScheduleParser.parseTimeSpec("in 15 minutes", now, zone)
        assertEquals(now + 15 * 60_000L, in15)

        val at3pm = TimeScheduleParser.parseTimeSpec("at 3:00 pm", now, zone)
        val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(at3pm), zone)
        assertEquals(15, zdt.hour)
        assertEquals(0, zdt.minute)
        assertEquals(4, zdt.dayOfMonth)

        val at1pm = TimeScheduleParser.parseTimeSpec("at 1:00 pm", now, zone)
        val nextDay = ZonedDateTime.ofInstant(Instant.ofEpochMilli(at1pm), zone)
        assertEquals(13, nextDay.hour)
        assertEquals(5, nextDay.dayOfMonth)
    }

    @Test fun scheduledWhatsAppChainVariantsAndContactKeysParseCleanly() {
        val mixedCase = AgentParser.parse("Open WhatsApp and message Mama hello at 3:00 pm")
        assertTrue(mixedCase is AgentCommand.ScheduledChain)
        val chain = mixedCase as AgentCommand.ScheduledChain
        assertEquals(listOf("Open WhatsApp", "message Mama hello"), chain.stepsRaw)
        assertEquals(
            AgentCommand.Communicate(CommunicationKind.Message, "Mama", "hello"),
            AgentParser.parse(chain.stepsRaw[1])
        )

        val multi = AgentParser.parse("Open WhatsApp, click Search, message Mama helo at 3:00 pm")
        assertTrue(multi is AgentCommand.ScheduledChain)
        val multiChain = multi as AgentCommand.ScheduledChain
        assertEquals(3, multiChain.stepsRaw.size)

        // Normalized keys match international & local phone formats as well as contact names
        assertEquals(
            CommunicationPolicy.normalizePhoneKey("+92 300 1234567"),
            CommunicationPolicy.normalizePhoneKey("03001234567")
        )
        assertEquals(
            CommunicationPolicy.normalizeWhatsAppKey("+92 300 1234567"),
            CommunicationPolicy.normalizeWhatsAppKey("03001234567")
        )

        // Spoken contact shorthand ("Mama") resolves uniquely to full contact display name ("Mama G")
        assertEquals(listOf(0), CommunicationPolicy.matchingRecipients("Mama", listOf("Mama G", "Ali", "Ahmad")))
        assertEquals(emptyList<Int>(), CommunicationPolicy.matchingRecipients("Ma", listOf("Mama G", "Maryam")))
        assertEquals(listOf(1), CommunicationPolicy.matchingRecipients("Mama", listOf("Mama G", "Mama")))
    }

    @Test fun multiTimeBanAndUnbanBatchParsesCleanly() {
        assertEquals(AgentCommand.Ban("add", "all", "mama g"), AgentParser.parse("add mama g to banned"))
        assertEquals(AgentCommand.Ban("add", "whatsapp", "mama g"), AgentParser.parse("add mama g to banned on whatsapp"))
        assertEquals(AgentCommand.Ban("add", "all", "mama g"), AgentParser.parse("ban mama g"))
        assertEquals(AgentCommand.Ban("remove", "all", "mama g"), AgentParser.parse("unban mama g"))
        assertEquals(AgentCommand.Ban("remove", "all", "mama g"), AgentParser.parse("remove mama g from banned"))

        val batch = AgentParser.parse("add mama g to banned at 10:25 pm and unban mama g at 10:30 pm")
        assertTrue(batch is AgentCommand.ScheduledBatch)
        val chains = (batch as AgentCommand.ScheduledBatch).chains
        assertEquals(2, chains.size)
        assertEquals("at 10:25 pm", chains[0].timeSpec)
        assertEquals(listOf("add mama g to banned"), chains[0].stepsRaw)
        assertEquals("at 10:30 pm", chains[1].timeSpec)
        assertEquals(listOf("unban mama g"), chains[1].stepsRaw)

        val singleBan = AgentParser.parse("add mama g to banned at 10:25 pm")
        assertTrue(singleBan is AgentCommand.ScheduledChain)
        assertEquals("at 10:25 pm", (singleBan as AgentCommand.ScheduledChain).timeSpec)
    }
}
