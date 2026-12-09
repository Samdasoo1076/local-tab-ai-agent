package kr.leejimin.localaiagent.platform

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A plain GET response (the chat transport is POST-only, so reads use this). */
data class HttpResult(
    val code: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
)

/** Small GET/download helper with redirects, timeouts and progress — no extra dependency. */
object HttpGet {

    fun fetch(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 20_000,
        maxBytes: Int = 2_000_000,
    ): HttpResult {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("Connection", "close")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                val builder = StringBuilder()
                val buffer = CharArray(8_192)
                while (builder.length < maxBytes) {
                    val read = reader.read(buffer)
                    if (read <= 0) break
                    builder.append(buffer, 0, read)
                }
                builder.toString()
            }.orEmpty()
            val responseHeaders = LinkedHashMap<String, String>()
            runCatching {
                connection.headerFields?.forEach { (name, values) ->
                    if (name != null && !values.isNullOrEmpty()) responseHeaders[name.lowercase()] = values.first().orEmpty()
                }
            }
            return HttpResult(code, body, responseHeaders)
        } finally {
            connection?.disconnect()
        }
    }

    /** Streams [url] into [dest], reporting bytes written so the UI can show a progress bar. */
    fun download(
        url: String,
        dest: File,
        headers: Map<String, String> = emptyMap(),
        onProgress: ((downloaded: Long, total: Long) -> Unit)? = null,
    ): File {
        dest.parentFile?.mkdirs()
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                setRequestProperty("Connection", "close")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("다운로드 실패: HTTP $code")
            }
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: 0L
            var downloaded = 0L
            connection.inputStream.use { input ->
                dest.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        onProgress?.invoke(downloaded, total)
                    }
                    output.flush()
                }
            }
            return dest
        } finally {
            connection?.disconnect()
        }
    }
}
