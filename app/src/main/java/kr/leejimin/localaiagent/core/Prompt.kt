package kr.leejimin.localaiagent.core

/** A stored long-term memory row (mirrors the SQLite table). */
data class MemoryEntry(
    val key: String,
    val content: String,
    val category: String = "memo",
    val updatedAt: Long = 0,
    /** When false the entry is kept but not injected into the system prompt. */
    val enabled: Boolean = true,
)

object PromptBuilder {
    const val DEFAULT_PERSONA = "너는 지민님의 갤럭시탭에 상주하는 개인 AI 에이전트다. 짧고 실용적으로 답하고, 필요하면 도구를 써서 직접 확인한다."
    const val DEFAULT_CALL = "지민님"

    /** Tool-usage guidance appended to every system prompt. */
    val TOOL_RULES = """
도구 사용 규칙:
- 사실 확인(날씨, 시각, 기기 상태, 저장된 기억, 웹 정보)이 필요하면 추측하지 말고 도구를 먼저 호출해라.
- 기억에 남길 만한 사용자 정보(이름, 취향, 일정, 반복 설정)는 memory_save로 저장해라. 같은 key는 덮어쓴다.
- 긴 조사 결과나 초안은 note_write로 파일에 남기고 답변에는 요약만 써라.
- 시간이 걸리는 알림은 schedule_reminder로 예약해라.
- 도구 호출은 OpenAI function calling(tool_calls)으로 보내고, 그게 안 되는 환경이면 다음처럼 텍스트로 보내도 된다:
  <tool_call>{"name":"도구이름","arguments":{"키":"값"}}</tool_call>
- 한 번에 여러 도구를 호출해도 되고, 최대 6스텝까지 이어진다. 도구 결과를 받으면 최종 답을 자연어로 정리해라.
""".trimIndent()

    fun build(
        persona: String = DEFAULT_PERSONA,
        callName: String = DEFAULT_CALL,
        memories: List<MemoryEntry> = emptyList(),
        toolNames: List<String> = emptyList(),
        nowKst: String = "",
        extra: String = "",
        project: Project? = null,
        skills: List<Skill> = emptyList(),
    ): String = buildString {
        append(ProjectRules.mergePersona(persona, project))
        append("\n\n사용자를 부를 때: ").append(callName.ifBlank { DEFAULT_CALL })
        append(". 답변은 한국어로, 태블릿 화면에서 읽기 편하게 짧은 문단으로 쓴다.")
        if (nowKst.isNotBlank()) append("\n현재 시각(기기): ").append(nowKst)
        if (toolNames.isNotEmpty()) append("\n사용 가능한 도구: ").append(toolNames.joinToString(", "))
        append("\n\n").append(TOOL_RULES)
        val active = memories.filter { it.enabled }
        if (active.isNotEmpty()) {
            append("\n\n[저장된 기억]\n")
            active.take(40).forEach { m ->
                val body = m.content.replace('\n', ' ').take(220)
                append("- (").append(m.category).append(") ").append(m.key).append(": ").append(body).append('\n')
            }
        }
        val skillsBlock = SkillRules.promptBlock(skills)
        if (skillsBlock.isNotBlank()) append("\n\n").append(skillsBlock)
        if (extra.isNotBlank()) append("\n\n").append(extra.trim())
    }

    /** Compact memory summary injected every turn (kept small so it does not crowd the context). */
    fun memorySummary(memories: List<MemoryEntry>, limit: Int = 24, perEntry: Int = 160): String =
        memories.filter { it.enabled }.sortedByDescending { it.updatedAt }.take(limit).joinToString("\n") { m ->
            "- [${m.category}] ${m.key}: ${m.content.replace('\n', ' ').take(perEntry)}"
        }
}

/**
 * Recovers tool calls a model wrote as text instead of native tool_calls. Some free models return
 * `{"name": "...", "arguments": {...}}` inside a code fence or a <tool_call> tag.
 */
object TextToolCalls {
    data class Parsed(val content: String, val calls: List<ToolCall>)

