package social.hop.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The updater must only ever offer a published, non-prerelease release. Drafts
 * exist while the release workflow verifies the uploaded assets, so they must
 * never be offered.
 */
class ReleaseSourceTest {

    private fun release(tag: String, draft: Boolean = false, prerelease: Boolean = false) = """
        {"tag_name":"$tag","name":"Hop","body":"notes","html_url":"https://example.invalid/r",
         "draft":$draft,"prerelease":$prerelease,
         "assets":[
           {"name":"hop-pub-0.2.1-linux-x86_64.tar.gz","browser_download_url":"https://example.invalid/pub","size":1},
           {"name":"hop-0.2.1.apk","browser_download_url":"https://example.invalid/apk","size":42},
           {"name":"SHA256SUMS","browser_download_url":"https://example.invalid/sums","size":3}
         ]}
    """.trimIndent()

    @Test
    fun aPublishedReleaseIsOffered() {
        val r = GitHubReleaseSource.parse(release("v0.2.1"))
        assertNotNull(r)
        assertEquals("v0.2.1", r!!.tag)
        assertEquals("hop-0.2.1.apk", r.apkName)
        assertEquals("https://example.invalid/sums", r.sumsUrl)
    }

    private val split = """
        {"tag_name":"v0.5.1","name":"Hop","body":"","html_url":"https://example.invalid/r",
         "assets":[
           {"name":"SHA256SUMS","browser_download_url":"https://example.invalid/sums","size":3},
           {"name":"hop-0.5.1.apk","browser_download_url":"https://example.invalid/arm","size":20},
           {"name":"hop-pub-0.5.1-linux-x86_64.tar.gz","browser_download_url":"https://example.invalid/pub","size":1},
           {"name":"x86_64-hop-0.5.1.apk","browser_download_url":"https://example.invalid/x86","size":21}
         ]}
    """.trimIndent()

    @Test
    fun eachDeviceGetsTheApkForItsAbi() {
        assertEquals("hop-0.5.1.apk", GitHubReleaseSource.parse(split, abi = "arm64-v8a")!!.apkName)
        assertEquals("x86_64-hop-0.5.1.apk", GitHubReleaseSource.parse(split, abi = "x86_64")!!.apkName)
        // Releases before the split have only hop-X.apk, holding both cores.
        assertEquals("hop-0.2.1.apk", GitHubReleaseSource.parse(release("v0.2.1"), abi = "x86_64")!!.apkName)
        assertEquals("hop-0.5.1.apk", GitHubReleaseSource.parse(split)!!.apkName)
    }

    @Test
    fun prereleasesAreNeverOffered() {
        assertNull(GitHubReleaseSource.parse(release("nightly", prerelease = true)))
    }

    @Test
    fun draftsAreNeverOffered() {
        assertNull(GitHubReleaseSource.parse(release("v0.2.1", draft = true)))
    }
}
