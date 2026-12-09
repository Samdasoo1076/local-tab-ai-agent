package kr.leejimin.localaiagent.tools

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kr.leejimin.localaiagent.core.Attachments
import kr.leejimin.localaiagent.core.Project
import kr.leejimin.localaiagent.core.ProjectFileEntry
import kr.leejimin.localaiagent.core.ProjectFileSystem
import kr.leejimin.localaiagent.core.RelativePaths
import java.io.File

/** Backend selection for a project's folder: app-internal by default, SAF when the user picked one. */
object ProjectFiles {
    fun forProject(context: Context, project: Project): ProjectFileSystem =
        if (project.hasCustomFolder) {
            SafProjectFiles(context, Uri.parse(project.sourceFolder), project.id)
        } else {
            InternalProjectFiles(projectRoot(context, project))
        }

    fun projectRoot(context: Context, project: Project): File =
        File(File(context.filesDir, "projects"), "project-" + project.id).apply { mkdirs() }
}

/** App-internal project folder (`filesDir/projects/project-<id>`). */
class InternalProjectFiles(private val root: File) : ProjectFileSystem {

    override fun list(path: String, limit: Int): List<ProjectFileEntry> {
        val relative = RelativePaths.normalize(path) ?: return emptyList()
        val directory = File(root, relative)
        if (!directory.isDirectory) return emptyList()
        return directory.listFiles().orEmpty()
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            .take(limit)
            .map { file ->
                ProjectFileEntry(
                    name = file.name,
                    path = RelativePaths.join(relative, file.name),
                    isDirectory = file.isDirectory,
                    size = if (file.isFile) file.length() else 0L,
                    modifiedAt = file.lastModified(),
                )
            }
    }

    override fun read(path: String, maxChars: Int): String {
        val relative = RelativePaths.normalize(path) ?: return "경로 오류: 상위 폴더로 나갈 수 없습니다."
        val file = File(root, relative)
        if (!file.isFile) return "파일이 없습니다: $relative"
        if (!Attachments.isTextFile(file.name)) return "텍스트 파일만 읽을 수 있습니다: ${file.name}"
        return file.readText().take(maxChars)
    }

    override fun write(path: String, content: String): String {
        val relative = RelativePaths.normalize(path) ?: return "경로 오류: 상위 폴더로 나갈 수 없습니다."
        if (relative.isBlank()) return "파일 이름이 필요합니다."
        val file = File(root, relative)
        file.parentFile?.mkdirs()
        file.writeText(content)
        return "저장됨: $relative (${content.length}자)"
    }

    override fun search(query: String, path: String, maxHits: Int): List<String> {
        val relative = RelativePaths.normalize(path) ?: return emptyList()
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val hits = ArrayList<String>()
        val base = File(root, relative)
        base.walkTopDown().maxDepth(6).filter { it.isFile && Attachments.isTextFile(it.name) }.forEach { file ->
            if (hits.size >= maxHits) return@forEach
            runCatching {
                file.forEachLine { line ->
                    if (hits.size < maxHits && line.contains(needle, ignoreCase = true)) {
                        val rel = file.relativeTo(root).path.replace('\\', '/')
                        hits.add("$rel: ${line.trim().take(180)}")
                    }
                }
            }
        }
        return hits
    }
}

/**
 * SAF tree backend (`ACTION_OPEN_DOCUMENT_TREE`). Uses DocumentsContract directly so the APK needs
 * no extra dependency; the persisted tree uri grant is what keeps access across restarts.
 */
