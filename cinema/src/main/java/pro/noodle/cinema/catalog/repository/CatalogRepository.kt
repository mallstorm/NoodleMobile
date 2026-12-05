package pro.noodle.cinema.catalog.repository

import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.catalog.TextNorm
import pro.noodle.cinema.catalog.classification.ClassifierInput
import pro.noodle.cinema.catalog.classification.RuleClassifier
import pro.noodle.cinema.catalog.deduplication.ContentMatcher
import pro.noodle.cinema.catalog.deduplication.ExistingContent
import pro.noodle.cinema.catalog.deduplication.MatchCandidate
import pro.noodle.cinema.catalog.deduplication.MatchIndex
import pro.noodle.cinema.catalog.taxonomy.CategoryRegistry
import pro.noodle.cinema.data.*

enum class CatalogSort(val sql: String) {
    POPULARITY("c.rating IS NULL, c.rating DESC, c.normTitle"),
    ADDED("c.firstSeenAt DESC, c.id DESC"),
    YEAR("c.year IS NULL, c.year DESC, c.normTitle"),
    RATING("c.rating IS NULL, c.rating DESC, c.normTitle"),
    TITLE("c.normTitle ASC"),
    UPDATED("c.updatedAt DESC, c.id DESC"),
}

data class CatalogFilter(
    val categoryId: String? = null, val genreId: String? = null, val year: Int? = null,
    val yearFrom: Int? = null, val yearTo: Int? = null, val country: String? = null, val minRating: Double? = null,
    val kind: String? = null, val sourceId: String? = null, val collection: String? = null, val voiceover: String? = null, val quality: String? = null,
    val sort: CatalogSort = CatalogSort.POPULARITY,
)

data class FilterFacets(
    val years: List<Int>, val countries: List<String>, val genres: List<GenreEntity>, val qualities: List<String>,
    val voiceovers: List<String>, val sources: List<String>, val hasRatings: Boolean,
)

/** Unified catalog: ingestion with classification and de-duplication, and all catalog queries. */
class CatalogRepository(val db: CinemaDatabase, private val clock: () -> Long = System::currentTimeMillis) {
    /** Setting "auto-categorization": when off, only categories confirmed by the source are used. */
    @Volatile var autoClassify: Boolean = true

    private val content = db.content()
    private val src = db.sources()
    private val tax = db.taxonomy()
    private val series = db.series()
    private val user = db.user()

    private val matcher = ContentMatcher(object : MatchIndex {
        override suspend fun byExternal(namespace: String, value: String) = src.contentByExternal(namespace, value)
        override suspend fun byOriginalYear(norm: String, year: Int, kind: String, except: Long) =
            content.byOriginalYear(norm, year, kind, except).map(::existing)
        override suspend fun byTitleYear(norm: String, year: Int, kind: String, except: Long) =
            content.byTitleYear(norm, year, kind, except).map(::existing)
    })

    private fun existing(c: ContentEntity) = ExistingContent(c.id, c.kind, c.normTitle, c.normOriginal, c.year, unpack(c.countries).map(TextNorm::normalize).toSet(), c.runtimeMin)

    suspend fun bootstrap() = db.withTransaction {
        for (g in CategoryRegistry.GLOBAL) {
            val old = tax.category(g.id)
            tax.upsertCategory(old?.copy(title = g.title, normTitle = TextNorm.normalize(g.title), sortOrder = g.order)
                ?: CategoryEntity(g.id, g.title, TextNorm.normalize(g.title), sortOrder = g.order))
        }
    }

    // ---------- taxonomy ----------
    suspend fun saveSourceCategories(sourceId: String, cats: List<SourceCategory>) = db.withTransaction {
        val out = ArrayList<SourceCategoryEntity>()
        for (c in cats) {
            var gid: String? = null
            if (c.kind == CategoryKind.TYPE) {
                gid = CategoryRegistry.match(c.title)?.id
                if (gid == null) {
                    gid = CategoryRegistry.dynamicId(sourceId, c.title)
                    if (tax.category(gid) == null)
                        tax.upsertCategory(CategoryEntity(gid, c.title, TextNorm.normalize(c.title), c.parentId, 100 + c.order, origin = sourceId))
                }
            }
            out += SourceCategoryEntity(sourceId, c.id, c.title, TextNorm.normalize(c.title), c.kind.name, c.parentId, c.url, c.order, c.locale, gid)
        }
        src.upsertSourceCategories(out)
    }

