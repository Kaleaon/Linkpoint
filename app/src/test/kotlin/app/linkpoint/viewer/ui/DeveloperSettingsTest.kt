package app.linkpoint.viewer.ui

import android.content.SharedPreferences
import app.linkpoint.core.diagnostics.MouselookSelfVisibility
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.SettingsBackupCodec
import app.linkpoint.viewer.data.SettingsBackupParseResult
import app.linkpoint.viewer.data.SettingsCategory
import app.linkpoint.viewer.diagnostics.AutoBugReporter
import app.linkpoint.viewer.diagnostics.BugReportSaveResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

private class InMemorySharedPreferences : SharedPreferences {
    private val store = LinkedHashMap<String, Any?>()

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(store)
    override fun getString(key: String?, defValue: String?): String? = (store[key] as? String) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (store[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = (store[key] as? Int) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = (store[key] as? Long) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = (store[key] as? Float) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = (store[key] as? Boolean) ?: defValue
    override fun contains(key: String?): Boolean = store.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val staged = LinkedHashMap<String, Any?>()
        private val removals = HashSet<String>()
        private var clearAll = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
            if (value == null) {
                removals += key
            } else {
                removals -= key
                staged[key] = value
            }
        }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (values == null) {
                removals += key
            } else {
                removals -= key
                staged[key] = values.toSet()
            }
        }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }
        override fun remove(key: String): SharedPreferences.Editor = apply {
            staged.remove(key)
            removals += key
        }
        override fun clear(): SharedPreferences.Editor = apply {
            clearAll = true
            staged.clear()
            removals.clear()
        }
        override fun commit(): Boolean {
            flush()
            return true
        }
        override fun apply() {
            flush()
        }
        private fun flush() {
            if (clearAll) store.clear()
            for (k in removals) store.remove(k)
            store.putAll(staged)
        }
    }

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit
}

class DeveloperSettingsTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun `developer settings preferences default safely and persist updates`() {
        val sp = InMemorySharedPreferences()
        val prefs = Prefs(sp)

        assertFalse("3D diagnostic HUD should default to off", prefs.developerModeEnabled)
        assertFalse("Performance monitor overlay should default to off", prefs.performanceMonitorEnabled)
        assertFalse("Compact render stats strip should default to off", prefs.showRenderStats)
        assertFalse("File log auto-export should default to off", prefs.bugAutoSaveDownloadsEnabled)
        assertTrue("Hide self in Mouselook should default to on", prefs.hideSelfInMouselook)

        prefs.developerModeEnabled = true
        prefs.performanceMonitorEnabled = true
        prefs.showRenderStats = true
        prefs.bugAutoSaveDownloadsEnabled = true
        prefs.hideSelfInMouselook = false

