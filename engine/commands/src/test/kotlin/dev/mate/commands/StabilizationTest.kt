package dev.mate.commands

import org.junit.Assert.*
import org.junit.Test

class StabilizationTest {
    @Test fun separatesLiteralTextFromSubmissionAndNumberedFields() {
        assertEquals(AgentCommand.Submit, AgentParser.parse("Enter"))
        assertEquals(AgentCommand.Type("505."), AgentParser.parse("Enter 505."))
        assertEquals(AgentCommand.Type("39", field = "2"), AgentParser.parse("In 2 enter 39"))
        assertEquals(AgentCommand.Type("39", field = "Roll Number"), AgentParser.parse("Type 39 in Roll Number"))
        assertEquals(AgentCommand.Type("39", field = "2"), AgentParser.parse("Select 2 and type 39"))
        assertEquals(AgentCommand.Type("what is a computer?"), AgentParser.parse("Type what is a computer?"))
    }

    @Test fun distinguishesSearchContextAndKeepsNumbers() {
        assertEquals(AgentCommand.Compound(listOf(AgentCommand.Open("Spotify"), AgentCommand.AppSearch("505"))),
            AgentParser.parse("Open Spotify and search for 505"))
        assertEquals(AgentCommand.Search("505"), AgentParser.parse("Search for 505"))
        assertEquals(AgentCommand.Open("YouTube"), AgentParser.parse("Open YouTube for me"))
        assertEquals(AgentCommand.Open("Spotify"), AgentParser.parse("Start Spotify"))
    }

    @Test fun sleepAliasesAndNumberedActions() {
        for (phrase in listOf("Go to sleep", "Mate, sleep", "Sleep now", "Stop listening", "Go to sleep, Mate", "Go sleep"))
            assertEquals(phrase, AgentCommand.Facts(Command.SLEEP), AgentParser.parse(phrase))
        for (verb in listOf("Open", "Press", "Tap", "Select", "Click"))
            assertEquals(AgentCommand.Select("1"), AgentParser.parse("$verb 1"))
        assertEquals(AgentCommand.Scroll("down"), AgentParser.parse("Scroll dawn"))
        assertEquals(AgentCommand.Read, AgentParser.parse("Read what's on screen"))
        assertEquals(AgentCommand.ReadFrom("hello"), AgentParser.parse("Read from the word hello"))
        assertEquals(AgentCommand.ReadChoice(2), AgentParser.parse("From two"))
    }

    @Test fun ranksSpeechVariantsAndRejectsCloseTies() {
        val self = MatchCandidate("self", listOf("My_Self(You)"))
        for (spoken in listOf("Myself", "my self", "my self you", "My_Self"))
            assertEquals(self, FuzzyMatchEngine.rank(spoken, listOf(self)).selected?.candidate)
        assertTrue(FuzzyMatchEngine.rank("Mune", listOf(MatchCandidate("a", listOf("Muneeb")),
            MatchCandidate("b", listOf("Muneer")))).ambiguous)
        assertNull(FuzzyMatchEngine.rank("bird", listOf(self)).selected)
    }
}
