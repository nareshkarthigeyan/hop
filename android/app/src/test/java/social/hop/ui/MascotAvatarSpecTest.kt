package social.hop.ui

import java.io.File
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import social.hop.ui.avatar.AvatarPosition
import social.hop.ui.avatar.MascotAvatarSpec
import social.hop.ui.mascot.MascotAccessory
import social.hop.ui.mascot.contrast

/** The default-avatar generator (#115) against the shared test vectors and the colour rules. */
class MascotAvatarSpecTest {

    private fun vectors(): List<JSONObject> {
        // Gradle runs unit tests from android/app; the file lives in docs/ at the repo root.
        val file = listOf("../../docs/avatar-test-vectors.json", "docs/avatar-test-vectors.json").map(::File).first { it.isFile }
        val arr = JSONObject(file.readText()).getJSONArray("vectors")
        return List(arr.length()) { arr.getJSONObject(it) }
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun rgb(argb: Long) = "#%06X".format(argb and 0xFFFFFF)
    private fun snake(name: String) = name.replace(Regex("(?<=[a-z])(?=[A-Z])"), "_").lowercase()

    @Test
    fun matchesTheSharedTestVectors() {
        val all = vectors()
        assertEquals(20, all.size)
        for (v in all) {
            val spec = MascotAvatarSpec.from(hex(v.getString("seed")))
            val seed = v.getString("seed")
            assertEquals(seed, v.getInt("pair"), spec.pair)
            assertEquals(seed, v.getString("pair_name"), MascotAvatarSpec.PAIRS[spec.pair].name)
            assertEquals(seed, v.getString("background"), rgb(spec.background))
            assertEquals(seed, v.getString("head"), rgb(spec.head))
            assertEquals(seed, v.getString("face"), rgb(spec.face))
            assertEquals(seed, v.getString("accessory_color"), rgb(spec.accessoryColor))
            assertEquals(seed, v.getString("eyes"), snake(spec.eyes.name))
            assertEquals(seed, v.getString("mouth"), snake(spec.mouth.name))
            assertEquals(seed, v.getInt("tilt"), spec.tilt)
            assertEquals(seed, v.getString("position"), snake(spec.position.name))
            assertEquals(seed, v.getString("cheeks"), snake(spec.cheeks.name))
            assertEquals(seed, v.getString("accessory"), snake(spec.accessory.name))
        }
    }

    @Test
    fun everyPairPassesTheContrastRules() {
        assertEquals(24, MascotAvatarSpec.PAIRS.size)
        for (p in MascotAvatarSpec.PAIRS) {
            val spec = MascotAvatarSpec.from(byteArrayOf(MascotAvatarSpec.PAIRS.indexOf(p).toByte()))
            assertTrue("${p.name}: face on head", contrast(spec.face, p.head) >= 4.5)
            assertTrue("${p.name}: head on background", contrast(p.head, p.background) >= 1.6)
            assertTrue("${p.name}: accessory on head", contrast(p.accessory, p.head) >= 2.0)
        }
    }

    @Test
    fun deterministicAndVaried() {
        val seeds = (0 until 2000).map { MessageDigest.getInstance("SHA-256").digest("person-$it".toByteArray()) }
        val specs = seeds.map { MascotAvatarSpec.from(it) }
        assertEquals(specs, seeds.map { MascotAvatarSpec.from(it.copyOf()) })
        assertEquals(24, specs.map { it.pair }.toSet().size)
        assertEquals(6, specs.map { it.eyes }.toSet().size)
        assertEquals(6, specs.map { it.mouth }.toSet().size)
        assertEquals(AvatarPosition.entries.toSet(), specs.map { it.position }.toSet())
        assertEquals(25, specs.map { it.tilt }.toSet().size)
        val dressed = specs.count { it.accessory != MascotAccessory.None }.toDouble() / specs.size
        assertTrue("about one in three wears something: $dressed", dressed in 0.28..0.39)
        // Thousands of distinct looks.
        assertTrue(specs.map { it.copy(tilt = 0) }.toSet().size > 1500)
    }

    @Test
    fun emptySeedReadsAsZeros() {
        assertEquals(MascotAvatarSpec.from(ByteArray(32)), MascotAvatarSpec.from(ByteArray(0)))
    }
}