    private fun genreId(name: String) = TextNorm.normalize(name).replace(' ', '-')

    suspend fun saveGenres(genres: List<SourceGenre>) = db.withTransaction {
        for (g in genres) tax.insertGenre(GenreEntity(genreId(g.title), g.title.replaceFirstChar(Char::uppercase)))
    }

    // ---------- ingestion ----------
    private fun pack(l: List<String>) = if (l.isEmpty()) "" else l.joinToString("|", "|", "|")
    private fun unpack(s: String) = s.split('|').filter { it.isNotBlank() }

    private fun candidate(i: SourceItem, countries: List<String> = i.countries, runtime: Int? = null) =
        MatchCandidate(i.kind?.name ?: "UNKNOWN", i.title, i.originalTitle, i.year, countries, runtime, i.externalIds)

    private fun newContent(i: SourceItem, now: Long) = ContentEntity(
        kind = i.kind?.name ?: "UNKNOWN", title = i.title, originalTitle = i.originalTitle,
        normTitle = TextNorm.normalize(i.title), normOriginal = i.originalTitle?.let(TextNorm::normalize)?.takeIf { it.isNotEmpty() },
        year = i.year, posterUrl = i.posterUrl, rating = i.rating, countries = pack(i.countries),
        firstSeenAt = now, updatedAt = now, hidden = (seasonOf(i) ?: 1) >= 2,
    )

    private fun seasonOf(i: SourceItem) = i.externalIds["sv.season"]?.toIntOrNull()

    private suspend fun registerExternalIds(cid: Long, ids: Map<String, String>) {
        for ((ns, v) in ContentMatcher.externalKeys(ids)) src.insertExternalId(ExternalIdEntity(ns, v, cid))
    }

    private suspend fun enrich(cid: Long, i: SourceItem, now: Long) {
        val c = content.get(cid) ?: return
        content.update(c.copy(
            posterUrl = c.posterUrl ?: i.posterUrl, year = c.year ?: i.year,
            originalTitle = c.originalTitle ?: i.originalTitle,
            normOriginal = c.normOriginal ?: i.originalTitle?.let(TextNorm::normalize)?.takeIf { it.isNotEmpty() },
            rating = i.rating ?: c.rating, countries = if (c.countries.isBlank()) pack(i.countries) else c.countries, updatedAt = now,
        ))
    }

    private suspend fun recomputeHidden(cid: Long) {
        val c = content.get(cid) ?: return
        val hidden = src.sourceContentsOf(cid).let { l -> l.isNotEmpty() && l.all { (it.seasonNumber ?: 1) >= 2 } }
        if (hidden != c.hidden) content.update(c.copy(hidden = hidden))
    }

    private suspend fun createOrMerge(sourceId: String, i: SourceItem, now: Long): Long {
        val match = matcher.find(candidate(i))
        val cid = if (match != null) { enrich(match.contentId, i, now); match.contentId } else content.insert(newContent(i, now))
        src.upsertSourceContent(SourceContentEntity(sourceId, i.contentId, cid, i.title, i.pageUrl, i.posterUrl, i.rating, seasonOf(i), now, now, mergeReason = match?.reason))
        registerExternalIds(cid, i.externalIds)
        if (match != null) recomputeHidden(cid)
        return cid
    }

    private suspend fun linkConfirmedAndGenres(cid: Long, i: SourceItem, catMap: Map<String, String?>): Set<String> {
        val confirmed = i.categoryIds.mapNotNull { catMap[it] }.toSet()
        for (g in confirmed) tax.upsertCategoryRef(ContentCategoryCrossRef(cid, g, true))
        for (g in i.genres) { val id = genreId(g); if (id.isNotEmpty()) { tax.insertGenre(GenreEntity(id, g.replaceFirstChar(Char::uppercase))); tax.insertGenreRef(ContentGenreCrossRef(cid, id)) } }
        return confirmed
    }

