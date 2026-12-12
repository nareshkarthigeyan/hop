package social.hop.data

/**
 * account: after "Delete account", removes everything Hop kept on this phone and starts it again
 * at onboarding. The core has already removed the identity, database and images; this clears the
 * app's own settings, caches and files (drafts, bookmarks, chat prefs, link previews, Jam logs).
 */
fun interface AccountWiper {
    suspend fun wipeAndRestart()
}
