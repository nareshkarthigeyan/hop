package social.hop.onboarding

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import social.hop.data.NotificationAsk
import social.hop.data.StarterFlags
import social.hop.data.StarterPrefs
import social.hop.ui.home.Karma
import social.hop.ui.home.KarmaAction
import social.hop.ui.home.StarterFacts
import social.hop.ui.home.StarterItem
import social.hop.ui.home.StarterRules

class StarterTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** A real DataStore on disk; a second one on the same file stands in for an app restart. */
    private fun <T> withStore(file: java.io.File, block: suspend (StarterPrefs) -> T): T {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = PreferenceDataStoreFactory.create(scope = scope) { file }
            return runBlocking { block(StarterPrefs(store)) }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun theNotificationAskedFlagSurvivesARestart() {
        val file = java.io.File(tmp.root, "starter.preferences_pb")
        withStore(file) { p ->
            assertFalse(p.current().notificationsAsked)
            p.setNotificationsAsked(prompted = true)
            p.setPendingInvite("hop1.abcdefghijklmnopqrstuvwxyz")
        }
        // Give the first store's scope a moment to release the file.
        Thread.sleep(100)
        withStore(file) { p ->
            val f = p.current()
            assertTrue(f.notificationsAsked)
            assertTrue(f.notificationsPrompted)
            assertFalse(f.batteryAsked)
            assertEquals("hop1.abcdefghijklmnopqrstuvwxyz", f.pendingInvite)
            p.setPendingInvite(null)
            assertNull(p.current().pendingInvite)
        }
    }

    @Test
    fun notificationsAreAskedAutomaticallyOnlyOnce() {
        assertTrue(NotificationAsk.shouldAutoAsk(sdk = 34, granted = false, asked = false))
        assertFalse(NotificationAsk.shouldAutoAsk(sdk = 34, granted = false, asked = true))
        assertFalse(NotificationAsk.shouldAutoAsk(sdk = 34, granted = true, asked = false))
        // Before Android 13 there's no runtime permission to ask for.
        assertFalse(NotificationAsk.shouldAutoAsk(sdk = 32, granted = false, asked = false))
        assertFalse(NotificationAsk.needed(sdk = 30, granted = false))
    }

    @Test
    fun theChecklistShowsAndroidsDialogOnlyWhileItCanStillAppear() {
        // "Not now" on Hop's own screen: Android's dialog never showed, so a tap can show it.
        assertTrue(NotificationAsk.canShowDialog(sdk = 34, prompted = false, rationale = false))
        // Denied once: Android allows one more ask.
        assertTrue(NotificationAsk.canShowDialog(sdk = 34, prompted = true, rationale = true))
        // Denied for good: only Settings.
        assertFalse(NotificationAsk.canShowDialog(sdk = 34, prompted = true, rationale = false))
        assertFalse(NotificationAsk.canShowDialog(sdk = 32, prompted = false, rationale = false))
    }

    private val nothing = StarterFacts(following = 0, posts = 0, hasPhoto = false, notificationsOn = false, backupChecked = false)

    @Test
    fun checklistItemsTickFromRealState() {
        assertEquals(0, StarterRules.doneCount(nothing))
        assertTrue(StarterRules.done(StarterItem.AddFriend, nothing.copy(following = 1)))
        assertTrue(StarterRules.done(StarterItem.FirstPost, nothing.copy(posts = 1)))
        assertTrue(StarterRules.done(StarterItem.Photo, nothing.copy(hasPhoto = true)))
        assertTrue(StarterRules.done(StarterItem.Notifications, nothing.copy(notificationsOn = true)))
        assertTrue(StarterRules.done(StarterItem.Backup, nothing.copy(backupChecked = true)))
        val all = StarterFacts(following = 3, posts = 2, hasPhoto = true, notificationsOn = true, backupChecked = true)
        assertTrue(StarterRules.allDone(all))
        assertEquals(1f, StarterRules.progress(all))
        assertEquals(0.4f, StarterRules.progress(nothing.copy(posts = 1, hasPhoto = true)), 0.001f)
    }

    @Test
    fun checklistShowsAfterOnboardingUntilDismissed() {
        assertFalse(StarterRules.showChecklist(StarterFlags()))
        assertTrue(StarterRules.showChecklist(StarterFlags(checklistActive = true)))
        assertFalse(StarterRules.showChecklist(StarterFlags(checklistActive = true, checklistDismissed = true)))
    }

    @Test
    fun backupCardShowsOnlyWithoutTheChecklistAndUntilDoneOrDismissed() {
        // Someone who updated from an older version: no checklist, so the card.
        assertTrue(StarterRules.showBackupCard(StarterFlags()))
        assertFalse(StarterRules.showBackupCard(StarterFlags(checklistActive = true)))
        assertTrue(StarterRules.showBackupCard(StarterFlags(checklistActive = true, checklistDismissed = true)))
        assertFalse(StarterRules.showBackupCard(StarterFlags(backupChecked = true)))
        assertFalse(StarterRules.showBackupCard(StarterFlags(backupCardDismissed = true)))
    }

    @Test
    fun karmaHintsAreOneMapAndHiddenUntilKarmaExists() {
        assertFalse(Karma.ENABLED)
        assertNull(Karma.hint(StarterItem.AddFriend))
        assertEquals(mapOf(KarmaAction.NewFriend to 10, KarmaAction.ProfilePhoto to 5, KarmaAction.Name to 5, KarmaAction.FirstPost to 3), Karma.POINTS)
        assertEquals("+10 karma", Karma.hint(StarterItem.AddFriend, enabled = true))
        assertEquals("+5 karma", Karma.hint(StarterItem.Photo, enabled = true))
        assertEquals("+3 karma", Karma.hint(StarterItem.FirstPost, enabled = true))
        assertNull(Karma.hint(StarterItem.Backup, enabled = true))
    }
}