    private suspend fun linkTaxonomy(cid: Long, i: SourceItem, catMap: Map<String, String?>) {
        val confirmed = linkConfirmedAndGenres(cid, i, catMap)
        if (confirmed.isEmpty()) classify(cid, i, null, null, confirmed)
    }

    private suspend fun classify(cid: Long, i: SourceItem, description: String?, seasons: Int?, confirmed: Set<String>) {
        if (!autoClassify) return
        val results = RuleClassifier.classify(ClassifierInput(
            kind = i.kind, title = i.title, originalTitle = i.originalTitle, description = description,
            genres = (i.genres + tax.genresOf(cid).map { it.title }).distinct(),
            countries = i.countries, url = i.pageUrl, seasonCount = seasons,
        ))
        tax.clearInferred(cid)
        val now = clock()
        for (r in results) {
            tax.upsertClassification(ClassificationEntity(cid, r.categoryId, r.confidence, r.features.joinToString(","), RuleClassifier.VERSION, now))
            if (r.categoryId !in confirmed) tax.upsertCategoryRef(ContentCategoryCrossRef(cid, r.categoryId, false))
        }
    }

    /** Stores one page of source items; returns the global content ids in input order. */
    suspend fun ingest(sourceId: String, rawItems: List<SourceItem>): List<Long> {
        val items = rawItems.distinctBy { it.contentId }
        if (items.isEmpty()) return emptyList()
        return db.withTransaction {
            val now = clock()
            val catMap = src.sourceCategories(sourceId).associate { it.categoryId to it.globalCategoryId }
            val known = items.map { it.contentId }.chunked(400).flatMap { src.sourceContents(sourceId, it) }.associateBy { it.sourceContentId }
            items.map { i ->
                val ex = known[i.contentId]
                val cid = if (ex != null) {
                    src.upsertSourceContent(ex.copy(title = i.title, pageUrl = i.pageUrl, posterUrl = i.posterUrl ?: ex.posterUrl, rating = i.rating ?: ex.rating, lastSeenAt = now))
                    enrich(ex.contentId, i, now); ex.contentId
                } else createOrMerge(sourceId, i, now)
                linkTaxonomy(cid, i, catMap)
                cid
            }
        }
    }

    suspend fun setCollection(name: String, sourceId: String, items: List<SourceItem>) {
        val ids = ingest(sourceId, items)
        db.withTransaction {
            src.clearCollection(name, sourceId)
            val now = clock()
            src.upsertCollection(ids.distinct().mapIndexed { n, id -> CollectionEntryEntity(name, sourceId, id, n, now) })
        }
    }

    /** Full metadata for one source record; may merge it into an existing global content (reversible). */
    suspend fun ingestDetails(sourceId: String, d: ContentDetails): Long = db.withTransaction {
        val now = clock(); val i = d.item
        var cid = src.sourceContent(sourceId, i.contentId)?.contentId ?: createOrMerge(sourceId, i, now)
        val sc = src.sourceContent(sourceId, i.contentId)!!
        // Verified match revealed by the full metadata → merge (reversible through unmerge()).
        if (!sc.userSplit) {
            val m = matcher.find(candidate(i, i.countries, d.runtimeMin), excluding = cid)
            if (m != null && m.contentId != cid) { mergeInto(cid, m.contentId, sourceId, i.contentId, m.reason); cid = m.contentId }
        }
        val c = content.get(cid)!!
        content.update(c.copy(
            kind = if (c.kind == "UNKNOWN") i.kind?.name ?: c.kind else c.kind,
            title = if (src.sourceContentsOf(cid).size <= 1) i.title else c.title,
            normTitle = if (src.sourceContentsOf(cid).size <= 1) TextNorm.normalize(i.title) else c.normTitle,
            originalTitle = i.originalTitle ?: c.originalTitle,
            normOriginal = (i.originalTitle ?: c.originalTitle)?.let(TextNorm::normalize)?.takeIf { it.isNotEmpty() },
            year = i.year ?: c.year, posterUrl = i.posterUrl ?: c.posterUrl, backdropUrl = d.backdropUrl ?: c.backdropUrl,
            description = d.description ?: c.description, runtimeMin = d.runtimeMin ?: c.runtimeMin, ageRating = d.ageRating ?: c.ageRating,
            rating = i.rating ?: c.rating, countries = if (i.countries.isNotEmpty()) pack(i.countries) else c.countries,
            quality = d.quality ?: c.quality, peopleJson = if (d.people.isNotEmpty()) peopleToJson(d.people) else c.peopleJson,
            updatedAt = now, detailsAt = now,
        ))
        src.upsertSourceContent(src.sourceContent(sourceId, i.contentId)!!.copy(title = i.title, posterUrl = i.posterUrl ?: sc.posterUrl, rating = i.rating ?: sc.rating, detailsAt = now, lastSeenAt = now))
        registerExternalIds(cid, i.externalIds)
        series.upsertRatings(d.ratings.map { RatingEntity(cid, it.key, it.value) })
        series.insertAudio(d.voiceovers.map { AudioTrackEntity(cid, 0, 0, it.name, null, sourceId) })
        val catMap = src.sourceCategories(sourceId).associate { it.categoryId to it.globalCategoryId }
        linkConfirmedAndGenres(cid, i, catMap)
        classify(cid, i, d.description, d.seasonCount, tax.confirmedCategoriesOf(cid).toSet())
        recomputeHidden(cid)
        cid
    }

