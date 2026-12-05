package pro.noodle.cinema.adapters.runtime

import org.json.JSONObject
import org.jsoup.nodes.Element
import pro.noodle.cinema.adapters.contract.Episode
import pro.noodle.cinema.adapters.contract.Season

/** Optional extension of noodle.snp/1; executable code and URL templates are not part of this block. */
data class SeriesSection(val item: String, val numberAttr: String, val title: String?, val link: String?)
data class SeriesSpec(val seasons: SeriesSection, val episodes: SeriesSection)

internal object SnpSeries {
    private val attr = Regex("[a-z][a-z0-9_-]{0,39}")
    private val digits = Regex("[0-9]{1,4}")

    fun read(value: JSONObject, checkCss: (String) -> Unit): SeriesSpec {
        fun section(name: String): SeriesSection {
            val obj = value.optJSONObject(name) ?: throw SnpException("В series нужен раздел $name")
            fun css(key: String) = obj.optString(key).trim().takeIf { it.isNotEmpty() }?.also {
                if (it.length > 240) throw SnpException("Слишком длинный селектор series.$name.$key")
                checkCss(it)
            }
            val key = obj.optString("numberAttr")
            if (!attr.matches(key)) throw SnpException("Некорректный series.$name.numberAttr")
            return SeriesSection(css("item") ?: throw SnpException("В series.$name нужен item"), key, css("title"), css("link"))
        }
        return SeriesSpec(section("seasons"), section("episodes"))
    }

    private fun number(el: Element, section: SeriesSection, min: Int): Int? =
        el.attr(section.numberAttr).trim().takeIf(digits::matches)?.toIntOrNull()?.takeIf { it >= min }

    private fun title(el: Element, section: SeriesSection, fallback: String): String =
        section.title?.let { el.selectFirst(it)?.text()?.trim()?.take(200) }?.takeIf { it.isNotEmpty() } ?: fallback

    fun link(el: Element, section: SeriesSection): String? =
        section.link?.let { css ->
            (if (el.`is`(css)) el else el.selectFirst(css))?.absUrl("href")?.takeIf { it.isNotEmpty() }
        }

    data class PickedSeason(val value: Season, val row: Element)
    data class PickedEpisode(val value: Episode, val row: Element)

    fun seasons(doc: Element, spec: SeriesSpec): List<PickedSeason> =
        doc.select(spec.seasons.item).take(1000).mapNotNull { row ->
            val n = number(row, spec.seasons, 0) ?: return@mapNotNull null
            PickedSeason(Season("s$n", n, title(row, spec.seasons, if (n == 0) "Спецвыпуски" else "Сезон $n")), row)
        }.distinctBy { it.value.number }.sortedBy { it.value.number }.take(100)

    fun episodes(scope: Element, season: Season, spec: SeriesSpec): List<PickedEpisode> =
        scope.select(spec.episodes.item).take(1000).mapNotNull { row ->
            val n = number(row, spec.episodes, 1) ?: return@mapNotNull null
            PickedEpisode(Episode("${season.id}e$n", season.number, n, title(row, spec.episodes, "Серия $n"), special = season.number == 0), row)
        }.distinctBy { it.value.number }.sortedBy { it.value.number }
}
