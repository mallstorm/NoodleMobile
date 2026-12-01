package pro.noodle.cinema.catalog

import java.text.Normalizer

object TextNorm {
    private val diacritics = Regex("\\p{Mn}+")
    private val nonWord = Regex("[^\\p{L}\\p{Nd}]+")
    private val yearTail = Regex("\\s*\\((?:19|20)\\d{2}\\)\\s*$")

    /** Lower-case, ё→е, diacritics removed, punctuation collapsed to single spaces. */
    fun normalize(s: String?): String {
        if (s.isNullOrBlank()) return ""
        val d = Normalizer.normalize(s.lowercase().replace('ё', 'е').replace('й', 'и'), Normalizer.Form.NFKD)
        return nonWord.replace(diacritics.replace(d, ""), " ").trim()
    }

    fun stripYear(s: String): String = yearTail.replace(s, "").trim()

    fun titleKey(s: String?): String = normalize(stripYear(s ?: ""))
}
