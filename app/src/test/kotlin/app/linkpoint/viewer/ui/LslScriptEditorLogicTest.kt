package app.linkpoint.viewer.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class LslScriptEditorLogicTest {

    private fun readEditorSource(): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/LslScriptEditorDialog.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/LslScriptEditorDialog.kt"),
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("Could not locate LslScriptEditorDialog.kt from ${File(".").absolutePath}")
    }

    @Test
    fun canSaveBlocksWhileLoadingSavingOrLoadErrorPresent() {
        assertFalse(LslScriptEditorLogic.canSave(saving = false, loading = true, loadError = null))
        assertFalse(LslScriptEditorLogic.canSave(saving = true, loading = false, loadError = null))
        assertFalse(LslScriptEditorLogic.canSave(saving = false, loading = false, loadError = "connection timed out"))
        assertFalse(LslScriptEditorLogic.canSave(saving = true, loading = true, loadError = "timeout"))
        assertTrue(LslScriptEditorLogic.canSave(saving = false, loading = false, loadError = null))
    }

    @Test
    fun isDirtyRequiresLoadedSourceWithoutLoadErrorAndTracksEdits() {
        val initial = "default { state_entry() { llSay(0, \"Hi\"); } }"
        val edited = "default { state_entry() { llSay(0, \"Updated\"); } }"

        // Not loaded yet
        assertFalse(
            LslScriptEditorLogic.isDirty(
                hasLoadedSource = false,
                loadError = null,
                source = edited,
                initialSource = initial,
            ),
        )
        // Load failed
        assertFalse(
            LslScriptEditorLogic.isDirty(
                hasLoadedSource = true,
                loadError = "download failed",
                source = edited,
                initialSource = initial,
            ),
        )
        // Loaded and unchanged
        assertFalse(
            LslScriptEditorLogic.isDirty(
                hasLoadedSource = true,
                loadError = null,
                source = initial,
                initialSource = initial,
            ),
        )
        // Loaded and edited (also stays dirty after compile failure)
        assertTrue(
            LslScriptEditorLogic.isDirty(
                hasLoadedSource = true,
                loadError = null,
                source = edited,
                initialSource = initial,
            ),
        )
        // Clean compile updates initialSource = source
        assertFalse(
            LslScriptEditorLogic.isDirty(
                hasLoadedSource = true,
                loadError = null,
                source = edited,
                initialSource = edited,
            ),
        )
    }

    @Test
    fun dismissActionBlocksWhileSavingAndConfirmsWhenDirty() {
        assertEquals(
            LslEditorDismissAction.BLOCK,
            LslScriptEditorLogic.dismissAction(saving = true, isDirty = false),
        )
        assertEquals(
            LslEditorDismissAction.BLOCK,
            LslScriptEditorLogic.dismissAction(saving = true, isDirty = true),
        )
        assertEquals(
            LslEditorDismissAction.CONFIRM_DISCARD,
            LslScriptEditorLogic.dismissAction(saving = false, isDirty = true),
        )
        assertEquals(
            LslEditorDismissAction.DISMISS,
            LslScriptEditorLogic.dismissAction(saving = false, isDirty = false),
        )
    }

    @Test
    fun shouldFetchSourceSkipsRefetchAfterRotationUnlessRetryRequested() {
        // Initial open before source is loaded
        assertTrue(LslScriptEditorLogic.shouldFetchSource(hasLoadedSource = false, loadAttempt = 0))
        // After configuration change (rotation) with already-loaded source
        assertFalse(LslScriptEditorLogic.shouldFetchSource(hasLoadedSource = true, loadAttempt = 0))
        // Explicit Retry increments loadAttempt
        assertTrue(LslScriptEditorLogic.shouldFetchSource(hasLoadedSource = false, loadAttempt = 1))
        assertTrue(LslScriptEditorLogic.shouldFetchSource(hasLoadedSource = true, loadAttempt = 1))
    }

    @Test
    fun isNewScriptAssetDetectsNullAndZeroUuids() {
        assertTrue(LslScriptEditorLogic.isNewScriptAsset(null))
        assertTrue(LslScriptEditorLogic.isNewScriptAsset(UUID(0L, 0L)))
        assertFalse(LslScriptEditorLogic.isNewScriptAsset(UUID.fromString("12345678-1234-4123-8123-123456789abc")))
    }

    @Test
    fun editorDialogWiringEnforcesNonDestructiveRecoveryPersistenceAndGuards() {
        val src = readEditorSource()

        assertFalse(
            "LslScriptEditorDialog must not overwrite source with a download error comment on failure",
            src.contains("// Could not download LSL source"),
        )
        assertTrue(
            "LslScriptEditorDialog must rethrow CancellationException on coroutine catch",
            src.contains("catch (ce: CancellationException)"),
        )
        assertTrue(
            "LslScriptEditorDialog must persist editor state with rememberSaveable(itemId)",
            src.contains("var source by rememberSaveable(itemId)") &&
                src.contains("var initialSource by rememberSaveable(itemId)") &&
                src.contains("var hasLoadedSource by rememberSaveable(itemId)") &&
                src.contains("var isMono by rememberSaveable(itemId)") &&
                src.contains("var running by rememberSaveable(itemId)"),
        )
        assertTrue(
            "LslScriptEditorDialog must expose a 48dp Retry control tagged lsl_retry_button",
            src.contains("testTag(\"lsl_retry_button\")") && src.contains("minHeight = 48.dp"),
        )
        assertTrue(
            "LslScriptEditorDialog must guard dirty dismissal via ConfirmDestructiveDialog",
            src.contains("ConfirmDestructiveDialog(") &&
                src.contains("onDismissRequest = requestDismiss") &&
                src.contains("onClick = requestDismiss"),
        )
        assertTrue(
            "LslScriptEditorDialog must style error status banners with error tokens and polite live region",
            src.contains("cs.errorContainer.copy(alpha = 0.4f)") &&
                src.contains("if (hasErrorStatus) cs.error else cs.primary") &&
                src.contains(".linkpointPoliteStatus()"),
        )
    }
}
