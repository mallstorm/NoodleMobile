package pro.noodle.cinema.adapters

import org.junit.Assert.*
import org.junit.Test
import pro.noodle.cinema.*
import pro.noodle.cinema.adapters.seasonvar.SeasonVarParser as P
import java.time.Instant
import java.time.LocalDate

class SeasonVarParserTest {
    @Test fun rssParsesSeasonEpisodeRangeVoiceoverAndPublicationInstant() {
        val r = P.parseRss(fixture("seasonvar_rss.xml"))
        assertEquals(4, r.size) // the broken item without an episode number is skipped, not guessed
        val cia = r[0]
        assertEquals("50535-TCRU-2-season", cia.item.contentId)
        assertEquals("ЦРУ (2 сезон)", cia.item.title)
        assertEquals(2, cia.episode.seasonNumber); assertEquals(8, cia.episode.number)
        assertNull(cia.episode.voiceover); assertNull(cia.episode.voiceoverPublishedAt)
        assertEquals(Instant.parse("2026-12-01T20:30:50Z"), cia.episode.publishedAt) // +03:00 → UTC
        assertNull(cia.episode.airDate) // publication time must never be presented as air date
        val trinity = r[1]
        assertEquals(1, trinity.episode.seasonNumber); assertEquals(6, trinity.episode.number); assertEquals(1, trinity.lastEpisodeInRange)
        assertEquals("RuDub", trinity.episode.voiceover); assertEquals(trinity.episode.publishedAt, trinity.episode.voiceoverPublishedAt)
        val kidnap = r[2]
        assertEquals(2026, kidnap.item.year); assertEquals("AniMaunt", kidnap.episode.voiceover); assertEquals(9, kidnap.episode.number)
        assertEquals(7, r[3].episode.number)
        assertTrue(r.all { it.item.pageUrl.startsWith("https://seasonvar.ru/serial-") })
    }

    @Test fun indexKeepsFirstOccurrenceIgnoresNonSerialLinksAndInfersSeason() {
        val idx = P.parseIndex(fixture("seasonvar_index.html"))
        assertEquals(listOf("23627-Detki_psvkepx", "31708-SenyaFedya_pslzsku-5-season", "31707-SenyaFedya_pslzsku", "50759-Igra_v_pohishenie_2026"), idx.map { it.contentId })
        assertEquals(5, idx[1].season); assertEquals(1, idx[2].season)
        assertEquals("#СеняФедя (5 сезон)", P.indexItem(idx[1]).title)
        assertEquals(2026, P.indexItem(idx[3]).year)
        assertEquals("https://cdn.svstat.net/oblojka/small/23627.jpg", P.indexItem(idx[0]).posterUrl)
    }

    @Test fun indexOfUnrelatedHtmlIsEmpty() { assertTrue(P.parseIndex("<html><body><p>x</p></body></html>").isEmpty()) }

    @Test fun serialPageMetadataAndSeasonList() {
        val p = P.parsePage(fixture("seasonvar_serial.html"), "10063-VVS_Sekrety_Superbrendov_pshjkux")!!
        val i = p.details.item
        assertEquals("BBC: Секреты Супербрендов", i.title); assertEquals("Secrets of the Superbrands", i.originalTitle)
        assertEquals(listOf("Discovery&BBC", "документальные"), i.genres); assertEquals(listOf("Великобритания"), i.countries)
        assertEquals(2011, i.year); assertEquals(7.7, i.rating!!, 0.001); assertEquals("18+", p.details.ageRating)
        assertEquals("https://cdn.svstat.net/oblojka/10063.jpg", i.posterUrl)
        assertEquals("Лиза Данн", p.details.people.single().name)
        assertEquals(2, p.seasons.size)
        assertEquals(1, p.seasons[0].publishedCount); assertEquals(1, p.seasons[0].totalCount); assertTrue(p.seasons[0].current)
        assertEquals(LocalDate.of(2014, 8, 4), p.seasons[0].lastDate)
        assertEquals(2, p.seasons[1].season); assertEquals(3, p.seasons[1].publishedCount); assertEquals(6, p.seasons[1].totalCount)
        assertTrue(p.details.voiceovers.isEmpty()) // voice-overs are JS-injected: not invented
    }

    @Test fun pageWithoutTitleBlockIsNull() { assertNull(P.parsePage("<html><body></body></html>", "1-x")) }

    @Test fun hrefParsing() {
        assertEquals("5-a_b", P.contentIdFromHref("/serial-5-a_b.html"))
        assertEquals("5-a_b", P.contentIdFromHref("https://seasonvar.ru/serial-5-a_b.html"))
        assertNull(P.contentIdFromHref("https://evil.example/serial-5-a_b.html"))
        assertNull(P.contentIdFromHref("/?mod=login"))
    }
}
