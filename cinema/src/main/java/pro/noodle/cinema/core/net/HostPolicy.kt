package pro.noodle.cinema.core.net

import okhttp3.Dns
import okhttp3.HttpUrl
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException

class PolicyViolation(message: String) : IOException(message)

/**
 * Network allow-list for one adapter: HTTPS only, standard port, no userinfo,
 * host must equal or be a sub-domain of a manifest domain. Applied to EVERY redirect hop.
 */
class HostPolicy(domains: Set<String>) {
    private val allowed: Set<String> = domains.map { it.lowercase().trim('.') }.toSet()

    fun isAllowedHost(host: String): Boolean {
        val h = host.lowercase().trim('.')
        return allowed.any { h == it || h.endsWith(".$it") }
    }

    fun check(url: HttpUrl) {
        if (url.scheme != "https") throw PolicyViolation("Только HTTPS: ${url.host}")
        if (url.port != 443) throw PolicyViolation("Нестандартный порт запрещён: ${url.port}")
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) throw PolicyViolation("Userinfo в URL запрещён")
        if (!isAllowedHost(url.host)) throw PolicyViolation("Домен вне списка адаптера: ${url.host}")
    }

    companion object {
        /** Validates a domain string coming from an imported manifest. */
        fun isValidDomain(d: String): Boolean =
            d.length in 4..253 && Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$").matches(d.lowercase()) &&
                !Regex("^[0-9.]+$").matches(d) && !d.endsWith(".local") && !d.endsWith(".internal") && !d.endsWith(".localhost")
    }
}

/** DNS resolver that refuses loopback/private/link-local/ULA/metadata addresses (SSRF guard for imported adapters). */
class SafeDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val result = delegate.lookup(hostname)
        if (result.isEmpty()) throw UnknownHostException(hostname)
        result.forEach { if (isInternal(it)) throw UnknownHostException("blocked internal address for $hostname") }
        return result
    }

    companion object {
        fun isInternal(a: InetAddress): Boolean {
            if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return true
            val b = a.address
            if (a is Inet4Address) {
                val b0 = b[0].toInt() and 0xff; val b1 = b[1].toInt() and 0xff
                if (b0 == 100 && b1 in 64..127) return true // CGNAT
                if (b0 == 169 && b1 == 254) return true      // metadata / link-local
                if (b0 == 0 || b0 >= 240) return true
            }
            if (a is Inet6Address && (b[0].toInt() and 0xfe) == 0xfc) return true // fc00::/7 ULA
            return false
        }
    }
}
