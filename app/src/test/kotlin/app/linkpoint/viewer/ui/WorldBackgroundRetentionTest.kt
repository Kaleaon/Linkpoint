package app.linkpoint.viewer.ui

import android.content.SharedPreferences
import app.linkpoint.viewer.data.Prefs
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private class BackgroundRetentionSharedPreferences : SharedPreferences {
    private val store = LinkedHashMap<String, Any?>()

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(store)

    override fun getString(
        key: String?,
        defValue: String?,
    ): String? = (store[key] as? String) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(
        key: String?,
        defValues: MutableSet<String>?,
    ): MutableSet<String>? = (store[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(
        key: String?,
        defValue: Int,
    ): Int = (store[key] as? Int) ?: defValue

    override fun getLong(
        key: String?,
        defValue: Long,
    ): Long = (store[key] as? Long) ?: defValue

    override fun getFloat(
        key: String?,
        defValue: Float,
    ): Float = (store[key] as? Float) ?: defValue

    override fun getBoolean(
        key: String?,
        defValue: Boolean,
    ): Boolean = (store[key] as? Boolean) ?: defValue

    override fun contains(key: String?): Boolean = store.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val staged = LinkedHashMap<String, Any?>()
        private val removals = HashSet<String>()
        private var clearAll = false

        override fun putString(
            key: String,
            value: String?,
        ): SharedPreferences.Editor = apply {
            if (value == null) {
                removals += key
            } else {
                removals -= key
                staged[key] = value
            }
        }

        override fun putStringSet(
            key: String,
            values: MutableSet<String>?,
        ): SharedPreferences.Editor = apply {
            if (values == null) {
                removals += key
            } else {
                removals -= key
                staged[key] = values.toSet()
            }
        }

        override fun putInt(
            key: String,
            value: Int,
        ): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }

        override fun putLong(
            key: String,
            value: Long,
        ): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }

        override fun putFloat(
            key: String,
            value: Float,
        ): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }

        override fun putBoolean(
            key: String,
            value: Boolean,
        ): SharedPreferences.Editor = apply {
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

class WorldBackgroundRetentionTest {
    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun `keepWorldSceneInBackground defaults to true and persists updates`() {
        val sp = BackgroundRetentionSharedPreferences()
        val prefs = Prefs(sp)

        assertTrue("Background 3D scene retention should default to on", prefs.keepWorldSceneInBackground)

        prefs.keepWorldSceneInBackground = false
        assertFalse(Prefs(sp).keepWorldSceneInBackground)

        prefs.keepWorldSceneInBackground = true
        assertTrue(Prefs(sp).keepWorldSceneInBackground)
    }

    @Test
    fun `root keeps WorldScreen warm in background via movableContentOf and pauses cleanly on hidden tabs`() {
        val rootSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()
        val worldSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText()
        val graphicsSrc =
            resolveAppFile(
                "src/main/kotlin/app/linkpoint/viewer/ui/GraphicsSettingsSection.kt",
            ).readText()
        val hostSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()

        assertTrue(Regex("""val worldViewport\s*=\s*remember\(host\)""").containsMatchIn(rootSrc))
        assertTrue(rootSrc.contains("movableContentOf"))
        assertTrue(rootSrc.contains("if (currentDestination != NavDestination.WORLD && mountWorldViewport)"))
        assertTrue(rootSrc.contains("worldViewport(false, false, toggleZen)"))

        assertTrue(worldSrc.contains("isActive: Boolean = true"))
        assertTrue(worldSrc.contains("if (isActive) View.VISIBLE else View.GONE"))
        assertTrue(worldSrc.contains("BackHandler(enabled = isActive &&"))
        assertTrue(
            worldSrc.contains("DisposableEffect(owner, isActive, renderer, keepWorldInBackground, batterySaver)"),
        )
        assertTrue(worldSrc.contains("DisposableEffect(renderer)"))
        assertTrue(worldSrc.contains("LaunchedEffect(isActive)"))

        assertTrue(hostSrc.contains("keepWorldSceneInBackground"))
        assertTrue(hostSrc.contains("setKeepWorldSceneInBackground"))
        assertTrue(graphicsSrc.contains("settings_keep_world_background_toggle"))
        assertTrue(graphicsSrc.contains("host.setKeepWorldSceneInBackground"))
    }
}