    private fun peopleToJson(p: List<Person>) = JSONArray().also { a -> p.forEach { a.put(JSONObject().put("n", it.name).put("r", it.role)) } }.toString()
    fun peopleFromJson(s: String?): List<Person> = if (s == null) emptyList() else runCatching {
        val a = JSONArray(s); (0 until a.length()).map { Person(a.getJSONObject(it).getString("n"), a.getJSONObject(it).getString("r")) }
    }.getOrDefault(emptyList())

    private suspend fun mergeInto(from: Long, to: Long, sourceId: String, scid: String, reason: String) {
        src.relink(sourceId, scid, to, reason, false)
        if (src.sourceContentsOf(from).isEmpty()) {
            src.moveExternalIds(from, to); tax.moveCategoryRefs(from, to); tax.moveGenreRefs(from, to)
            series.moveSeasons(from, to); series.moveEpisodes(from, to); series.moveAudio(from, to); series.moveOptions(from, to); series.moveRatings(from, to)
            user.moveLibrary(from, to); user.moveProgress(from, to); user.moveHistory(from, to); user.moveCollections(from, to)
            content.deleteOrphans()
        }
        recomputeHidden(to)
    }

    /** Undo an automatic merge: the source record gets its own content again and is never re-merged. */
    suspend fun unmerge(sourceId: String, sourceContentId: String): Long? = db.withTransaction {
        val sc = src.sourceContent(sourceId, sourceContentId) ?: return@withTransaction null
        val old = content.get(sc.contentId) ?: return@withTransaction null
        if (src.sourceContentsOf(old.id).size <= 1) return@withTransaction old.id
        val now = clock()
        val id = content.insert(old.copy(id = 0, title = sc.title, normTitle = TextNorm.normalize(sc.title), posterUrl = sc.posterUrl ?: old.posterUrl, firstSeenAt = now, updatedAt = now, detailsAt = null))
        src.relink(sourceId, sourceContentId, id, null, true)
        recomputeHidden(old.id); recomputeHidden(id)
        id
    }

    suspend fun saveSeasons(cid: Long, sourceId: String, seasons: List<Season>) = db.withTransaction {
        series.upsertSeasons(seasons.map { SeasonEntity(cid, it.number, it.title, it.airDate?.toString(), it.episodeCount, sourceId, it.sourceContentId) })
    }

