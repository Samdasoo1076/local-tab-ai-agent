package kr.leejimin.localaiagent.server

import kr.leejimin.localaiagent.core.*
import kr.leejimin.localaiagent.data.MemoryDb
import kr.leejimin.localaiagent.platform.Prefs
import kr.leejimin.localaiagent.tools.AndroidToolBox
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Route table for the local bridge: web chat UI, OpenAI-compatible gateway, and status endpoints.
 */
class BridgeRoutes(
    private val prefs: Prefs,
    private val db: MemoryDb,
    private val toolBox: AndroidToolBox,
    private val engine: AgentEngine,
    private val gateway: Gateway,
) {
    fun handle(request: HttpProtocol.Request, body: String, out: OutputStream) {
        when {
            request.method == "OPTIONS" -> write(out, HttpProtocol.Response(204, "text/plain", ""))
            request.method == "GET" && request.path == "/" -> write(out, HttpProtocol.Response.html(WebUi.page()))
            request.method == "GET" && request.path == "/health" ->
                write(out, HttpProtocol.Response.json("""{"ok":true,"service":"local-ai-agent"}"""))
            request.method == "GET" && request.path == "/v1/models" ->
                write(out, HttpProtocol.Response.json(gateway.modelsJson(prefs.toAgentConfig())))
            request.method == "POST" && request.path == "/v1/chat/completions" -> completions(body, out)
            request.method == "POST" && request.path == "/api/chat" -> chat(body, out)
            request.method == "GET" && request.path == "/api/status" -> status(out)
            else -> write(
                out,
                HttpProtocol.Response.json(
                    OpenAi.errorJson("없는 경로입니다: ${request.method} ${request.path}", "not_found", 404),
                    404,
                ),
            )
        }
    }

    private fun status(out: OutputStream) {
        val config = prefs.toAgentConfig()
        val chain = config.chain()
        val body = Json.obj(
            "running" to Json.of(true),
            "port" to Json.of(prefs.bridgePort),
            "baseUrl" to Json.of("http://${BridgeServer.localIp()}:${prefs.bridgePort}/v1"),
            "providers" to Json.obj(
                "openrouter" to Json.of(prefs.openRouterKey.isNotBlank()),
                "groq" to Json.of(prefs.groqKey.isNotBlank()),
                "gemini" to Json.of(prefs.geminiKey.isNotBlank()),
            ),
            "chain" to Json.arr(chain.map { Json.obj("provider" to Json.of(it.provider.wireName), "model" to Json.of(it.id)) }),
            "models" to Json.arr(Json.parse(gateway.modelsJson(config))["data"]!!.asArray().map { it["id"]!! }),
            "tools" to Json.arr(toolBox.defs.map { Json.of(it.name) }),
            "memories" to Json.of(db.memories(500).size),
        ).stringify()
        write(out, HttpProtocol.Response.json(body))
    }

    /** OpenAI-compatible endpoint: transparent proxy with provider fallback. */
    private fun completions(body: String, out: OutputStream) {
        val parsed = Json.parseLenient(body)
        if (parsed == null) {
            write(out, HttpProtocol.Response.json(OpenAi.errorJson("JSON 본문이 필요합니다", "invalid_request_error", 400), 400))
            return
        }
        val streaming = parsed["stream"]?.asBool() ?: false
        val config = prefs.toAgentConfig()
        if (!config.hasAnyKey()) {
            write(
                out,
                HttpProtocol.Response.json(
                    OpenAi.errorJson("앱에 API 키가 없습니다. 태블릿 앱 설정에서 키를 넣어 주세요.", "no_api_key", 503),
                    503,
                ),
            )
            return
        }
        if (!streaming) {
            val result = gateway.chat(body, config)
            write(out, HttpProtocol.Response(result.code, "application/json; charset=utf-8", result.body))
            return
        }
        out.write(HttpProtocol.Response.streamHead())
        out.flush()
        val result = gateway.chat(body, config) { chunk ->
            runCatching {
                out.write(chunk.toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
        if (result.code != 200) {
            runCatching {
                out.write(("data: " + result.body + "\n\n").toByteArray(Charsets.UTF_8))
                out.write("data: [DONE]\n\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
    }

    /** Web UI endpoint: runs the full agent (tools + memory) and streams our own SSE chunks. */
    private fun chat(body: String, out: OutputStream) {
        val request = Json.parseLenient(body)
        if (request == null) {
            write(out, HttpProtocol.Response.json("""{"error":"bad json"}""", 400))
            return
        }
        val incoming = request["messages"]?.asArray().orEmpty()
        val mapped = incoming.mapNotNull { m ->
            val role = Role.fromWire(m["role"]?.asString())
            val content = m["content"]?.asString() ?: return@mapNotNull null
            if (role == null || role == Role.SYSTEM) null else ChatMessage(role, content)
        }
        val lastUser = mapped.lastOrNull { it.role == Role.USER }
            ?: run {
                write(out, HttpProtocol.Response.json("""{"error":"no user message"}""", 400))
                return
            }
        val lastIndex = mapped.indexOfLast { it.role == Role.USER }
        val history = if (lastIndex > 0) mapped.subList(0, lastIndex).toList() else emptyList()
        val config = prefs.toAgentConfig()
        if (!config.hasAnyKey()) {
            write(
                out,
                HttpProtocol.Response.json(
                    OpenAi.errorJson("앱에 API 키가 없습니다. 태블릿 앱 설정에서 키를 넣어 주세요.", "no_api_key", 503),
                    503,
                ),
            )
            return
        }

        val streaming = request["stream"]?.asBool() != false
        val conversationId = ensureConversation(lastUser.content)
        db.appendMessage(conversationId, lastUser)

        val nowText = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd (E) HH:mm", Locale.KOREA))
        if (!streaming) {
            val result = engine.run(
                history = history,
                userMessage = lastUser,
                config = config,
                memories = db.memories(100),
                nowText = nowText,
            )
            result.message?.let { db.appendMessage(conversationId, it) }
            write(out, HttpProtocol.Response.json(chatJson(result.message)))
            return
        }

        out.write(HttpProtocol.Response.streamHead())
        out.flush()
        val id = "chatcmpl-" + UUID.randomUUID().toString().take(8)
        var streamedModel = config.primary?.id ?: "auto"
        fun send(text: String) {
            runCatching {
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
        send(OpenAi.streamChunk(id, streamedModel))
        val result = engine.run(
            history = history,
            userMessage = lastUser,
            config = config,
            memories = db.memories(100),
            nowText = nowText,
        ) { event ->
            when (event) {
                is AgentEvent.Delta -> send(OpenAi.streamChunk(id, streamedModel, content = event.text))
                is AgentEvent.ToolStarted -> send(
                    localEvent(Json.obj("type" to Json.of("tool_start"), "name" to Json.of(event.name), "arguments" to Json.of(event.arguments))),
                )
                is AgentEvent.ToolFinished -> send(
                    localEvent(
                        Json.obj(
                            "type" to Json.of("tool_end"),
                            "name" to Json.of(event.invocation.name),
                            "ok" to Json.of(event.invocation.ok),
                            "result" to Json.of(event.invocation.result.take(1200)),
                            "elapsed" to Json.of(event.invocation.elapsedMs),
                        ),
                    ),
                )
                is AgentEvent.FallbackHop -> send(
                    localEvent(
                        Json.obj(
                            "type" to Json.of("fallback"),
                            "provider" to Json.of(event.attempt.spec.provider.displayName),
                            "model" to Json.of(event.attempt.spec.id),
                            "reason" to Json.of(event.attempt.message.take(200)),
                        ),
                    ),
                )
                is AgentEvent.Completed -> {
                    event.message.model?.let { streamedModel = it }
                }
                else -> Unit
            }
        }
        val message = result.message
        message?.let { db.appendMessage(conversationId, it) }
        if (message != null) {
            send(
                localEvent(
                    Json.obj(
                        "type" to Json.of("final"),
                        "model" to Json.of(message.model ?: streamedModel),
                        "provider" to Json.strOrNull(message.provider),
                        "elapsed" to Json.of(message.elapsedMs),
                        "failed" to Json.of(message.failed),
                        "tools" to Json.arr(message.tools.map { t ->
                            Json.obj(
                                "name" to Json.of(t.name),
                                "ok" to Json.of(t.ok),
                                "arguments" to Json.of(t.argumentsJson),
                                "result" to Json.of(t.result.take(1500)),
                                "elapsed" to Json.of(t.elapsedMs),
                            )
                        }),
                    ),
                ),
            )
        }
        send(OpenAi.streamChunk(id, streamedModel, finishReason = "stop"))
        send("data: [DONE]\n\n")
    }

    private fun localEvent(fields: Json): String = "data: " + Json.obj("local" to fields).stringify() + "\n\n"

    private fun chatJson(message: ChatMessage?): String {
        if (message == null) return """{"error":"empty"}"""
        return Json.obj(
            "message" to Json.obj(
                "role" to Json.of("assistant"),
                "content" to Json.of(message.content),
                "model" to Json.strOrNull(message.model),
                "provider" to Json.strOrNull(message.provider),
                "elapsed" to Json.of(message.elapsedMs),
                "tools" to Json.arr(message.tools.map { Json.of(it.name) }),
                "failed" to Json.of(message.failed),
            ),
        ).stringify()
    }

    private fun ensureConversation(firstMessage: String): Long {
        val active = prefs.activeConversation
        val exists = active > 0 && db.conversations().any { it.id == active }
        if (exists) return active
        val created = db.createConversation(titleFor(firstMessage))
        prefs.activeConversation = created.id
        return created.id
    }

    private fun titleFor(text: String): String =
        text.replace('\n', ' ').trim().take(24).ifBlank { "웹 대화" }

    private fun write(out: OutputStream, response: HttpProtocol.Response) {
        out.write(response.toBytes())
        out.flush()
    }
}
