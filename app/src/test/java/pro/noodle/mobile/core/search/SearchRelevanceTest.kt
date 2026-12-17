package pro.noodle.mobile.core.search

import org.junit.Assert.*
import org.junit.Test

class SearchRelevanceTest {
    @Test fun destinationMustCarrySubmittedQuery() {
        assertTrue(SearchRelevance.urlHasQuery("https://demo.example/search/?q=brown+bears", "brown bears"))
        assertTrue(SearchRelevance.urlHasQuery("https://demo.example/search/brown-bears/", "brown bears"))
        assertFalse(SearchRelevance.urlHasQuery("https://demo.example/new/", "brown bears"))
        assertFalse(SearchRelevance.urlHasQuery("https://demo.example/?q=ear", "bear"))
    }
    @Test fun removesUnrelatedFallbackCardsWithoutTreatingRedirectTokenAsTitle() {
        assertTrue(SearchRelevance.matches("brown bears", "Two brown bears crossing a river"))
        assertFalse(SearchRelevance.matches("brown bears", "Blue dolphins at sea", "https://demo.example/out?ps=brown%20bears"))
        assertFalse(SearchRelevance.matches("brown bears", "Bears swimming on a blue lake"))
        assertTrue(SearchRelevance.matches("бурые медведи", "Бурые медведи на Камчатке"))
        assertTrue(SearchRelevance.matches("brown bears", "", "https://demo.example/video/brown-bears-123"))
    }
}
