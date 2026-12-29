package app.linkpoint.viewer.data

import android.content.SharedPreferences
import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.PhotoLookFilter
import app.linkpoint.core.scene.SavedLookPreset
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.core.scene.ToneMapperCurve
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.removeSavedLookPreset
import app.linkpoint.viewer.upsertSavedLookPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private class PhototoolsInMemoryPrefs : SharedPreferences {
    val data = LinkedHashMap<String, Any?>()

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
    override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (data[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
    override fun contains(key: String?): Boolean = data.containsKey(key)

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
            apply()
            return true
        }
        override fun apply() {
            if (clearAll) data.clear()
            for (k in removals) data.remove(k)
            data.putAll(staged)
        }
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}

class PrefsPhototoolsPersistenceTest {

    @Test
    fun cameraBookmarksCinematicLookAndSavedLookPresetsSurviveColdRestart() {
        val sp = PhototoolsInMemoryPrefs()
        val firstRun = Prefs(sp)

        val bookmarks = listOf(
            CameraBookmark(
                id = "b1",
                name = "Portrait Close (20°, +15°)",
                yaw = 0.5f,
                pitch = 0.12f,
                distance = 2.6f,
                fovDegrees = 20f,
                mode = CameraMode.FOCUS,
                focusTarget = Vec3(128.5f, 129.2f, 26.8f),
                rollDegrees = 15f,
            ),
            CameraBookmark(
                id = "b2",
                name = "Plaza Wide (135°, 0°)",
                yaw = -1.2f,
                pitch = 0.35f,
                distance = 10f,
                fovDegrees = 135f,
                mode = CameraMode.FREE_PAN,
                freeOffset = Vec3(3.0f, -1.5f, 2.0f),
                rollDegrees = 0f,
            ),
        )
        val look = CinematicLookSettings(
            lookFilter = PhotoLookFilter.GOLDEN_FILM,
            toneMapper = ToneMapperCurve.ACES,
            exposureEv = 0.25f,
            contrast = 1.12f,
            saturation = 1.08f,
            temperature = 0.26f,
            tint = -0.08f,
            shadowsBalance = -0.12f,
            midtonesBalance = 0.04f,
            highlightsBalance = 0.18f,
            dofEnabled = true,
            dofFocusDistanceMeters = 3.5f,
            dofApertureFStop = 2.2f,
            isolateSelfOnly = false,
            studioBackdrop = StudioBackdropMode.WORLD,
        )
        val lookPresets = listOf(
            SavedLookPreset(id = "lp1", name = "My Sunset", settings = look),
        )

        firstRun.saveCameraBookmarks(bookmarks)
        firstRun.saveCinematicLook(look)
        firstRun.saveSavedLookPresets(lookPresets)

        // Simulate cold restart with a brand-new Prefs instance over the same backing store.
        val restarted = Prefs(sp)
        assertEquals(bookmarks, restarted.loadCameraBookmarks())
        assertEquals(look, restarted.loadCinematicLook())
        assertEquals(lookPresets, restarted.loadSavedLookPresets())
    }

    @Test
    fun malformedPhototoolsPrefsNeverCrashStartup() {
        val sp = PhototoolsInMemoryPrefs()
        sp.data["phototools_camera_bookmarks_json"] = "{corrupt"
        sp.data["phototools_cinematic_look_json"] = "not-json"
        sp.data["phototools_saved_look_presets_json"] = "[1, 2, 3]"

        val prefs = Prefs(sp)
        assertTrue(prefs.loadCameraBookmarks().isEmpty())
        assertEquals(CinematicLookSettings.DEFAULT, prefs.loadCinematicLook())
        assertTrue(prefs.loadSavedLookPresets().isEmpty())
    }

    @Test
    fun rendererAndDrawerContractsStayWired() {
        val appRoot = listOf(File("src/main/kotlin/app/linkpoint/viewer"), File("app/src/main/kotlin/app/linkpoint/viewer"))
            .first { it.isDirectory }

        val worldRendererSrc = File(appRoot, "world/WorldRenderer.kt").readText()
        assertTrue("WorldRenderer must cap frustum FOV at 165f", worldRendererSrc.contains(".coerceAtMost(165f)"))
        assertTrue("WorldRenderer must wire whiteBalance with tint", worldRendererSrc.contains(".whiteBalance(grade.temperature, grade.tint)"))
        assertTrue("WorldRenderer must wire shadowsMidtonesHighlights", worldRendererSrc.contains(".shadowsMidtonesHighlights("))

        val phototoolsSrc = File(appRoot, "ui/PhototoolsDrawer.kt").readText()
        assertTrue("PhototoolsDrawer must hoist sky state via host.phototoolsSkyState", phototoolsSrc.contains("host.phototoolsSkyState"))
        assertTrue("PhototoolsDrawer must include GLES notice tag", phototoolsSrc.contains("phototools_gles_notice"))
        assertTrue("PhototoolsDrawer must include roll slider tag", phototoolsSrc.contains("phototools_roll_slider"))
    }

    @Test
    fun savedLookPresetUpsertRejectsBlankNamesAndReplacesCaseInsensitiveDuplicates() {
        val warm = CinematicLookSettings(temperature = 0.35f, tint = -0.10f)
        val cool = CinematicLookSettings(temperature = -0.40f, shadowsBalance = -0.25f)

        assertNull(upsertSavedLookPreset(emptyList(), "", warm))
        assertNull(upsertSavedLookPreset(emptyList(), "   \t\n  ", warm))

        val initial = requireNotNull(upsertSavedLookPreset(emptyList(), "  Golden Hour  ", warm) { "id-1" })
        assertEquals(1, initial.size)
        assertEquals("Golden Hour", initial.single().name)
        assertEquals(warm, initial.single().settings)

        val replaced = requireNotNull(upsertSavedLookPreset(initial, "golden hour", cool) { "id-2" })
        assertEquals(1, replaced.size)
        assertEquals("id-2", replaced.single().id)
        assertEquals("golden hour", replaced.single().name)
        assertEquals(cool, replaced.single().settings)
    }

    @Test
    fun savedLookPresetUpsertCapsAt24MostRecentAndSurvivesPrefsRoundTrip() {
        var presets = emptyList<SavedLookPreset>()
        val total = SavedLookPreset.MAX_SAVED_LOOK_PRESETS + 3
        for (i in 1..total) {
            val look = CinematicLookSettings(
                temperature = ((i % 10) - 5) / 10f,
                highlightsBalance = 0.2f,
            )
            presets = requireNotNull(upsertSavedLookPreset(presets, "Look $i", look) { "id-$i" })
        }

        assertEquals(SavedLookPreset.MAX_SAVED_LOOK_PRESETS, presets.size)
        assertEquals("Look 4", presets.first().name)
        assertEquals("Look $total", presets.last().name)

        val sp = PhototoolsInMemoryPrefs()
        val prefs = Prefs(sp)
        prefs.saveSavedLookPresets(presets)
        val reloaded = Prefs(sp).loadSavedLookPresets()
        assertEquals(presets, reloaded)
        assertEquals("Look $total", reloaded.last().name)
    }

    @Test
    fun savedLookPresetDeleteRemovesMatchingIdAndSanitizesOutOfRangeSettings() {
        val unsanitized = CinematicLookSettings(
            temperature = 5f,
            tint = Float.NaN,
            shadowsBalance = -3f,
            midtonesBalance = 2f,
            highlightsBalance = Float.POSITIVE_INFINITY,
        )
        val p1 = requireNotNull(upsertSavedLookPreset(emptyList(), "First", unsanitized) { "id-1" })
        assertEquals(1f, p1.single().settings.temperature, 1e-6f)
        assertEquals(0f, p1.single().settings.tint, 1e-6f)
        assertEquals(-1f, p1.single().settings.shadowsBalance, 1e-6f)
        assertEquals(1f, p1.single().settings.midtonesBalance, 1e-6f)
        assertEquals(0f, p1.single().settings.highlightsBalance, 1e-6f)

        val p2 = requireNotNull(upsertSavedLookPreset(p1, "Second", CinematicLookSettings.DEFAULT) { "id-2" })
        val afterDelete = removeSavedLookPreset(p2, "id-1")
        assertEquals(1, afterDelete.size)
        assertEquals("id-2", afterDelete.single().id)
        assertEquals("Second", afterDelete.single().name)
    }
}
