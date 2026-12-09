package kr.leejimin.localaiagent.core

import java.io.File
import java.security.MessageDigest

/**
 * Version handling and GitHub Releases payload parsing for the in-app update check.
 *
 * Everything here is pure Kotlin so the SemVer comparison and the release JSON parsing are covered
 * by plain JVM unit tests, while the networking/download side lives in `platform/UpdateManager`.
 */
object SemVer {

    data class Version(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val preRelease: String? = null,
    ) : Comparable<Version> {
        override fun compareTo(other: Version): Int {
            major.compareTo(other.major).let { if (it != 0) return it }
            minor.compareTo(other.minor).let { if (it != 0) return it }
            patch.compareTo(other.patch).let { if (it != 0) return it }
            // A release (no pre-release tag) outranks its pre-releases: 1.0.1 > 1.0.1-beta.
            return when {
                preRelease == null && other.preRelease == null -> 0
                preRelease == null -> 1
                other.preRelease == null -> -1
                else -> comparePreRelease(preRelease, other.preRelease)
            }
        }

        private fun comparePreRelease(a: String, b: String): Int {
            val left = a.split('.')
            val right = b.split('.')
            for (i in 0 until minOf(left.size, right.size)) {
                val l = left[i].toIntOrNull()
                val r = right[i].toIntOrNull()
                val cmp = when {
                    l != null && r != null -> l.compareTo(r)
                    l != null -> -1
                    r != null -> 1
                    else -> left[i].compareTo(right[i])
                }
                if (cmp != 0) return cmp
            }
            return left.size.compareTo(right.size)
        }

        val name: String get() = "$major.$minor.$patch" + (preRelease?.let { "-$it" } ?: "")
    }

    /** Accepts `1`, `1.0`, `v1.0.1`, `V2.3.4`, `1.0.1-beta.2` and `1.0.1+build5`. */
    fun parse(raw: String?): Version? {
        var text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (text.startsWith("v") || text.startsWith("V")) text = text.substring(1)
        text = text.substringBefore('+').trim()
        if (text.isEmpty()) return null
        val core = text.substringBefore('-')
        val pre = text.substringAfter('-', "").trim().ifEmpty { null }
        val pieces = core.split('.')
        if (pieces.isEmpty() || pieces.size > 3) return null
        val numbers = IntArray(3)
        for ((index, piece) in pieces.withIndex()) {
            val value = piece.trim().toIntOrNull() ?: return null
            if (value < 0) return null
            numbers[index] = value
        }
        return Version(numbers[0], numbers[1], numbers[2], pre)
    }

    /** Null when either side is not a version. */
    fun compare(a: String?, b: String?): Int? {
        val left = parse(a) ?: return null
        val right = parse(b) ?: return null
        return left.compareTo(right)
    }

    /** True only when both parse and [candidate] is strictly newer than [current]. */
    fun isNewer(candidate: String?, current: String?): Boolean = (compare(candidate, current) ?: 0) > 0
}

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val size: Long = 0L,
    val contentType: String? = null,
    /** GitHub publishes `sha256:<hex>` here when the asset is uploaded through the API. */
    val digest: String? = null,
) {
    val isApk: Boolean get() = name.endsWith(".apk", ignoreCase = true)

    /** Lower-case sha256 hex from [digest], or null when GitHub did not supply one. */
    val sha256: String? get() = ApkDigest.normalized(digest)
}

data class GitHubRelease(
    val tagName: String,
    val title: String? = null,
    val notes: String? = null,
    val pageUrl: String? = null,
    val publishedAt: String? = null,
    val prerelease: Boolean = false,
    val draft: Boolean = false,
    val assets: List<ReleaseAsset> = emptyList(),
) {
    val version: SemVer.Version? get() = SemVer.parse(tagName)

    /** The installable APK: a .apk asset, preferring a universal build, then a plain release build. */
    fun apkAsset(): ReleaseAsset? = selectApk(assets)

    fun isNewerThan(currentVersion: String?): Boolean = SemVer.isNewer(tagName, currentVersion)

    companion object {
        /** A tag without a version stays usable for display, but never counts as an update. */
        fun parse(body: String): GitHubRelease {
            val root = Json.parse(body)
            val error = root["error"]
            if (error != null && !error.isNull) {
                val message = error["message"]?.asString() ?: error.asString() ?: "GitHub 오류"
                throw JsonException(message)
            }
            val tag = root["tag_name"]?.asString()?.trim()
                ?: throw JsonException("tag_name이 없어요")
            if (tag.isEmpty()) throw JsonException("tag_name이 비어 있어요")
            val assets = root["assets"]?.asArray()?.mapNotNull { item ->
                val name = item["name"]?.asString() ?: return@mapNotNull null
                val url = item["browser_download_url"]?.asString() ?: return@mapNotNull null
                ReleaseAsset(
                    name = name,
                    downloadUrl = url,
                    size = item["size"]?.asLong() ?: 0L,
                    contentType = item["content_type"]?.asString(),
                    digest = item["digest"]?.asString(),
                )
            }.orEmpty()
            return GitHubRelease(
                tagName = tag,
                title = root["name"]?.asString(),
                notes = root["body"]?.asString(),
                pageUrl = root["html_url"]?.asString(),
                publishedAt = root["published_at"]?.asString(),
                prerelease = root["prerelease"]?.asBool() ?: false,
                draft = root["draft"]?.asBool() ?: false,
                assets = assets,
            )
        }

        fun selectApk(assets: List<ReleaseAsset>): ReleaseAsset? {
            val apks = assets.filter { it.isApk }
            if (apks.isEmpty()) return null
            return apks.firstOrNull { it.name.contains("universal", ignoreCase = true) }
                ?: apks.firstOrNull {
                    it.name.contains("release", ignoreCase = true) ||
                        it.name.contains("signed", ignoreCase = true)
                }
                ?: apks.first()
        }
    }
}

