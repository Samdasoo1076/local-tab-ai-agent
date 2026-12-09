package kr.leejimin.localaiagent.platform

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kr.leejimin.localaiagent.BuildConfig
import kr.leejimin.localaiagent.core.ApkDigest
import kr.leejimin.localaiagent.core.DownloadCheck
import kr.leejimin.localaiagent.core.DownloadUrl
import kr.leejimin.localaiagent.core.GitHubRelease
import kr.leejimin.localaiagent.core.InstallSpec
import kr.leejimin.localaiagent.core.UpdateConfig
import kr.leejimin.localaiagent.core.UpdateInfo
import kr.leejimin.localaiagent.core.UpdatePaths
import java.io.File

class UpdateException(message: String) : Exception(message)

class InstallPermissionException : Exception("앱 설치 권한이 꺼져 있어요")

/** How the installer was started, for the diagnostic line under the button. */
data class InstallStart(
    val method: String,
    val sessionId: Int = -1,
    val detail: String = "",
)

/**
 * Checks GitHub Releases for a newer build, downloads the `.apk` asset into `filesDir/updates/`
 * and hands it to the system installer.
 *
 * The install path uses [PackageInstaller] first (the system streams the APK out of our own
 * app-private storage, so no FileProvider grant can be lost) and falls back to a typed
 * `ACTION_VIEW` intent through a [FileProvider] uri.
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
                "Cache-Control" to "no-cache",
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
            apkSha256 = asset?.sha256,
            checkedAt = System.currentTimeMillis(),
            missingApk = newer && asset == null,
        )
        store.edit().putLong(KEY_LAST_CHECK, info.checkedAt).putString(KEY_LATEST_TAG, info.latestVersion).apply()
        return info
    }

    /**
     * Downloads the release APK, reporting 0..100 progress.
     *
     * Every download is verified twice before it can reach the installer: the byte count must match
     * both `Content-Length` and the release's asset size, and the sha256 must match the release
     * digest when GitHub supplies one. A bad file is deleted and reported instead of installed.
     */
    fun downloadApk(info: UpdateInfo, onProgress: (Int) -> Unit): File {
        val rawUrl = info.apkUrl ?: throw UpdateException("이 릴리스에는 .apk 파일이 없어요.")
        val url = if (DownloadUrl.hasCacheBuster(rawUrl)) rawUrl
        else DownloadUrl.withCacheBuster(rawUrl, System.currentTimeMillis())

        val directory = updatesDir().apply { mkdirs() }
        // Only the APK we are about to install may stay around; older downloads are stale by definition.
        val target = File(directory, info.apkName ?: UpdatePaths.apkFileName(info.latestVersion))
        directory.listFiles()?.forEach { old -> if (old.absolutePath != target.absolutePath) old.delete() }

        if (target.exists() && info.apkSize > 0 && target.length() == info.apkSize) {
            if (ApkDigest.matches(info.apkSha256, runCatching { ApkDigest.sha256(target) }.getOrNull())) {
                onProgress(100)
                return target
            }
            target.delete()
        }

        val result = HttpGet.download(
            url = url,
            dest = target,
            headers = mapOf(
                "User-Agent" to UpdateConfig.USER_AGENT,
                "Accept" to "application/octet-stream",
                "Cache-Control" to "no-cache",
                "Pragma" to "no-cache",
            ),
        ) { downloaded, total ->
            val percent = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else 0
            onProgress(percent)
        }

        DownloadCheck.verify(result.bytes, result.contentLength, info.apkSize)?.let { reason ->
            target.delete()
            throw UpdateException("다운로드 검증 실패 — $reason 다시 시도해 주세요.")
        }
        if (!looksLikeApk(target)) {
            target.delete()
            throw UpdateException("APK 형식이 아니에요 (다운로드 손상). 다시 시도해 주세요.")
        }
        val actualSha = runCatching { ApkDigest.sha256(target) }.getOrNull()
        if (!ApkDigest.matches(info.apkSha256, actualSha)) {
            target.delete()
            throw UpdateException(
                "APK 해시가 릴리스와 달라요 (${actualSha?.take(12)}… ≠ ${info.apkSha256?.take(12)}…). " +
                    "CDN 캐시 문제일 수 있어요 — 다시 시도해 주세요.",
            )
        }
        store.edit()
            .putLong(KEY_LAST_SIZE, target.length())
            .putString(KEY_LAST_SHA, actualSha)
            .apply()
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

    /**
     * Starts the system installer for a downloaded APK.
     *
     * [PackageInstaller] first: we open a `MODE_FULL_INSTALL` session, stream the APK from app-private
     * storage and commit. If a session cannot be created (OEM restrictions, a locked-down device), the
     * typed FileProvider intent is used instead.
     */
    fun install(apk: File): InstallStart {
        if (!apk.exists()) throw UpdateException("APK 파일이 없어요. 다시 다운로드해 주세요.")
        if (!looksLikeApk(apk)) throw UpdateException("APK 파일이 손상됐어요. 다시 다운로드해 주세요.")
        if (!canInstallPackages()) throw InstallPermissionException()
        store.edit().putString(KEY_LAST_DIAG, describeApk(apk)).apply()

        val sessionFailure = runCatching { installWithSession(apk) }
        sessionFailure.getOrNull()?.let { return it }

        val reason = sessionFailure.exceptionOrNull()
        val viaIntent = startInstallIntent(apk)
        return viaIntent.copy(detail = viaIntent.detail + " · 세션 실패: " + (reason?.message ?: reason?.javaClass?.simpleName ?: "알 수 없음"))
    }

    private fun installWithSession(apk: File): InstallStart {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
        }
        val sessionId = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("base.apk", 0, apk.length()).use { output ->
                        input.copyTo(output, 64 * 1024)
                        session.fsync(output)
                    }
                }
                val statusIntent = Intent(ACTION_INSTALL_RESULT).setPackage(context.packageName)
                val flags = PendingIntentFlags.updateCurrent
                val callback = android.app.PendingIntent.getBroadcast(context, sessionId, statusIntent, flags)
                session.commit(callback.intentSender)
                committed = true
            }
        } catch (e: Exception) {
            if (!committed) runCatching { installer.abandonSession(sessionId) }
            throw e
        }
        return InstallStart(
            method = "PackageInstaller",
            sessionId = sessionId,
            detail = "세션 $sessionId · ${apk.length()}B · ${digestLabel(apk)}",
        )
    }

    private fun startInstallIntent(apk: File): InstallStart {
        val authority = context.packageName + ".fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, apk)
        val spec = InstallSpec.view
        val view = Intent(spec.action).apply {
            setDataAndType(uri, spec.mimeType)
            if (spec.hasFlag(FLAG_GRANT_READ_URI_PERMISSION)) addFlags(FLAG_GRANT_READ_URI_PERMISSION)
            if (spec.hasFlag(FLAG_ACTIVITY_NEW_TASK)) addFlags(FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(view)
        } catch (e: ActivityNotFoundException) {
            val legacySpec = InstallSpec.legacy
            val legacy = Intent(legacySpec.action).apply {
                setDataAndType(uri, legacySpec.mimeType)
                addFlags(FLAG_GRANT_READ_URI_PERMISSION or FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(legacy)
            } catch (e2: Exception) {
                throw UpdateException("설치 화면을 열지 못했어요: " + (e2.message ?: "알 수 없는 오류"))
            }
        }
        return InstallStart(
            method = "ACTION_VIEW($authority)",
            detail = "${apk.length()}B · ${digestLabel(apk)} · uri=$uri",
        )
    }

    /** Short, user-readable facts about the APK that is about to be installed. */
    fun describeApk(apk: File): String {
        val archive = runCatching {
            context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
        }.getOrNull()
        val apkVersion = archive?.let {
            val code = if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong()
            "${it.versionName}($code)"
        } ?: "버전 확인 실패"
        val installed = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            "${info.versionName}($code)"
        }.getOrDefault("?")
        return "파일 ${apk.length()}B · ${digestLabel(apk)} · APK v$apkVersion · 설치됨 v$installed"
    }

    private fun digestLabel(apk: File): String {
        val sha = runCatching { ApkDigest.sha256(apk) }.getOrNull() ?: return "sha256 계산 실패"
        return "sha256 ${sha.take(12)}…"
    }

    fun lastDiagnostics(): String? = store.getString(KEY_LAST_DIAG, null)

    /** Removes downloaded APKs from both the current files dir and the legacy cache dir. */
    fun clearCache() {
        runCatching { updatesDir().deleteRecursively() }
        runCatching { File(context.cacheDir, UpdatePaths.updatesDirName()).deleteRecursively() }
    }

    private fun updatesDir(): File = File(context.filesDir, UpdatePaths.updatesDirName())

    companion object {
        const val ACTION_INSTALL_RESULT = "kr.leejimin.localaiagent.INSTALL_RESULT"
        private const val KEY_LAST_CHECK = "last_check"
        private const val KEY_LATEST_TAG = "latest_tag"
        private const val KEY_LAST_SIZE = "last_size"
        private const val KEY_LAST_SHA = "last_sha"
        private const val KEY_LAST_DIAG = "last_diag"

        private const val FLAG_GRANT_READ_URI_PERMISSION = 0x00000001
        private const val FLAG_ACTIVITY_NEW_TASK = 0x10000000
    }
}

