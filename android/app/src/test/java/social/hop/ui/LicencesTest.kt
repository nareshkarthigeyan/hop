package social.hop.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.settings.Licences
import social.hop.ui.settings.SettingsGate
import social.hop.ui.settings.SettingsIndex
import social.hop.ui.settings.SettingsRoutes

/**
 * Attribution is a licence condition for every dataset and font Hop bundles, and the UK
 * Advanced Cryptics Dictionary also requires its document verbatim. Both are easy to drop by
 * accident, so this test pins them: NOTICE credits each source, and every licence text the
 * Licences screen offers is in the APK and says what it should.
 *
 * The checks run on text with runs of whitespace collapsed, so rewrapping a paragraph of
 * NOTICE never fails them.
 */
class LicencesTest {
    // The working directory differs between the :app and :desktop test tasks, as in ContributorsTest.
    private fun repoFile(fromApp: String, fromAndroid: String): File =
        listOf(fromApp, fromAndroid).map(::File).first { it.exists() }

    private fun flat(text: String) = text.replace(Regex("\\s+"), " ")

    // The repo root is two levels above android/app and one above android. Both candidates can
    // name a file, so take the one that is Hop's NOTICE.
    private val notice = flat(
        listOf("../../NOTICE", "../NOTICE")
            .map(::File)
            .first { it.exists() && it.readText().startsWith("Hop") }
            .readText(),
    )

    private fun asset(path: String) = repoFile("src/main/assets/$path", "app/src/main/assets/$path")

    @Test
    fun noticeCreditsEveryBundledSource() {
        listOf(
            "Open Trivia Database",
            "https://opentdb.com/",
            "PIXELTAIL GAMES LLC",
            "Creative Commons Attribution-ShareAlike 4.0 International License",
            "CC-BY-SA-4.0",
            "android/app/src/main/assets/games/trivia-v2.tsv",
            "SCOWL (Spell Checker Oriented Word Lists) release 2020.12.07",
            "Kevin Atkinson",
            "android/app/src/main/assets/games/hopwords-valid-v2.txt",
            "android/app/src/main/assets/games/hopwords-answers-v2.txt",
            "UK Advanced Cryptics Dictionary",
            "J Ross Beresford",
            "SIL Open Font License",
        ).forEach { assertTrue("NOTICE does not mention $it", it in notice) }
    }

    @Test
    fun noticeSaysShareAlikeOutlivesHopsOwnLicence() {
        assertTrue("NOTICE must say the trivia file stays under CC BY-SA 4.0", "stay under CC BY-SA 4.0" in notice)
        assertTrue("NOTICE must contrast that with Hop's GPL-3.0", "GPL-3.0" in notice)
    }

    @Test
    fun everyLicenceTextIsBundledAndSaysWhatItShould() {
        val required = mapOf(
            "trivia" to "Attribution-ShareAlike 4.0 International",
            "scowl" to "Permission to use, copy, modify, distribute and sell these word lists",
            "ukacd" to "the text of this document must be included verbatim",
            "inter" to "SIL OPEN FONT LICENSE Version 1.1",
        )
        assertEquals(required.keys, Licences.all.map { it.id }.toSet())
        Licences.all.forEach { l ->
            val raw = asset(l.asset).readText()
            assertTrue("${l.asset} is too short to be a licence", raw.length > 1000)
            assertTrue("${l.asset} is missing its licence text", required.getValue(l.id) in flat(raw))
            assertTrue("NOTICE does not name ${l.asset}", l.asset.substringAfterLast('/') in notice)
        }
    }

    @Test
    fun theUkacdDocumentShipsInFull() {
        val text = flat(asset(Licences.all.first { it.id == "ukacd" }.asset).readText())
        // Its licence asks for the whole document, not only the restriction: title page to licence.
        listOf(
            "The UK Advanced Cryptics Dictionary",
            "Copyright (c) J Ross Beresford 1993-2000",
            "INTRODUCTION",
            "EDITORIAL POLICY",
            "LICENSING INFORMATION",
            "the copyright notice must be prominently displayed",
        ).forEach { assertTrue("UKACD.txt is missing \"$it\"", it in text) }
    }

    @Test
    fun eachEntryShowsAHolderAndALicence() {
        Licences.all.forEach { l ->
            assertEquals("Copyright ${l.holder} · ${l.licence}", l.credit)
            assertTrue("${l.id}: covers should read as a sentence", l.covers.endsWith("."))
        }
        assertEquals(Licences.all.size, Licences.all.map { it.id }.toSet().size)
        // The trivia row has to say this on screen: ShareAlike outlives Hop's own licence.
        val trivia = Licences.all.first { it.id == "trivia" }
        assertEquals("CC BY-SA 4.0", trivia.licence)
        assertTrue("the trivia row must mention ShareAlike", "ShareAlike" in trivia.covers)
    }

    @Test
    fun searchLeadsToTheLicencesScreen() {
        val open = SettingsGate.entries.toSet()
        listOf("licence", "trivia", "open trivia db", "cc by-sa", "word list", "scowl", "ukacd").forEach { q ->
            val hit = SettingsIndex.search(q, open).firstOrNull { it.id == "licences" }
            assertTrue("search(\"$q\") does not find the licences row", hit != null)
            assertEquals(SettingsRoutes.LICENCES, SettingsIndex.routeOf(hit!!))
        }
    }
}
