package dev.mate.commands

import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class MateLanguageEvaluationTest {
    private fun rows(file: String) = checkNotNull(javaClass.getResourceAsStream("/mate-nlu/$file"))
        .bufferedReader().useLines { it.drop(1).map { line -> line.split('\t') }.toList() }

    private fun signature(command: AgentCommand): String = when (command) {
        is AgentCommand.Facts -> "Facts:${command.command.name}"
        is AgentCommand.Utility -> "Utility:${command.name}"
        is AgentCommand.Open -> "Open:${command.name}"
        is AgentCommand.Scroll -> "Scroll:${command.direction}:${command.small}"
        is AgentCommand.Explore -> "Explore:${command.mode}"
        is AgentCommand.Select -> "Select:${command.label.orEmpty()}"
        is AgentCommand.ElementAction -> "ElementAction:${command.verb}:${command.label}"
        is AgentCommand.Type -> "Type:${command.text.orEmpty()}:${command.replace}:${command.field.orEmpty()}"
        is AgentCommand.Search -> "Search:${command.query.orEmpty()}"
        is AgentCommand.Gemini -> "Gemini:${command.query.orEmpty()}"
        is AgentCommand.AppSearch -> "AppSearch:${command.query}"
        is AgentCommand.Communicate -> "Communicate:${command.kind}:${command.recipient}:${command.message.orEmpty()}:${command.app.orEmpty()}"
        is AgentCommand.Calculate -> "Calculate:${command.expression}"
        is AgentCommand.Reminder -> "Reminder:${command.action}:${command.text.orEmpty()}:${command.timeSpec.orEmpty()}"
        is AgentCommand.Note -> "Note:${command.action}:${command.content.orEmpty()}:${command.query.orEmpty()}"
        is AgentCommand.Routine -> "Routine:${command.action}:${command.name.orEmpty()}:${command.stepsRaw.orEmpty()}"
        is AgentCommand.DeviceControl -> "DeviceControl:${command.kind}:${command.argument.orEmpty()}"
        is AgentCommand.Notifications -> "Notifications:${command.action}:${command.target.orEmpty()}:${command.replyText.orEmpty()}"
        is AgentCommand.Ban -> "Ban:${command.action}:${command.kind}:${command.target}"
        is AgentCommand.Goal -> "Goal:${command.targetLabel.orEmpty()}:${command.scrollDirection.orEmpty()}"
        is AgentCommand.Alias -> "Alias:${command.action}:${command.alias}:${command.target.orEmpty()}"
        is AgentCommand.Compound -> command.actions.joinToString("|", "Compound:", transform = ::signature)
        is AgentCommand.ScheduledChain -> {
            val now = 1_800_000_000_000L
            val delta = TimeScheduleParser.parseTimeSpec(command.timeSpec, now, ZoneOffset.UTC) - now
            command.stepsRaw.map(AgentParser::parse).joinToString("|", "ScheduledChain:$delta:", transform = ::signature)
        }
        else -> command.javaClass.simpleName
    }

    private fun verify(file: String) {
        val data = rows(file)
        val observed = data.map { (input, expected) -> Triple(input, expected, signature(AgentParser.parse(input))) }
        val matches = observed.count { (_, expected, actual) -> expected == actual }
        val intents = observed.count { (_, expected, actual) -> expected.substringBefore(':') == actual.substringBefore(':') }
        println("$file intent: $intents/${data.size}, full structured output: $matches/${data.size}")
        val failures = observed.filter { (_, expected, actual) -> expected != actual }
        assertTrue(failures.joinToString("\n") { (input, expected, actual) -> "$input → $actual (expected $expected)" }, failures.isEmpty())
    }

    @Test fun developmentExamples() = verify("training.tsv")
    @Test fun phaseSixDevelopmentExamples() = verify("phase6_development.tsv")
    @Test fun heldOutExamples() = verify("heldout.tsv")

    @Test fun catalogCoverageAndDataSeparation() {
        val catalog = rows("features.tsv")
        assertEquals(CommandRegistry.features.size, catalog.size)
        CommandRegistry.features.zip(catalog).forEach { (feature, row) ->
            assertTrue(row[0], row[0] in feature.phrases)
            assertEquals(7, row.size)
            assertTrue(row.all(String::isNotBlank))
        }
        val development = rows("training.tsv") + rows("phase6_development.tsv")
        assertTrue(development.map { it[0] }.toSet().intersect(rows("heldout.tsv").map { it[0] }.toSet()).isEmpty())
    }

    @Test fun recentReferencesUseTheirOwnTimestamps() {
        val memory = SessionMemory(100L)
        memory.recordContact("Riley Chen", 1000L)
        memory.recordQuery("fixture", 1000L)
        memory.recordApp("Calculator", 1100L)
        assertEquals("message Riley Chen saying bring it", memory.resolveCoreference("message her bring it", 1050L))
        assertEquals("message her bring it", memory.resolveCoreference("message her bring it", 1101L))
        assertEquals("search for it", memory.resolveCoreference("search for it", 1101L))
        assertEquals("open Calculator", memory.resolveCoreference("open that app", 1101L))
    }

    @Test fun followUpSchedulesOnlyTheLatestVerifiedReadOnlyFact() {
        val memory = SessionMemory(100L)
        val input = "Can you do that again after five minutes?"
        fun plan(now: Long) = AutonReasoner.plan(input, "", memory, emptyList(), false, .75, .10, now).command
        val fact = AgentCommand.Facts(Command.BATTERY)
        assertTrue(plan(1000L) is AgentCommand.Clarify)
        memory.recordCommandResult(fact, ExecutionOutcome.SUCCEEDED, 1000L)
        val scheduled = plan(1010L) as AgentCommand.ScheduledChain
        assertEquals(listOf(fact), AgentParser.parseChainSteps(scheduled.stepsRaw))
        assertEquals(301010L, TimeScheduleParser.parseTimeSpec(scheduled.timeSpec, 1010L))
        assertTrue(plan(1101L) is AgentCommand.Clarify)
        memory.recordCommandResult(AgentCommand.Communicate(CommunicationKind.Message, "Fixture", "hi"), ExecutionOutcome.SUCCEEDED, 1020L)
        assertTrue(plan(1021L) is AgentCommand.Clarify)
        memory.recordCommandResult(fact, ExecutionOutcome.FAILED, 1030L)
        assertTrue(plan(1031L) is AgentCommand.Clarify)
    }

    @Test fun recipientSelectionAndGuardedLearning() {
        val labels = listOf("Rowan Lee", "Rowan Kay", "Rowan", "Ronan")
        assertEquals(listOf(2), CommunicationPolicy.recipientChoices("Rowan", labels, .75))
        assertEquals(setOf(0, 1), CommunicationPolicy.recipientChoices("Rowan", labels.take(2), .75).toSet())
        assertEquals(emptyList<Int>(), CommunicationPolicy.recipientChoices("Rowan", labels.take(2), 1.0))
        assertEquals(emptyList<Int>(), CommunicationPolicy.recipientChoices("Zoo", labels, .75))
        assertEquals(listOf(0, 1), CommunicationPolicy.recipientChoices("Tess", listOf("Tess", "Tess"), .75))
        val sent = RecentOutgoingActions()
        val request = AgentCommand.Communicate(CommunicationKind.Message, "Fixture Recipient", "helo")
        assertTrue(sent.reserve(request, 1000, "chain-a"))
        assertFalse(sent.reserve(request, 1001, "chain-a"))
        assertTrue(sent.reserve(request, 1002, "chain-b"))
        val learned = AutonLesson(kind = AutonReasoner.KIND_PHRASE_FIX, patternKey = "test shorthand", contextPkg = "",
            resolution = "send Harper helo", failureReason = "", failCount = 0, successCount = 2, updatedAt = 1000)
        val plan = AutonReasoner.plan("test shorthand", "", SessionMemory(), listOf(learned), true, .75, .10)
        assertTrue(plan.command is AgentCommand.Unknown)
    }

    @Test fun conversationReferencePreservesMessageBody() {
        val context = SessionMemory()
        context.recordApp("WhatsApp", 1000)
        context.recordContact("Riley Chen", 1000)
        val text = context.resolveCoreference("Message her Say hello to him", 1001)
        assertEquals(AgentCommand.Communicate(CommunicationKind.Message, "Riley Chen", "Say hello to him"),
            AgentParser.parse(text))
        assertEquals("WhatsApp", context.recentApp(1002))
        assertNull(context.recentApp(400_000))
    }

    @Test fun quotedScheduledMessageProducesAnOrderedAutonPlan() {
        val input = "open whatsapp and message Mama \"helo\" with 1 min time"
        val plan = AutonReasoner.plan(input, "", SessionMemory(), emptyList(), true, .75, .10)
        val chain = plan.command as AgentCommand.ScheduledChain
        assertEquals(input, chain.rawInput)
        assertEquals(listOf(AgentCommand.Open("whatsapp"), AgentCommand.Communicate(CommunicationKind.Message, "Mama", "helo")),
            AgentParser.parseChainSteps(chain.stepsRaw))
        assertEquals(60_000L, TimeScheduleParser.parseTimeSpec(chain.timeSpec, 0L))
        assertEquals(listOf("Schedule (with 1 min time)", "Launch whatsapp", "Find and verify Mama", "Open the chat",
            "Enter the exact message", "Send once"), plan.thought.planSteps)
        assertEquals(listOf(0), CommunicationPolicy.recipientChoices("Mama", listOf("Mama G", "Someone Else"), .75))
    }
}
