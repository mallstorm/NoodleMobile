package pro.noodle.cinema.studio

import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.adapters.runtime.SnpSpec

/** Exercise the same adapter calls from the app; the fetcher is replaceable for offline tests. */
internal suspend fun checkStudioPackage(spec: SnpSpec, ad: CinemaAdapter): StudioCheckResult {
    var preview: pro.noodle.cinema.playback.WebPlaybackTarget? = null
    val lines = ArrayList<String>(); var ok = true; var degraded = false
    var testedSeason: Int? = null
    var testedEpisode: Int? = null
    val samples = linkedMapOf<String, SourceItem>()
    fun rememberItems(results: List<SourceItem>) { results.take(4).forEach { samples.putIfAbsent(it.contentId, it) } }
    val list = spec.list?.let { ad.browse(CatalogRequest(page = 1)) }
    var first: SourceItem? = null
    when (list) {
        is AdapterResult.Success -> { rememberItems(list.value.items); first = list.value.items.firstOrNull(); if (first == null) { ok = false; lines += "list: 0 карточек — селекторы не совпали" } else lines += "list: ${list.value.items.size} карточек, пример «${first.title}»" }
        is AdapterResult.Failure -> { ok = false; lines += "list: ${list.error.message}" }
        else -> {}
    }
    if (spec.search != null) {
        val q = first?.title?.split(' ')?.firstOrNull { it.length >= 3 } ?: "a"
        when (val r = ad.search(SearchRequest(q))) {
            is AdapterResult.Success -> {
                rememberItems(r.value.items)
                if (first == null) first = r.value.items.firstOrNull()
                if (r.value.items.isEmpty()) { degraded = true; lines += "search «$q»: 0 результатов" }
                else lines += "search «$q»: ${r.value.items.size} результатов"
            }
            is AdapterResult.Failure -> { degraded = true; lines += "search: ${r.error.message}" }
            else -> {}
        }
    }
    if (first != null && Capability.DETAILS in spec.manifest.capabilities) {
        when (val r = ad.getDetails(first.contentId)) {
            is AdapterResult.Success -> {
                lines += "detail: карточка открылась"
                if (spec.detailDescription != null && r.value.description.isNullOrBlank()) { degraded = true; lines += "detail: описание не найдено" }
            }
            is AdapterResult.Failure -> { degraded = true; lines += "detail: ${r.error.message}" }
            else -> {}
        }
    }
    var playbackItem = first
    if (spec.series != null) {
        var picked: Pair<SourceItem, List<Season>>? = null
        for (sample in samples.values.take(4)) {
            when (val found = ad.getSeasons(sample.contentId)) {
                is AdapterResult.Success -> if (found.value.isNotEmpty()) { picked = sample to found.value; break }
                is AdapterResult.Failure -> lines += "Сезоны «${sample.title}»: ${found.error.message}"
                is AdapterResult.Unsupported -> lines += "Сезоны «${sample.title}»: ${found.reason}"
            }
        }
        if (picked == null) {
            degraded = true
            lines += "Сезоны: не подтверждены на ${samples.size.coerceAtMost(4)} карточках"
        } else {
            val (sample, seasons) = picked
            playbackItem = sample
            lines += "Сезоны «${sample.title}»: найдено ${seasons.size}"
            for (season in seasons.take(3)) {
                when (val found = ad.getEpisodes(sample.contentId, season.id)) {
                    is AdapterResult.Success -> {
                        if (found.value.isEmpty()) degraded = true
                        lines += "Серии, сезон ${season.number}: ${found.value.size}" +
                            (found.value.firstOrNull()?.let { " · ${it.number}. ${it.title}" } ?: "")
                        if (testedEpisode == null && found.value.isNotEmpty()) {
                            testedSeason = season.number
                            testedEpisode = found.value.first().number
                        }
                    }
                    is AdapterResult.Failure -> { degraded = true; lines += "Серии, сезон ${season.number}: ${found.error.message}" }
                    is AdapterResult.Unsupported -> { degraded = true; lines += "Серии, сезон ${season.number}: ${found.reason}" }
                }
            }
        }
    }
    if (playbackItem != null && (spec.series == null || testedEpisode != null)) {
        when (val result = ad.getPlaybackOptions(PlaybackRequest(playbackItem.contentId, testedSeason, testedEpisode))) {
            is AdapterResult.Success -> {
                val direct = result.value.options.count { it is PlaybackOption.Direct }
                lines += "Плеер: найдено прямых ссылок $direct, внешних ${result.value.options.size - direct}. Воспроизведение не запускалось."
                preview = pro.noodle.cinema.playback.webTarget(result.value.options, spec.manifest.domains, testedEpisode != null)
                if (spec.playerSelector != null && result.value.options.filterIsInstance<PlaybackOption.External>().none { it.officialFrame }) {
                    degraded = true; lines += "Встроенный iframe: не подтверждён на проверенной карточке"
                }
                if (preview != null) lines += "Веб-плеер: доступен ручной предпросмотр в приложении."
                if (spec.series == null && spec.stream != null && direct == 0) degraded = true
            }
            is AdapterResult.Failure -> { degraded = true; lines += "Плеер: ${result.error.message}" }
            is AdapterResult.Unsupported -> lines += "Плеер: ${result.reason}; каталог проверен независимо"
        }
    } else if (spec.series != null) lines += "Плеер для серии: не проверялся"
    return StudioCheckResult(ok, if (!ok) "broken" else if (degraded) "degraded" else "healthy", lines, preview)
}
