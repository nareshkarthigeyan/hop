package social.hop.links

import java.net.Inet6Address
import java.net.InetAddress

/**
 * Keeps link previews on the public internet. A post could link to
 * `http://192.168.1.1/` or a name that resolves to the phone itself; fetching
 * that from every reader's phone would poke at their home network.
 */
object AddressGuard {
    /** Names that never leave the local network, whatever DNS says. */
    private val LOCAL_SUFFIXES = listOf(".localhost", ".local", ".lan", ".home", ".internal", ".intranet", ".corp", ".home.arpa", ".onion")

    /** False for loopback, private, link-local, CGNAT, multicast, documentation and reserved ranges. */
    fun isPublic(address: InetAddress): Boolean = isPublic(address.address)

    fun isPublic(bytes: ByteArray): Boolean = when (bytes.size) {
        4 -> isPublicV4(bytes)
        16 -> isPublicV6(bytes)
        else -> false
    }

    /**
     * Rejects hosts that are plainly local before any DNS lookup: `localhost`,
     * single-label names (resolved through the LAN's search domains), local
     * suffixes, and IP literals in private ranges.
     */
    fun isAllowedHost(host: String): Boolean {
        val h = host.lowercase().trimEnd('.').removePrefix("[").removeSuffix("]")
        if (h.isEmpty() || h == "localhost") return false
        if (LOCAL_SUFFIXES.any { h.endsWith(it) }) return false
        if (':' in h) {
            // An IPv6 literal: parsing it does no lookup.
            val addr = runCatching { InetAddress.getByName(h) }.getOrNull() ?: return false
            return addr is Inet6Address && isPublic(addr)
        }
        val v4 = parseV4Literal(h)
        if (v4 != null) return isPublicV4(v4)
        if ('.' !in h) return false
        // Digits-and-dots that aren't a dotted quad (e.g. "127.1") are odd IPv4 forms: refuse.
        if (h.all { it.isDigit() || it == '.' }) return false
        return true
    }

    /** A dotted-quad IPv4 literal, or null. Also catches hex and single-number forms as "not allowed". */
    internal fun parseV4Literal(h: String): ByteArray? {
        val parts = h.split('.')
        if (parts.size != 4 || parts.any { it.isEmpty() || it.length > 3 || !it.all(Char::isDigit) }) {
            // "0x7f000001" or "2130706433": treat as a (non-public) literal.
            if (h.startsWith("0x") || h.all { it.isDigit() }) return byteArrayOf(0, 0, 0, 0)
            return null
        }
        val nums = parts.map { it.toInt() }
        if (nums.any { it > 255 }) return byteArrayOf(0, 0, 0, 0)
        return ByteArray(4) { nums[it].toByte() }
    }

    private fun u(b: Byte) = b.toInt() and 0xFF

    private fun isPublicV4(b: ByteArray): Boolean {
        val a = u(b[0]); val c = u(b[1]); val d = u(b[2])
        return when {
            a == 0 -> false                              // 0.0.0.0/8 "this network"
            a == 10 -> false                             // private
            a == 100 && c in 64..127 -> false            // carrier-grade NAT
            a == 127 -> false                            // loopback
            a == 169 && c == 254 -> false                // link-local
            a == 172 && c in 16..31 -> false             // private
            a == 192 && c == 0 && d == 0 -> false        // IETF protocol assignments
            a == 192 && c == 0 && d == 2 -> false        // documentation
            a == 192 && c == 88 && d == 99 -> false      // 6to4 relay anycast
            a == 192 && c == 168 -> false                // private
            a == 198 && (c == 18 || c == 19) -> false    // benchmarking
            a == 198 && c == 51 && d == 100 -> false     // documentation
            a == 203 && c == 0 && d == 113 -> false      // documentation
            a >= 224 -> false                            // multicast, reserved, broadcast
            else -> true
        }
    }

    private fun isPublicV6(b: ByteArray): Boolean {
        val first12Zero = (0 until 12).all { b[it] == 0.toByte() }
        if (first12Zero) return false                    // ::, ::1, IPv4-compatible
        val mapped = (0 until 10).all { b[it] == 0.toByte() } && u(b[10]) == 0xFF && u(b[11]) == 0xFF
        if (mapped) return isPublicV4(b.copyOfRange(12, 16))
        val w0 = (u(b[0]) shl 8) or u(b[1])
        val w1 = (u(b[2]) shl 8) or u(b[3])
        return when {
            // NAT64 64:ff9b::/96: judge the IPv4 inside.
            w0 == 0x0064 && w1 == 0xff9b && (4 until 12).all { b[it] == 0.toByte() } -> isPublicV4(b.copyOfRange(12, 16))
            w0 == 0x0064 && w1 == 0xff9b -> false        // 64:ff9b:1::/48 local-use NAT64
            w0 == 0x0100 && (2 until 8).all { b[it] == 0.toByte() } -> false // discard-only 100::/64
            w0 == 0x2001 && w1 == 0x0db8 -> false        // documentation
            w0 == 0x2001 && w1 == 0x0000 -> false        // Teredo
            w0 == 0x2002 -> isPublicV4(b.copyOfRange(2, 6)) // 6to4: the IPv4 inside
            (w0 and 0xFE00) == 0xFC00 -> false           // unique local fc00::/7
            (w0 and 0xFFC0) == 0xFE80 -> false           // link-local fe80::/10
            (w0 and 0xFFC0) == 0xFEC0 -> false           // site-local fec0::/10
            (w0 and 0xFF00) == 0xFF00 -> false           // multicast
            else -> true
        }
    }
}
