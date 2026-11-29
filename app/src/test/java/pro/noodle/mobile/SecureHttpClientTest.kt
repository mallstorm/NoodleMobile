package pro.noodle.mobile

import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test
import pro.noodle.mobile.core.network.NetworkPolicy
import pro.noodle.mobile.core.network.SecureHttpClient

class SecureHttpClientTest {
    private val url = "https://93.184.215.14/preview.jpg"
    private val policy = NetworkPolicy(listOf("93.184.215.14"))
    private var closed = false

    private fun client(failure: Exception? = null, failOnClose: Boolean = false): SecureHttpClient {
        val body = object : ResponseBody() {
            private var sent = false
            private val input = object : Source {
                override fun timeout() = Timeout.NONE
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (sent) {
                        if (failure != null) throw failure
                        return -1
                    }
                    sent = true
                    sink.writeUtf8("ok")
                    return 2
                }
                override fun close() {
                    closed = true
                    if (failOnClose) throw IOException("close failed")
                }
            }.buffer()
            override fun contentType(): MediaType? = null
            override fun contentLength() = -1L
            override fun source(): BufferedSource = input
        }
        return SecureHttpClient(OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body).build()
        }.build())
    }

    @Test fun binaryTimeoutAfterPartialBodyReturnsErrorAndClosesResponse() = runBlocking {
        val result = client(SocketTimeoutException("timeout")).fetchBytes(url, policy)
        assertFalse(result.success)
        assertEquals("HTTP_IO_ERROR", result.errorCode)
        assertTrue(result.bytes.isEmpty())
        assertTrue(closed)
    }

    @Test fun textDisconnectAfterPartialBodyReturnsErrorAndClosesResponse() = runBlocking {
        val result = client(IOException("connection reset")).fetchText(url, policy)
        assertFalse(result.success)
        assertEquals("HTTP_IO_ERROR", result.errorCode)
        assertTrue(result.text.isEmpty())
        assertTrue(closed)
    }

    @Test fun ajaxTimeoutAfterPartialBodyReturnsErrorAndClosesResponse() = runBlocking {
        val result = client(SocketTimeoutException("timeout")).requestText(url, policy, "test")
        assertFalse(result.success)
        assertEquals("HTTP_IO_ERROR", result.errorCode)
        assertTrue(closed)
    }

    @Test fun successfulBodyIsPreserved() = runBlocking {
        val result = client().fetchBytes(url, policy)
        assertTrue(result.success)
        assertArrayEquals("ok".toByteArray(), result.bytes)
        assertTrue(closed)
    }

    @Test fun cancellationIsNotConvertedIntoNetworkFailure() = runBlocking {
        try {
            client(CancellationException("cancelled")).fetchBytes(url, policy)
            fail("Cancellation must propagate")
        } catch (_: CancellationException) {
            assertTrue(closed)
        }
    }

    @Test fun bodyLimitStillApplies() = runBlocking {
        val result = client().fetchBytes(url, policy.copy(maxResponseBytes = 1))
        assertEquals("HTTP_BODY_TOO_LARGE", result.errorCode)
        assertTrue(closed)
    }
}
