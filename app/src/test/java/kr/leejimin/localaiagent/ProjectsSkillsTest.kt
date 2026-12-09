package kr.leejimin.localaiagent

import kr.leejimin.localaiagent.core.*
import org.junit.Assert.*
import org.junit.Test

/** Projects: CRUD contract, validation, folder labels and prompt merging. */
class ProjectCoreTest {

    private fun freshRepository() = ProjectRepository(InMemoryProjectStore(), now = { 1_000L })

    @Test
    fun projectCrudThroughRepository() {
        val repository = freshRepository()
        val created = repository.create(
            name = "  dasoo split  ",
            description = "키보드 PCB",
            instructions = "KiCad 규칙을 지켜라",
            sourceFolder = "content://com.android.externalstorage.documents/tree/primary%3ADownload",
        )
        assertEquals("dasoo split", created.name)
        assertEquals(1_000L, created.createdAt)
        assertTrue(created.id > 0)
        assertTrue(created.hasCustomFolder)

        assertEquals(1, repository.list().size)
        assertEquals(created, repository.get(created.id))

        val updated = repository.update(created.copy(name = "dasoo split v2", customInstructions = "새 지침"))
        assertNotNull(updated)
        assertEquals("dasoo split v2", updated!!.name)
        assertEquals("새 지침", updated.customInstructions)
        assertEquals("dasoo split v2", repository.get(created.id)?.name)

        assertTrue(repository.delete(created.id))
        assertNull(repository.get(created.id))
        assertTrue(repository.list().isEmpty())
        assertFalse(repository.delete(created.id))
    }

    @Test
    fun blankNameIsRejected() {
        val repository = freshRepository()
        assertThrows(IllegalArgumentException::class.java) { repository.create(name = "   ") }
        assertNotNull(ProjectRules.validate(""))
        assertNull(ProjectRules.validate("정상 이름"))
    }

    @Test
    fun defaultFolderLabelAndPaths() {
        val repository = freshRepository()
        val project = repository.create(name = "app only")
        assertEquals("앱 기본 폴더", project.folderLabel)
        assertFalse(project.hasCustomFolder)
        val internal = repository.create(name = "internal", sourceFolder = "internal:shared")
        assertEquals("shared", internal.folderLabel)
    }

    @Test
    fun projectInstructionsAreMergedIntoTheSystemPrompt() {
        val project = Project(
            id = 7,
            name = "탭 에이전트",
            description = "안드로이드 앱",
            customInstructions = "항상 Kotlin 코드로 답한다",
            sourceFolder = "content://tree/x",
        )
        val prompt = PromptBuilder.build(
            persona = "너는 비서다",
            memories = emptyList(),
            project = project,
        )
        assertTrue(prompt.startsWith("너는 비서다"))
        assertTrue(prompt.contains("[프로젝트] 탭 에이전트"))
        assertTrue(prompt.contains("항상 Kotlin 코드로 답한다"))
        assertTrue(prompt.contains("project_read_file"))
        // Without a project the persona is not extended by a project block.
        val plain = PromptBuilder.build(persona = "너는 비서다")
        assertTrue(plain.startsWith("너는 비서다"))
        assertFalse(plain.contains("[프로젝트]"))
    }

    @Test
    fun relativePathsRejectEscapes() {
        assertEquals("docs/a.md", RelativePaths.normalize("/docs/a.md"))
        assertEquals("a/b", RelativePaths.normalize("a//b"))
        assertNull(RelativePaths.normalize("../secret"))
        assertNull(RelativePaths.normalize("a/../../etc"))
        assertEquals("b/c", RelativePaths.join("b", "c"))
        assertEquals("c", RelativePaths.fileName("b/c"))
    }
}

/** Memory: the enabled switch decides prompt injection. */
class MemoryPromptTest {

    @Test
    fun disabledMemoriesAreNotInjected() {
        val memories = listOf(
            MemoryEntry("car", "모닝 디럭스", "car", 1L, enabled = true),
            MemoryEntry("secret", "이건 넣으면 안 됨", "memo", 2L, enabled = false),
        )
        val prompt = PromptBuilder.build(memories = memories)
        assertTrue(prompt.contains("모닝 디럭스"))
        assertFalse(prompt.contains("이건 넣으면 안 됨"))

        val summary = PromptBuilder.memorySummary(memories)
        assertTrue(summary.contains("car"))
        assertFalse(summary.contains("secret"))
    }

    @Test
    fun memoryEntryKeepsEnabledFlag() {
        assertEquals(true, MemoryEntry("a", "b").enabled)
        assertEquals(false, MemoryEntry("a", "b", enabled = false).enabled)
    }
}

/** Multimodal messages: image parts and inlined text files. */
class MultimodalMessageTest {

    private fun userMessage(vararg attachments: Attachment) =
        ChatMessage(Role.USER, "이 사진 뭐야?", attachments = attachments.toList())

    @Test
    fun imageBecomesImageUrlPart() {
        val image = Attachments.image("image/png", "shot.png", "QUJD", 1234)
        val json = OpenAi.messageJson(userMessage(image))
        val content = json["content"]!!
        assertTrue(content is Json.Arr)
        val parts = content.asArray()
        assertEquals(2, parts.size)
        assertEquals("text", parts[0]["type"]!!.asString())
        assertEquals("이 사진 뭐야?", parts[0]["text"]!!.asString())
        assertEquals("image_url", parts[1]["type"]!!.asString())
        assertEquals("data:image/png;base64,QUJD", parts[1]["image_url"]!!["url"]!!.asString())
    }

