package dev.mate.commands

import org.junit.Assert.*
import org.junit.Test

class AgentParserTest {
    @Test fun universalCommands() {
        val examples = mapOf(
            "left" to AgentCommand.Swipe("left"), "Mate, go right" to AgentCommand.Swipe("right"),
            "up" to AgentCommand.Scroll("up"), "down" to AgentCommand.Scroll("down"),
            "Scroll down a little" to AgentCommand.Scroll("down", true),
            "search" to AgentCommand.Search(null), "search for what is wood" to AgentCommand.Search("what is wood"),
            "search what is a computer" to AgentCommand.Search("what is a computer"),
            "Can you search Google for what is a computer?" to AgentCommand.Search("what is a computer"),
            "Google what is a computer" to AgentCommand.Search("what is a computer"),
            "Look up what is a computer on Google" to AgentCommand.Search("what is a computer"),
            "tell me what is a computer" to AgentCommand.Gemini("what is a computer"),
            "check what is AI" to AgentCommand.Gemini("what is AI"),
            "see what is AI" to AgentCommand.Gemini("what is AI"),
            "view information about AI" to AgentCommand.Gemini("information about AI"),
            "look for information about AI" to AgentCommand.Gemini("information about AI"),
            "select the notification" to AgentCommand.Select("notification"),
            "type hello world" to AgentCommand.Type("hello world"),
            "enter" to AgentCommand.Submit, "back" to AgentCommand.Back,
            "home" to AgentCommand.Home, "stop" to AgentCommand.Stop)
        examples.forEach { (text, action) -> assertEquals(text, action, AgentParser.parse(text)) }
    }
    @Test fun payloadsStayLiteral() {
        assertEquals(AgentCommand.Type("search for better results and open Chrome"), AgentParser.parse("Type search for better results and open Chrome"))
        assertEquals(AgentCommand.Gemini("the difference between RAM and ROM"), AgentParser.parse("Tell me the difference between RAM and ROM"))
        assertEquals(AgentCommand.Type("Line one\nLine two"), AgentParser.parse("Type Line one\nLine two"))
        assertEquals(AgentCommand.Type("Hello, کیسے ہو؟"), AgentParser.parse("Type Hello, کیسے ہو؟"))
        assertEquals(AgentCommand.Compound(listOf(AgentCommand.Back, AgentCommand.Scroll("down"))),
            AgentParser.parse("Go back and scroll down"))
        assertTrue(AgentParser.parse("somewhere left of the screen") is AgentCommand.Unknown)
    }
    @Test fun factsPrecedeBroadGeminiTriggers() {
        assertEquals(AgentCommand.Facts(Command.BATTERY), AgentParser.parse("check battery"))
        assertEquals(AgentCommand.Facts(Command.TIME), AgentParser.parse("Tell me the time"))
        assertEquals(AgentCommand.Facts(Command.SLEEP), AgentParser.parse("Bro go to sleep"))
    }
}
