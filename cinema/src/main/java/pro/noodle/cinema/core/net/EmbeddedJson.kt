package pro.noodle.cinema.core.net

import org.json.JSONArray
import org.json.JSONObject

/** Helpers for reading JSON out of server-rendered React Server Component payloads (Next.js). */
object EmbeddedJson {
    private const val PUSH = "self.__next_f.push([1,\""

    /** Concatenates and unescapes every `self.__next_f.push([1,"..."])` chunk of an HTML page. */
    fun extractRsc(html: String): String {
        val sb = StringBuilder()
        var from = 0
        while (true) {
            val s = html.indexOf(PUSH, from)
            if (s < 0) break
            val litStart = s + PUSH.length - 1 // the opening quote
            var i = litStart + 1
            while (i < html.length) {
                val c = html[i]
                if (c == '\\') { i += 2; continue }
                if (c == '"') break
                i++
            }
            if (i >= html.length) break
            val literal = html.substring(litStart, i + 1)
            try { sb.append(JSONArray("[$literal]").getString(0)) } catch (_: Exception) { /* skip broken chunk */ }
            from = i + 1
        }
        return sb.toString()
    }

    /** Index of the '}' matching the '{' at [start], honouring JSON strings; -1 if unbalanced. */
    fun matchBrace(t: String, start: Int, open: Char = '{', close: Char = '}'): Int {
        var depth = 0; var inStr = false; var i = start
        while (i < t.length) {
            val c = t[i]
            if (inStr) { if (c == '\\') i++ else if (c == '"') inStr = false }
            else when (c) {
                '"' -> inStr = true
                open -> depth++
                close -> { depth--; if (depth == 0) return i }
            }
            i++
        }
        return -1
    }

    class Located(val start: Int, val end: Int, val obj: JSONObject)

    /** Nearest valid JSON object that encloses [keyIndex], searching outward from it. */
    fun enclosing(t: String, keyIndex: Int, before: Int = keyIndex): Located? {
        var i = before
        var tries = 0
        while (tries++ < 30_000) {
            i = t.lastIndexOf('{', i - 1)
            if (i < 0) return null
            val e = matchBrace(t, i)
            if (e > keyIndex) {
                try { return Located(i, e, JSONObject(t.substring(i, e + 1))) } catch (_: Exception) { /* keep searching */ }
            }
        }
        return null
    }

    /** All top-level JSON objects that start with `{"slug":"` (list cards). */
    fun objectsStartingWith(t: String, prefix: String, limit: Int = 5000): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        var from = 0
        while (out.size < limit) {
            val s = t.indexOf(prefix, from); if (s < 0) break
            val e = matchBrace(t, s)
            if (e < 0) { from = s + prefix.length; continue }
            try { out += JSONObject(t.substring(s, e + 1)) } catch (_: Exception) { /* ignore */ }
            from = e + 1
        }
        return out
    }
}

fun JSONObject.str(key: String): String? = if (has(key) && !isNull(key)) optString(key).takeIf { it.isNotBlank() } else null
fun JSONObject.dbl(key: String): Double? = if (has(key) && !isNull(key)) optDouble(key, Double.NaN).takeIf { !it.isNaN() } else null
fun JSONObject.int(key: String): Int? = if (has(key) && !isNull(key)) optInt(key, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE } else null
inline fun <T> JSONArray.mapObjects(f: (JSONObject) -> T?): List<T> {
    val out = ArrayList<T>(length())
    for (i in 0 until length()) optJSONObject(i)?.let { f(it)?.let(out::add) }
    return out
}
