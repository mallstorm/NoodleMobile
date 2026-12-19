package pro.noodle.mobile

import org.junit.Assert.assertEquals
import org.junit.Test
import pro.noodle.mobile.core.engine.runtime.EngineParsing

class HtmlEntityTitleTest {
    @Test fun decodesOpenGraphTitle() {
        val html = """<meta property="og:title" content="&Kcy;&rcy;&acy;&scy;&icy;&vcy;&ycy;&jcy; &kcy;&acy;&dcy;&rcy;">"""
        assertEquals("Красивый кадр", EngineParsing.titleFromHtml(html))
    }

    @Test fun decodesFallbackTitleAndKeepsExistingEntities() {
        val html = """<title>&IEcy;&lcy;&kcy;&acy; &amp; &IOcy;&jcy; &#1044;</title>"""
        assertEquals("Елка & Ёй Д", EngineParsing.titleFromHtml(html))
    }

    @Test fun leavesUnknownEntitiesUnchanged() {
        assertEquals("&NotARealEntity; Кк", EngineParsing.htmlDecode("&NotARealEntity; &Kcy;&kcy;"))
    }
}
