package kr.leejimin.localaiagent.platform

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kr.leejimin.localaiagent.BuildConfig
import kr.leejimin.localaiagent.core.GitHubRelease
import kr.leejimin.localaiagent.core.UpdateConfig
import kr.leejimin.localaiagent.core.UpdateInfo
import kr.leejimin.localaiagent.core.UpdatePaths
import java.io.File
import java.io.IOException

class UpdateException(message: String) : Exception(message)

class InstallPermissionException : Exception("앱 설치 권한이 꺼져 있어요")

/**
 * Checks GitHub Releases for a newer build, downloads the `.apk` asset into
 * `cacheDir/updates/` and hands it to the system installer through a [FileProvider] uri.
 */
class UpdateManager(private val context: Context) {

    private val store = context.getSharedPreferences("update-manager", Context.MODE_PRIVATE)

    fun currentVersion(): String = BuildConfig.VERSION_NAME

    fun lastCheckedAt(): Long = store.getLong(KEY_LAST_CHECK, 0L)

    /** Latest release info. Throws [UpdateException] on a network/API failure. */
    fun checkLatest(): UpdateInfo {
        val result = HttpGet.fetch(
            UpdateConfig.LATEST_RELEASE_URL,
            headers = mapOf(
                "Accept" to "application/vnd.github+json",
                "User-Agent" to UpdateConfig.USER_AGENT,
            ),
        )
        if (result.code == 404) throw UpdateException("아직 공개된 릴리스가 없어요 (GitHub 404).")
        if (result.code == 403) throw UpdateException("GitHub API 한도 또는 권한 문제예요 (HTTP 403).")
        if (result.code !in 200..299) throw UpdateException("GitHub 응답 오류: HTTP ${result.code}")

        val release = GitHubRelease.parse(result.body)
        val asset = release.apkAsset()
        val newer = release.isNewerThan(currentVersion())
        val info = UpdateInfo(
            currentVersion = currentVersion(),
            latestVersion = release.tagName,
            newer = newer,
            notes = release.notes,
            pageUrl = release.pageUrl ?: UpdateConfig.RELEASES_PAGE,
            apkUrl = asset?.downloadUrl,
            apkSize = asset?.size ?: 0L,
            apkName = asset?.name,
            checkedAt = System.currentTimeMillis(),
            missingApk = newer && asset == null,
        )
        store.edit().putLong(KEY_LAST_CHECK, info.checkedAt).putString(KEY_LATEST_TAG, info.latestVersion).apply()
        return info
    }

    /** Downloads the release APK, reporting 0..100 progress. */
    fun downloadApk(info: UpdateInfo, onProgress: (Int) -> Unit): File {
        val url = info.apkUrl ?: throw UpdateException("이 릴리스에는 .apk 파일이 없어요.")
        val directory = File(context.cacheDir, UpdatePaths.updatesDirName()).apply { mkdirs() }
        val target = File(directory, info.apkName ?: UpdatePaths.apkFileName(info.latestVersion))
        if (target.exists() && info.apkSize > 0 && target.length() == info.apkSize) {
            onProgress(100)
            return target
        }
        HttpGet.download(
            url = url,
            dest = target,
            headers = mapOf("User-Agent" to UpdateConfig.USER_AGENT, "Accept" to "application/octet-stream"),
        ) { downloaded, total ->
            val percent = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else 0
            onProgress(percent)
        }
        if (!target.exists() || target.length() < 1024) throw UpdateException("다운로드한 파일이 비어 있어요.")
        if (!looksLikeApk(target)) throw UpdateException("APK 형식이 아니에요 (다운로드 손상 가능).")
        onProgress(100)
        return target
    }

    /** `PK\u0003\u0004zip` — an APK is a zip archive. */
    private fun looksLikeApk(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(4)
            if (input.read(header) != 4) return false
            header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte() &&
                header[2] == 3.toByte() && header[3] == 4.toByte()
        }
    }.getOrDefault(false)

    fun canInstallPackages(): Boolean =
        runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(true)

    /** Opens the per-app "install unknown apps" screen. */
    fun unknownSourcesIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Starts the system installer for a downloaded APK. */
    fun install(apk: File) {
        if (!apk.exists()) throw UpdateException("APK 파일이 없어요. 다시 다운로드해 주세요.")
        if (!canInstallPackages()) throw InstallPermissionException()
        val authority = context.packageName + ".fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, apk)
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(view)
        } catch (e: ActivityNotFoundException) {
            val legacy = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                data = uri
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(legacy)
            } catch (e2: Exception) {
                throw UpdateException("설치 화면을 열지 못했어요: " + (e2.message ?: "알 수 없는 오류"))
            }
        }
    }

    fun clearCache() {
        runCatching { File(context.cacheDir, UpdatePaths.updatesDirName()).deleteRecursively() }
    }

    companion object {
        private const val KEY_LAST_CHECK = "last_check"
        private const val KEY_LATEST_TAG = "latest_tag"
    }
}
