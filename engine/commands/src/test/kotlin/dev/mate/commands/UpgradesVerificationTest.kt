package dev.mate.commands

import org.junit.Assert.*
import org.junit.Test

class UpgradesVerificationTest {
    @Test fun offlineCalculatorEvaluatesMathAndUnitConversions() {
        assertEquals("120.", OfflineCalculator.evaluate("25% of 480")?.let { if (it.endsWith("is 120.")) "120." else it })
        assertEquals("25% of 480 is 120.", OfflineCalculator.evaluate("what is 25% of 480"))
        assertEquals("322.", OfflineCalculator.evaluate("14 * 23"))
        assertEquals("5 km is 3.1069 miles.", OfflineCalculator.evaluate("convert 5 km to miles"))
        assertEquals("100 °C is 212 °F.", OfflineCalculator.evaluate("100 C to F"))
        assertNull(OfflineCalculator.evaluate("hello world"))
    }

    @Test fun sessionMemoryResolvesCoreferencesAndRespectsTtl() {
        val memory = SessionMemory(ttlMs = 10_000L)
        memory.recordContact("Alice", 1000L)
        memory.recordApp("Spotify", 1000L)
        memory.recordQuery("Kotlin coroutines", 1000L)
        memory.recordScreenItems(listOf("Home", "Profile", "Settings"), 1000L)

        assertEquals("send Alice a message", memory.resolveCoreference("send him a message", 5000L))
        assertEquals("open Spotify", memory.resolveCoreference("open it", 5000L))
        assertEquals("search Kotlin coroutines", memory.resolveCoreference("search it", 5000L))
        assertEquals("click Profile", memory.resolveCoreference("click the second one", 5000L))

        // Expired TTL leaves input untouched
        assertEquals("open it", memory.resolveCoreference("open it", 20_000L))
        memory.clear()
        assertNull(memory.lastApp)
    }

    @Test fun semanticNluParsesUpgradedCommands() {
        assertEquals(AgentCommand.Calculate("What is 25% of 480"), AgentParser.parse("What is 25% of 480?"))
        assertEquals(AgentCommand.Reminder("add", "check oven", "in 15 minutes"), AgentParser.parse("Remind me in 15 minutes to check oven"))
        assertEquals(AgentCommand.Reminder("list"), AgentParser.parse("Show my reminders"))
        assertEquals(AgentCommand.Note("add", content = "gate code is 4412"), AgentParser.parse("Take a note gate code is 4412"))
        assertEquals(AgentCommand.Note("search", query = "gate"), AgentParser.parse("Find note about gate"))
        assertEquals(AgentCommand.Routine("create", "morning", "check battery and today's date"),
            AgentParser.parse("Create routine morning as check battery and today's date"))
        assertEquals(AgentCommand.Routine("run", "morning"), AgentParser.parse("Run routine morning"))
        assertEquals(AgentCommand.DeviceControl("flashlight_on"), AgentParser.parse("Turn on flashlight"))
        assertEquals(AgentCommand.DeviceControl("media_pause"), AgentParser.parse("Pause music"))
        assertEquals(AgentCommand.DeviceControl("set_timer", "5 minutes"), AgentParser.parse("Set timer for 5 minutes"))
        assertEquals(AgentCommand.Notifications("read"), AgentParser.parse("Read my notifications"))
        assertEquals(AgentCommand.Notifications("reply", "Alice", "On my way"), AgentParser.parse("Reply to Alice saying On my way"))
        assertEquals(AgentCommand.Alias("control", "Play", null), AgentParser.parse("Call this button Play"))
        assertEquals(AgentCommand.Alias("app", "music", "Spotify"), AgentParser.parse("Nickname Spotify as music"))
        assertEquals(AgentCommand.Goal("Scroll down until you find Details", "Details", "down"),
            AgentParser.parse("Scroll down until you find Details"))
        assertEquals(AgentCommand.CloudQuery("quantum computing"), AgentParser.parse("Ask cloud ai about quantum computing"))
    }
}
