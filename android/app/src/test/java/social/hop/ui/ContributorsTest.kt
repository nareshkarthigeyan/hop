package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.settings.Contributor
import social.hop.ui.settings.Contributors

class ContributorsTest {
    @Test
    fun parsesTheAssetFormat() {
        val json = """[
            {"login":"ada","name":"Ada Lovelace","contributions":102},
            {"login":"bob","name":"bob","contributions":1}
        ]"""
        assertEquals(
            listOf(Contributor("ada", "Ada Lovelace", 102), Contributor("bob", "bob", 1)),
            Contributors.parse(json),
        )
    }

    @Test
    fun missingOrNullNameFallsBackToLogin() {
        val list = Contributors.parse("""[{"login":"cy","contributions":3},{"login":"di","name":null,"contributions":2},{"login":"ed","name":"  ","contributions":1}]""")
        assertEquals(listOf("cy", "di", "ed"), list.map { it.name })
    }

    @Test
    fun skipsEntriesWithoutALoginAndSurvivesBrokenFiles() {
        assertEquals(listOf("ok"), Contributors.parse("""[{"name":"x"},{"login":""},3,{"login":"ok"}]""").map { it.login })
        assertTrue(Contributors.parse("not json").isEmpty())
        assertTrue(Contributors.parse("{}").isEmpty())
    }

    @Test
    fun captionAndProfileLink() {
        assertEquals("1 contribution", Contributors.caption(Contributor("a", "A", 1)))
        assertEquals("12 contributions", Contributors.caption(Contributor("a", "A", 12)))
        assertEquals("https://github.com/ada", Contributor("ada", "Ada", 1).profileUrl)
    }

    @Test
    fun bundledListHasNoBotsOrAssistants() {
        val f = listOf("src/main/assets/contributors.json", "app/src/main/assets/contributors.json").map { java.io.File(it) }.first { it.exists() }
        val list = Contributors.parse(f.readText())
        assertTrue(list.isNotEmpty())
        list.forEach { c ->
            val s = (c.login + " " + c.name).lowercase()
            assertTrue(c.login, !c.login.endsWith("[bot]") && "claude" !in s && "anthropic" !in s)
        }
        assertEquals(list.sortedByDescending { it.contributions }.map { it.contributions }, list.map { it.contributions })
    }

    @Test
    fun avatarsAreBundledAssetsOnlyForRealLogins() {
        assertEquals("contributors/nareshkarthigeyan", Contributors.avatarAsset("nareshkarthigeyan"))
        assertEquals("contributors/some-one-2", Contributors.avatarAsset("some-one-2"))
        // Nothing that could leave the folder or isn't a GitHub login.
        assertEquals(null, Contributors.avatarAsset("../secrets"))
        assertEquals(null, Contributors.avatarAsset("a/b"))
        assertEquals(null, Contributors.avatarAsset(""))
        assertEquals(null, Contributors.avatarAsset("x".repeat(40)))
    }

    @Test
    fun generatedAvatarSeedIsStablePerLogin() {
        assertEquals(32, Contributors.seed("alice").size)
        assertTrue(Contributors.seed("alice").contentEquals(Contributors.seed("Alice")))
        assertFalse(Contributors.seed("alice").contentEquals(Contributors.seed("bob")))
    }
}
