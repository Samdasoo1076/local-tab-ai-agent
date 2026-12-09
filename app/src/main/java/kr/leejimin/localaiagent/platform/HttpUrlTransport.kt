package kr.leejimin.localaiagent.platform

import kr.leejimin.localaiagent.core.HttpRequest
import kr.leejimin.localaiagent.core.HttpResponse
import kr.leejimin.localaiagent.core.Transport
import kr.leejimin.localaiagent.core.TransportException
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * HttpURLConnection transport. Line-by-line delivery is what makes live token streaming work
 * without pulling an HTTP client library into the APK.
 */
class HttpUrlTransport : Transport {
    override fun execute(request: HttpRequest, onLine: ((String) -> Unit)?): HttpResponse {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(request.url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = request.timeoutMs
                doOutput = true
                setRequestProperty("Connection", "close")
                request.headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            connection.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val error = code !in 200..299
            val responseHeaders = readHeaders(connection)
            val stream = (if (error) connection.errorStream else connection.inputStream)
                ?: return HttpResponse(code, "", responseHeaders)
            if (onLine != null && !error) {
                val reader = BufferedReader(InputStreamReader(BufferedInputStream(stream), Charsets.UTF_8))
                val accumulated = StringBuilder()
                reader.use { r ->
                    while (true) {
                        val line = r.readLine() ?: break
                        if (accumulated.length < MAX_CAPTURE) accumulated.append(line).append('\n')
                        onLine(line)
                    }
                }
                return HttpResponse(code, accumulated.toString(), responseHeaders)
            }
            val body = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return HttpResponse(code, body.take(MAX_BODY), responseHeaders)
        } catch (e: Exception) {
            throw TransportException(e.message ?: "네트워크 오류 (${request.url})", e)
        } finally {
            connection?.disconnect()
        }
    }

    /** Header names lowercased so callers can look up rate-limit headers without guessing case. */
    private fun readHeaders(connection: HttpURLConnection): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        runCatching {
            connection.headerFields?.forEach { (name, values) ->
                if (name != null && !values.isNullOrEmpty()) out[name.lowercase()] = values.first().orEmpty()
            }
        }
        return out
    }

    companion object {
        private const val MAX_BODY = 2_000_000
        private const val MAX_CAPTURE = 400_000
    }
}
