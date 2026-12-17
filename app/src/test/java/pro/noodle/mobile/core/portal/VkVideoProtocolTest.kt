package pro.noodle.mobile.core.portal

import org.junit.Assert.*
import org.junit.Test

class VkVideoProtocolTest {
    private val a = requireNotNull(PortalHosts.byId("portal-vk"))

    @Test fun emptySuccessIsNotAnError() {
        val (items, error) = VkVideoProtocol.parse(a, """{"response":{"count":0,"items":[]}}""", 40)
        assertTrue(items.isEmpty())
        assertNull(error)
    }

    @Test fun normalizesCardsAndFiltersPrivateAndDuplicates() {
        val json = """{"response":{"items":[
            {"owner_id":-32,"id":13,"title":"Космос","duration":3604,"views":230,"image":[{"width":70,"url":"https://cdn.example/s.png"},{"width":400,"url":"http://invalid.example/no.png"},{"width":300,"url":"https://cdn.example/l.png"}]},
            {"owner_id":-32,"id":13,"title":"Дубль"},
            {"owner_id":-32,"id":14,"title":"Закрыто","is_private":1},
            {"owner_id":-32,"id":0,"title":"Некорректный id"}
        ]}}"""
        val (items, error) = VkVideoProtocol.parse(a, json, 40)
        assertNull(error)
        val item = items.single()
        assertEquals("portal-vk|-32_13", item.id)
        assertEquals("https://vkvideo.ru/video-32_13", item.watchUrl)
        assertEquals("https://cdn.example/l.png", item.thumbnailUrl)
        assertEquals("1:00:04", item.duration)
    }

    @Test fun noTokensOrRawProviderErrorsInUi() {
        val json = """{"error":{"error_code":7,"error_msg":"example_secrets_should_not_appear","request_params":[{"key":"access_token","value":"example_secrets_should_not_appear"}]}}"""
        val (items, error) = VkVideoProtocol.parse(a, json, 40)
        assertTrue(items.isEmpty())
        assertEquals("VK_ACCESS_DENIED", error?.errorCode)
        assertFalse(error.toString().contains("example_secrets_should_not_appear"))
        assertEquals("VK_BAD_RESPONSE", VkVideoProtocol.parse(a, "{}", 40).second?.errorCode)
    }

    @Test fun paginationStartsAfterInitialBatch() {
        assertEquals(0, VkVideoProtocol.offset(-1))
        assertEquals(40, VkVideoProtocol.offset(1))
        assertEquals(64, VkVideoProtocol.offset(2))
    }
}
