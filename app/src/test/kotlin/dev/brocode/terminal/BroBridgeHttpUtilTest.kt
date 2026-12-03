package dev.brocode.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class BroBridgeHttpUtilTest {

    @Test
    fun parseQueryParams_decodesKeysAndValues() {
        assertEquals(emptyMap<String, String>(), BroBridgeHttpUtil.parseQueryParams("/api/location"))

        val params = BroBridgeHttpUtil.parseQueryParams(
            "/api/sensor/stream?sensor=gyro&delay=game&note=hello%20world&flag"
        )
        assertEquals("gyro", params["sensor"])
        assertEquals("game", params["delay"])
        assertEquals("hello world", params["note"])
        assertEquals("", params["flag"])
    }

    @Test
    fun sendPlainText_writesValidHttpResponse() {
        val out = ByteArrayOutputStream()
        BroBridgeHttpUtil.sendPlainText(out, 200, "hello\n")
        val raw = out.toString(Charsets.UTF_8.name())
        assertTrue(raw.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(raw.contains("Content-Length: 6\r\n"))
        assertTrue(raw.endsWith("\r\n\r\nhello\n"))
    }
}
