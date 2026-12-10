package social.hop.jam

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test
import social.hop.ui.jam.StageColors

/** The stage's head colours match the mascot avatars (docs/avatar-test-vectors.json, #115). */
class StageColorsTest {
    private fun seed(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // seed, pair, head, face: five of the mascot lane's vectors.
    private val vectors = listOf(
        listOf("0000000000000000000000000000000000000000000000000000000000000000", "0", "FF5B2E", "111214"),
        listOf("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", "15", "8A9A3B", "111214"),
        listOf("f39a33d8d5373fd9fe83d31e4ce84cbdec67a8975e3ce41a6065c86877d16dcf", "3", "93C23A", "111214"),
        listOf("8f6b888fbb857ee7728c752452fe67a00ac5f8b8a3506bd9661eca7cc0cad2e0", "23", "D7263D", "FAF8F5"),
        listOf("cbb10e24440e30b1b16e8fe63e15f4934476e096d85fb71cbde979f6647256b4", "11", "F2708F", "111214"),
    )

    @Test
    fun matchesTheMascotVectors() {
        for ((hex, pair, head, face) in vectors) {
            val s = seed(hex)
            assertEquals(hex, pair.toInt(), StageColors.pair(s))
            assertEquals(hex, Color(0xFF000000 or head.toLong(16)), StageColors.head(s))
            assertEquals(hex, Color(0xFF000000 or face.toLong(16)), StageColors.face(StageColors.head(s)))
        }
    }
}
