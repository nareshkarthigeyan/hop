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

    @Test
    fun prereleasesAreNeverOffered() {
        assertNull(GitHubReleaseSource.parse(release("nightly", prerelease = true)))
    }

    @Test
    fun draftsAreNeverOffered() {
        assertNull(GitHubReleaseSource.parse(release("v0.2.1", draft = true)))
    }
}
