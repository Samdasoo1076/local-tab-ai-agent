package kr.leejimin.localaiagent.core

/** A model endpoint: which provider serves it and the model id sent on the wire. */
data class ModelSpec(
    val provider: Provider,
    val id: String,
    val label: String = id,
) {
    val key: String get() = provider.wireName + "::" + id

    companion object {
        fun parse(value: String): ModelSpec? {
            val parts = value.split("::", limit = 2)
            if (parts.size != 2) return null
            val provider = Provider.fromWire(parts[0]) ?: return null
            if (parts[1].isBlank()) return null
            return ModelSpec(provider, parts[1])
        }
    }
}

enum class Provider(val wireName: String, val displayName: String, val baseUrl: String, val docsUrl: String) {
    OPENROUTER(
        wireName = "openrouter",
        displayName = "OpenRouter",
        baseUrl = "https://openrouter.ai/api/v1",
        docsUrl = "https://openrouter.ai/keys",
    ),
    GROQ(
        wireName = "groq",
        displayName = "Groq",
        baseUrl = "https://api.groq.com/openai/v1",
        docsUrl = "https://console.groq.com/keys",
    ),
    GEMINI(
        wireName = "gemini",
        displayName = "Google Gemini",
        baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        docsUrl = "https://aistudio.google.com/apikey",
    );

    val chatUrl: String get() = baseUrl + "/chat/completions"
    val modelsUrl: String get() = baseUrl + "/models"

    companion object {
        fun fromWire(value: String?): Provider? =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) }
    }
}

/** Free-tier model presets offered in Settings. Order is the default fallback order. */
object Presets {
    val openRouter: List<String> = listOf(
        "openrouter/free",
        "meta-llama/llama-3.3-70b-instruct:free",
        "qwen/qwen3-235b-a22b:free",
        "google/gemma-3-27b-it:free",
        "deepseek/deepseek-r1-0528:free",
    )

    val groq: List<String> = listOf(
        "llama-3.3-70b-versatile",
        "llama-3.1-8b-instant",
        "qwen/qwen3-32b",
        "openai/gpt-oss-120b",
    )

    val gemini: List<String> = listOf(
        "gemini-2.0-flash",
        "gemini-2.0-flash-lite",
        "gemini-2.5-flash",
    )

    fun forProvider(provider: Provider): List<String> = when (provider) {
        Provider.OPENROUTER -> openRouter
        Provider.GROQ -> groq
        Provider.GEMINI -> gemini
    }

    /** Every preset as a [ModelSpec], used for the /v1/models listing. */
    fun all(): List<ModelSpec> =
        Provider.entries.flatMap { p -> forProvider(p).map { ModelSpec(p, it) } }
}

enum class Role(val wire: String) {
    SYSTEM("system"),
    USER("user"),
    ASSISTANT("assistant"),
    TOOL("tool");

    companion object {
        fun fromWire(value: String?): Role? = entries.firstOrNull { it.wire.equals(value, ignoreCase = true) }
    }
}

data class ToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String,
) {
    fun arguments(): Json = Json.parseLenient(argumentsJson) ?: Json.obj()
}

/** One executed tool call, kept for the UI badge ("탭하면 입력/출력 상세"). */
data class ToolInvocation(
    val id: String,
    val name: String,
    val argumentsJson: String,
    val result: String,
    val ok: Boolean,
    val elapsedMs: Long,
)

enum class AttachmentKind { IMAGE, FILE }

/** A chat attachment: an image (base64 data url for vision models) or a text document. */
data class Attachment(
    val kind: AttachmentKind,
    val name: String,
    val mimeType: String = "",
    val dataBase64: String = "",
    val text: String = "",
    val sizeBytes: Long = 0L,
) {
    val isImage: Boolean get() = kind == AttachmentKind.IMAGE

    fun dataUrl(): String? =
        if (isImage && dataBase64.isNotBlank()) "data:" + mimeType.ifBlank { "image/jpeg" } + ";base64," + dataBase64
        else null
}

