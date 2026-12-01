package pro.noodle.cinema.catalog

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import pro.noodle.cinema.adapters.contract.ContentKind
import pro.noodle.cinema.catalog.classification.ClassifierInput
import pro.noodle.cinema.catalog.classification.RuleClassifier
import pro.noodle.cinema.catalog.deduplication.*
import pro.noodle.cinema.catalog.taxonomy.CategoryRegistry

class ClassifierAndMatcherTest {
    private fun ids(i: ClassifierInput) = RuleClassifier.classify(i).associate { it.categoryId to it.confidence }

    @Test fun structuralKindGivesMoviesOrSeries() {
        assertTrue("movies" in ids(ClassifierInput(ContentKind.MOVIE, "Фильм")))
        assertTrue("series" in ids(ClassifierInput(ContentKind.SERIES, "Сериал")))
    }

    @Test fun unknownWithoutSignalsStaysUnclassified() {
        assertTrue(RuleClassifier.classify(ClassifierInput(null, "Нечто")).isEmpty())
    }

    @Test fun genreLabelIsStrongEvidenceAndMultipleCategoriesAreAllowed() {
        val r = ids(ClassifierInput(ContentKind.SERIES, "Рик и Морти", genres = listOf("Мультфильм", "Комедия")))
        assertTrue(r.getValue("animation") >= 0.8); assertTrue("series" in r)
    }

    @Test fun animationFromJapanBecomesAnimeToo() {
        val r = ids(ClassifierInput(ContentKind.SERIES, "Атака титанов", genres = listOf("мультфильм"), countries = listOf("Япония")))
        assertTrue("anime" in r && "animation" in r)
    }

    @Test fun asianDramaSeriesIsDorama() {
        assertTrue("dorama" in ids(ClassifierInput(ContentKind.SERIES, "Игра в кальмара", genres = listOf("драма"), countries = listOf("Южная Корея"))))
        assertFalse("dorama" in ids(ClassifierInput(ContentKind.SERIES, "Дом", genres = listOf("драма"), countries = listOf("США"))))
    }

    @Test fun descriptionKeywordsReachThresholdWithRenormalizedWeights() {
        val r = ids(ClassifierInput(ContentKind.MOVIE, "Земля", description = "Документальный фильм о природе планеты", url = "https://x.example/movie/1"))
        assertTrue("documentary" in r)
    }

    @Test fun sportGenreDoesNotCreateSportsCategory() {
        val r = ids(ClassifierInput(ContentKind.MOVIE, "Рокки", genres = listOf("спорт", "драма")))
        assertEquals(setOf("movies"), r.keys)
    }

    @Test fun categoryRegistryNormalizesSynonymsAndNeverMapsUnknown() {
        for (t in listOf("Movies", "Films", "Кино", "ФИЛЬМЫ")) assertEquals("movies", CategoryRegistry.match(t)?.id)
        assertEquals("series", CategoryRegistry.match("TV Series")?.id)
        assertEquals("anime", CategoryRegistry.match("Аниме")?.id)
        assertEquals("documentary", CategoryRegistry.match("Документальные")?.id)
        assertNull(CategoryRegistry.match("Спортивные трансляции"))
        assertEquals("x.kinobox.спортивные-трансляции", CategoryRegistry.dynamicId("cinema.kinobox", "Спортивные трансляции"))
    }

