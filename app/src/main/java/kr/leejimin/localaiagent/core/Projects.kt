package kr.leejimin.localaiagent.core

/**
 * Projects: a named workspace with its own custom instructions and source folder. A conversation
 * can belong to one project; its instructions are merged into the system prompt and the
 * `project_*` tools read and write inside that project's folder.
 *
 * The model, validation, instruction merging and the store contract live here so they are tested
 * on the JVM. `data/MemoryDb` supplies the SQLite rows and `tools/ProjectFiles` the SAF/File
 * backends for the folders.
 */
data class Project(
    val id: Long,
    val name: String,
    val description: String = "",
    val customInstructions: String = "",
    /** SAF tree uri (content://…) or `internal:<relative>`; blank means the app folder. */
    val sourceFolder: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    val hasCustomFolder: Boolean get() = sourceFolder.startsWith("content://")
    val folderLabel: String
        get() = when {
            sourceFolder.isBlank() -> "앱 기본 폴더"
            hasCustomFolder -> "선택한 폴더"
            else -> sourceFolder.removePrefix("internal:")
        }
}

data class ProjectFileEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long = 0L,
    val modifiedAt: Long = 0L,
)

/** Read/write access to one project's folder (app-internal folder or a SAF tree). */
interface ProjectFileSystem {
    fun list(path: String = "", limit: Int = 200): List<ProjectFileEntry>
    fun read(path: String, maxChars: Int = 12_000): String
    fun write(path: String, content: String): String
    fun search(query: String, path: String = "", maxHits: Int = 30): List<String>
}

/** Filesystem-like CRUD used by [ProjectRepository]; SQLite or memory in practice. */
interface ProjectStore {
    fun list(): List<Project>
    fun get(id: Long): Project?
    fun insert(project: Project): Project
    fun update(project: Project): Boolean
    fun delete(id: Long): Boolean
}

object ProjectRules {
    const val MAX_NAME = 80
    const val MAX_INSTRUCTIONS = 8_000

    fun normalizeName(raw: String): String = raw.trim().replace(Regex("\\s+"), " ").take(MAX_NAME)

    /** Null when the project is acceptable, otherwise a message for the UI. */
    fun validate(name: String): String? = when {
        name.isBlank() -> "프로젝트 이름을 입력해 주세요."
        name.trim().length > MAX_NAME -> "이름은 ${MAX_NAME}자까지 가능해요."
        else -> null
    }

    /** The system-prompt block a project contributes (empty for no project). */
    fun instructionsBlock(project: Project?): String {
        if (project == null) return ""
        val builder = StringBuilder()
        builder.append("[프로젝트] ").append(project.name)
        if (project.description.isNotBlank()) builder.append(" — ").append(project.description.trim())
        if (project.customInstructions.isNotBlank()) {
            builder.append("\n이 프로젝트의 사용자 지정 지침:\n").append(project.customInstructions.trim())
        }
        builder.append("\n이 프로젝트의 소스 폴더: ").append(project.folderLabel)
        if (project.customInstructions.isNotBlank() || project.description.isNotBlank()) {
            builder.append("\n프로젝트 파일은 project_list_files / project_read_file / project_write_file / project_search_text 도구로 다뤄라.")
        }
        return builder.toString()
    }

    /** Combines the base persona with the project block, base first. */
    fun mergePersona(persona: String, project: Project?): String {
        val block = instructionsBlock(project)
        return if (block.isBlank()) persona else persona.trim().ifBlank { PromptBuilder.DEFAULT_PERSONA } + "\n\n" + block
    }
}

/**
 * CRUD with the rules applied (trimmed name, timestamps, validation). Both the SQLite store and
 * the in-memory store go through it, so their behaviour is identical.
 */
class ProjectRepository(
    private val store: ProjectStore,
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun list(): List<Project> = store.list()

    fun get(id: Long?): Project? = id?.let { store.get(it) }

    fun create(
        name: String,
        description: String = "",
        instructions: String = "",
        sourceFolder: String = "",
    ): Project {
        val clean = ProjectRules.normalizeName(name)
        ProjectRules.validate(clean)?.let { throw IllegalArgumentException(it) }
        val stamp = now()
        val project = Project(
            id = 0,
            name = clean,
            description = description.trim(),
            customInstructions = instructions.trim().take(ProjectRules.MAX_INSTRUCTIONS),
            sourceFolder = sourceFolder.trim(),
            createdAt = stamp,
            updatedAt = stamp,
        )
        return store.insert(project)
    }

    fun update(project: Project): Project? {
        val clean = ProjectRules.normalizeName(project.name)
        if (ProjectRules.validate(clean) != null) return null
        val next = project.copy(
            name = clean,
            description = project.description.trim(),
            customInstructions = project.customInstructions.trim().take(ProjectRules.MAX_INSTRUCTIONS),
            sourceFolder = project.sourceFolder.trim(),
            updatedAt = now(),
        )
        return if (store.update(next)) next else null
    }

    fun delete(id: Long): Boolean = store.delete(id)

    fun instructions(project: Project?): String = ProjectRules.instructionsBlock(project)
}

/** Memory-backed store: used by unit tests and as a fallback when SQLite is unavailable. */
class InMemoryProjectStore(initial: List<Project> = emptyList()) : ProjectStore {
    private val rows = LinkedHashMap<Long, Project>()
    private var sequence = 0L

    init {
        initial.forEach { rows[it.id] = it }
        sequence = initial.maxOfOrNull { it.id } ?: 0L
    }

    override fun list(): List<Project> = rows.values.sortedByDescending { it.updatedAt }

    override fun get(id: Long): Project? = rows[id]

    override fun insert(project: Project): Project {
        val id = if (project.id > 0) project.id else ++sequence
        val stored = project.copy(id = id, createdAt = if (project.createdAt > 0) project.createdAt else id)
        rows[id] = stored
        return stored
    }

    override fun update(project: Project): Boolean {
        if (!rows.containsKey(project.id)) return false
        rows[project.id] = project
        return true
    }

    override fun delete(id: Long): Boolean = rows.remove(id) != null
}

/** Relative-path handling shared by the folder backends; rejects escapes and absolute paths. */
object RelativePaths {
    fun normalize(raw: String): String? {
        var value = raw.trim().replace('\\', '/')
        if (value.startsWith("/")) value = value.trimStart('/')
        if (value.isEmpty()) return ""
        val parts = ArrayList<String>()
        for (segment in value.split('/')) {
            when {
                segment.isEmpty() || segment == "." -> Unit
                segment == ".." -> return null
                segment.contains('\u0000') -> return null
                else -> parts.add(segment)
            }
        }
        val joined = parts.joinToString("/")
        return joined.take(240)
    }

    fun join(base: String, child: String): String {
        val left = base.trim('/')
        val right = child.trim('/')
        return when {
            left.isEmpty() -> right
            right.isEmpty() -> left
            else -> "$left/$right"
        }
    }

    fun parent(path: String): String = path.substringBeforeLast('/', "")

    fun fileName(path: String): String = path.substringAfterLast('/')
}
