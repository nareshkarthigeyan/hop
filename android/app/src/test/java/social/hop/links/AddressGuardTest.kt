package social.hop.links

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class AddressGuardTest {
    private fun ip(s: String) = InetAddress.getByName(s) // literals only: no DNS

    @Test
    fun blocksPrivateAndSpecialIpv4() {
        listOf(
            "0.0.0.0", "10.1.2.3", "100.64.0.1", "100.127.255.255", "127.0.0.1", "127.8.8.8",
            "169.254.169.254", "172.16.0.1", "172.31.255.255", "192.0.0.1", "192.0.2.5",
            "192.168.1.1", "198.18.0.1", "198.51.100.1", "203.0.113.9", "224.0.0.1", "239.1.1.1",
            "240.0.0.1", "255.255.255.255",
        ).forEach { assertFalse(it, AddressGuard.isPublic(ip(it))) }
    }

    @Test
    fun allowsPublicIpv4() {
        listOf("1.1.1.1", "8.8.8.8", "93.184.216.34", "172.15.0.1", "172.32.0.1", "100.63.0.1", "100.128.0.1", "192.169.0.1")
            .forEach { assertTrue(it, AddressGuard.isPublic(ip(it))) }
    }

    @Test
    fun blocksPrivateAndSpecialIpv6() {
        listOf(
            "::", "::1", "::ffff:127.0.0.1", "::ffff:192.168.0.1", "::127.0.0.1", "fc00::1", "fd12:3456::1",
            "fe80::1", "fec0::1", "ff02::1", "2001:db8::1", "64:ff9b::a00:1", "2002:c0a8:0101::1", "100::1",
            "2001:0::1",
        ).forEach { assertFalse(it, AddressGuard.isPublic(ip(it))) }
    }

    @Test
    fun allowsPublicIpv6() {
        listOf("2606:4700:4700::1111", "2a00:1450:4001:80b::200e", "::ffff:8.8.8.8", "64:ff9b::808:808", "2002:0808:0808::1")
            .forEach { assertTrue(it, AddressGuard.isPublic(ip(it))) }
    }

    @Test
    fun refusesLocalNamesBeforeAnyLookup() {
        listOf(
            "localhost", "LOCALHOST.", "foo.localhost", "printer.local", "router.lan", "nas.home.arpa",
            "intranet", "my.internal", "127.0.0.1", "10.0.0.1", "[::1]", "2130706433", "0x7f000001",
            "127.1", "0177.0.0.1", "999.1.1.1", "abc.onion",
        ).forEach { assertFalse(it, AddressGuard.isAllowedHost(it)) }
    }

    @Test
    fun allowsOrdinaryNamesAndPublicLiterals() {
        listOf("example.com", "en.wikipedia.org", "img.youtube.com", "8.8.8.8", "[2606:4700:4700::1111]")
            .forEach { assertTrue(it, AddressGuard.isAllowedHost(it)) }
    }

    @Test
    fun fetcherRefusesWhatResolvesPrivately() {
        val f = SafeFetcher(resolve = { host -> if (host == "evil.example") listOf(ip("192.168.0.10")) else listOf(ip("93.184.216.34")) })
        assertFalse(f.allowed(java.net.URL("https://evil.example/")))
        assertTrue(f.allowed(java.net.URL("https://good.example/")))
        assertFalse(f.allowed(java.net.URL("http://good.example/")))
        assertFalse(f.allowed(java.net.URL("https://good.example:22/")))
        assertFalse(f.allowed(java.net.URL("https://user:pw@good.example/")))
        // One private address among public ones is enough to refuse.
        val mixed = SafeFetcher(resolve = { listOf(ip("93.184.216.34"), ip("10.0.0.1")) })
        assertFalse(mixed.allowed(java.net.URL("https://mixed.example/")))
    }

    @Test
    fun upgradesHttpAndRefusesOtherSchemes() {
        run {
            org.junit.Assert.assertEquals("https://a.com/x", SafeFetcher.upgrade("http://a.com/x"))
            org.junit.Assert.assertEquals("https://a.com/x", SafeFetcher.upgrade("https://a.com/x"))
            org.junit.Assert.assertNull(SafeFetcher.upgrade("file:///etc/passwd"))
            org.junit.Assert.assertNull(SafeFetcher.upgrade("ftp://a.com"))
        }
    }
}
