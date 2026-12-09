package kr.leejimin.localaiagent.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kr.leejimin.localaiagent.core.*

data class Conversation(
    val id: Long,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val messageCount: Int = 0,
    val projectId: Long? = null,
)

/**
 * SQLite storage: memories, conversations, messages, projects and skills.
 *
 * Schema version 3 adds the project workspace (`projects`, `conversations.project_id`), the
 * memory `enabled` switch and `skills`. All upgrades are additive so existing chat history and
 * memories survive.
 */
class MemoryDb(context: Context) : SQLiteOpenHelper(context, "local-ai-agent.db", null, VERSION), ProjectStore {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE memories (key TEXT PRIMARY KEY, content TEXT NOT NULL, category TEXT NOT NULL, " +
                "updated_at INTEGER NOT NULL, enabled INTEGER NOT NULL DEFAULT 1)",
        )
        db.execSQL(
            "CREATE TABLE conversations (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, " +
                "created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, project_id INTEGER)",
        )
        db.execSQL(
            "CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, conv_id INTEGER NOT NULL, role TEXT NOT NULL, " +
                "content TEXT NOT NULL, meta TEXT NOT NULL, created_at INTEGER NOT NULL)",
        )
        db.execSQL("CREATE INDEX idx_messages_conv ON messages(conv_id, id)")
        createProjectTables(db)
        seedSkills(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS reminders (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, " +
                        "message TEXT, trigger_at INTEGER NOT NULL)",
                )
            }
        }
        if (oldVersion < 3) {
            addColumnIfMissing(db, "memories", "enabled", "INTEGER NOT NULL DEFAULT 1")
            addColumnIfMissing(db, "conversations", "project_id", "INTEGER")
            createProjectTables(db)
            seedSkills(db)
        }
    }

    private fun addColumnIfMissing(db: SQLiteDatabase, table: String, column: String, definition: String) {
        val exists = runCatching {
            db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
                var found = false
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == column) found = true
                }
                found
            }
        }.getOrDefault(true)
        if (!exists) runCatching { db.execSQL("ALTER TABLE $table ADD COLUMN $column $definition") }
    }

    private fun createProjectTables(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS projects (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, " +
                "description TEXT NOT NULL DEFAULT '', custom_instructions TEXT NOT NULL DEFAULT '', " +
                "source_folder_uri_or_path TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS skills (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE, " +
                "description TEXT NOT NULL DEFAULT '', instructions TEXT NOT NULL DEFAULT '', " +
                "enabled INTEGER NOT NULL DEFAULT 1, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)",
        )
    }

    private fun seedSkills(db: SQLiteDatabase) {
        val count = runCatching {
            db.rawQuery("SELECT COUNT(*) FROM skills", null).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
        }.getOrDefault(0)
        if (count > 0) return
        val now = System.currentTimeMillis()
        SkillRules.seeds(now).forEach { skill -> runCatching { insertSkillRow(db, skill) } }
    }

    // ---------------------------------------------------------------- memories

    @Synchronized
    fun saveMemory(key: String, content: String, category: String, enabled: Boolean = true): MemoryEntry {
        val now = System.currentTimeMillis()
        val cleanCategory = category.ifBlank { "memo" }
        val values = ContentValues().apply {
            put("key", key)
            put("content", content)
            put("category", cleanCategory)
            put("updated_at", now)
            put("enabled", if (enabled) 1 else 0)
        }
        writableDatabase.insertWithOnConflict("memories", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        return MemoryEntry(key, content, cleanCategory, now, enabled)
    }

    @Synchronized
    fun memories(limit: Int = 200): List<MemoryEntry> {
        val out = ArrayList<MemoryEntry>()
        readableDatabase.rawQuery(
            "SELECT key, content, category, updated_at, enabled FROM memories ORDER BY updated_at DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out.add(MemoryEntry(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getLong(3), cursor.getInt(4) != 0))
            }
        }
        return out
    }

    @Synchronized
    fun memory(key: String): MemoryEntry? = memories(1000).firstOrNull { it.key == key }

    @Synchronized
    fun searchMemories(query: String, limit: Int = 20): List<MemoryEntry> {
        val terms = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (terms.isEmpty()) return memories(limit)
        val where = terms.joinToString(" AND ") { "(key LIKE ? OR content LIKE ? OR category LIKE ?)" }
        val args = ArrayList<String>()
        terms.forEach { term ->
            val like = "%$term%"
            args.add(like); args.add(like); args.add(like)
        }
        args.add(limit.toString())
        // LIKE on Korean text works without tokenisation, unlike FTS4's default tokenizer.
        val out = ArrayList<MemoryEntry>()
        readableDatabase.rawQuery(
            "SELECT key, content, category, updated_at, enabled FROM memories WHERE $where ORDER BY updated_at DESC LIMIT ?",
            args.toTypedArray(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out.add(MemoryEntry(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getLong(3), cursor.getInt(4) != 0))
            }
        }
        return out
    }

    @Synchronized
    fun setMemoryEnabled(key: String, enabled: Boolean): Boolean =
        writableDatabase.update(
            "memories",
            ContentValues().apply {
                put("enabled", if (enabled) 1 else 0)
                put("updated_at", System.currentTimeMillis())
            },
            "key = ?",
            arrayOf(key),
        ) > 0

    @Synchronized
    fun deleteMemory(key: String): Boolean =
        writableDatabase.delete("memories", "key = ?", arrayOf(key)) > 0

    // ---------------------------------------------------------------- conversations

    @Synchronized
    fun conversations(): List<Conversation> {
        val out = ArrayList<Conversation>()
        readableDatabase.rawQuery(
            "SELECT c.id, c.title, c.created_at, c.updated_at, (SELECT COUNT(*) FROM messages m WHERE m.conv_id = c.id), c.project_id " +
                "FROM conversations c ORDER BY c.updated_at DESC",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val projectId = if (cursor.isNull(5)) null else cursor.getLong(5)
                out.add(Conversation(cursor.getLong(0), cursor.getString(1), cursor.getLong(2), cursor.getLong(3), cursor.getInt(4), projectId))
            }
        }
        return out
    }

    @Synchronized
    fun createConversation(title: String, projectId: Long? = null): Conversation {
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("title", title.ifBlank { "새 대화" })
            put("created_at", now)
            put("updated_at", now)
            if (projectId != null) put("project_id", projectId) else putNull("project_id")
        }
        val id = writableDatabase.insert("conversations", null, values)
        return Conversation(id, title.ifBlank { "새 대화" }, now, now, 0, projectId)
    }

    @Synchronized
    fun setConversationProject(conversationId: Long, projectId: Long?) {
        writableDatabase.update(
            "conversations",
            ContentValues().apply {
                if (projectId != null) put("project_id", projectId) else putNull("project_id")
                put("updated_at", System.currentTimeMillis())
            },
            "id = ?",
            arrayOf(conversationId.toString()),
        )
    }

    @Synchronized
    fun renameConversation(id: Long, title: String) {
        writableDatabase.update(
            "conversations",
            ContentValues().apply { put("title", title.take(80)); put("updated_at", System.currentTimeMillis()) },
            "id = ?",
            arrayOf(id.toString()),
        )
    }

    @Synchronized
    fun deleteConversation(id: Long) {
        writableDatabase.delete("messages", "conv_id = ?", arrayOf(id.toString()))
        writableDatabase.delete("conversations", "id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun clearMessages(id: Long) {
        writableDatabase.delete("messages", "conv_id = ?", arrayOf(id.toString()))
    }

    @Synchronized
    fun messages(conversationId: Long): List<ChatMessage> {
        val out = ArrayList<ChatMessage>()
        readableDatabase.rawQuery(
            "SELECT role, content, meta FROM messages WHERE conv_id = ? ORDER BY id",
            arrayOf(conversationId.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val role = Role.fromWire(cursor.getString(0)) ?: Role.USER
                out.add(fromMeta(role, cursor.getString(1), cursor.getString(2)))
            }
        }
        return out
    }

    @Synchronized
    fun appendMessage(conversationId: Long, message: ChatMessage): Long {
        val id = writableDatabase.insert(
            "messages",
            null,
            ContentValues().apply {
                put("conv_id", conversationId)
                put("role", message.role.wire)
                put("content", message.content)
                put("meta", toMeta(message).stringify())
                put("created_at", System.currentTimeMillis())
            },
        )
        writableDatabase.update(
            "conversations",
            ContentValues().apply { put("updated_at", System.currentTimeMillis()) },
            "id = ?",
            arrayOf(conversationId.toString()),
        )
        return id
    }

    private fun toMeta(message: ChatMessage): Json {
        val fields = LinkedHashMap<String, Json>()
        message.model?.let { fields["model"] = Json.of(it) }
        message.provider?.let { fields["provider"] = Json.of(it) }
        if (message.elapsedMs > 0) fields["elapsed"] = Json.of(message.elapsedMs)
        if (message.failed) fields["failed"] = Json.of(true)
        if (message.attachments.isNotEmpty()) fields["attachments"] = Attachments.toJson(message.attachments)
        if (message.tools.isNotEmpty()) {
            fields["tools"] = Json.arr(
                message.tools.map { t ->
                    Json.obj(
                        "id" to Json.of(t.id),
                        "name" to Json.of(t.name),
                        "args" to Json.of(t.argumentsJson),
                        "result" to Json.of(t.result),
                        "ok" to Json.of(t.ok),
                        "elapsed" to Json.of(t.elapsedMs),
                    )
                },
            )
        }
        if (message.toolCalls.isNotEmpty()) {
            fields["toolCalls"] = Json.arr(message.toolCalls.map(OpenAi::toolCallJson))
        }
        return Json.obj(fields)
    }

    private fun fromMeta(role: Role, content: String, raw: String): ChatMessage {
        val meta = Json.parseLenient(raw) ?: Json.obj()
        val tools = meta["tools"]?.asArray()?.map { t ->
            ToolInvocation(
                id = t["id"]?.asString() ?: "",
                name = t["name"]?.asString() ?: "tool",
                argumentsJson = t["args"]?.asString() ?: "{}",
                result = t["result"]?.asString() ?: "",
                ok = t["ok"]?.asBool() ?: true,
                elapsedMs = t["elapsed"]?.asLong() ?: 0,
            )
        }.orEmpty()
        val calls = meta["toolCalls"]?.asArray()?.mapNotNull(OpenAi::parseToolCall).orEmpty()
        return ChatMessage(
            role = role,
            content = content,
            toolCalls = calls,
            attachments = Attachments.fromJson(meta["attachments"]),
            model = meta["model"]?.asString(),
            provider = meta["provider"]?.asString(),
            elapsedMs = meta["elapsed"]?.asLong() ?: 0,
            tools = tools,
            failed = meta["failed"]?.asBool() ?: false,
        )
    }

    // ---------------------------------------------------------------- projects (ProjectStore)

    @Synchronized
    override fun list(): List<Project> {
        val out = ArrayList<Project>()
        readableDatabase.rawQuery(
            "SELECT id, name, description, custom_instructions, source_folder_uri_or_path, created_at, updated_at " +
                "FROM projects ORDER BY updated_at DESC",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out.add(
                    Project(
                        id = cursor.getLong(0),
                        name = cursor.getString(1),
                        description = cursor.getString(2),
                        customInstructions = cursor.getString(3),
                        sourceFolder = cursor.getString(4),
                        createdAt = cursor.getLong(5),
                        updatedAt = cursor.getLong(6),
                    ),
                )
            }
        }
        return out
    }

    @Synchronized
    override fun get(id: Long): Project? = list().firstOrNull { it.id == id }

    @Synchronized
    override fun insert(project: Project): Project {
        val values = ContentValues().apply {
            put("name", project.name)
            put("description", project.description)
            put("custom_instructions", project.customInstructions)
            put("source_folder_uri_or_path", project.sourceFolder)
            put("created_at", project.createdAt)
            put("updated_at", project.updatedAt)
        }
        val id = if (project.id > 0) {
            writableDatabase.insertWithOnConflict("projects", null, values.apply { put("id", project.id) }, SQLiteDatabase.CONFLICT_REPLACE)
        } else {
            writableDatabase.insert("projects", null, values)
        }
        return project.copy(id = id)
    }

    @Synchronized
    override fun update(project: Project): Boolean =
        writableDatabase.update(
            "projects",
            ContentValues().apply {
                put("name", project.name)
                put("description", project.description)
                put("custom_instructions", project.customInstructions)
                put("source_folder_uri_or_path", project.sourceFolder)
                put("updated_at", project.updatedAt)
            },
            "id = ?",
            arrayOf(project.id.toString()),
        ) > 0

    /** Deleting a project keeps its conversations but detaches them. */
    @Synchronized
    override fun delete(id: Long): Boolean {
        writableDatabase.update(
            "conversations",
            ContentValues().apply { putNull("project_id") },
            "project_id = ?",
            arrayOf(id.toString()),
        )
        return writableDatabase.delete("projects", "id = ?", arrayOf(id.toString())) > 0
    }

    // ---------------------------------------------------------------- skills (SkillStore)

    @Synchronized
    fun skills(): List<Skill> {
        val out = ArrayList<Skill>()
        readableDatabase.rawQuery(
            "SELECT id, name, description, instructions, enabled, created_at, updated_at FROM skills ORDER BY name",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out.add(
                    Skill(
                        id = cursor.getLong(0),
                        name = cursor.getString(1),
                        description = cursor.getString(2),
                        instructions = cursor.getString(3),
                        enabled = cursor.getInt(4) != 0,
                        createdAt = cursor.getLong(5),
                        updatedAt = cursor.getLong(6),
                    ),
                )
            }
        }
        return out
    }

    @Synchronized
    fun skill(id: Long): Skill? = skills().firstOrNull { it.id == id }

    @Synchronized
    fun insertSkill(skill: Skill): Skill {
        val id = insertSkillRow(writableDatabase, skill)
        return skill.copy(id = id)
    }

    private fun insertSkillRow(db: SQLiteDatabase, skill: Skill): Long = db.insertWithOnConflict(
        "skills",
        null,
        ContentValues().apply {
            if (skill.id > 0) put("id", skill.id)
            put("name", skill.name)
            put("description", skill.description)
            put("instructions", skill.instructions)
            put("enabled", if (skill.enabled) 1 else 0)
            put("created_at", skill.createdAt)
            put("updated_at", skill.updatedAt)
        },
        SQLiteDatabase.CONFLICT_REPLACE,
    )

    @Synchronized
    fun updateSkill(skill: Skill): Boolean =
        writableDatabase.update(
            "skills",
            ContentValues().apply {
                put("name", skill.name)
                put("description", skill.description)
                put("instructions", skill.instructions)
                put("enabled", if (skill.enabled) 1 else 0)
                put("updated_at", skill.updatedAt)
            },
            "id = ?",
            arrayOf(skill.id.toString()),
        ) > 0

    @Synchronized
    fun deleteSkill(id: Long): Boolean =
        writableDatabase.delete("skills", "id = ?", arrayOf(id.toString())) > 0

    companion object {
        const val VERSION = 3
    }
}

/** Adapts the memory database's skill rows to [SkillStore]. */
class SqliteSkillStore(private val db: MemoryDb) : SkillStore {
    override fun list(): List<Skill> = db.skills()
    override fun get(id: Long): Skill? = db.skill(id)
    override fun insert(skill: Skill): Skill = db.insertSkill(skill)
    override fun update(skill: Skill): Boolean = db.updateSkill(skill)
    override fun delete(id: Long): Boolean = db.deleteSkill(id)
}
