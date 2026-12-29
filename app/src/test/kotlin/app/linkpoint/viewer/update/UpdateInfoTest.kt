package app.linkpoint.viewer.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class UpdateInfoTest {

    // ---- runFromVersion -------------------------------------------------

    @Test
    fun `run parses from a v-prefixed tag`() {
        assertEquals(15, runFromVersion("v2.0.0.15"))
    }

    @Test
    fun `run parses without the v prefix`() {
        assertEquals(15, runFromVersion("2.0.0.15"))
        assertEquals(7, runFromVersion("2.0.0.007"))
    }

    @Test
    fun `run is null for missing or malformed versions`() {
        assertNull(runFromVersion(null))
        assertNull(runFromVersion(""))
        assertNull(runFromVersion("v"))
        assertNull(runFromVersion("garbage"))
        assertNull(runFromVersion("v2.0.0.x"))
        assertNull(runFromVersion("2.0.0."))
    }

    // ---- installedRun ---------------------------------------------------

    @Test
    fun `installed run comes from a CI-stamped version name`() {
        assertEquals(27, installedRun("2.0.0.27", 1027))
        assertEquals(15, installedRun("2.0.0.15", 1015))
        assertEquals(11, installedRun("v2.0.0.11", 1011))
    }

    @Test
    fun `installed run falls back to versionCode minus 1000`() {
        assertEquals(15, installedRun(null, 1015))
        assertEquals(7, installedRun("unparseable", 1007))
        assertEquals(15, installedRun("2.0.0", 1015))
    }

    @Test
    fun `2-0-x display name falls back to versionCode minus 1000`() {
        // Version roll (Joe, Dec 5): run 103 stamps display name 2.0.1 with
        // versionCode 1103 while tags stay v2.0.0.<run>. The parser reads
        // "2.0.1" as run 1 and versionNameHasRun is false (2 dots), so the
        // versionCode fallback must land on the real run.
        assertEquals(103, installedRun("2.0.1", 1103))
        assertEquals(104, installedRun("2.0.2", 1104))
    }

    @Test
    fun `display version roll boundary keeps installed run from versionCode`() {
        // Joe, Dec 19, 2026: n = run - 102; 2.0.999 (n=999, run 1101,
        // versionCode 2101) rolls to 2.1.0 (n=1000, run 1102, code 2102),
        // never 2.0.1000. Three-part names carry no run, so the versionCode
        // fallback must land on the real run on both sides of the roll.
        assertEquals(1101, installedRun("2.0.999", 2101))
        assertEquals(1102, installedRun("2.1.0", 2102))
        assertTrue(
            isUpdateAvailable(
                release("v2.0.0.1102"),
                installedRun = installedRun("2.0.999", 2101),
                skippedTag = "",
            ),
        )
        assertFalse(
            isUpdateAvailable(
                release("v2.0.0.1102"),
                installedRun = installedRun("2.1.0", 2102),
                skippedTag = "",
            ),
        )
    }

    @Test
    fun `dev build is run zero`() {
        // Plain local defaults: versionName "2.0.0", versionCode 1.
        assertEquals(0, installedRun("2.0.0", 1))
        assertEquals(0, installedRun(null, 1))
        assertEquals(0, installedRun(null, 999))
    }

    // ---- selectApkAsset -------------------------------------------------

    private fun asset(
        name: String,
        downloadUrl: String = "https://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.15/$name",
    ) = ReleaseAsset(
        name = name,
        downloadUrl = downloadUrl,
        sizeBytes = 123L,
        sha256 = null,
    )

    @Test
    fun `apk asset is selected among other assets`() {
        val assets = listOf(asset("checksums.txt"), asset("Linkpoint-2.0.0.15.apk"), asset("mapping.zip"))
        assertEquals("Linkpoint-2.0.0.15.apk", selectApkAsset(assets)?.name)
    }

    @Test
    fun `selectApkAsset ignores symbol zip and sha256 release assets`() {
        val assets = listOf(
            asset("Linkpoint-2.0.1.apk.sha256"),
            asset("Linkpoint-2.0.1-mapping.zip"),
            asset("Linkpoint-2.0.1-mapping.zip.sha256"),
            asset("Linkpoint-2.0.1-native-symbols.zip"),
            asset("Linkpoint-2.0.1-native-symbols.zip.sha256"),
            asset("Linkpoint-2.0.1.apk"),
        )
        assertEquals("Linkpoint-2.0.1.apk", selectApkAsset(assets)?.name)

        val nonApkAssets = listOf(
            asset("Linkpoint-2.0.1.apk.sha256"),
            asset("Linkpoint-2.0.1-mapping.zip"),
            asset("Linkpoint-2.0.1-mapping.zip.sha256"),
            asset("Linkpoint-2.0.1-native-symbols.zip"),
            asset("Linkpoint-2.0.1-native-symbols.zip.sha256"),
        )
        assertNull(selectApkAsset(nonApkAssets))
    }

    @Test
    fun `apk match is case-insensitive and first wins`() {
        val assets = listOf(asset("A.APK"), asset("B.apk"))
        assertEquals("A.APK", selectApkAsset(assets)?.name)
    }

    @Test
    fun `no apk asset yields null`() {
        assertNull(selectApkAsset(listOf(asset("notes.txt"))))
        assertNull(selectApkAsset(emptyList()))
    }

    @Test
    fun `selectApkAsset skips Wear OS apks even when listed before phone apk`() {
        val mixedAssets = listOf(
            asset("Linkpoint-Wear-2.0.586.apk"),
            asset("Linkpoint-Wear-2.0.586.apk.sha256"),
            asset("Linkpoint-2.0.586-wear.apk"),
            asset("wear-release.apk"),
            asset("LINKPOINT-WEAR-2.0.586.APK"),
            asset("Linkpoint-2.0.586.apk"),
            asset("Linkpoint-2.0.586.apk.sha256"),
        )
        assertEquals("Linkpoint-2.0.586.apk", selectApkAsset(mixedAssets)?.name)
        assertTrue(isWearApkAssetName("Linkpoint-Wear-2.0.586.apk"))
        assertTrue(isWearApkAssetName("Linkpoint-2.0.586-wear.apk"))
        assertTrue(isWearApkAssetName("wear-release.apk"))
        assertFalse(isWearApkAssetName("Linkpoint-2.0.586.apk"))

        val wearOnlyAssets = listOf(
            asset("Linkpoint-Wear-2.0.586.apk"),
            asset("Linkpoint-Wear-2.0.586.apk.sha256"),
            asset("Linkpoint-2.0.586-wear.apk"),
        )
        assertNull(selectApkAsset(wearOnlyAssets))
    }

    @Test
    fun `parseReleaseJson ignores Wear OS apk listed first and picks phone apk`() {
        val json = """
            {"tag_name":"v2.0.0.689","name":"Linkpoint 2.0.587","assets":[
              {"name":"Linkpoint-Wear-2.0.587.apk","size":1234567,
               "browser_download_url":"https://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.689/Linkpoint-Wear-2.0.587.apk"},
              {"name":"Linkpoint-Wear-2.0.587.apk.sha256","size":96,
               "browser_download_url":"https://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.689/Linkpoint-Wear-2.0.587.apk.sha256"},
              {"name":"Linkpoint-2.0.587.apk","size":45927654,
               "browser_download_url":"https://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.689/Linkpoint-2.0.587.apk"},
              {"name":"Linkpoint-2.0.587.apk.sha256","size":91,
               "browser_download_url":"https://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.689/Linkpoint-2.0.587.apk.sha256"}
            ]}
        """.trimIndent()
        val info = parseReleaseJson(json)
        assertNotNull(info)
        assertEquals("Linkpoint-2.0.587.apk", info?.apk?.name)
        assertEquals(45_927_654L, info?.apk?.sizeBytes)
    }

    // ---- isUpdateAvailable ----------------------------------------------

    private fun release(tag: String, apk: ReleaseAsset? = asset("Linkpoint.apk")) = ReleaseInfo(
        tag = tag,
        name = null,
        run = runFromVersion(tag),
        apk = apk,
    )

    @Test
    fun `newer release is an update`() {
        assertTrue(isUpdateAvailable(release("v2.0.0.15"), installedRun = 11, skippedTag = ""))
    }

    @Test
    fun `2-0-1 release tag is offered to a device on 2-0-0-102`() {
        // Same roll: the device on 2.0.0.102 (run 102) must be offered the
        // v2.0.0.103 tag carrying display name 2.0.1.
        assertTrue(
            isUpdateAvailable(
                release("v2.0.0.103"),
                installedRun = installedRun("2.0.0.102", 1102),
                skippedTag = "",
            ),
        )
    }

    @Test
    fun `next 2-0-0-run tag is offered to a device on 2-0-1`() {
        // And a device already on 2.0.1 (installed run 103 via the
        // versionCode fallback) must be offered v2.0.0.104.
        assertTrue(
            isUpdateAvailable(
                release("v2.0.0.104"),
                installedRun = installedRun("2.0.1", 1103),
                skippedTag = "",
            ),
        )
    }

    @Test
    fun `equal or older release is not an update`() {
        assertFalse(isUpdateAvailable(release("v2.0.0.15"), installedRun = 15, skippedTag = ""))
        assertFalse(isUpdateAvailable(release("v2.0.0.9"), installedRun = 15, skippedTag = ""))
    }

    @Test
    fun `skipped tag does not pop but a newer one does`() {
        assertFalse(isUpdateAvailable(release("v2.0.0.15"), installedRun = 11, skippedTag = "v2.0.0.15"))
        assertTrue(isUpdateAvailable(release("v2.0.0.16"), installedRun = 11, skippedTag = "v2.0.0.15"))
    }

    @Test
    fun `release without apk or run is not an update`() {
        assertFalse(isUpdateAvailable(release("v2.0.0.15", apk = null), installedRun = 11, skippedTag = ""))
        assertFalse(isUpdateAvailable(release("nightly"), installedRun = 0, skippedTag = ""))
    }

    @Test
    fun `dev build sees every published release as an update`() {
        assertTrue(isUpdateAvailable(release("v2.0.0.11"), installedRun = installedRun("2.0.0", 1), skippedTag = ""))
    }

    // ---- parseReleaseJson -----------------------------------------------

    @Test
    fun `parses a realistic latest-release payload`() {
        val info = parseReleaseJson(LATEST_RELEASE_JSON)
        assertEquals("v2.0.0.15", info?.tag)
        assertEquals("Linkpoint v2.0.0.15", info?.name)
        assertEquals(15, info?.run)
        val apk = info?.apk
        assertEquals("Linkpoint-2.0.0.15.apk", apk?.name)
        assertEquals(45_927_654L, apk?.sizeBytes)
        assertEquals(
            "https://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.15/Linkpoint-2.0.0.15.apk",
            apk?.downloadUrl,
        )
        assertEquals(
            "8dde71774e4f1b8825816721dbb5eb2aca73251a672f90010d48ecd80d880995",
            apk?.sha256,
        )
    }

    @Test
    fun `payload without a digest parses with a null checksum`() {
        val json = """
            {"tag_name":"v2.0.0.16","name":null,"assets":[
              {"name":"Linkpoint-2.0.0.16.apk","size":100,
               "browser_download_url":"https://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.16/Linkpoint-2.0.0.16.apk"}
            ]}
        """.trimIndent()
        val info = parseReleaseJson(json)
        assertEquals(16, info?.run)
        assertNull(info?.name)
        assertNotNull(info?.apk)
        assertNull(info?.apk?.sha256)
    }

    @Test
    fun `payload with no apk asset yields a release with no apk`() {
        val json = """
            {"tag_name":"v2.0.0.15","name":"Linkpoint v2.0.0.15","assets":[
              {"name":"checksums.txt","size":96,
               "browser_download_url":"https://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.15/checksums.txt"}
            ]}
        """.trimIndent()
        val info = parseReleaseJson(json)
        assertEquals("v2.0.0.15", info?.tag)
        assertNull(info?.apk)
        assertFalse(isUpdateAvailable(info!!, installedRun = 0, skippedTag = ""))
    }

    @Test
    fun `parseReleaseJson and selectApkAsset reject traversal names and untrusted URLs`() {
        val badNames = listOf(
            "../escaped.apk",
            "sub/dir.apk",
            "sub\\dir.apk",
            ".hidden.apk",
            "foo..bar.apk",
            "evil\u0000.apk",
            ".apk",
            "",
        )
        for (bad in badNames) {
            assertFalse("Expected unsafe name '$bad' to be rejected", isSafeApkAssetName(bad))
            assertNull(
                "Expected selectApkAsset to reject '$bad'",
                selectApkAsset(
                    listOf(
                        asset(
                            name = bad,
                            downloadUrl = "https://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.15/Linkpoint.apk",
                        ),
                    ),
                ),
            )
        }

        val badUrls = listOf(
            "http://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.15/Linkpoint.apk",
            "https://example.invalid/Linkpoint.apk",
            "https://github.com.evil.example/Linkpoint.apk",
            "https://github.com@evil.example/Linkpoint.apk",
            "file:///tmp/Linkpoint.apk",
        )
        for (badUrl in badUrls) {
            assertFalse("Expected URL '$badUrl' to be rejected", isAllowedUpdateDownloadUrl(badUrl))
            assertNull(
                "Expected selectApkAsset to reject URL '$badUrl'",
                selectApkAsset(listOf(asset("Linkpoint-2.0.0.15.apk", downloadUrl = badUrl))),
            )
        }

        val json = """
            {"tag_name":"v2.0.0.20","name":"Linkpoint v2.0.0.20","assets":[
              {"name":"../escaped.apk","size":100,
               "browser_download_url":"https://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.20/Linkpoint.apk"},
              {"name":"sub/dir.apk","size":100,
               "browser_download_url":"https://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.20/Linkpoint.apk"},
              {"name":"Linkpoint-http.apk","size":100,
               "browser_download_url":"http://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.20/Linkpoint.apk"},
              {"name":"Linkpoint-untrusted.apk","size":100,
               "browser_download_url":"https://example.invalid/Linkpoint.apk"}
            ]}
        """.trimIndent()
        val info = parseReleaseJson(json)
        assertNotNull(info)
        assertNull("All unsafe/untrusted assets must be filtered out", info?.apk)
    }

    @Test
    fun `parseReleaseJson accepts all allowlisted GitHub download hosts`() {
        for (host in ALLOWED_UPDATE_DOWNLOAD_HOSTS) {
            val json = """
                {"tag_name":"v2.0.0.21","name":"Linkpoint v2.0.0.21","assets":[
                  {"name":"Linkpoint-2.0.0.21.apk","size":1234,
                   "browser_download_url":"https://$host/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.21/Linkpoint-2.0.0.21.apk"}
                ]}
            """.trimIndent()
            val info = parseReleaseJson(json)
            assertNotNull("Expected host $host to be accepted", info?.apk)
            assertEquals("Linkpoint-2.0.0.21.apk", info?.apk?.name)
        }
    }

    @Test
    fun `resolveUpdateApkFile enforces canonical containment inside updatesDir`() {
        val updatesDir = Files.createTempDirectory("linkpoint-containment-test").toFile()
        try {
            val valid = UpdateController.resolveUpdateApkFile(updatesDir, "Linkpoint-2.0.0.15.apk")
            assertEquals(updatesDir.canonicalFile, valid.parentFile)
            assertEquals("Linkpoint-2.0.0.15.apk", valid.name)

            for (badName in listOf("../escaped.apk", "sub/dir.apk", "sub\\dir.apk", ".hidden.apk")) {
                val _ = assertThrows(IllegalArgumentException::class.java) {
                    val _ = UpdateController.resolveUpdateApkFile(updatesDir, badName)
                }
            }
        } finally {
            updatesDir.deleteRecursively()
        }
    }

    @Test
    fun `malformed payloads parse to null`() {
        assertNull(parseReleaseJson("not json"))
        assertNull(parseReleaseJson(""))
        assertNull(parseReleaseJson("{}"))
        assertNull(parseReleaseJson("""{"name":"no tag here","assets":[]}"""))
    }

    // ---- download progress state ----------------------------------------

    @Test
    fun `downloading state reports fraction and percent`() {
        val s = UpdateUiState.Downloading(release("v2.0.0.15"), downloaded = 25L, total = 200L)
        assertEquals(0.125f, s.fraction, 0.0001f)
        assertEquals(12, s.percent)
        val unknown = UpdateUiState.Downloading(release("v2.0.0.15"), downloaded = 10L, total = -1L)
        assertEquals(0f, unknown.fraction, 0.0001f)
        assertEquals(0, unknown.percent)
    }

    // ---- pruneUpdateApks ------------------------------------------------

    @Test
    fun `pruneUpdateApks removes stale apks and preserves kept pending apk`() {
        val updatesDir = Files.createTempDirectory("linkpoint-updates-test").toFile()
        try {
            val oldApk = File(updatesDir, "Linkpoint-2.0.0.14.apk").apply { writeBytes(ByteArray(128) { 1 }) }
            val activeApk = File(updatesDir, "Linkpoint-2.0.0.15.apk").apply { writeBytes(ByteArray(256) { 2 }) }
            val stalePartial = File(updatesDir, "Linkpoint-2.0.0.13.apk.part").apply { writeBytes(ByteArray(64) { 3 }) }

            val deletedKeepingActive = UpdateController.pruneUpdateApks(updatesDir, keepFile = activeApk)
            assertEquals(2, deletedKeepingActive)
            assertFalse("Old APK must be removed", oldApk.exists())
            assertFalse("Stale partial file must be removed", stalePartial.exists())
            assertTrue("Pending APK must be preserved when keepFile is specified", activeApk.exists())

            val deletedAll = UpdateController.pruneUpdateApks(updatesDir)
            assertEquals(1, deletedAll)
            assertFalse("Pending APK must be removed on full sweep", activeApk.exists())
        } finally {
            updatesDir.deleteRecursively()
        }
    }

    @Test
    fun `pruneUpdateApks handles missing directory safely`() {
        val missingDir = File(System.getProperty("java.io.tmpdir"), "linkpoint-nonexistent-updates-${System.nanoTime()}")
        assertEquals(0, UpdateController.pruneUpdateApks(missingDir))
    }

    private companion object {
        /** Trimmed shape of the real `GET /releases/latest` payload for v2.0.0.15. */
        val LATEST_RELEASE_JSON = """
            {
              "url": "https://api.github.com/repos/Kaleaon/Linkpoint-Android/releases/246810121",
              "assets_url": "https://api.github.com/repos/Kaleaon/Linkpoint-Android/releases/246810121/assets",
              "html_url": "https://github.com/Kaleaon/Linkpoint-Android/releases/tag/v2.0.0.15",
              "id": 246810121,
              "node_id": "RE_kwDOExample15",
              "tag_name": "v2.0.0.15",
              "target_commitish": "main",
              "name": "Linkpoint v2.0.0.15",
              "draft": false,
              "prerelease": false,
              "created_at": "2026-12-01T18:40:00Z",
              "published_at": "2026-12-01T18:54:00Z",
              "assets": [
                {
                  "url": "https://api.github.com/repos/Kaleaon/Linkpoint-Android/releases/assets/300111222",
                  "id": 300111222,
                  "node_id": "RA_kwDOExampleAPK",
                  "name": "Linkpoint-2.0.0.15.apk",
                  "label": "",
                  "content_type": "application/vnd.android.package-archive",
                  "state": "uploaded",
                  "size": 45927654,
                  "digest": "sha256:8dde71774e4f1b8825816721dbb5eb2aca73251a672f90010d48ecd80d880995",
                  "download_count": 3,
                  "created_at": "2026-12-01T18:54:10Z",
                  "updated_at": "2026-12-01T18:54:10Z",
                  "browser_download_url": "https://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.15/Linkpoint-2.0.0.15.apk"
                },
                {
                  "url": "https://api.github.com/repos/Kaleaon/Linkpoint-Android/releases/assets/300111223",
                  "id": 300111223,
                  "node_id": "RA_kwDOExampleSUM",
                  "name": "checksums.txt",
                  "label": "",
                  "content_type": "text/plain",
                  "state": "uploaded",
                  "size": 96,
                  "download_count": 0,
                  "created_at": "2026-12-01T18:54:10Z",
                  "updated_at": "2026-12-01T18:54:10Z",
                  "browser_download_url": "https://github.com/Kaleaon/Linkpoint-Android/releases/download/v2.0.0.15/checksums.txt"
                }
              ],
              "tarball_url": "https://api.github.com/repos/Kaleaon/Linkpoint-Android/tarball/v2.0.0.15",
              "zipball_url": "https://api.github.com/repos/Kaleaon/Linkpoint-Android/zipball/v2.0.0.15",
              "body": "Automated release from CI."
            }
        """.trimIndent()
    }
}
