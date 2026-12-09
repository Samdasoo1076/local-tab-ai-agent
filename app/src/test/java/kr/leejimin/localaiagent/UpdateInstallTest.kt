package kr.leejimin.localaiagent

import android.content.Intent
import kr.leejimin.localaiagent.core.ApkDigest
import kr.leejimin.localaiagent.core.DownloadCheck
import kr.leejimin.localaiagent.core.DownloadUrl
import kr.leejimin.localaiagent.core.GitHubRelease
import kr.leejimin.localaiagent.core.InstallSpec
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * v1.0.2 install-path tests: the typed install intent, the truncated-download guard and the
 * cache-busted GitHub URL. These are the three things that let a bad APK reach the installer, where
 * Android only says "앱이 설치되지 않았습니다".
 */
class UpdateInstallTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun installIntentIsTypedViewWithReadGrant() {
        val spec = InstallSpec.view
        // Same values Android's own Intent constants carry (checked here so they cannot drift).
        assertEquals(Intent.ACTION_VIEW, spec.action)
        assertEquals("application/vnd.android.package-archive", spec.mimeType)
        assertTrue(spec.hasFlag(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        assertTrue(spec.hasFlag(Intent.FLAG_ACTIVITY_NEW_TASK))

        val legacy = InstallSpec.legacy
        assertEquals(Intent.ACTION_INSTALL_PACKAGE, legacy.action)
        assertEquals("application/vnd.android.package-archive", legacy.mimeType)
        assertTrue(legacy.hasFlag(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    @Test
    fun downloadCheckRejectsShortOrMismatchedFiles() {
        val expected = 6_972_200L
        assertEquals(null, DownloadCheck.verify(expected, expected, expected))
        // A cut-off transfer: fewer bytes than Content-Length.
        assertNotNull(DownloadCheck.verify(3_000_000, expected, expected))
        // Bytes match Content-Length but not the release asset size.
        assertNotNull(DownloadCheck.verify(6_972_200, 6_972_200, 7_000_000))
        // Nothing usable at all.
        assertNotNull(DownloadCheck.verify(10, 0, 0))
        // Servers that use chunked encoding give no Content-Length; the asset size still decides.
        assertEquals(null, DownloadCheck.verify(expected, 0, expected))
        assertNotNull(DownloadCheck.verify(expected, 0, expected + 1))
    }

    @Test
    fun cacheBusterMakesEveryDownloadUrlUnique() {
        val base = "https://github.com/o/r/releases/download/v1.0.2/local-ai-agent-1.0.2.apk"
        assertEquals("$base?t=1700000000000", DownloadUrl.withCacheBuster(base, 1_700_000_000_000L))
        val signed = "https://objects.githubusercontent.com/x?sig=abc"
        assertEquals("$signed&t=42", DownloadUrl.withCacheBuster(signed, 42))
        assertTrue(DownloadUrl.hasCacheBuster(DownloadUrl.withCacheBuster(base, 1)))
        assertFalse(DownloadUrl.hasCacheBuster(base))
        assertFalse(DownloadUrl.hasCacheBuster("$base?token=1"))
    }

    @Test
    fun digestParsesGitHubSha256PrefixAndHashesFiles() {
        val hex = "41eef14ffbe41e4cc1751ac838e0985d5c9bf80c509b4b4c6f276979f24a2018"
        assertEquals(hex, ApkDigest.normalized("sha256:$hex"))
        assertEquals(hex, ApkDigest.normalized(hex.uppercase()))
        assertNull(ApkDigest.normalized("sha256:abc"))
        assertNull(ApkDigest.normalized(null))
        assertNull(ApkDigest.normalized("md5:$hex"))
        assertFalse(ApkDigest.matches(hex, hex.reversed()))

        val file = temp.newFile("sample.apk").apply { writeText("PK\u0003\u0004 hello") }
        val sha = ApkDigest.sha256(file)
        assertEquals(64, sha.length)
        assertEquals(sha, ApkDigest.sha256(file))
        assertTrue(ApkDigest.matches("sha256:$sha", sha))
        assertFalse(ApkDigest.matches(hex, sha))
    }

    @Test
    fun releaseAssetCarriesDigest() {
        val json = """
        {
          "tag_name": "v1.0.2",
          "assets": [
            {
              "name": "local-ai-agent-1.0.2.apk",
              "browser_download_url": "https://github.com/o/r/releases/download/v1.0.2/local-ai-agent-1.0.2.apk",
              "size": 4200000,
              "content_type": "application/vnd.android.package-archive",
              "digest": "sha256:41eef14ffbe41e4cc1751ac838e0985d5c9bf80c509b4b4c6f276979f24a2018"
            }
          ]
        }
        """.trimIndent()
        val asset = GitHubRelease.parse(json).apkAsset()
        assertNotNull(asset)
        assertEquals(4_200_000L, asset!!.size)
        assertEquals("41eef14ffbe41e4cc1751ac838e0985d5c9bf80c509b4b4c6f276979f24a2018", asset.sha256)
    }
}
