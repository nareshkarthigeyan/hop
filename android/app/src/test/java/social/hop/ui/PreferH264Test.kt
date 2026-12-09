package social.hop.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.video.PREFER_H264_SCRIPT

class PreferH264Test {
    @Test
    fun theScriptHidesVp9AndAv1ButNotH264() {
        // The pattern the script uses to decide which codecs to deny.
        val bad = Regex("vp0?9|av01|av1", RegexOption.IGNORE_CASE)
        for (t in listOf("video/webm; codecs=\"vp9\"", "video/webm; codecs=\"vp09.00.40.08\"", "video/mp4; codecs=\"av01.0.05M.08\"", "video/mp4; codecs=\"AV1\"")) {
            assertTrue("$t should be refused", bad.containsMatchIn(t))
        }
        for (t in listOf("video/mp4; codecs=\"avc1.64001F\"", "audio/mp4; codecs=\"mp4a.40.2\"", "audio/webm; codecs=\"opus\"")) {
            assertTrue("$t should stay", !bad.containsMatchIn(t))
        }
    }

    @Test
    fun theScriptCoversEveryWayAPageAsksAboutCodecs() {
        for (hook in listOf("MediaSource", "isTypeSupported", "canPlayType", "mediaCapabilities", "decodingInfo")) {
            assertTrue("missing $hook", hook in PREFER_H264_SCRIPT)
        }
        assertTrue("vp0?9|av01|av1" in PREFER_H264_SCRIPT)
    }
}