    fun parse(text: String, knownTools: Set<String>): Parsed {
        if (text.isBlank()) return Parsed(text, emptyList())
        val calls = ArrayList<ToolCall>()
        val stripped = StringBuilder()
        var index = 0
        val lower = text
        while (index < text.length) {
            val tagStart = lower.indexOf("<tool_call>", index, ignoreCase = true)
            if (tagStart < 0) {
                stripped.append(text.substring(index))
                break
            }
            stripped.append(text.substring(index, tagStart))
            val tagEnd = lower.indexOf("</tool_call>", tagStart, ignoreCase = true)
            val body = if (tagEnd < 0) text.substring(tagStart + 11) else text.substring(tagStart + 11, tagEnd)
            collect(body, knownTools, calls)
            index = if (tagEnd < 0) text.length else tagEnd + 12
        }

        var result = stripped.toString()
        if (calls.isEmpty()) {
            for (block in fencedBlocks(result)) {
                if (collect(block.body, knownTools, calls)) {
                    result = result.replace(block.raw, "").trim()
                }
            }
        }
        if (calls.isEmpty()) {
            val candidate = trailingJson(result, knownTools)
            if (candidate != null && collect(candidate, knownTools, calls)) {
                result = result.dropLast(candidate.length).trim().trimEnd(':', '-', '\n').trim()
            }
        }
        // Nothing recognised: leave the model's text exactly as it wrote it.
        if (calls.isEmpty()) return Parsed(text, emptyList())
        return Parsed(result.trim(), calls)
    }

    private data class Fence(val raw: String, val body: String)

    private fun fencedBlocks(text: String): List<Fence> {
        val out = ArrayList<Fence>()
        var cursor = 0
        while (true) {
            val start = text.indexOf("```", cursor)
            if (start < 0) break
            val end = text.indexOf("```", start + 3)
            if (end < 0) break
            val raw = text.substring(start, end + 3)
            var body = text.substring(start + 3, end)
            if (body.startsWith("json")) body = body.removePrefix("json")
            out.add(Fence(raw, body.trim()))
            cursor = end + 3
        }
        return out
    }

    /** Finds the last balanced JSON object in the text that looks like a tool call. */
    private fun trailingJson(text: String, knownTools: Set<String>): String? {
        val trimmed = text.trim()
        var searchEnd = trimmed.length
        while (true) {
            val start = trimmed.lastIndexOf('{', searchEnd - 1)
            if (start < 0) return null
            val candidate = trimmed.substring(start)
            val parsed = Json.parseLenient(candidate)
            val name = parsed?.get("name")?.asString()
                ?: parsed?.get("tool")?.asString()
                ?: parsed?.get("function")?.get("name")?.asString()
            if (name != null && (knownTools.isEmpty() || name in knownTools)) {
                val balanced = balancedPrefix(candidate)
                if (balanced != null) return balanced
            }
            searchEnd = start
        }
    }

    private fun balancedPrefix(text: String): String? {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in text.indices) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(0, i + 1)
                }
            }
        }
        return null
    }

    private fun collect(body: String, knownTools: Set<String>, into: MutableList<ToolCall>): Boolean {
        val parsed = Json.parseLenient(body) ?: return false
        val nodes = if (parsed is Json.Arr) parsed.items else listOf(parsed)
        var found = false
        nodes.forEachIndexed { i, node ->
            val name = node["name"]?.asString()
                ?: node["tool"]?.asString()
                ?: node["function"]?.get("name")?.asString()
                ?: return@forEachIndexed
            if (knownTools.isNotEmpty() && name !in knownTools) return@forEachIndexed
            val args = node["arguments"] ?: node["parameters"] ?: node["input"] ?: node["args"]
                ?: node["function"]?.get("arguments")
            val argsText = when (args) {
                null, is Json.Null -> "{}"
                is Json.Str -> args.value
                else -> args.stringify()
            }
            into.add(ToolCall("txt_" + name + "_" + i, name, argsText))
            found = true
        }
        return found
    }
}
