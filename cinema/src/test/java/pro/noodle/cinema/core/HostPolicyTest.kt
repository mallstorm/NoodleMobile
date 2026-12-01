package pro.noodle.cinema.core

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import pro.noodle.cinema.core.net.*
import java.net.InetAddress

class HostPolicyTest {
    private val p = HostPolicy(setOf("kinobox.io"))
    @Test fun allowsExactAndSubdomain() { p.check("https://kinobox.io/x".toHttpUrl()); p.check("https://img.kinobox.io/x".toHttpUrl()) }
    @Test fun rejectsLookalikeAndOtherDomains() {
        for (u in listOf("https://evilkinobox.io/", "https://kinobox.io.evil.com/", "https://example.org/"))
            assertThrows(PolicyViolation::class.java) { p.check(u.toHttpUrl()) }
    }
    @Test fun rejectsHttpPortAndUserinfo() {
        for (u in listOf("http://kinobox.io/", "https://kinobox.io:8443/", "https://user:pw@kinobox.io/"))
            assertThrows(PolicyViolation::class.java) { p.check(u.toHttpUrl()) }
    }
    @Test fun domainValidationForImportedManifests() {
        assertTrue(HostPolicy.isValidDomain("example.org")); assertTrue(HostPolicy.isValidDomain("cdn.svstat.net"))
        for (d in listOf("localhost", "127.0.0.1", "10.0.0.1", "foo.local", "foo.internal", "a", "exa mple.org", "-bad.com"))
            assertFalse(d, HostPolicy.isValidDomain(d))
    }
    @Test fun internalAddressesAreBlocked() {
        for (ip in listOf("127.0.0.1", "10.1.2.3", "192.168.0.5", "172.16.9.9", "169.254.169.254", "100.64.0.1", "0.0.0.0", "::1", "fd00::1", "fe80::1"))
            assertTrue(ip, SafeDns.isInternal(InetAddress.getByName(ip)))
        for (ip in listOf("8.8.8.8", "93.184.216.34", "2606:4700:4700::1111"))
            assertFalse(ip, SafeDns.isInternal(InetAddress.getByName(ip)))
    }
}
