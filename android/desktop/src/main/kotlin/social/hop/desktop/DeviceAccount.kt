package social.hop.desktop

import java.io.File

/**
 * Which account this computer runs, and in what role. The seam for one account on many
 * devices (#126): today the desktop always has its own account ([Role.Main]: created or
 * restored here, like a phone). When pairing lands, a [Role.Linked] account is one whose keys
 * a main device handed over; it lives in its own folder so unlinking (or the auto-off timer)
 * can drop it without touching anything else. The UI reads nothing from here except [role].
 */
data class DeviceAccount(
    val role: Role,
    /** Everything for this account: the core's store, settings, cache. */
    val dataDir: File,
) {
    enum class Role {
        /** The account's own device (created or restored from the backup words here). */
        Main,

        /** A device paired to a main device's account (#126, not built yet). */
        Linked,
    }

    /** Where hop-core keeps the identity, feeds and blobs. */
    val coreDir: File get() = File(File(dataDir, "files"), "hop")

    companion object {
        /**
         * The folder for this computer's data. HOP_DESKTOP_DATA moves it (a second account for
         * testing, a build kept apart from the installed app); from Swaroop's desktop app (#18).
         */
        fun defaultDataDir(env: (String) -> String? = System::getenv, os: String = System.getProperty("os.name"), home: String = System.getProperty("user.home")): File {
            env("HOP_DESKTOP_DATA")?.takeIf { it.isNotBlank() }?.let { return File(it) }
            val name = "social.hop.desktop"
            return when {
                os.startsWith("Mac", ignoreCase = true) -> File(home, "Library/Application Support/$name")
                os.startsWith("Windows", ignoreCase = true) -> File(env("APPDATA") ?: "$home\\AppData\\Roaming", name)
                else -> File(env("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.local/share", name)
            }
        }

        /**
         * Things this computer keeps for every account and can download again (the Jam's video
         * player): the system's cache folder, so signing out or unlinking never takes it along.
         */
        fun sharedCacheDir(env: (String) -> String? = System::getenv, os: String = System.getProperty("os.name"), home: String = System.getProperty("user.home")): File {
            val name = "social.hop.desktop"
            return when {
                os.startsWith("Mac", ignoreCase = true) -> File(home, "Library/Caches/$name")
                os.startsWith("Windows", ignoreCase = true) -> File(env("LOCALAPPDATA") ?: "$home\\AppData\\Local", name)
                else -> File(env("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.cache", name)
            }
        }

        /** Today's only kind: this computer's own account in [dir]. */
        fun main(dir: File = defaultDataDir()) = DeviceAccount(Role.Main, dir)
    }
}
