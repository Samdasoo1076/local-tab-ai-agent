package kr.leejimin.localaiagent.tools

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import kr.leejimin.localaiagent.core.*
import kr.leejimin.localaiagent.data.MemoryDb
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The agent's on-device tools: memory, notes, web, reminders and device status. */
class AndroidToolBox(
    private val context: Context,
    private val db: MemoryDb,
    /** Names of tools the user switched off in Settings. */
    private val disabledTools: () -> Set<String> = { emptySet() },
    /** Looks a skill up by name for the `skill_read` tool. */
    private val skillLookup: (String) -> Skill? = { null },
) : ToolBox {

    /** The project of the conversation being answered (set per turn by the ViewModel). */
    @Volatile
    var activeProject: Project? = null

    private val workspace: File
        get() = File(context.filesDir, "workspace").apply { mkdirs() }

    override val defs: List<ToolDef>
        get() {
            val off = disabledTools()
            return allDefs.filter { it.name !in off }
        }

    internal val allDefs: List<ToolDef> = listOf(
        ToolDef(
            "memory_save",
            "장기 기억에 저장한다. 같은 key는 덮어쓴다. 이름/취향/일정/설정처럼 다음 대화에도 필요한 사실을 저장.",
            Schema.objectOf(
                mapOf(
                    "key" to Schema.string("짧은 식별자 (예: car_model, coffee)"),
                    "content" to Schema.string("기억할 내용"),
                    "category" to Schema.string("분류: profile, taste, schedule, car, project, memo 중 하나"),
                ),
                listOf("key", "content"),
            ),
        ) { args ->
            val key = args["key"]?.asString()?.trim().orEmpty()
            val content = args["content"]?.asString()?.trim().orEmpty()
            if (key.isBlank() || content.isBlank()) return@ToolDef "도구 오류: key와 content가 필요합니다."
            val category = args["category"]?.asString()?.trim()?.ifBlank { "memo" } ?: "memo"
            db.saveMemory(key, content, category)
            "저장됨: [$category] $key"
        },
        ToolDef(
            "memory_search",
            "저장된 장기 기억을 검색한다. 대화 전에 사용자에 대해 확인할 때 쓴다.",
            Schema.objectOf(mapOf("query" to Schema.string("검색어 (비우면 최근 기억 전체)")), listOf("query")),
        ) { args ->
            val query = args["query"]?.asString().orEmpty()
            val rows = db.searchMemories(query)
            if (rows.isEmpty()) "저장된 기억이 없습니다."
            else rows.joinToString("\n") { "- [${it.category}] ${it.key}: ${it.content}" }
        },
        ToolDef(
            "memory_delete",
            "저장된 기억을 key로 삭제한다.",
            Schema.objectOf(mapOf("key" to Schema.string("삭제할 key")), listOf("key")),
        ) { args ->
            val key = args["key"]?.asString()?.trim().orEmpty()
            if (key.isBlank()) "도구 오류: key가 필요합니다."
            else if (db.deleteMemory(key)) "삭제됨: $key" else "해당 key의 기억이 없습니다: $key"
        },
        ToolDef(
            "web_search",
            "API 키 없이 DuckDuckGo에서 웹 검색을 한다. 제목·URL·요약을 돌려준다.",
            Schema.objectOf(
                mapOf(
                    "query" to Schema.string("검색어"),
                    "max_results" to Schema.integer("결과 개수 (기본 5, 최대 8)", 1, 8),
                ),
                listOf("query"),
            ),
        ) { args ->
            val query = args["query"]?.asString()?.trim().orEmpty()
            val max = (args["max_results"]?.asInt() ?: 5).coerceIn(1, 8)
            if (query.isBlank()) "도구 오류: query가 필요합니다." else webSearch(query, max)
        },
        ToolDef(
            "web_fetch",
            "URL 페이지의 본문 텍스트를 가져온다. 스크립트/광고는 제거되고 글자 수 제한이 있다.",
            Schema.objectOf(
                mapOf(
                    "url" to Schema.string("http(s) 주소"),
                    "max_chars" to Schema.integer("최대 글자 수 (기본 6000, 최대 12000)", 500, 12000),
                ),
                listOf("url"),
            ),
        ) { args ->
            val url = args["url"]?.asString()?.trim().orEmpty()
            val max = (args["max_chars"]?.asInt() ?: 6000).coerceIn(500, 12000)
            if (url.isBlank()) "도구 오류: url이 필요합니다." else webFetch(url, max)
        },
        ToolDef(
            "note_write",
            "앱 워크스페이스(filesDir/workspace)에 마크다운/텍스트 파일을 저장한다. 덮어쓴다.",
            Schema.objectOf(
                mapOf(
                    "filename" to Schema.string("파일 이름 (예: 조사.md)"),
                    "content" to Schema.string("파일 내용"),
                ),
                listOf("filename", "content"),
            ),
        ) { args ->
            val name = sanitize(args["filename"]?.asString().orEmpty())
            val content = args["content"]?.asString().orEmpty()
            if (name == null) return@ToolDef "도구 오류: 쓸 수 없는 파일 이름입니다."
            val file = File(workspace, name)
            file.writeText(content)
            "저장됨: ${file.name} (${content.length}자)"
        },
        ToolDef(
            "note_read",
            "앱 워크스페이스의 파일을 읽는다.",
            Schema.objectOf(mapOf("filename" to Schema.string("파일 이름")), listOf("filename")),
        ) { args ->
            val name = sanitize(args["filename"]?.asString().orEmpty())
                ?: return@ToolDef "도구 오류: 파일 이름이 필요합니다."
            val file = File(workspace, name)
            if (!file.exists()) "파일이 없습니다: $name"
            else file.readText().take(12000)
        },
        ToolDef(
            "note_list",
            "앱 워크스페이스의 파일 목록을 보여준다.",
            Schema.objectOf(emptyMap()),
        ) {
            val files = workspace.listFiles()?.sortedByDescending { it.lastModified() }.orEmpty()
            if (files.isEmpty()) "워크스페이스가 비어 있습니다."
            else files.joinToString("\n") { "${it.name} (${it.length()}바이트, ${formatTime(it.lastModified())})" }
        },
        ToolDef(
            "schedule_reminder",
            "지정한 시간 뒤(또는 지정한 시각)에 푸시 알림을 예약한다.",
            Schema.objectOf(
                mapOf(
                    "title" to Schema.string("알림 제목"),
                    "delay_minutes_or_iso" to Schema.string("분 단위 숫자(예: 30) 또는 ISO 시각(2026-12-09T15:30)"),
                    "message" to Schema.string("알림 본문"),
                ),
                listOf("title", "delay_minutes_or_iso"),
            ),
        ) { args ->
            val title = args["title"]?.asString()?.trim().orEmpty()
            val whenValue = args["delay_minutes_or_iso"]?.asString()?.trim().orEmpty()
            val message = args["message"]?.asString().orEmpty()
            if (title.isBlank()) "도구 오류: title이 필요합니다." else scheduleReminder(title, message, whenValue)
        },
        ToolDef(
            "get_current_time",
            "기기의 현재 날짜·요일·시각을 알려준다.",
            Schema.objectOf(emptyMap()),
        ) {
            val now = LocalDateTime.now()
            "지금은 ${now.format(DATE_TIME)} (${dayName(now.dayOfWeek.value)}) 입니다. ISO: ${now.withNano(0)}"
        },
        ToolDef(
            "get_device_status",
            "배터리·충전 상태·네트워크·남은 저장공간을 알려준다.",
            Schema.objectOf(emptyMap()),
        ) { deviceStatus() },
        ToolDef(
            "skill_read",
            "스킬의 전체 지침(instructions)을 읽는다. <available_skills>에 이름이 보이는 스킬에만 사용한다.",
            Schema.objectOf(mapOf("name" to Schema.string("스킬 이름 (예: code-reviewer)")), listOf("name")),
        ) { args ->
            val name = args["name"]?.asString()?.trim().orEmpty()
            if (name.isBlank()) return@ToolDef "도구 오류: name이 필요합니다."
            SkillTools.read(skillLookup(name))
        },
        ToolDef(
            "project_list_files",
            "현재 프로젝트 소스 폴더의 파일·하위 폴더 목록을 보여준다.",
            Schema.objectOf(mapOf("path" to Schema.string("하위 경로 (비우면 루트)"))),
        ) { args ->
            val (project, fs) = projectContext()
                ?: return@ToolDef "이 대화에는 연결된 프로젝트가 없습니다."
            val path = args["path"]?.asString().orEmpty()
            val entries = fs.list(path, 200)
            if (entries.isEmpty()) "폴더가 비어 있거나 접근할 수 없습니다. (${project.folderLabel})"
            else buildString {
                append("프로젝트 '").append(project.name).append("' (").append(project.folderLabel).append(")\n")
                entries.joinTo(this, "\n") { e ->
                    val kind = if (e.isDirectory) "폴더" else "${e.size}바이트"
                    "- " + e.path + " (" + kind + ")"
                }
            }
        },
        ToolDef(
            "project_read_file",
            "프로젝트 소스 폴더의 텍스트 파일을 읽는다.",
            Schema.objectOf(
                mapOf(
                    "path" to Schema.string("프로젝트 기준 상대 경로"),
                    "max_chars" to Schema.integer("최대 글자 수 (기본 8000)", 200, 20000),
                ),
                listOf("path"),
            ),
        ) { args ->
            val (_, fs) = projectContext() ?: return@ToolDef "이 대화에는 연결된 프로젝트가 없습니다."
            val path = args["path"]?.asString()?.trim().orEmpty()
            if (path.isBlank()) "도구 오류: path가 필요합니다."
            else fs.read(path, (args["max_chars"]?.asInt() ?: 8000).coerceIn(200, 20000))
        },
        ToolDef(
            "project_write_file",
            "프로젝트 소스 폴더에 텍스트 파일을 쓰거나 덮어쓴다.",
            Schema.objectOf(
                mapOf(
                    "path" to Schema.string("프로젝트 기준 상대 경로"),
                    "content" to Schema.string("파일 내용"),
                ),
                listOf("path", "content"),
            ),
        ) { args ->
            val (_, fs) = projectContext() ?: return@ToolDef "이 대화에는 연결된 프로젝트가 없습니다."
            val path = args["path"]?.asString()?.trim().orEmpty()
            if (path.isBlank()) "도구 오류: path가 필요합니다."
            else fs.write(path, args["content"]?.asString().orEmpty())
        },
        ToolDef(
            "project_search_text",
            "프로젝트 소스 폴더 안의 텍스트 파일에서 문자열을 검색한다.",
            Schema.objectOf(
                mapOf(
                    "query" to Schema.string("찾을 문자열"),
                    "path" to Schema.string("검색을 시작할 하위 경로 (비우면 루트)"),
                ),
                listOf("query"),
            ),
        ) { args ->
            val (_, fs) = projectContext() ?: return@ToolDef "이 대화에는 연결된 프로젝트가 없습니다."
            val query = args["query"]?.asString()?.trim().orEmpty()
            if (query.isBlank()) "도구 오류: query가 필요합니다."
            else {
                val hits = fs.search(query, args["path"]?.asString().orEmpty(), 30)
                if (hits.isEmpty()) "'$query' 검색 결과가 없습니다." else hits.joinToString("\n")
            }
        },
    )

    private fun projectContext(): Pair<Project, ProjectFileSystem>? {
        val project = activeProject ?: return null
        return project to ProjectFiles.forProject(context, project)
    }

    override fun execute(name: String, arguments: Json): String {
        val def = defs.firstOrNull { it.name == name } ?: return "도구 오류: '$name' 도구가 없습니다."
        return def.run(arguments)
    }

    // ---------------------------------------------------------------- web

    private fun webSearch(query: String, max: Int): String {
        val encoded = URLEncoder.encode(query, "UTF-8")
        var lastError: Exception? = null
        // 1) DuckDuckGo HTML, 2) DuckDuckGo Lite, 3) Wikipedia search API, 4) DDG instant answer.
        val duckUrls = listOf(
            "https://html.duckduckgo.com/html/?q=$encoded" to "DuckDuckGo",
            "https://lite.duckduckgo.com/lite/?q=$encoded" to "DuckDuckGo Lite",
        )
        for ((url, label) in duckUrls) {
            try {
                val doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept-Language", "ko-KR,ko;q=0.9,en;q=0.8")
                    .timeout(15_000)
                    .get()
                val results = parseDuckDuckGo(doc, max)
                if (results.isNotEmpty()) return formatHits(label, query, results)
            } catch (e: Exception) {
                lastError = e
            }
        }
        try {
            val wiki = searchWikipedia(query, max)
            if (wiki.isNotEmpty()) return formatHits("Wikipedia", query, wiki)
        } catch (e: Exception) {
            lastError = e
        }
        try {
            val instant = searchInstantAnswer(encoded, max)
            if (instant.isNotEmpty()) return formatHits("DuckDuckGo 즉답", query, instant)
        } catch (e: Exception) {
            lastError = e
        }
        return "웹 검색 실패: " + (lastError?.message ?: "결과를 찾지 못했습니다")
    }

    private fun formatHits(source: String, query: String, results: List<SearchHit>): String =
        "웹 검색 결과 ($source, '$query')\n" +
            results.mapIndexed { i, r -> "${i + 1}. ${r.title}\n   ${r.url}\n   ${r.snippet}" }.joinToString("\n")

    /** Keyless Wikipedia full-text search; reliable when search engines throttle the device. */
    private fun searchWikipedia(query: String, max: Int): List<SearchHit> {
        val hits = ArrayList<SearchHit>()
        for (lang in listOf("ko", "en")) {
            val url = "https://$lang.wikipedia.org/w/api.php?action=query&list=search&srsearch=" +
                URLEncoder.encode(query, "UTF-8") + "&format=json&utf8=1&srlimit=$max"
            val body = Jsoup.connect(url)
                .userAgent(USER_AGENT)
                .ignoreContentType(true)
                .timeout(15_000)
                .execute()
                .body()
            val root = Json.parseLenient(body) ?: continue
            root["query"]?.get("search")?.asArray()?.forEach { item ->
                val title = item["title"]?.asString() ?: return@forEach
                val snippet = Jsoup.parse(item["snippet"]?.asString().orEmpty()).text()
                val page = "https://$lang.wikipedia.org/wiki/" + URLEncoder.encode(title.replace(' ', '_'), "UTF-8")
                hits.add(SearchHit(title, page, snippet))
            }
            if (hits.isNotEmpty()) return hits.take(max)
        }
        return hits
    }

    /** DuckDuckGo Instant Answer: entity summaries when HTML search is blocked. */
    private fun searchInstantAnswer(encodedQuery: String, max: Int): List<SearchHit> {
        val url = "https://api.duckduckgo.com/?q=$encodedQuery&format=json&no_html=1&skip_disambig=1"
        val root = Json.parseLenient(
            Jsoup.connect(url).userAgent(USER_AGENT).ignoreContentType(true).timeout(15_000).execute().body(),
        ) ?: return emptyList()
        val hits = ArrayList<SearchHit>()
        val abstract = root["AbstractText"]?.asString().orEmpty()
        val abstractUrl = root["AbstractURL"]?.asString().orEmpty()
        if (abstract.isNotBlank() && abstractUrl.isNotBlank()) {
            hits.add(SearchHit(root["Heading"]?.asString() ?: "요약", abstractUrl, abstract))
        }
        root["RelatedTopics"]?.asArray()?.forEach { topic ->
            topic["Topics"]?.asArray()?.forEach inner@{ inner ->
                val text = inner["Text"]?.asString() ?: return@inner
                val link = inner["FirstURL"]?.asString() ?: return@inner
                if (hits.size < max) hits.add(SearchHit(text.take(60), link, text))
            }
            val text = topic["Text"]?.asString() ?: return@forEach
            val link = topic["FirstURL"]?.asString() ?: return@forEach
            if (hits.size < max) hits.add(SearchHit(text.take(60), link, text))
        }
        return hits
    }

    private data class SearchHit(val title: String, val url: String, val snippet: String)

    private fun parseDuckDuckGo(doc: Document, max: Int): List<SearchHit> {
        val hits = ArrayList<SearchHit>()
        doc.select("div.result").forEach { element ->
            val link = element.selectFirst("a.result__a") ?: return@forEach
            val snippet = element.selectFirst(".result__snippet")?.text().orEmpty()
            val href = cleanDuckUrl(link.attr("href"))
            if (href.startsWith("http")) hits.add(SearchHit(link.text(), href, snippet))
        }
        if (hits.isEmpty()) {
            doc.select("a.result-link").forEach { link ->
                val row = link.closest("tr")?.nextElementSibling()
                val snippet = row?.selectFirst("td.result-snippet")?.text().orEmpty()
                val href = cleanDuckUrl(link.attr("href"))
                if (href.startsWith("http")) hits.add(SearchHit(link.text(), href, snippet))
            }
        }
        return hits.take(max)
    }

    private fun cleanDuckUrl(href: String): String {
        val value = if (href.startsWith("//")) "https:$href" else href
        val marker = "uddg="
        val index = value.indexOf(marker)
        if (index < 0) return value
        val rest = value.substring(index + marker.length)
        val end = rest.indexOf('&').let { if (it < 0) rest.length else it }
        return try {
            URLDecoder.decode(rest.substring(0, end), "UTF-8")
        } catch (e: Exception) {
            value
        }
    }

    private fun webFetch(url: String, maxChars: Int): String {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return "도구 오류: http(s) 주소만 가능합니다."
        return try {
            val doc = Jsoup.connect(url)
                .userAgent(USER_AGENT)
                .header("Accept-Language", "ko-KR,ko;q=0.9")
                .timeout(20_000)
                .maxBodySize(3_000_000)
                .get()
            doc.select("script, style, noscript, nav, header, footer, aside, form, iframe").remove()
            val main = doc.selectFirst("article") ?: doc.selectFirst("main") ?: doc.body()
            val text = (main?.text() ?: "").replace(Regex("\\s{2,}"), " ").trim()
            val title = doc.title()
            "제목: $title\nURL: $url\n\n" + text.take(maxChars) +
                if (text.length > maxChars) "\n\n…(총 ${text.length}자 중 ${maxChars}자까지 표시)" else ""
        } catch (e: Exception) {
            "페이지를 가져오지 못했습니다: " + (e.message ?: "오류")
        }
    }

    // ---------------------------------------------------------------- notes

    private fun sanitize(raw: String): String? {
        val name = raw.trim().replace('\\', '_').replace('/', '_').replace("\u0000", "")
        if (name.isBlank() || name == "." || name == "..") return null
        if (name.contains("..")) return null
        return if (name.contains('.')) name.take(80) else (name + ".md").take(80)
    }

    // ---------------------------------------------------------------- reminders

    private fun scheduleReminder(title: String, message: String, whenValue: String): String {
        val triggerAt = parseWhen(whenValue)
            ?: return "도구 오류: 시간 형식이 올바르지 않습니다. 분 단위 숫자나 ISO 시각(2026-12-09T15:30)을 주세요."
        if (triggerAt <= System.currentTimeMillis()) return "도구 오류: 이미 지난 시각입니다 ($whenValue)."
        ensureChannel()
        val id = (System.currentTimeMillis() % 100_000).toInt()
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            putExtra(ReminderReceiver.EXTRA_TITLE, title)
            putExtra(ReminderReceiver.EXTRA_MESSAGE, message)
            putExtra(ReminderReceiver.EXTRA_ID, id)
        }
        val pending = PendingIntent.getBroadcast(
            context, id, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val alarm = context.getSystemService(AlarmManager::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 31 && !alarm.canScheduleExactAlarms()) {
                alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            } else {
                alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            }
        } catch (e: SecurityException) {
            alarm.set(AlarmManager.RTC_WAKEUP, triggerAt, pending)
        }
        val local = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(triggerAt), ZoneId.systemDefault())
        return "알림 예약됨: '$title' → ${local.format(DATE_TIME)} (${dayName(local.dayOfWeek.value)})"
    }

    fun parseWhen(value: String): Long? {
        val text = value.trim()
        if (text.isEmpty()) return null
        text.toDoubleOrNull()?.let { minutes ->
            return System.currentTimeMillis() + (minutes * 60_000).toLong()
        }
        val zone = ZoneId.systemDefault()
        runCatching { LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli() }
            .getOrNull()?.let { return it }
        runCatching { LocalDateTime.parse(text, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")).atZone(zone).toInstant().toEpochMilli() }
            .getOrNull()?.let { return it }
        runCatching {
            val time = LocalTime.parse(text)
            var at = LocalDateTime.now().withHour(time.hour).withMinute(time.minute).withSecond(0)
            if (at.isBefore(LocalDateTime.now())) at = at.plusDays(1)
            at.atZone(zone).toInstant().toEpochMilli()
        }.getOrNull()?.let { return it }
        return null
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(ReminderReceiver.CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    ReminderReceiver.CHANNEL_ID,
                    "AI 알림",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply { description = "에이전트가 예약한 알림" },
            )
        }
    }

    // ---------------------------------------------------------------- device

    private fun deviceStatus(): String {
        val battery = context.getSystemService(BatteryManager::class.java)
        val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = battery.isCharging
        val thermal = if (Build.VERSION.SDK_INT >= 29) {
            context.getSystemService(android.os.PowerManager::class.java).currentThermalStatus
        } else -1
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = cm.activeNetwork
        val caps = cm.getNetworkCapabilities(network)
        val networkText = when {
            caps == null -> "오프라인"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "모바일 데이터"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "이더넷"
            else -> "연결됨"
        }
        val wifiName = if (Build.VERSION.SDK_INT >= 29 && networkText == "Wi-Fi") {
            runCatching { cm.activeNetwork?.let { cm.getLinkProperties(it)?.interfaceName } }.getOrNull()
        } else null
        val stat = StatFs(Environment.getDataDirectory().path)
        val freeGb = stat.availableBytes / 1_000_000_000.0
        val totalGb = stat.totalBytes / 1_000_000_000.0
        return buildString {
            append("배터리: $level%")
            append(if (charging) " (충전 중)" else " (충전 안 함)")
            if (thermal >= 0) append(", 열 상태 코드 $thermal")
            append("\n네트워크: $networkText")
            wifiName?.let { append(" ($it)") }
            append("\n저장공간: 남음 %.1fGB / 전체 %.1fGB".format(Locale.KOREA, freeGb, totalGb))
            append("\n기기: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
        }
    }

    private fun formatTime(epoch: Long): String =
        LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(epoch), ZoneId.systemDefault()).format(DATE_TIME)

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; SM-T870) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
        private val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        fun dayName(day: Int): String = when (day) {
            1 -> "월요일"
            2 -> "화요일"
            3 -> "수요일"
            4 -> "목요일"
            5 -> "금요일"
            6 -> "토요일"
            else -> "일요일"
        }
    }
}
