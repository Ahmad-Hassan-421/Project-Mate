package dev.mate.commands

import org.junit.Assert.*
import org.junit.Test

class ScreenIntelligenceTest {
    private fun candidate(name: String,enabled: Boolean=true,actionable: Boolean=true)=MatchCandidate(name,listOf(name),enabled,actionable)
    @Test fun intendedApproximateNames() {
        for((heard,label) in listOf("Mune" to "Muneeb","notification" to "Notifications","settin" to "Settings","profil" to "Profile","reel" to "Reels","mesage" to "Messages","searc" to "Search","magnifying glass" to "Search","Jon" to "John")) {
            val result=FuzzyMatchEngine.rank(heard,listOf(candidate(label)))
            assertNotNull("$heard -> $label: ${result.ranked}",result.selected)
            assertTrue(result.selected!!.score in .75..1.0)
        }
    }
    @Test fun exactDisabledAndInvalid() {
        assertTrue(FuzzyMatchEngine.rank("Profile",listOf(candidate("Profile"))).selected!!.exact)
        assertNull(FuzzyMatchEngine.rank("Profile",listOf(candidate("Profile",false))).selected)
        assertNull(FuzzyMatchEngine.rank("Profile",listOf(candidate("Profile",actionable=false))).selected)
        for(query in listOf("", "x", "mu", "refrigerator", "zzzz")) assertNull(query,FuzzyMatchEngine.rank(query,listOf(candidate("Muneeb"),candidate("Search"))).selected)
        assertNull(FuzzyMatchEngine.rank("profil",listOf(candidate("Profile")),false).selected)
    }
    @Test fun ambiguityAndExactPrecedence() {
        val decision=FuzzyMatchEngine.rank("Mune",listOf(candidate("Muneeb"),candidate("Muneer")))
        assertTrue(decision.ranked.toString(),decision.ambiguous)
        assertNull(decision.selected)
        assertEquals("Muneeb",FuzzyMatchEngine.rank("Muneeb",listOf(candidate("Muneeb"),candidate("Muneer"))).selected!!.candidate.id)
        assertTrue(FuzzyMatchEngine.rank("Search",listOf(MatchCandidate("1",listOf("Search")),MatchCandidate("2",listOf("Search")))).ambiguous)
    }
    @Test fun thresholdsAndScoreBounds() {
        val score=FuzzyMatchEngine.rank("Mune",listOf(candidate("Muneeb"))).selected!!.score
        assertNotNull(FuzzyMatchEngine.rank("Mune",listOf(candidate("Muneeb")),threshold=score).selected)
        assertNull(FuzzyMatchEngine.rank("Mune",listOf(candidate("Muneeb")),threshold=score+.001).selected)
        for(a in listOf("profile","notifications","Muneeb","search")) for(b in listOf("profli","Mune","search","xyz"))
            assertTrue(FuzzyMatchEngine.similarity(a,b) in 0.0..1.0)
    }
    @Test fun compoundsAndPayloadBoundaries() {
        assertEquals(AgentCommand.Compound(listOf(AgentCommand.Open("WhatsApp"),AgentCommand.Select("Mune"))),AgentParser.parse("Hey Mate, open WhatsApp, click Mune"))
        assertEquals(AgentCommand.Compound(listOf(AgentCommand.Open("Instagram"),AgentCommand.Select("search"),AgentCommand.Select("search box"))),AgentParser.parse("Open Instagram, click search, then select the search box"))
        assertEquals(AgentCommand.Compound(listOf(AgentCommand.Open("YouTube"),AgentCommand.Select("Search"),AgentCommand.Type("Android development"))),AgentParser.parse("Open YouTube, select Search, and type Android development"))
        assertEquals(AgentCommand.Type("hello, open Chrome and click Search"),AgentParser.parse("Type hello, open Chrome and click Search"))
        assertEquals(AgentCommand.Explore("read"),AgentParser.parse("Mate, what can I click?"))
        assertEquals(AgentCommand.Select("magnifying glass"),AgentParser.parse("Press the magnifying glass"))
        assertEquals(AgentCommand.ElementAction("disable","notifications"),AgentParser.parse("Disable notifications"))
        assertEquals(AgentCommand.Compound(listOf(AgentCommand.ElementAction("enable","notifications"),AgentCommand.Select("Profile"))),AgentParser.parse("Enable notifications and click Profile"))
        assertEquals(AgentCommand.ElementAction("check","this option"),AgentParser.parse("Check this option"))
        assertEquals(AgentCommand.Select("Profile"),AgentParser.parse("Go to Profile"))
        assertEquals(AgentCommand.Select("number 4"),AgentParser.parse("Select number 4"))
    }
    @Test fun tenSecondsStartsAtReadinessAndDoesNotTruncateSpeech() {
        val window=CommandListeningWindow(10_000)
        assertFalse(window.expired(99999))
        window.ready(500)
        window.ready(2000) // A provider restart must not reset the original window.
        assertEquals(4000L,window.remaining(6500))
        assertEquals(1000L,window.remaining(9500))
        assertFalse(window.expired(10499))
        assertTrue(window.expired(10500))
        val longSpeech=CommandListeningWindow(); longSpeech.ready(0); longSpeech.speech()
        assertFalse(longSpeech.expired(50000))
    }
}
