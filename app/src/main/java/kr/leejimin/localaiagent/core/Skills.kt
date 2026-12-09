package kr.leejimin.localaiagent.core

/**
 * Skills: reusable instruction packs the user keeps (e.g. code-reviewer, translator). Only the
 * name and one-line description go into the system prompt; the agent calls `skill_read` to pull
 * the full instructions when a skill actually applies.
 */
data class Skill(
    val id: Long,
    val name: String,
    val description: String = "",
    val instructions: String = "",
    val enabled: Boolean = true,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

interface SkillStore {
    fun list(): List<Skill>
    fun get(id: Long): Skill?
    fun insert(skill: Skill): Skill
    fun update(skill: Skill): Boolean
    fun delete(id: Long): Boolean
}

object SkillRules {
    const val MAX_NAME = 60
    const val MAX_DESCRIPTION = 200
    const val MAX_INSTRUCTIONS = 20_000

    fun normalizeName(raw: String): String =
        raw.trim().removePrefix("/").replace(Regex("\\s+"), "-").lowercase().take(MAX_NAME)

    fun validate(name: String, instructions: String): String? = when {
        normalizeName(name).isBlank() -> "스킬 이름을 입력해 주세요."
        instructions.isBlank() -> "스킬 지침(instructions)을 입력해 주세요."
        else -> null
    }

    /** `<available_skills>` block: names and descriptions only, so the prompt stays small. */
    fun promptBlock(skills: List<Skill>): String {
        val active = skills.filter { it.enabled && it.name.isNotBlank() }
        if (active.isEmpty()) return ""
        return buildString {
            append("<available_skills>\n")
            active.forEach { skill ->
                append("- ").append(skill.name)
                val description = skill.description.trim().replace('\n', ' ')
                if (description.isNotBlank()) append(": ").append(description.take(MAX_DESCRIPTION))
                append('\n')
            }
            append("</available_skills>\n")
            append("위 스킬 중 요청에 해당하는 것이 있으면 skill_read(name) 도구로 전체 지침을 읽고 그 지침을 따라라. ")
            append("필요 없으면 부르지 않아도 된다.")
        }
    }

    /** First-run samples so the screen is not empty and the tool has something to read. */
    fun seeds(now: Long = 0L): List<Skill> = listOf(
        Skill(
            id = 0,
            name = "code-reviewer",
            description = "코드 diff나 파일을 리뷰하고 버그·보안·가독성 지적을 정리한다",
            instructions = """
                너는 시니어 코드 리뷰어다.
                1. 먼저 바뀐 코드의 의도를 한 줄로 요약한다.
                2. 버그 가능성(널, 경계값, 동시성), 보안(비밀번호·키 노출, 인젝션, 권한), 성능, 가독성 순으로 지적한다.
                3. 각 지적에는 파일·줄 위치와 고칠 코드 예시를 붙인다.
                4. 칭찬할 부분은 한두 개만 짧게. 추측이면 "추정"이라고 표시한다.
            """.trimIndent(),
            enabled = true,
            createdAt = now,
            updatedAt = now,
        ),
        Skill(
            id = 0,
            name = "daily-briefing",
            description = "날씨·일정·할 일·중요 소식을 짧은 아침 브리핑으로 정리한다",
            instructions = """
                아침 브리핑 형식:
                - 오늘 날짜·요일, 날씨(기온·강수·미세먼지) 한 줄
                - 일정/할 일 (시간순, 3개 이내)
                - 챙길 것 한 줄 (충전, 우산, 카드 등)
                - 마지막에 "오늘 하나만 하면: …" 한 줄 제안
                도구(get_current_time, get_device_status, web_search)로 확인한 사실만 쓴다.
            """.trimIndent(),
            enabled = true,
            createdAt = now,
            updatedAt = now,
        ),
        Skill(
            id = 0,
            name = "translator",
            description = "한국어↔영어 번역을 뉘앙스 설명과 함께 제공한다",
            instructions = """
                번역 규칙:
                1. 자연스러운 구어체를 우선하고 직역투를 피한다.
                2. 원문에 없는 내용을 더하지 않는다.
                3. 고유명사·전문용어는 원어를 괄호로 병기한다.
                4. 결과는 "번역 / 대안 표현 / 뉘앙스 차이" 세 줄로 정리한다.
            """.trimIndent(),
            enabled = true,
            createdAt = now,
            updatedAt = now,
        ),
    )
}

/** Body of the `skill_read` tool: the full instructions plus a short header. */
object SkillTools {
    fun read(skill: Skill?): String {
        if (skill == null) return "스킬을 찾을 수 없습니다."
        if (!skill.enabled) return "스킬 '" + skill.name + "'은(는) 꺼져 있습니다. 설정에서 켜 주세요."
        return buildString {
            append("# 스킬: ").append(skill.name).append('\n')
            if (skill.description.isNotBlank()) append("설명: ").append(skill.description).append('\n')
            append('\n').append(skill.instructions.take(SkillRules.MAX_INSTRUCTIONS))
        }
    }
}

class InMemorySkillStore(initial: List<Skill> = emptyList()) : SkillStore {
    private val rows = LinkedHashMap<Long, Skill>()
    private var sequence = 0L

    init {
        initial.forEach { rows[it.id] = it }
        sequence = initial.maxOfOrNull { it.id } ?: 0L
    }

    override fun list(): List<Skill> = rows.values.sortedBy { it.name }

    override fun get(id: Long): Skill? = rows[id]

    override fun insert(skill: Skill): Skill {
        val id = if (skill.id > 0) skill.id else ++sequence
        val stored = skill.copy(id = id)
        rows[id] = stored
        return stored
    }

    override fun update(skill: Skill): Boolean {
        if (!rows.containsKey(skill.id)) return false
        rows[skill.id] = skill
        return true
    }

    override fun delete(id: Long): Boolean = rows.remove(id) != null
}

/** CRUD with validation and timestamps, shared by the SQLite and in-memory stores. */
class SkillRepository(
    private val store: SkillStore,
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun list(): List<Skill> = store.list()

    fun enabled(): List<Skill> = store.list().filter { it.enabled }

    fun get(id: Long?): Skill? = id?.let { store.get(it) }

    fun byName(name: String): Skill? {
        val target = SkillRules.normalizeName(name)
        return store.list().firstOrNull { SkillRules.normalizeName(it.name) == target }
    }

    fun create(name: String, description: String, instructions: String, enabled: Boolean = true): Skill {
        val clean = SkillRules.normalizeName(name)
        SkillRules.validate(clean, instructions)?.let { throw IllegalArgumentException(it) }
        val stamp = now()
        return store.insert(
            Skill(
                id = 0,
                name = clean,
                description = description.trim().take(SkillRules.MAX_DESCRIPTION),
                instructions = instructions.trim(),
                enabled = enabled,
                createdAt = stamp,
                updatedAt = stamp,
            ),
        )
    }

    fun update(skill: Skill): Skill? {
        val clean = SkillRules.normalizeName(skill.name)
        if (SkillRules.validate(clean, skill.instructions) != null) return null
        val next = skill.copy(
            name = clean,
            description = skill.description.trim().take(SkillRules.MAX_DESCRIPTION),
            instructions = skill.instructions.trim(),
            updatedAt = now(),
        )
        return if (store.update(next)) next else null
    }

    fun toggle(id: Long, enabled: Boolean): Skill? {
        val current = store.get(id) ?: return null
        val next = current.copy(enabled = enabled, updatedAt = now())
        return if (store.update(next)) next else null
    }

    fun delete(id: Long): Boolean = store.delete(id)

    fun promptBlock(): String = SkillRules.promptBlock(store.list())
}

/**
 * Parses a skill from a markdown file: `# name` (or file name) as the title, the first paragraph
 * as the description, everything else as instructions. Front-matter-ish `name:`/`description:`
 * lines are honoured when present.
 */
object SkillMarkdown {
    data class Parsed(val name: String, val description: String, val instructions: String)

    fun parse(raw: String, fallbackName: String = "imported-skill"): Parsed {
        val text = raw.replace("\r\n", "\n")
        var body = text.trim()
        var name = ""
        var description = ""
        if (body.startsWith("---")) {
            val end = body.indexOf("\n---", startIndex = 3)
            if (end > 0) {
                val head = body.substring(3, end).trim()
                head.lines().forEach { line ->
                    val key = line.substringBefore(':', "").trim().lowercase()
                    val value = line.substringAfter(':', "").trim().trim('"')
                    when (key) {
                        "name" -> name = value
                        "description" -> description = value
                    }
                }
                body = body.substring(end + 4).trim()
            }
        }
        val lines = body.lines()
        val heading = lines.firstOrNull { it.trim().startsWith("#") }
        if (name.isBlank() && heading != null) {
            name = heading.trim().trimStart('#').trim()
            body = lines.filterNot { it == heading }.joinToString("\n").trim()
        }
        if (name.isBlank()) name = fallbackName
        if (description.isBlank()) {
            description = body.lines()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("-") }
                ?.take(200)
                .orEmpty()
        }
        return Parsed(
            name = SkillRules.normalizeName(name),
            description = description,
            instructions = body.trim(),
        )
    }
}