    // ---- matcher ----
    private class Index(val ext: Map<Pair<String, String>, Long> = emptyMap(), val rows: List<ExistingContent> = emptyList()) : MatchIndex {
        override suspend fun byExternal(namespace: String, value: String) = ext[namespace to value]
        override suspend fun byOriginalYear(norm: String, year: Int, kind: String, except: Long) = rows.filter { (it.normOriginal == norm || it.normTitle == norm) && it.year == year && it.id != except }
        override suspend fun byTitleYear(norm: String, year: Int, kind: String, except: Long) = rows.filter { it.normTitle == norm && it.year == year && it.id != except }
    }
    private fun row(id: Long, title: String, orig: String?, year: Int?, kind: String = "MOVIE", c: Set<String> = emptySet(), rt: Int? = null) =
        ExistingContent(id, kind, TextNorm.normalize(title), orig?.let(TextNorm::normalize), year, c, rt)
    private fun cand(title: String, orig: String?, year: Int?, kind: String = "MOVIE", c: List<String> = emptyList(), rt: Int? = null, ids: Map<String, String> = emptyMap()) =
        MatchCandidate(kind, title, orig, year, c, rt, ids)

    @Test fun externalIdWinsOverEverything() = runBlocking {
        val m = ContentMatcher(Index(ext = mapOf(("tmdb_tv" to "60625") to 7L))).find(cand("Другое", null, null, ids = mapOf("key" to "tmdb_tv:60625")))
        assertEquals(Match(7, "ext:tmdb_tv"), m)
    }

    @Test fun externalIdOfTheSameContentIsIgnoredWhenExcluded() = runBlocking {
        val idx = Index(ext = mapOf(("tmdb_tv" to "1") to 7L))
        assertNull(ContentMatcher(idx).find(cand("A", null, null, ids = mapOf("key" to "tmdb_tv:1")), excluding = 7))
    }

    @Test fun movieAndTvIdSpacesDoNotCollide() = runBlocking {
        val idx = Index(ext = mapOf(("tmdb_movie" to "100") to 1L))
        assertNull(ContentMatcher(idx).find(cand("A", null, 2020, ids = mapOf("key" to "tmdb_tv:100"))))
    }

    @Test fun originalTitleAndYearMerge() = runBlocking {
        val m = ContentMatcher(Index(rows = listOf(row(3, "1+1", "Intouchables", 2011)))).find(cand("Неприкасаемые", "Intouchables", 2011))
        assertEquals(Match(3, "orig+year"), m)
    }

    @Test fun differentYearOrKindNeverMerge() = runBlocking {
        val idx = Index(rows = listOf(row(3, "Дюна", "Dune", 1984)))
        assertNull(ContentMatcher(idx).find(cand("Дюна", "Dune", 2021)))
        assertNull(ContentMatcher(Index(rows = listOf(row(3, "X", "X", 2020, kind = "SERIES")))).find(cand("X", "X", 2020, kind = "MOVIE")))
    }

    @Test fun bareTitleMatchIsNotEnoughButCorroboratedOneIs() = runBlocking {
        val idx = Index(rows = listOf(row(5, "Оно", null, 2017, c = setOf("сша"), rt = 135)))
        assertNull(ContentMatcher(idx).find(cand("Оно", null, 2017)))
        assertEquals(5L, ContentMatcher(idx).find(cand("Оно", null, 2017, c = listOf("США")))?.contentId)
        assertEquals(5L, ContentMatcher(idx).find(cand("Оно", null, 2017, rt = 137))?.contentId)
        assertNull(ContentMatcher(idx).find(cand("Оно", null, 2017, rt = 200)))
    }

    @Test fun ambiguityNeverMerges() = runBlocking {
        val idx = Index(rows = listOf(row(1, "A", "Same", 2000), row(2, "B", "Same", 2000)))
        assertNull(ContentMatcher(idx).find(cand("C", "Same", 2000)))
    }

    @Test fun noYearMeansNoTitleMatching() = runBlocking {
        assertNull(ContentMatcher(Index(rows = listOf(row(1, "Матрица", "The Matrix", 1999)))).find(cand("Матрица", "The Matrix", null)))
    }

    @Test fun yearSuffixAndPunctuationAreNormalized() {
        assertEquals(TextNorm.titleKey("Игра в похищение (2026)"), TextNorm.titleKey("игра в похищение"))
        assertEquals("елка", TextNorm.normalize("Ёлка!"))
    }
}
