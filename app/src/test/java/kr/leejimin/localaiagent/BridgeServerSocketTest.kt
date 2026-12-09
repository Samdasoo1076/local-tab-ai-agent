package kr.leejimin.localaiagent

import kr.leejimin.localaiagent.core.HttpProtocol
import kr.leejimin.localaiagent.server.BridgeServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

/** Exercises the bridge over a real socket: request parsing, routing and response writing. */
class BridgeServerSocketTest {

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    @Test
    fun servesHealthAndEchoOverRealHttp() {
        val port = freePort()
        var seen: HttpProtocol.Request? = null
        var seenBody: String? = null
        val server = BridgeServer(
            port = port,
            handler = { request, body, out: OutputStream ->
                seen = request
                seenBody = body
                val response = if (request.path == "/health") {
                    HttpProtocol.Response.json("""{"ok":true}""")
                } else {
                    HttpProtocol.Response.json(
                        """{"path":"${request.path}","method":"${request.method}","len":${body.length}}""",
                        code = 201,
                    )
                }
                out.write(response.toBytes())
            },
            onStatus = {},
        )
        val status = server.start()
        try {
            assertTrue(status.running)
            val health = get("http://127.0.0.1:$port/health")
            assertEquals(200, health.first)
            assertEquals("""{"ok":true}""", health.second)

            val post = post("http://127.0.0.1:$port/v1/chat/completions?x=1", """{"model":"auto"}""")
            assertEquals(201, post.first)
            assertTrue(post.second.contains("\"path\":\"/v1/chat/completions\""))
            assertEquals("POST", seen!!.method)
            assertEquals("1", seen!!.query["x"])
            assertEquals("""{"model":"auto"}""", seenBody)
            assertEquals("application/json", seen!!.header("content-type"))
        } finally {
            server.stop()
        }
    }

    private fun get(url: String): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 3000
        connection.readTimeout = 3000
        return try {
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            code to body
        } finally {
            connection.disconnect()
        }
    }

    private fun post(url: String, body: String): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = 3000
        connection.readTimeout = 3000
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.use { it.write(body.toByteArray()) }
        return try {
            val code = connection.responseCode
            val responseBody = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            code to responseBody
        } finally {
            connection.disconnect()
        }
    }
}