/** PendingIntent flags that keep the install callback mutable (the system fills in its extras). */
private object PendingIntentFlags {
    val updateCurrent: Int
        get() = android.app.PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) android.app.PendingIntent.FLAG_MUTABLE else 0
}

/**
 * Records the result the system installer reports after a [PackageInstaller] session commit.
 * Declared in the manifest because the installer may answer after our process was recreated.
 */
class InstallResultReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != UpdateManager.ACTION_INSTALL_RESULT) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        InstallStatusStore.record(
            context,
            InstallStatus(
                ok = status == PackageInstaller.STATUS_SUCCESS,
                code = status,
                message = message.orEmpty(),
                at = System.currentTimeMillis(),
            ),
        )
    }
}

data class InstallStatus(
    val ok: Boolean,
    val code: Int,
    val message: String,
    val at: Long,
) {
    fun describe(): String = when {
        ok -> "설치 완료 (코드 $code)"
        else -> "설치 실패: ${statusName(code)}" + if (message.isBlank()) "" else " — $message"
    }

    private fun statusName(code: Int): String = when (code) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> "중단됨"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "차단됨"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "충돌(서명/버전)"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "호환되지 않음"
        PackageInstaller.STATUS_FAILURE_INVALID -> "APK 손상/형식 오류"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "저장 공간 부족"
        else -> "실패($code)"
    }
}

/** Keeps the last installer answer in prefs and in memory for the settings screen. */
object InstallStatusStore {
    private const val PREFS = "update-manager"
    private const val KEY_STATUS = "last_install_status"
    private const val KEY_CODE = "last_install_code"
    private const val KEY_MESSAGE = "last_install_message"
    private const val KEY_AT = "last_install_at"

    private val _status = kotlinx.coroutines.flow.MutableStateFlow<InstallStatus?>(null)
    val status: kotlinx.coroutines.flow.StateFlow<InstallStatus?> = _status

    fun record(context: Context, status: InstallStatus) {
        _status.value = status
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_STATUS, status.ok)
            .putInt(KEY_CODE, status.code)
            .putString(KEY_MESSAGE, status.message)
            .putLong(KEY_AT, status.at)
            .apply()
    }

    fun read(context: Context): InstallStatus? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = prefs.getLong(KEY_AT, 0L)
        if (at == 0L) return _status.value
        return InstallStatus(
            ok = prefs.getBoolean(KEY_STATUS, false),
            code = prefs.getInt(KEY_CODE, PackageInstaller.STATUS_FAILURE),
            message = prefs.getString(KEY_MESSAGE, "").orEmpty(),
            at = at,
        )
    }
}