/** Result of one update check, ready for the UI. */
data class UpdateInfo(
    val currentVersion: String,
    val latestVersion: String? = null,
    val newer: Boolean = false,
    val notes: String? = null,
    val pageUrl: String? = null,
    val apkUrl: String? = null,
    val apkSize: Long = 0L,
    val apkName: String? = null,
    /** sha256 hex of the APK asset, when the release carries a digest. */
    val apkSha256: String? = null,
    val checkedAt: Long = 0L,
    /** A newer release exists but carries no .apk asset. */
    val missingApk: Boolean = false,
)

object UpdateConfig {
    const val OWNER = "Samdasoo1076"
    const val REPO = "local-tab-ai-agent"
    const val LATEST_RELEASE_URL = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
    const val RELEASES_PAGE = "https://github.com/$OWNER/$REPO/releases"
    const val USER_AGENT = "TabAgent-Android"
}

object UpdatePaths {
    /** `local-ai-agent-1.0.2.apk`, used both inside filesDir/updates and on the release page. */
    fun apkFileName(version: String?): String {
        val clean = (version ?: "latest").trim().removePrefix("v").removePrefix("V")
        val safe = clean.map { if (it.isLetterOrDigit() || it == '.' || it == '-' || it == '_') it else '_' }
            .joinToString("")
        return "local-ai-agent-" + safe.ifBlank { "latest" } + ".apk"
    }

    fun updatesDirName(): String = "updates"
}

/**
 * Query-string cache buster for GitHub's release CDN.
 *
 * `objects.githubusercontent.com` keeps an asset under a signed URL that outlives a re-upload,
 * so a plain re-download can hand back the previous APK. A changing `t` parameter makes every
 * download a distinct URL and forces an edge fetch of the current object.
 */
object DownloadUrl {
    fun withCacheBuster(url: String, stamp: Long): String {
        if (url.isBlank()) return url
        val separator = if (url.contains('?')) '&' else '?'
        return url + separator + "t=" + stamp
    }

    /** True when the URL already carries a `t=` buster (so it is not appended twice). */
    fun hasCacheBuster(url: String): Boolean = Regex("[?&]t=\\d+").containsMatchIn(url)
}

/** sha256 helpers for downloaded APKs (pure JVM, unit-testable). */
object ApkDigest {
    private val HEX64 = Regex("^[0-9a-fA-F]{64}$")

    /** Accepts `sha256:<hex>` (GitHub), bare hex, or null/garbage → null. */
    fun normalized(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val colon = text.indexOf(':')
        val hex = if (colon >= 0) {
            if (!text.substring(0, colon).trim().equals("sha256", ignoreCase = true)) return null
            text.substring(colon + 1).trim()
        } else {
            text
        }
        val lower = hex.lowercase()
        return if (HEX64.matches(lower)) lower else null
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Null-safe comparison; an unknown expectation never blocks an install. */
    fun matches(expected: String?, actual: String?): Boolean {
        val left = normalized(expected) ?: return true
        val right = normalized(actual) ?: return false
        return left == right
    }
}

/**
 * Rejects a download that is shorter than what the release says it should be.
 *
 * A truncated APK still starts with `PK\u0003\u0004`, so the zip-header check alone let a broken
 * file reach the installer where it failed as "앱이 설치되지 않았습니다".
 */
object DownloadCheck {
    const val MIN_APK_BYTES = 1024L

    /** null when the file looks complete, otherwise a Korean reason for the user. */
    fun verify(downloadedBytes: Long, contentLength: Long, expectedSize: Long): String? {
        if (downloadedBytes < MIN_APK_BYTES) {
            return "다운로드한 파일이 너무 작아요 (${downloadedBytes}B)."
        }
        if (contentLength > 0 && downloadedBytes != contentLength) {
            return "다운로드가 중간에 끊겼어요 ($downloadedBytes/$contentLength 바이트)."
        }
        if (expectedSize > 0 && downloadedBytes != expectedSize) {
            return "파일 크기가 릴리스 정보와 달라요 ($downloadedBytes/$expectedSize 바이트)."
        }
        return null
    }
}

/**
 * The install call, expressed as data so the MIME type and flags can be unit-tested on the JVM
 * (a real [android.content.Intent] cannot be inspected under the mockable android.jar).
 */
data class InstallIntentSpec(
    val action: String,
    val mimeType: String?,
    val flags: Int,
) {
    fun hasFlag(flag: Int): Boolean = flags and flag == flag
}

object InstallSpec {
    const val MIME_APK = "application/vnd.android.package-archive"

    /** The installer only accepts a typed VIEW intent on Android 10+. */
    val view = InstallIntentSpec(
        action = "android.intent.action.VIEW",
        mimeType = MIME_APK,
        flags = 0x00000001 /* FLAG_GRANT_READ_URI_PERMISSION */ or 0x10000000 /* FLAG_ACTIVITY_NEW_TASK */,
    )

    /** Pre-Android-10 fallback; keeps the MIME type + read grant so the installer can read the uri. */
    val legacy = InstallIntentSpec(
        action = "android.intent.action.INSTALL_PACKAGE",
        mimeType = MIME_APK,
        flags = 0x00000001 or 0x10000000,
    )
}
