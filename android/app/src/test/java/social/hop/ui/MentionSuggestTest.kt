package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import social.hop.ui.compose.ActiveMention
import social.hop.ui.compose.MentionSuggest

class MentionSuggestTest {
    private val maya = TestData.person("maya", "Maya Lin")
    private val mateo = TestData.person("mateo", "Mateo Cruz", hop = 2)
    private val theo = TestData.person("theo", "Theo Park")

    @Test
    fun findsTheWordAfterAnAt() {
        assertEquals(ActiveMention(6, "ma"), MentionSuggest.active("hello @ma", 9))
        assertEquals(ActiveMention(0, ""), MentionSuggest.active("@", 1))
        assertEquals(ActiveMention(6, "maya.te"), MentionSuggest.active("hello @maya.te", 14))
    }

    @Test
    fun usesTheCaretNotTheEnd() {
        assertEquals(ActiveMention(0, "ma"), MentionSuggest.active("@ma and more", 3))
    }

    @Test
    fun ignoresEmailsAndPlainText() {
        assertNull(MentionSuggest.active("me@example.com", 14))
        assertNull(MentionSuggest.active("hello", 5))
        assertNull(MentionSuggest.active("hello @maya done", 16))
    }

    @Test
    fun ranksPrefixMatchesAheadOfContainsAndDropsMisses() {
        val people = listOf(theo, mateo, maya)
        assertEquals(listOf("Maya Lin", "Mateo Cruz"), MentionSuggest.rank(people, "ma").map { it.name })
        assertEquals(listOf("Theo Park"), MentionSuggest.rank(people, "par").map { it.name })
        assertEquals(emptyList<String>(), MentionSuggest.rank(people, "zzz").map { it.name })
    }

    @Test
    fun matchesTheLastNameAndTheHandle() {
        assertEquals(listOf("Mateo Cruz"), MentionSuggest.rank(listOf(mateo, theo), "cruz").map { it.name })
        assertEquals(listOf("Theo Park"), MentionSuggest.rank(listOf(mateo, theo), "theo.te").map { it.name })
    }

    @Test
    fun emptyQueryListsEveryoneWithTheReplyAuthorFirst() {
        val out = MentionSuggest.rank(listOf(maya, mateo, theo), "", first = theo.feed)
        assertEquals("Theo Park", out.first().name)
        assertEquals(3, out.size)
    }

    @Test
    fun hidesMeAndBlockedPeopleAndDuplicates() {
        val me = TestData.person("me", hop = 0)
        val blocked = maya.copy(blocked = true)
        assertEquals(listOf("Theo Park"), MentionSuggest.rank(listOf(me, blocked, theo, theo), "").map { it.name })
    }

    @Test
    fun capsTheList() {
        val many = (1..9).map { TestData.person("p$it", "Pal $it") }
        assertEquals(MentionSuggest.MAX_SUGGESTIONS, MentionSuggest.rank(many, "pal").size)
    }

    @Test
    fun insertReplacesTheTokenAndAddsASpace() {
        val m = MentionSuggest.active("hi @ma", 6)!!
        assertEquals("hi @maya.test " to 14, MentionSuggest.insert("hi @ma", m, 6, "maya.test"))
    }

    @Test
    fun insertMidTextKeepsTheRest() {
        val text = "hi @ma and you"
        val m = MentionSuggest.active(text, 6)!!
        assertEquals("hi @maya.test and you" to 14, MentionSuggest.insert(text, m, 6, "maya.test"))
    }
}
