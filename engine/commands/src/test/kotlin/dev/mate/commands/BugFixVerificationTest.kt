package dev.mate.commands

import org.junit.Assert.*
import org.junit.Test

class BugFixVerificationTest {
    @Test fun bareWakeWordsWithPunctuationResolveToHello() {
        assertEquals(AgentCommand.Facts(Command.HELLO), AgentParser.parse("Bro."))
        assertEquals(AgentCommand.Facts(Command.HELLO), AgentParser.parse("Hey Mate!"))
        assertEquals(AgentCommand.Facts(Command.HELLO), AgentParser.parse("Mate?"))
    }

    @Test fun spokenNumbersSixThroughTenWorkInSelectAndType() {
        assertEquals(AgentCommand.Type("hello", field = "six"), AgentParser.parse("Select six and type hello"))
        assertEquals(AgentCommand.Type("42", field = "ten"), AgentParser.parse("Tap number ten and enter 42"))
    }

    @Test fun typeInFieldAndCompoundSearchBackHomeSplitCleanly() {
        assertEquals(
            AgentCommand.Compound(listOf(AgentCommand.Type("hello", field = "Search"), AgentCommand.Submit)),
            AgentParser.parse("Type hello in Search and enter")
        )
        assertEquals(
            AgentCommand.Compound(listOf(AgentCommand.Search("cats"), AgentCommand.Open("YouTube"))),
            AgentParser.parse("Search for cats and open YouTube")
        )
        assertEquals(
            AgentCommand.Compound(listOf(AgentCommand.Open("Chrome"), AgentCommand.Back)),
            AgentParser.parse("Open Chrome and back")
        )
        assertEquals(
            AgentCommand.Compound(listOf(AgentCommand.Open("Chrome"), AgentCommand.Home)),
            AgentParser.parse("Open Chrome and home")
        )
    }

    @Test fun checkAndViewUiLabelsDoNotHijackToGemini() {
        assertEquals(AgentCommand.ElementAction("check", "notifications"), AgentParser.parse("Check notifications"))
        assertEquals(AgentCommand.Select("profile"), AgentParser.parse("View profile"))
        assertEquals(AgentCommand.Select("comments"), AgentParser.parse("See comments"))
        assertEquals(AgentCommand.Gemini("what is AI"), AgentParser.parse("Check what is AI"))
    }

    @Test fun singleWordButtonLabelIsNotStrippedToBlank() {
        assertEquals("button", FuzzyMatchEngine.normalize("Button"))
        assertNotNull(FuzzyMatchEngine.rank("Button", listOf(MatchCandidate("b1", listOf("Button")))).selected)
    }
}
