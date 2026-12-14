package app.linkpoint.viewer.ui.components

import android.content.SharedPreferences
import android.os.Build
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.platform.AccessibilityManager
import app.linkpoint.core.mcp.McpPolicyController
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UndoSnackbarTimeoutTest {

    private class FakeComposeAccessibilityManager(
        private val recommendedMs: Long,
    ) : AccessibilityManager {
        var lastOriginalTimeoutMillis: Long? = null
        var lastContainsIcons: Boolean? = null
        var lastContainsText: Boolean? = null
        var lastContainsControls: Boolean? = null

        override fun calculateRecommendedTimeoutMillis(
            originalTimeoutMillis: Long,
            containsIcons: Boolean,
            containsText: Boolean,
            containsControls: Boolean,
        ): Long {
            lastOriginalTimeoutMillis = originalTimeoutMillis
            lastContainsIcons = containsIcons
            lastContainsText = containsText
            lastContainsControls = containsControls
            return recommendedMs
        }
    }

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun api29PlusQueriesComposeAccessibilityManagerWithTextAndControls() {
        val fakeA11y = FakeComposeAccessibilityManager(recommendedMs = 30_000L)

        val effective =
            resolveUndoSnackbarTimeoutMs(
                baseTimeoutMs = UNDO_SNACKBAR_TIMEOUT_MS,
                sdkInt = Build.VERSION_CODES.Q,
                composeAccessibilityManager = fakeA11y,
                isTouchExplorationEnabled = false,
            )

        assertEquals(30_000L, effective)
        assertEquals(UNDO_SNACKBAR_TIMEOUT_MS, fakeA11y.lastOriginalTimeoutMillis)
        assertEquals(false, fakeA11y.lastContainsIcons)
        assertEquals(true, fakeA11y.lastContainsText)
        assertEquals(true, fakeA11y.lastContainsControls)
    }

    @Test
    fun api29PlusNeverShrinksBelowBaseTimeout() {
        val fakeA11y = FakeComposeAccessibilityManager(recommendedMs = 1_000L)

        val effective =
            resolveUndoSnackbarTimeoutMs(
                baseTimeoutMs = UNDO_SNACKBAR_TIMEOUT_MS,
                sdkInt = Build.VERSION_CODES.Q,
                composeAccessibilityManager = fakeA11y,
            )

        assertEquals(UNDO_SNACKBAR_TIMEOUT_MS, effective)
    }

    @Test
    fun api26To28Applies15SecondFallbackWhenTouchExplorationIsActive() {
        val withTalkBack =
            resolveUndoSnackbarTimeoutMs(
                baseTimeoutMs = UNDO_SNACKBAR_TIMEOUT_MS,
                sdkInt = Build.VERSION_CODES.P,
                composeAccessibilityManager = null,
                isTouchExplorationEnabled = true,
            )
        assertEquals(UNDO_SNACKBAR_TOUCH_EXPLORATION_FALLBACK_MS, withTalkBack)
        assertTrue(withTalkBack >= 15_000L)

        val withoutTalkBack =
            resolveUndoSnackbarTimeoutMs(
                baseTimeoutMs = UNDO_SNACKBAR_TIMEOUT_MS,
                sdkInt = Build.VERSION_CODES.O,
                composeAccessibilityManager = null,
                isTouchExplorationEnabled = false,
            )
        assertEquals(UNDO_SNACKBAR_TIMEOUT_MS, withoutTalkBack)
    }

    @Test
    fun showUndoSnackbarExposesDismissActionOnlyWhenExtendedAndHonorsUndo() = runBlocking {
        val hostState = SnackbarHostState()
        val extendedA11y = FakeComposeAccessibilityManager(recommendedMs = 10_000L)
        var undoCalled = false

        val job =
            async {
                showUndoSnackbar(
                    hostState = hostState,
                    message = "Reset controls",
                    undoLabel = "Undo",
                    timeoutMs = UNDO_SNACKBAR_TIMEOUT_MS,
                    accessibilityManager = extendedA11y,
                    sdkInt = Build.VERSION_CODES.Q,
                ) {
                    undoCalled = true
                }
            }

        var current = hostState.currentSnackbarData
        var attempts = 0
        while (current == null && attempts < 50) {
            delay(10L)
            current = hostState.currentSnackbarData
            attempts++
        }
        assertNotNull("Snackbar must be shown", current)
        assertTrue(
            "Extended snackbar must expose explicit Dismiss action",
            current!!.visuals.withDismissAction,
        )
        current.performAction()

        assertTrue("performAction must return true and invoke onUndo", job.await())
        assertTrue(undoCalled)

        // Default 5s timeout does not show extra Dismiss action
        val defaultA11y = FakeComposeAccessibilityManager(recommendedMs = UNDO_SNACKBAR_TIMEOUT_MS)
        val defaultJob =
            async {
                showUndoSnackbar(
                    hostState = hostState,
                    message = "Reset shape",
                    undoLabel = "Undo",
                    timeoutMs = UNDO_SNACKBAR_TIMEOUT_MS,
                    accessibilityManager = defaultA11y,
                    sdkInt = Build.VERSION_CODES.Q,
                ) {}
            }
        current = hostState.currentSnackbarData
        attempts = 0
        while (current == null && attempts < 50) {
            delay(10L)
            current = hostState.currentSnackbarData
            attempts++
        }
        assertNotNull(current)
        assertFalse(
            "Default 5s snackbar must not enable redundant Dismiss action",
            current!!.visuals.withDismissAction,
        )
        current.dismiss()
        assertFalse(defaultJob.await())
    }

    @Test
    fun showUndoSnackbarUsesRegistryResolverForSharedCallSites() = runBlocking {
        val hostState = SnackbarHostState()
        val resolver: (Long) -> Long = { 15_000L }
        UndoSnackbarTimeoutRegistry.register(hostState, resolver)
        try {
            val job =
                async {
                    showUndoSnackbar(
                        hostState = hostState,
                        message = "Contact deleted",
                        undoLabel = "Undo",
                    ) {}
                }
            var current = hostState.currentSnackbarData
            var attempts = 0
            while (current == null && attempts < 50) {
                delay(10L)
                current = hostState.currentSnackbarData
                attempts++
            }
            assertNotNull(current)
            assertTrue(
                "Registry-scaled snackbar must expose Dismiss action without per-screen timeout params",
                current!!.visuals.withDismissAction,
            )
            current.dismiss()
            assertFalse(job.await())
        } finally {
            UndoSnackbarTimeoutRegistry.unregister(hostState, resolver)
        }
    }

    @Test
    fun linkpointSnackbarHostWiresAccessibilityManagerAnd48DpDismissButton() {
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/UndoSnackbar.kt")
        assertTrue(src.contains("LocalAccessibilityManager.current"))
        assertTrue(src.contains("isTouchExplorationEnabled"))
        assertTrue(src.contains("testTag(\"undo_snackbar_dismiss\")"))
        assertTrue(
            Regex("""defaultMinSize\s*\(\s*minWidth\s*=\s*48\.dp\s*,\s*minHeight\s*=\s*48\.dp\s*\)""")
                .findAll(src)
                .count() >= 2,
        )
    }

    @Test
    fun prefsMcpApprovalTimeoutMsPersistsAndClampsAcrossRestarts() {
        val backing = InMemorySharedPreferences()
        val prefs1 = Prefs(backing)
        assertEquals(McpPolicyController.DEFAULT_APPROVAL_TIMEOUT_MS, prefs1.mcpApprovalTimeoutMs)

        prefs1.mcpApprovalTimeoutMs = 450_000L
        val prefs2 = Prefs(backing)
        assertEquals(450_000L, prefs2.mcpApprovalTimeoutMs)

        prefs2.mcpApprovalTimeoutMs = 1_000L
        assertEquals(McpPolicyController.MIN_APPROVAL_TIMEOUT_MS, Prefs(backing).mcpApprovalTimeoutMs)

        prefs2.mcpApprovalTimeoutMs = 999_000L
        assertEquals(McpPolicyController.MAX_APPROVAL_TIMEOUT_MS, Prefs(backing).mcpApprovalTimeoutMs)
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = EditorImpl(data)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        private class EditorImpl(
            private val target: LinkedHashMap<String, Any?>,
        ) : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }

            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values?.toSet() }

            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }

            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }

            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }

            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }

            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }

            override fun clear() = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) target.clear()
                for ((k, v) in pending) {
                    if (v == null) target.remove(k) else target[k] = v
                }
            }
        }
    }
}
