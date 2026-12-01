package pro.noodle.cinema.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import pro.noodle.cinema.adapters.contract.AdapterError
import java.util.concurrent.ConcurrentHashMap

/** Parsed robots.txt rules for one user agent (RFC 9309: longest match wins, Allow beats Disallow on a tie). */
class RobotsRules(private val rules: List<Pair<Boolean, String>>, val note: String = "") {
    fun allowed(path: String): Boolean {
        var allow = true; var bestLen = -1
        for ((a, pattern) in rules) {
            if (pattern.isEmpty() || !matches(pattern, path)) continue
            if (pattern.length > bestLen || (pattern.length == bestLen && a)) { allow = a; bestLen = pattern.length }
        }
        return allow
    }

    private fun matches(pattern: String, path: String): Boolean {
        val anchored = pattern.endsWith("$")
        val body = pattern.removeSuffix("$")
        val rx = body.split("*").joinToString(".*") { Regex.escape(it) }
        return Regex("^$rx" + if (anchored) "$" else "").containsMatchIn(path)
    }

    companion object {
        val ALLOW_ALL = RobotsRules(emptyList())
        fun disallowAll(note: String) = RobotsRules(listOf(false to "/"), note)

        fun parse(text: String, agent: String = "noodlemobilepro"): RobotsRules {
            data class Group(val agents: MutableList<String> = ArrayList(), val rules: MutableList<Pair<Boolean, String>> = ArrayList())
            val groups = ArrayList<Group>(); var cur: Group? = null; var lastWasAgent = false
            for (raw in text.lineSequence()) {
                val line = raw.substringBefore('#').trim(); val i = line.indexOf(':'); if (i < 0) continue
                val k = line.substring(0, i).trim().lowercase(); val v = line.substring(i + 1).trim()
                when (k) {
                    "user-agent" -> { if (!lastWasAgent || cur == null) { cur = Group().also { groups += it } }; cur!!.agents += v.lowercase(); lastWasAgent = true }
                    "allow" -> { cur?.rules?.add(true to v); lastWasAgent = false }
                    "disallow" -> { cur?.rules?.add(false to v); lastWasAgent = false }
                    else -> lastWasAgent = false
                }
            }
            val a = agent.lowercase()
            val specific = groups.filter { g -> g.agents.any { it != "*" && (a.contains(it) || it.contains("noodle")) } }
            val chosen = specific.ifEmpty { groups.filter { "*" in it.agents } }
            return RobotsRules(chosen.flatMap { it.rules })
        }
    }
}

/** Fetches and caches robots.txt per host. 4xx → everything allowed; 5xx / network error → everything disallowed (conservative). */
class RobotsChecker(private val client: OkHttpClient, private val userAgent: String = "NoodleMobilePro") {
    private val cache = ConcurrentHashMap<String, RobotsRules>()

    suspend fun rules(host: String): RobotsRules {
        cache[host]?.let { return it }
        val r = withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder().url("https://$host/robots.txt").header("User-Agent", userAgent).build()
                client.newCall(req).execute().use { resp ->
                    when {
                        resp.code in 200..299 -> RobotsRules.parse((resp.body?.source()?.let { s -> s.request(512 * 1024); s.buffer.clone().readUtf8() }) ?: "", userAgent)
                        resp.code in 400..499 -> RobotsRules.ALLOW_ALL
                        else -> RobotsRules.disallowAll("robots.txt недоступен (HTTP ${resp.code})")
                    }
                }
            } catch (e: java.io.IOException) { RobotsRules.disallowAll("robots.txt недоступен: ${e.message}") }
        }
        cache[host] = r; return r
    }

    suspend fun allowed(url: String): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        return rules(u.host).allowed(u.encodedPath + (u.encodedQuery?.let { "?$it" } ?: ""))
    }
}

/** Wraps a fetcher so that nothing is requested from a path the site's robots.txt disallows. */
class RobotsAwareFetcher(private val delegate: HttpFetcher, private val robots: RobotsChecker) : HttpFetcher {
    override suspend fun get(url: String, accept: String): HttpResponse {
        if (!robots.allowed(url)) throw AdapterException(AdapterError.AccessRestricted("robots.txt сайта запрещает автоматический доступ к $url"))
        return delegate.get(url, accept)
    }
}
