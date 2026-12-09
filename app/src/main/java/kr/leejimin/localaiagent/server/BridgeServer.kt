package kr.leejimin.localaiagent.server

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kr.leejimin.localaiagent.core.HttpProtocol

/** Live status of the on-device bridge, observed by the UI. */
data class BridgeStatus(
    val running: Boolean = false,
    val port: Int = 8765,
    val address: String = "",
    val requests: Int = 0,
    val lastError: String? = null,
    val startedAt: Long = 0,
) {
    val baseUrl: String get() = if (address.isBlank()) "http://<태블릿IP>:$port/v1" else "http://$address:$port/v1"
    val webUrl: String get() = if (address.isBlank()) "http://<태블릿IP>:$port" else "http://$address:$port"
}

/**
 * A ServerSocket HTTP server. It serves the web chat UI, the OpenAI-compatible gateway, and status
 * endpoints; everything stays on the local network (no TLS, no auth — the app warns about this).
 */
class BridgeServer(
    private val port: Int,
    private val handler: (HttpProtocol.Request, String, OutputStream) -> Unit,
    private val onStatus: (BridgeStatus) -> Unit,
) {
    private var socket: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(4)
    private val counter = AtomicInteger(0)
    @Volatile private var running = false
    private var startedAt = 0L

    fun start(): BridgeStatus {
        if (running) return status()
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(port))
        socket = server
        running = true
        startedAt = System.currentTimeMillis()
        Thread({ acceptLoop(server) }, "bridge-accept").apply { isDaemon = true }.start()
        val status = status()
        onStatus(status)
        return status
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
        pool.shutdownNow()
        onStatus(BridgeStatus(running = false, port = port, address = localIp(), requests = counter.get()))
    }

    fun status(): BridgeStatus = BridgeStatus(
        running = running,
        port = port,
        address = localIp(),
        requests = counter.get(),
        startedAt = startedAt,
        lastError = lastError,
    )

    @Volatile private var lastError: String? = null

    private fun acceptLoop(server: ServerSocket) {
        while (running) {
            val client = try {
                server.accept()
            } catch (e: Exception) {
                break
            }
            pool.execute { serve(client) }
        }
    }

    private fun serve(client: Socket) {
        try {
            client.soTimeout = 120_000
            val input = BufferedInputStream(client.getInputStream())
            val request = readRequest(input) ?: return
            counter.incrementAndGet()
            val output = client.getOutputStream()
            handler(request.first, request.second, output)
            output.flush()
        } catch (e: Exception) {
            lastError = e.message
        } finally {
            runCatching { client.close() }
            onStatus(status())
        }
    }

    private fun readRequest(input: InputStream): Pair<HttpProtocol.Request, String>? {
        val head = StringBuilder()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            head.append(b.toChar())
            last4 = (last4 shl 8) or (b and 0xFF)
            if (last4 == 0x0D0A0D0A) break
            if (head.length > 64_000) return null
        }
        val lines = head.toString().split("\r\n").filter { it.isNotEmpty() }
        val request = HttpProtocol.parseHead(lines) ?: return null
        val length = request.header("content-length")?.toIntOrNull() ?: 0
        val body = if (length > 0) {
            val buffer = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(buffer, read, length - read)
                if (n < 0) break
                read += n
            }
            String(buffer, 0, read, Charsets.UTF_8)
        } else {
            ""
        }
        return request to body
    }

    companion object {
        fun localIp(): String {
            return try {
                NetworkInterface.getNetworkInterfaces().toList()
                    .filter { it.isUp && !it.isLoopback }
                    .flatMap { it.inetAddresses.toList() }
                    .filterIsInstance<Inet4Address>()
                    .firstOrNull { it.isSiteLocalAddress }
                    ?.hostAddress
                    ?: "0.0.0.0"
            } catch (e: Exception) {
                "0.0.0.0"
            }
        }
    }
}
