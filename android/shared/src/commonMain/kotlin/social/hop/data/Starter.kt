package social.hop.data

import social.hop.platform.PlatformContext
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import social.hop.platform.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * What the first-run experience remembers on this phone: which system prompts were
 * already shown (so they are never asked twice, even after a restart), an invite that
 * arrived before onboarding finished, and the Home starter checklist and backup card.
 */
data class StarterFlags(
    /** The notification permission was asked for (by onboarding or Home). Never asked again automatically. */
    val notificationsAsked: Boolean = false,
    /** Android's own permission dialog was shown (not just Hop's screen, where "Not now" skips it). */
    val notificationsPrompted: Boolean = false,
    /** The "run in the background" (battery optimisation) prompt was shown. */
    val batteryAsked: Boolean = false,
    /** An invite code from a link or a share, kept until onboarding has used it. */
    val pendingInvite: String? = null,
    /** Onboarding finished on this phone, so Home shows the starter checklist. */
    val checklistActive: Boolean = false,
    /** The checklist was closed for good. */
    val checklistDismissed: Boolean = false,
    /** The backup words were shown and three of them checked. */
    val backupChecked: Boolean = false,
    /** The stand-alone "Save your backup words" card was closed. */
    val backupCardDismissed: Boolean = false,
)

private val PlatformContext.starterStore: DataStore<Preferences> get() = preferencesDataStore("hop_starter")

/** [StarterFlags], in DataStore (or in memory when [store] is null: tests and previews). */
class StarterPrefs(private val store: DataStore<Preferences>?) {
    private val memory = MutableStateFlow(StarterFlags())

    val flags: Flow<StarterFlags> =
        store?.data?.catch { emit(emptyPreferences()) }?.map(::read) ?: memory

    suspend fun current(): StarterFlags = flags.first()

    suspend fun update(change: (StarterFlags) -> StarterFlags) {
        if (store == null) {
            memory.update(change)
        } else {
            store.edit { p -> write(p, change(read(p))) }
        }
    }

    suspend fun setNotificationsAsked(prompted: Boolean = false) =
        update { it.copy(notificationsAsked = true, notificationsPrompted = it.notificationsPrompted || prompted) }
    suspend fun setBatteryAsked() = update { it.copy(batteryAsked = true) }
    suspend fun setPendingInvite(code: String?) = update { it.copy(pendingInvite = code) }
    suspend fun setChecklistActive() = update { it.copy(checklistActive = true) }
    suspend fun dismissChecklist() = update { it.copy(checklistDismissed = true) }
    suspend fun setBackupChecked() = update { it.copy(backupChecked = true) }
    suspend fun dismissBackupCard() = update { it.copy(backupCardDismissed = true) }

    private object Keys {
        val notificationsAsked = booleanPreferencesKey("notifications_asked")
        val notificationsPrompted = booleanPreferencesKey("notifications_prompted")
        val batteryAsked = booleanPreferencesKey("battery_asked")
        val pendingInvite = stringPreferencesKey("pending_invite")
        val checklistActive = booleanPreferencesKey("checklist_active")
        val checklistDismissed = booleanPreferencesKey("checklist_dismissed")
        val backupChecked = booleanPreferencesKey("backup_checked")
        val backupCardDismissed = booleanPreferencesKey("backup_card_dismissed")
    }

    private fun read(p: Preferences) = StarterFlags(
        notificationsAsked = p[Keys.notificationsAsked] ?: false,
        notificationsPrompted = p[Keys.notificationsPrompted] ?: false,
        batteryAsked = p[Keys.batteryAsked] ?: false,
        pendingInvite = p[Keys.pendingInvite],
        checklistActive = p[Keys.checklistActive] ?: false,
        checklistDismissed = p[Keys.checklistDismissed] ?: false,
        backupChecked = p[Keys.backupChecked] ?: false,
        backupCardDismissed = p[Keys.backupCardDismissed] ?: false,
    )

    private fun write(p: MutablePreferences, f: StarterFlags) {
        p[Keys.notificationsAsked] = f.notificationsAsked
        p[Keys.notificationsPrompted] = f.notificationsPrompted
        p[Keys.batteryAsked] = f.batteryAsked
        if (f.pendingInvite != null) p[Keys.pendingInvite] = f.pendingInvite else p.remove(Keys.pendingInvite)
        p[Keys.checklistActive] = f.checklistActive
        p[Keys.checklistDismissed] = f.checklistDismissed
        p[Keys.backupChecked] = f.backupChecked
        p[Keys.backupCardDismissed] = f.backupCardDismissed
    }

    companion object {
        fun persistent(context: PlatformContext) = StarterPrefs(context.starterStore)
        fun inMemory() = StarterPrefs(null)
    }
}

/** When Hop may ask for the notification permission on its own. */
object NotificationAsk {
    /** Android 13 added the runtime permission; older versions allow notifications by default. */
    const val RUNTIME_SDK = 33

    fun needed(sdk: Int, granted: Boolean): Boolean = sdk >= RUNTIME_SDK && !granted

    /** Ask automatically only once per install: after that, only from a button the person taps. */
    fun shouldAutoAsk(sdk: Int, granted: Boolean, asked: Boolean): Boolean = needed(sdk, granted) && !asked

    /**
     * From a tap (the Home checklist): Android's dialog can still show if it never has, or if it
     * says a rationale is due (denied once). Otherwise only the app's notification settings can help.
     */
    fun canShowDialog(sdk: Int, prompted: Boolean, rationale: Boolean): Boolean = sdk >= RUNTIME_SDK && (!prompted || rationale)
}
