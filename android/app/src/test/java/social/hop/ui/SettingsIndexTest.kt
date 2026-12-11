package social.hop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.settings.SettingsGate
import social.hop.ui.settings.SettingsIndex
import social.hop.ui.settings.SettingsRoutes
import social.hop.ui.settings.SettingsSection

class SettingsIndexTest {
    private val all = SettingsGate.entries.toSet()
    private fun ids(q: String, open: Set<SettingsGate> = all) = SettingsIndex.search(q, open).map { it.id }

    @Test
    fun everySectionIsOnTheTopLevelScreenOnce() {
        val shown = SettingsIndex.groups.flatten()
        assertEquals(SettingsSection.entries.toList(), shown)
        assertEquals(shown.size, shown.toSet().size)
    }

    @Test
    fun entryIdsAreUniqueAndEverySectionHasRows() {
        val ids = SettingsIndex.entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        SettingsSection.entries.forEach { s -> assertTrue("$s has no rows", SettingsIndex.entries.any { it.section == s && it.route == null }) }
    }

    @Test
    fun blankQueryFindsNothing() {
        assertTrue(ids("").isEmpty())
        assertTrue(ids("   ").isEmpty())
    }

    @Test
    fun matchesTitlesCaseInsensitively() {
        assertEquals("blocked", ids("BLOCKED").first())
        assertEquals("read-receipts", ids("read rec").first())
    }

    @Test
    fun matchesKeywords() {
        assertTrue("backup-words" in ids("recovery phrase"))
        assertTrue("read-receipts" in ids("seen"))
        assertTrue("theme" in ids("dark"))
        assertTrue("storage" in ids("cache"))
    }

    @Test
    fun everyWordMustMatch() {
        assertTrue(ids("dark storage").isEmpty())
        assertTrue(ids("zzz").isEmpty())
    }

    @Test
    fun titleMatchesComeBeforeKeywordMatches() {
        // "Pubs" is a title; "Host a pub" and the auto-pubs row mention pubs too.
        val r = ids("pub")
        assertEquals("pubs", r.first())
        assertTrue(r.indexOf("pubs") < r.indexOf("reach").let { if (it < 0) Int.MAX_VALUE else it })
    }

    @Test
    fun gatedRowsOnlyWhenTheGateIsOpen() {
        assertFalse("incoming-calls" in ids("incoming", emptySet()))
        assertTrue("incoming-calls" in ids("incoming", setOf(SettingsGate.Api34)))
        assertFalse("demo-ring" in ids("ring", setOf(SettingsGate.DemoBuild)))
        assertTrue("demo-ring" in ids("ring", setOf(SettingsGate.DemoBuild, SettingsGate.DemoOn)))
    }

    @Test
    fun technicalRowsLiveInAdvanced() {
        listOf("node-id", "this-node", "relay").forEach { id ->
            assertEquals(SettingsSection.Advanced, SettingsIndex.entries.first { it.id == id }.section)
        }
    }

    @Test
    fun resultsLeadToTheirSectionOrTheirOwnScreen() {
        val blocked = SettingsIndex.entries.first { it.id == "blocked" }
        assertEquals("settings/privacy", SettingsIndex.routeOf(blocked))
        val bookmarks = SettingsIndex.entries.first { it.id == "bookmarks" }
        assertEquals(Routes.BOOKMARKS, SettingsIndex.routeOf(bookmarks))
        assertEquals("Settings", bookmarks.breadcrumb)
        SettingsSection.entries.forEach { assertEquals(it, SettingsSection.fromKey(SettingsRoutes.section(it).removePrefix("settings/"))) }
        assertEquals(null, SettingsSection.fromKey("nope"))
    }

    // multi-device (#126)
    @Test
    fun devicesIsFoundUnderAccount() {
        assertEquals("devices", ids("link a computer").first())
        assertEquals("devices", ids("devices").first())
        val e = SettingsIndex.entries.first { it.id == "devices" }
        assertEquals(SettingsSection.Account, e.section)
        assertEquals(SettingsRoutes.DEVICES, e.route)
    }
}