    suspend fun saveEpisodes(cid: Long, sourceId: String, eps: List<Episode>) = db.withTransaction {
        val rows = ArrayList<EpisodeEntity>(); val audio = ArrayList<AudioTrackEntity>()
        for (e in eps) {
            val old = series.episode(cid, e.seasonNumber, e.number)
            rows += EpisodeEntity(
                cid, e.seasonNumber, e.number, if (e.derived && old != null && !old.derived) old.title else e.title,
                e.airDate?.toString() ?: old?.airDate, e.publishedAt?.toEpochMilli() ?: old?.publishedAt,
                e.voiceover ?: old?.voiceover, e.voiceoverPublishedAt?.toEpochMilli() ?: old?.voiceoverPublishedAt,
                e.stillUrl ?: old?.stillUrl, e.derived && (old?.derived ?: true), e.special || (old?.special ?: false), sourceId,
            )
            e.voiceover?.let { audio += AudioTrackEntity(cid, e.seasonNumber, e.number, it, (e.voiceoverPublishedAt ?: e.publishedAt)?.toEpochMilli(), sourceId) }
        }
        series.upsertEpisodes(rows); series.insertAudio(audio)
    }

    suspend fun saveReleases(sourceId: String, releases: List<EpisodeRelease>) {
        if (releases.isEmpty()) return
        ingest(sourceId, releases.map { it.item })
        // Feeds list the newest first; apply oldest first so the newest voice-over/date wins.
        for ((scid, rels) in releases.groupBy { it.item.contentId }) {
            val sc = src.sourceContent(sourceId, scid) ?: continue
            saveEpisodes(sc.contentId, sourceId, rels.reversed().map { it.episode })
        }
    }

    // ---------- queries ----------
    private val visible = "EXISTS (SELECT 1 FROM source_content sc JOIN source s ON s.adapterId = sc.sourceId WHERE sc.contentId = c.id AND s.enabled = 1)"

    suspend fun catalog(f: CatalogFilter, page: Int, size: Int): List<ContentEntity> {
        val args = ArrayList<Any>()
        val sb = StringBuilder("SELECT c.* FROM content c ")
        if (f.categoryId != null) { sb.append("JOIN content_category cc ON cc.contentId = c.id AND cc.categoryId = ? "); args += f.categoryId }
        sb.append("WHERE c.hidden = 0 AND $visible ")
        f.collection?.let { sb.append("AND c.id IN (SELECT contentId FROM collection_entry WHERE collection = ?) "); args += it }
        f.genreId?.let { sb.append("AND EXISTS (SELECT 1 FROM content_genre g WHERE g.contentId = c.id AND g.genreId = ?) "); args += it }
        f.year?.let { sb.append("AND c.year = ? "); args += it }
        f.yearFrom?.let { sb.append("AND c.year >= ? "); args += it }
        f.yearTo?.let { sb.append("AND c.year <= ? "); args += it }
        f.country?.let { sb.append("AND c.countries LIKE ? "); args += "%|$it|%" }
        f.minRating?.let { sb.append("AND c.rating >= ? "); args += it }
        f.kind?.let { sb.append("AND c.kind = ? "); args += it }
        f.quality?.let { sb.append("AND c.quality = ? "); args += it }
        f.sourceId?.let { sb.append("AND EXISTS (SELECT 1 FROM source_content x WHERE x.contentId = c.id AND x.sourceId = ?) "); args += it }
        f.voiceover?.let { sb.append("AND EXISTS (SELECT 1 FROM audio_track a WHERE a.contentId = c.id AND a.name = ?) "); args += it }
        sb.append("ORDER BY ${f.sort.sql} LIMIT ? OFFSET ?"); args += size; args += (page - 1) * size
        return content.raw(SimpleSQLiteQuery(sb.toString(), args.toTypedArray()))
    }

    fun collection(name: String, limit: Int): Flow<List<ContentEntity>> = content.rawFlow(SimpleSQLiteQuery(
        "SELECT c.* FROM (SELECT contentId, MIN(position) AS p FROM collection_entry WHERE collection = ? AND sourceId IN (SELECT adapterId FROM source WHERE enabled = 1) GROUP BY contentId) e " +
            "JOIN content c ON c.id = e.contentId ORDER BY e.p LIMIT ?", arrayOf<Any>(name, limit)))

    suspend fun collectionNow(name: String, limit: Int): List<ContentEntity> = content.raw(SimpleSQLiteQuery(
        "SELECT c.* FROM (SELECT contentId, MIN(position) AS p FROM collection_entry WHERE collection = ? AND sourceId IN (SELECT adapterId FROM source WHERE enabled = 1) GROUP BY contentId) e " +
            "JOIN content c ON c.id = e.contentId ORDER BY e.p LIMIT ?", arrayOf<Any>(name, limit)))

