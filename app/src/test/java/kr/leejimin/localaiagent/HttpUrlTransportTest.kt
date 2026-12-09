package kr.leejimin.localaiagent

import java.io.OutputStream
import java.net.ServerSocket
import kr.leejimin.localaiagent.core.HttpProtocol
import kr.leejimin.localaiagent.core.HttpRequest
import kr.leejimin.localaiagent.core.TransportException
import kr.leejimin.localaiagent.platform.HttpUrlTransport
import kr.leejimin.localaiagent.server.BridgeServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs the real HttpURLConnection transport against a real socket server. */
class HttpUrlTransportTest {

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    @Test
    fun streamsSseLinesAsTheyArrive() {
        val port = freePort()
        var seenAuth: String? = null
        var seenBody: String? = null
        val server = BridgeServer(
            port = port,
            handler = { request, body, out: OutputStream ->
                seenAuth = request.header("authorization")
                seenBody = body
                out.write(HttpProtocol.Response.streamHead())
                out.flush()
                out.write("data: {\"choices\":[{\"delta\":{\"content\":\"안\"}}]}\n\n".toByteArray())
                out.flush()
                out.write("data: {\"choices\":[{\"delta\":{\"content\":\"녕\"}}]}\n\n".toByteArray())
                out.flush()
                out.write("data: [DONE]\n\n".toByteArray())
            },
            onStatus = {},
        )
        server.start()
        try {
            val lines = ArrayList<String>()
            val response = HttpUrlTransport().execute(
                HttpRequest(
                    url = "http://127.0.0.1:$port/v1/chat/completions",
                    headers = mapOf("Content-Type" to "application/json", "Authorization" to "Bearer test-key"),
                    body = """{"model":"x","stream":true}""",
                ),
            ) { line -> if (line.isNotBlank()) lines.add(line) }
            assertEquals(200, response.code)
            assertEquals("Bearer test-key", seenAuth)
            assertEquals("""{"model":"x","stream":true}""", seenBody)
            assertEquals(3, lines.size)
            assertTrue(lines[0].contains("\"안\""))
            assertTrue(lines[2].contains("[DONE]"))
            assertTrue(response.body.contains("\"녕\""))
        } finally {
            server.stop()
        }
    }

    @Test
    fun returnsErrorBodyForRateLimit() {
        val port = freePort()
        val server = BridgeServer(
            port = port,
            handler = { _, _, out ->
                val body = """{"error":{"message":"Rate limit exceeded"}}"""
                out.write(
                    HttpProtocol.Response(429, "application/json; charset=utf-8", body).toBytes(),
                )
            },
            onStatus = {},
        )
        server.start()
        try {
            val response = HttpUrlTransport().execute(
                HttpRequest(
                    url = "http://127.0.0.1:$port/v1/chat/completions",
                    headers = mapOf("Content-Type" to "application/json"),
                    body = """{"model":"x"}""",
                ),
            )
            assertEquals(429, response.code)
            assertTrue(response.body.contains("Rate limit"))
        } finally {
            server.stop()
        }
    }

    @Test(expected = TransportException::class)
    fun throwsOnUnreachableHost() {
        val port = freePort() // closed immediately, nothing listens there
        HttpUrlTransport().execute(
            HttpRequest(url = "http://127.0.0.1:$port/v1/chat/completions", headers = emptyMap(), body = "{}", timeoutMs = 1500),
        )
    }
}