    @Test
    fun textFileIsInlinedAsTextPart() {
        val file = Attachments.file("main.kt", "fun main() {}", 12)
        val json = OpenAi.messageJson(userMessage(file))
        val parts = json["content"]!!.asArray()
        assertEquals(2, parts.size)
        val text = parts[1]["text"]!!.asString()!!
        assertTrue(text.contains("[첨부 파일: main.kt]"))
        assertTrue(text.contains("fun main()"))
    }

    @Test
    fun textOnlyMessageStaysAString() {
        val json = OpenAi.messageJson(ChatMessage(Role.USER, "안녕"))
        assertEquals("안녕", json["content"]!!.asString())
    }

    @Test
    fun attachmentsSurviveJsonRoundTrip() {
        val list = listOf(
            Attachments.image("image/jpeg", "a.jpg", "AAAA", 10),
            Attachments.file("notes.md", "# 제목", 20),
        )
        val restored = Attachments.fromJson(Attachments.toJson(list))
        assertEquals(2, restored.size)
        assertEquals(AttachmentKind.IMAGE, restored[0].kind)
        assertEquals("a.jpg", restored[0].name)
        assertEquals("AAAA", restored[0].dataBase64)
        assertEquals(AttachmentKind.FILE, restored[1].kind)
        assertEquals("# 제목", restored[1].text)
    }

    @Test
    fun fileTypeDetection() {
        assertTrue(Attachments.isTextFile("Main.kt"))
        assertTrue(Attachments.isTextFile("notes.md"))
        assertFalse(Attachments.isTextFile("photo.jpg"))
        assertTrue(Attachments.isImageMime("image/png", "x"))
        assertTrue(Attachments.isImageMime(null, "x.JPEG"))
    }
}

/** Skills: CRUD, availability block and the skill_read tool body. */
class SkillCoreTest {

    private fun repository() = SkillRepository(InMemorySkillStore(), now = { 5_000L })

    @Test
    fun skillCrudAndToggle() {
        val repo = repository()
        val created = repo.create("Code Reviewer", "리뷰", "규칙: 버그부터 본다")
        assertEquals("code-reviewer", created.name)
        assertEquals("code-reviewer", repo.byName("Code Reviewer")?.name)
        assertEquals(1, repo.list().size)

        val updated = repo.update(created.copy(instructions = "규칙: 보안부터 본다"))
        assertEquals("규칙: 보안부터 본다", updated!!.instructions)

        assertNotNull(repo.toggle(created.id, false))
        assertTrue(repo.enabled().isEmpty())
        assertNotNull(repo.toggle(created.id, true))
        assertEquals(1, repo.enabled().size)

        assertTrue(repo.delete(created.id))
        assertTrue(repo.list().isEmpty())
    }

    @Test
    fun blankSkillIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { repository().create("", "", "") }
        assertThrows(IllegalArgumentException::class.java) { repository().create("name", "", "  ") }
    }

    @Test
    fun availableSkillsBlockListsOnlyEnabledNamesAndDescriptions() {
        val skills = listOf(
            Skill(1, "code-reviewer", "코드 리뷰", "자세한 지침 A", enabled = true),
            Skill(2, "translator", "번역", "자세한 지침 B", enabled = false),
        )
        val block = SkillRules.promptBlock(skills)
        assertTrue(block.contains("<available_skills>"))
        assertTrue(block.contains("code-reviewer: 코드 리뷰"))
        assertTrue(block.contains("skill_read"))
        assertFalse(block.contains("translator"))
        // Only names and descriptions: instructions stay out of the prompt.
        assertFalse(block.contains("자세한 지침 A"))
    }

    @Test
    fun skillReadReturnsFullInstructions() {
        val skill = Skill(3, "daily-briefing", "아침 브리핑", "1. 날씨\n2. 일정", enabled = true)
        val body = SkillTools.read(skill)
        assertTrue(body.contains("# 스킬: daily-briefing"))
        assertTrue(body.contains("1. 날씨"))
        assertEquals("스킬을 찾을 수 없습니다.", SkillTools.read(null))
        assertTrue(SkillTools.read(skill.copy(enabled = false)).contains("꺼져"))
    }

    @Test
    fun markdownImportReadsFrontMatterAndHeading() {
        val withFrontMatter = SkillMarkdown.parse(
            """
            ---
            name: code-reviewer
            description: 리뷰 스킬
            ---
            # Code Reviewer
            버그부터 본다.
            """.trimIndent(),
        )
        assertEquals("code-reviewer", withFrontMatter.name)
        assertEquals("리뷰 스킬", withFrontMatter.description)
        assertTrue(withFrontMatter.instructions.contains("버그부터 본다"))

        val heading = SkillMarkdown.parse("# Translator\n한영 번역을 한다.", "imported")
        assertEquals("translator", heading.name)
        assertTrue(heading.instructions.contains("한영 번역"))
    }

    @Test
    fun seededSkillsExist() {
        val seeds = SkillRules.seeds(1_000L)
        assertTrue(seeds.size >= 3)
        assertTrue(seeds.any { it.name == "code-reviewer" })
        assertTrue(seeds.all { it.instructions.isNotBlank() && it.enabled })
    }
}