    fun latestReleases(limit: Int): Flow<List<ReleaseRow>> = series.latestFlow(limit)

    suspend fun releases(limit: Int, offset: Int) = series.latest(limit, offset)
    suspend fun upcoming(todayIso: String, limit: Int) = series.upcoming(todayIso, limit)

    suspend fun search(text: String, limit: Int = 60): List<ContentEntity> {
        val tokens = TextNorm.normalize(text).split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val q = tokens.joinToString(" ") { "$it*" }
        val visibleIds = content.fts(q, limit * 2)
        val ok = db.sources().sourcesNow().filter { it.enabled }.map { it.adapterId }.toSet()
        return visibleIds.filter { c -> src.sourceContentsOf(c.id).any { it.sourceId in ok } }.take(limit)
    }

    suspend fun facets(): FilterFacets {
        val countries = content.countryStrings().flatMap(::unpack).distinct().sorted()
        val voices = series.allVoiceovers()
        val srcs = src.sourcesNow().filter { it.enabled }.map { it.adapterId }
        val hasRatings = content.raw(SimpleSQLiteQuery("SELECT * FROM content c WHERE c.rating IS NOT NULL AND c.hidden = 0 LIMIT 1")).isNotEmpty()
        return FilterFacets(content.years(), countries, tax.usedGenres(), content.qualities(), voices, srcs, hasRatings)
    }

    suspend fun categoryAvailability(): Map<String, Int> = tax.categoryCounts().associate { it.key to it.n }

    suspend fun content(id: Long) = content.get(id)
    fun observeContent(id: Long) = content.observe(id)
    suspend fun sourcesOf(id: Long) = src.sourceContentsOf(id)
    suspend fun genresOf(id: Long) = tax.genresOf(id)
    suspend fun categoriesOf(id: Long) = tax.categoriesOf(id)
    suspend fun classificationsOf(id: Long) = tax.classificationsOf(id)
    suspend fun ratingsOf(id: Long) = series.ratingsOf(id)
    suspend fun voiceoversOf(id: Long) = series.voiceoversOf(id)
    fun seasons(id: Long) = series.seasons(id)
    fun episodes(id: Long, season: Int) = series.episodes(id, season)

    // ---------- user data ----------
    suspend fun toggleLibrary(contentId: Long, list: String, on: Boolean) =
        if (on) user.addToLibrary(LibraryEntity(contentId, list, clock())) else user.removeFromLibrary(contentId, list)

    suspend fun markOpened(contentId: Long, sourceId: String?, season: Int?, episode: Int?) = db.withTransaction {
        val now = clock()
        user.addHistory(WatchHistoryEntity(contentId = contentId, seasonNumber = season, episodeNumber = episode, sourceId = sourceId, watchedAt = now))
        val s = season ?: 0; val e = episode ?: 0
        val old = user.progress(contentId, s, e)
        user.upsertProgress((old ?: WatchProgressEntity(contentId, s, e, updatedAt = now)).copy(updatedAt = now))
    }

    suspend fun setWatched(contentId: Long, season: Int, episode: Int, watched: Boolean) {
        val now = clock(); val old = user.progress(contentId, season, episode)
        user.upsertProgress((old ?: WatchProgressEntity(contentId, season, episode, updatedAt = now)).copy(watched = watched, updatedAt = now))
    }

    suspend fun saveProgress(contentId: Long, season: Int, episode: Int, positionMs: Long, durationMs: Long) {
        val now = clock(); val old = user.progress(contentId, season, episode)
        val done = durationMs > 0 && positionMs >= durationMs * 0.92
        user.upsertProgress((old ?: WatchProgressEntity(contentId, season, episode, updatedAt = now))
            .copy(positionMs = if (done) 0 else positionMs, durationMs = durationMs, watched = done || (old?.watched ?: false), updatedAt = now))
    }

    suspend fun progress(contentId: Long, season: Int, episode: Int) = user.progress(contentId, season, episode)
}