object Attachments {
    const val MAX_TEXT_CHARS = 20_000
    const val MAX_IMAGE_BASE64 = 1_600_000

    val textExtensions = setOf(
        "txt", "md", "markdown", "json", "csv", "tsv", "kt", "kts", "java", "py", "php", "js", "ts",
        "html", "htm", "xml", "css", "yml", "yaml", "log", "ini", "gradle", "sh", "sql", "c", "cpp", "h",
    )

    fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase()

    fun isTextFile(name: String): Boolean = extensionOf(name) in textExtensions

    fun isImageMime(mime: String?, name: String): Boolean {
        val type = mime.orEmpty().lowercase()
        if (type.startsWith("image/")) return true
        return extensionOf(name) in setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "bmp")
    }

    fun fileText(name: String, raw: String): String {
        val clipped = raw.take(MAX_TEXT_CHARS)
        return if (raw.length > MAX_TEXT_CHARS) clipped + "\n…(총 ${raw.length}자 중 ${MAX_TEXT_CHARS}자까지 첨부)" else clipped
    }

    fun image(mimeType: String?, name: String, base64: String, sizeBytes: Long): Attachment = Attachment(
        kind = AttachmentKind.IMAGE,
        name = name.ifBlank { "image.jpg" },
        mimeType = mimeType?.takeIf { it.startsWith("image/") } ?: "image/jpeg",
        dataBase64 = base64.take(MAX_IMAGE_BASE64),
        sizeBytes = sizeBytes,
    )

    fun file(name: String, text: String, sizeBytes: Long): Attachment = Attachment(
        kind = AttachmentKind.FILE,
        name = name.ifBlank { "file.txt" },
        mimeType = "text/plain",
        text = fileText(name, text),
        sizeBytes = sizeBytes,
    )

    /** Compact label for the chat bubble ("사진 1 · 파일 1"). */
    fun describe(list: List<Attachment>): String {
        if (list.isEmpty()) return ""
        val images = list.count { it.isImage }
        val files = list.size - images
        val parts = ArrayList<String>()
        if (images > 0) parts.add("사진 $images")
        if (files > 0) parts.add("파일 $files")
        return parts.joinToString(" · ")
    }

    fun toJson(list: List<Attachment>): Json = Json.arr(
        list.map { a ->
            Json.obj(
                "kind" to Json.of(a.kind.name.lowercase()),
                "name" to Json.of(a.name),
                "mime" to Json.of(a.mimeType),
                "b64" to Json.of(a.dataBase64),
                "text" to Json.of(a.text),
                "size" to Json.of(a.sizeBytes),
            )
        },
    )

    fun fromJson(node: Json?): List<Attachment> {
        val items = node?.asArray() ?: return emptyList()
        return items.mapNotNull { item ->
            val name = item["name"]?.asString() ?: return@mapNotNull null
            val kind = if (item["kind"]?.asString()?.equals("image", true) == true) AttachmentKind.IMAGE else AttachmentKind.FILE
            Attachment(
                kind = kind,
                name = name,
                mimeType = item["mime"]?.asString().orEmpty(),
                dataBase64 = item["b64"]?.asString().orEmpty(),
                text = item["text"]?.asString().orEmpty(),
                sizeBytes = item["size"]?.asLong() ?: 0L,
            )
        }
    }
}

data class ChatMessage(
    val role: Role,
    val content: String,
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
    val name: String? = null,
    val attachments: List<Attachment> = emptyList(),
    /** Assistant answer metadata, shown under the bubble. */
    val model: String? = null,
    val provider: String? = null,
    val elapsedMs: Long = 0,
    val tools: List<ToolInvocation> = emptyList(),
    val failed: Boolean = false,
)

/** The assistant turn distilled from a provider response. */
data class AssistantTurn(
    val content: String,
    val toolCalls: List<ToolCall>,
    val finishReason: String?,
    val model: String?,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
)