        val reloaded = Prefs(sp)
        assertTrue(reloaded.developerModeEnabled)
        assertTrue(reloaded.performanceMonitorEnabled)
        assertTrue(reloaded.showRenderStats)
        assertTrue(reloaded.bugAutoSaveDownloadsEnabled)
        assertFalse(reloaded.hideSelfInMouselook)
        assertEquals(MouselookSelfVisibility.SHOW_ALL, reloaded.mouselookSelfVisibility)
    }

    @Test
    fun `mouselook self visibility defaults, persists all modes, migrates legacy boolean, and round-trips backup`() {
        // Default on fresh install is HIDE_ALL
        val freshSp = InMemorySharedPreferences()
        val freshPrefs = Prefs(freshSp)
        assertEquals(MouselookSelfVisibility.HIDE_ALL, freshPrefs.mouselookSelfVisibility)
        assertTrue(freshPrefs.hideSelfInMouselook)

        // Legacy migration: hide_self_in_mouselook=false -> SHOW_ALL
        val legacyFalseSp = InMemorySharedPreferences().apply {
            edit().putBoolean("hide_self_in_mouselook", false).apply()
        }
        assertEquals(MouselookSelfVisibility.SHOW_ALL, Prefs(legacyFalseSp).mouselookSelfVisibility)

        // Legacy migration: hide_self_in_mouselook=true -> HIDE_ALL
        val legacyTrueSp = InMemorySharedPreferences().apply {
            edit().putBoolean("hide_self_in_mouselook", true).apply()
        }
        assertEquals(MouselookSelfVisibility.HIDE_ALL, Prefs(legacyTrueSp).mouselookSelfVisibility)

        // Persist HIDE_HEAD_ONLY and reload
        freshPrefs.mouselookSelfVisibility = MouselookSelfVisibility.HIDE_HEAD_ONLY
        val reloaded = Prefs(freshSp)
        assertEquals(MouselookSelfVisibility.HIDE_HEAD_ONLY, reloaded.mouselookSelfVisibility)
        assertTrue(reloaded.hideSelfInMouselook)

        // Backup and restore round-trip preserves HIDE_HEAD_ONLY
        val exportedDoc = reloaded.exportSettingsBackup(
            categories = setOf(SettingsCategory.CONTROLS_AUDIO),
            appVersion = "test",
        )
        val encodedJson = SettingsBackupCodec.encode(exportedDoc)
        val parsed = SettingsBackupCodec.decode(encodedJson)
        assertTrue("Expected backup JSON to decode cleanly", parsed is SettingsBackupParseResult.Success)
        val restoredSp = InMemorySharedPreferences()
        val restoredPrefs = Prefs(restoredSp)
        val _ = restoredPrefs.importSettingsBackup(
            document = (parsed as SettingsBackupParseResult.Success).document,
            selectedCategories = setOf(SettingsCategory.CONTROLS_AUDIO),
        )
        assertEquals(MouselookSelfVisibility.HIDE_HEAD_ONLY, restoredPrefs.mouselookSelfVisibility)

        // Legacy backup JSON containing only hide_self_in_mouselook=false migrates to SHOW_ALL on restore
        val legacyBackupJson = """
            {
              "schemaVersion": 1,
              "exportedAtUtc": "2026-01-01T00:00:00Z",
              "appVersion": "legacy",
              "categories": {
                "controls_audio": {
                  "hide_self_in_mouselook": { "type": "boolean", "value": false }
                }
              }
            }
        """.trimIndent()
        val legacyParsed = SettingsBackupCodec.decode(legacyBackupJson)
        assertTrue("Expected legacy backup JSON to decode cleanly", legacyParsed is SettingsBackupParseResult.Success)
        val _ = restoredPrefs.importSettingsBackup(
            document = (legacyParsed as SettingsBackupParseResult.Success).document,
            selectedCategories = setOf(SettingsCategory.CONTROLS_AUDIO),
        )
        assertEquals(MouselookSelfVisibility.SHOW_ALL, restoredPrefs.mouselookSelfVisibility)
    }

    @Test
    fun `session log export redacts credentials and writes markdown to Downloads exporter`() {
        val reportsDir = Files.createTempDirectory("linkpoint-dev-log-export").toFile()
        try {
            val prefs = Prefs(InMemorySharedPreferences()).apply {
                bugAutoUploadEnabled = false
                bugUploadEndpoint = ""
            }
            val exported = CopyOnWriteArrayList<Pair<String, String>>()
            val reporter = AutoBugReporter(
                context = null,
                prefs = prefs,
                reportsDir = reportsDir,
                installDefaultHandler = false,
                downloadsExporter = { _, fileName, markdown ->
                    exported += fileName to markdown
                    BugReportSaveResult.Saved(fileName, "Downloads/Linkpoint/$fileName")
                },
                reportUploader = { endpoint, _, _ ->
                    throw AssertionError("Unexpected bug report upload to $endpoint in unit test")
                },
            )
            reporter.recordBreadcrumb(
                "settings",
                "Logged with password=SecretDevPass! token=tok_dev_12345 cap=https://sim1.agni.lindenlab.com:12043/cap/11112222-3333-4444-5555-666677778888",
            )

            val result = reporter.exportSessionLogToDownloads(
                ctx = null,
                extraDiagnosticsLines = listOf("3D Diagnostic HUD=true, Performance Overlay=true"),
            )

            assertTrue(result is BugReportSaveResult.Saved)
            assertEquals(1, exported.size)
            val (fileName, md) = exported.single()
            assertTrue(fileName.startsWith("linkpoint-session-log-"))
            assertTrue(fileName.endsWith(".md"))
            assertTrue(md.contains("3D Diagnostic HUD=true, Performance Overlay=true"))
            assertFalse("Exported log must redact passwords", md.contains("SecretDevPass!"))
            assertFalse("Exported log must redact tokens", md.contains("tok_dev_12345"))
            assertFalse("Exported log must redact capability UUIDs", md.contains("11112222-3333-4444-5555-666677778888"))
            assertTrue(reporter.lastDownloadsExport.value?.contains("Downloads/Linkpoint/") == true)
        } finally {
            reportsDir.deleteRecursively()
        }
    }

    @Test
    fun `developer settings screen, navigation wiring, and overlay follow theme and accessibility guardrails`() {
        val devScreenSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/DeveloperSettingsScreen.kt").readText()
        val perfOverlaySrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldPerformanceOverlay.kt").readText()
        val moreSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/MoreScreens.kt").readText() +
            "\n" + resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/SettingsScreen.kt").readText()
        val loginSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt").readText()
        val worldSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText()

        // Material 3 palette discipline: zero hardcoded Color(...) literals
        assertFalse("DeveloperSettingsScreen must not hardcode Color(...) literals", Regex("""\bColor\s*\(""").containsMatchIn(devScreenSrc))
        assertFalse("WorldPerformanceOverlay must not hardcode Color(...) literals", Regex("""\bColor\s*\(""").containsMatchIn(perfOverlaySrc))

        // Accessibility & touch targets
        assertTrue(devScreenSrc.contains("48.dp"))
        assertTrue(devScreenSrc.contains("contentDescription"))
        assertTrue(perfOverlaySrc.contains("48.dp"))
        assertTrue(perfOverlaySrc.contains("contentDescription"))

        // Required toggles & controls on DeveloperSettingsScreen
        assertTrue(devScreenSrc.contains("dev_settings_3d_hud_toggle"))
        assertTrue(devScreenSrc.contains("dev_settings_perf_monitor_toggle"))
        assertTrue(devScreenSrc.contains("dev_settings_file_log_export_toggle"))
        assertTrue(devScreenSrc.contains("dev_settings_export_session_log_button"))
        assertTrue(devScreenSrc.contains("dev_settings_export_all_reports_button"))
        assertTrue(devScreenSrc.contains("dev_settings_open_mcp_agent_button"))
        assertTrue(devScreenSrc.contains("onOpenMcpAgent"))
        assertTrue(devScreenSrc.contains("host.setDeveloperModeEnabled"))
        assertTrue(devScreenSrc.contains("host.setPerformanceMonitorEnabled"))
        assertTrue(devScreenSrc.contains("host.bugReporter.setAutoSaveToDownloadsEnabled"))

        // Settings menu entry & routing in both Settings paths (in-session MoreScreen + pre-login LoginScreen)
        assertTrue(moreSrc.contains("settings_open_developer_settings"))
        assertTrue(moreSrc.contains("MoreScreen.DEVELOPER_SETTINGS"))
        assertTrue(moreSrc.contains("DeveloperSettingsScreen("))
        assertTrue(loginSrc.contains("StartupOverlay.DEVELOPER_SETTINGS"))
        assertTrue(loginSrc.contains("DeveloperSettingsScreen("))

        // Live 3D WorldScreen wiring for both 3D Diagnostic HUD & Performance Monitor Overlay / Stats toggle
        assertTrue(worldSrc.contains("WorldPerformanceMonitorOverlay("))
        assertTrue(worldSrc.contains("world_render_stats_overlay"))
        assertTrue(worldSrc.contains("world_stats_toggle_chip"))
        assertTrue(worldSrc.contains("world_inspect_3d_button"))
        assertTrue(perfOverlaySrc.contains("world_performance_monitor_overlay"))
    }
}
