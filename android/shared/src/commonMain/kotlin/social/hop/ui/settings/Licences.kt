package social.hop.ui.settings

import social.hop.platform.PlatformContext
import social.hop.platform.readAsset

/**
 * One work Hop bundles from someone else, and the licence text that ships with it.
 * [asset]: the licence text in the APK, under `assets/`. [url]: the upstream page, or null
 * when the work has none.
 */
data class Licence(
    val id: String,
    val title: String,
    val holder: String,
    val licence: String,
    val covers: String,
    val asset: String,
    val url: String? = null,
) {
    /** The credit line under the title: who holds the copyright and under what licence. */
    val credit: String get() = "Copyright $holder · $licence"
}

/**
 * What Settings → About & support → Licences shows. Every entry's licence requires
 * attribution, and the UK Advanced Cryptics Dictionary also requires its document to ship
 * verbatim, so the list and NOTICE have to stay in step. `LicencesTest` pins both.
 *
 * Read from the APK only, like the contributors list: this screen never fetches anything.
 * `android/shared/build.gradle.kts` copies `assets/` onto the desktop classpath, so the same
 * files are there on the desktop.
 */
object Licences {
    val all: List<Licence> = listOf(
        Licence(
            id = "trivia",
            title = "Open Trivia Database",
            holder = "PIXELTAIL GAMES LLC",
            licence = "CC BY-SA 4.0",
            covers = "The questions in Hop's trivia game. ShareAlike: the bundled question file, and any adaptation of it, stay under CC BY-SA 4.0 even though the rest of Hop is GPL v3.",
            asset = "licenses/OpenTriviaDB-CC-BY-SA-4.0.txt",
            url = "https://opentdb.com/",
        ),
        Licence(
            id = "scowl",
            title = "SCOWL 2020.12.07",
            holder = "2000-2018 Kevin Atkinson",
            licence = "BSD-style permission notice",
            covers = "The 11,423 words Hop Words accepts as a guess, and the 2,035 it takes the word of the day from.",
            asset = "licenses/SCOWL.txt",
            url = "http://wordlist.aspell.net/",
        ),
        Licence(
            id = "ukacd",
            title = "UK Advanced Cryptics Dictionary",
            holder = "J Ross Beresford 1993-2000",
            licence = "Freeware",
            covers = "Part of that guess list: SCOWL size 80, which Hop Words uses, includes it. Its licence asks that this notice be displayed and that its document ship in full, so the whole document is below.",
            asset = "licenses/UKACD.txt",
        ),
        Licence(
            id = "inter",
            title = "Inter",
            holder = "2016 The Inter Project Authors",
            licence = "SIL Open Font License 1.1",
            covers = "The typeface Hop is set in.",
            asset = "licenses/Inter-OFL.txt",
            url = "https://github.com/rsms/inter",
        ),
    )

    /** [licence]'s bundled text, or null when the build is missing the file. */
    fun text(context: PlatformContext, licence: Licence): String? =
        runCatching { context.readAsset(licence.asset)!!.decodeToString() }.getOrNull()
}