class SafProjectFiles(
    private val context: Context,
    private val treeUri: Uri,
    private val projectId: Long,
) : ProjectFileSystem {

    private val resolver get() = context.contentResolver

    private fun rootDocId(): String? = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()

    private fun childrenOf(documentId: String): List<Triple<String, String, String>> {
        val output = ArrayList<Triple<String, String, String>>()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        runCatching {
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                ),
                null, null, null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    output.add(Triple(cursor.getString(0), cursor.getString(1), cursor.getString(2)))
                }
            }
        }
        return output
    }

    private fun resolve(documentId: String, segments: List<String>, createFolders: Boolean = false): String? {
        var current = documentId
        for (segment in segments) {
            val child = childrenOf(current).firstOrNull { it.second == segment }
            current = when {
                child != null -> child.first
                createFolders -> {
                    val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, current)
                    val created = runCatching {
                        DocumentsContract.createDocument(resolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, segment)
                    }.getOrNull() ?: return null
                    DocumentsContract.getDocumentId(created)
                }
                else -> return null
            }
        }
        return current
    }

    private fun documentUri(documentId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)

    override fun list(path: String, limit: Int): List<ProjectFileEntry> {
        val relative = RelativePaths.normalize(path) ?: return emptyList()
        val root = rootDocId() ?: return emptyList()
        val dirId = if (relative.isBlank()) root else resolve(root, relative.split('/')) ?: return emptyList()
        return childrenOf(dirId).take(limit).map { (id, name, mime) ->
            val uri = documentUri(id)
            var size = 0L
            var modified = 0L
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            if (!cursor.isNull(0)) size = cursor.getLong(0)
                            if (!cursor.isNull(1)) modified = cursor.getLong(1)
                        }
                    }
            }
            ProjectFileEntry(
                name = name,
                path = RelativePaths.join(relative, name),
                isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                size = size,
                modifiedAt = modified,
            )
        }
    }

    override fun read(path: String, maxChars: Int): String {
        val relative = RelativePaths.normalize(path) ?: return "경로 오류: 상위 폴더로 나갈 수 없습니다."
        if (relative.isBlank()) return "파일 이름이 필요합니다."
        val root = rootDocId() ?: return "폴더 접근 권한이 없습니다. 프로젝트에서 폴더를 다시 선택해 주세요."
        val docId = resolve(root, relative.split('/')) ?: return "파일이 없습니다: $relative"
        if (!Attachments.isTextFile(RelativePaths.fileName(relative))) {
            return "텍스트 파일만 읽을 수 있습니다: ${RelativePaths.fileName(relative)}"
        }
        return runCatching {
            resolver.openInputStream(documentUri(docId))?.bufferedReader()?.use { it.readText().take(maxChars) }
                ?: "파일을 열 수 없습니다: $relative"
        }.getOrElse { "읽기 실패: " + (it.message ?: "오류") }
    }

    override fun write(path: String, content: String): String {
        val relative = RelativePaths.normalize(path) ?: return "경로 오류: 상위 폴더로 나갈 수 없습니다."
        if (relative.isBlank()) return "파일 이름이 필요합니다."
        val root = rootDocId() ?: return "폴더 접근 권한이 없습니다. 프로젝트에서 폴더를 다시 선택해 주세요."
        val segments = relative.split('/')
        val parent = if (segments.size == 1) root else resolve(root, segments.dropLast(1), createFolders = true)
            ?: return "상위 폴더를 만들 수 없습니다."
        val name = segments.last()
        val existing = childrenOf(parent).firstOrNull { it.second == name }
        val docId = existing?.first ?: run {
            val parentUri = documentUri(parent)
            val created = runCatching {
                DocumentsContract.createDocument(resolver, parentUri, "text/plain", name)
            }.getOrNull() ?: return "파일을 만들 수 없습니다: $relative"
            DocumentsContract.getDocumentId(created)
        }
        return runCatching {
            resolver.openOutputStream(documentUri(docId), "wt")?.use { it.write(content.toByteArray()) }
            "저장됨: $relative (${content.length}자)"
        }.getOrElse { "쓰기 실패: " + (it.message ?: "오류") }
    }

    override fun search(query: String, path: String, maxHits: Int): List<String> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val root = rootDocId() ?: return emptyList()
        val startPath = RelativePaths.normalize(path) ?: return emptyList()
        val startId = if (startPath.isBlank()) root else resolve(root, startPath.split('/')) ?: return emptyList()
        val hits = ArrayList<String>()
        val queue = ArrayDeque<Pair<String, String>>()
        queue.add(startId to startPath)
        var visited = 0
        while (queue.isNotEmpty() && hits.size < maxHits && visited < 500) {
            val (docId, relative) = queue.removeFirst()
            visited++
            for ((id, name, mime) in childrenOf(docId)) {
                val childPath = RelativePaths.join(relative, name)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (childPath.count { it == '/' } < 4) queue.add(id to childPath)
                    continue
                }
                if (!Attachments.isTextFile(name)) continue
                val text = runCatching {
                    resolver.openInputStream(documentUri(id))?.bufferedReader()?.use { reader ->
                        val builder = StringBuilder()
                        while (builder.length < 200_000) {
                            val line = reader.readLine() ?: break
                            builder.append(line).append('\n')
                        }
                        builder.toString()
                    }.orEmpty()
                }.getOrDefault("")
                if (text.isBlank()) continue
                text.lineSequence().forEach { line ->
                    if (hits.size < maxHits && line.contains(needle, ignoreCase = true)) {
                        hits.add("$childPath: ${line.trim().take(180)}")
                    }
                }
            }
        }
        return hits
    }
}
