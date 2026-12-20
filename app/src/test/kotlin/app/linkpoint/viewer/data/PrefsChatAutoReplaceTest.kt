package app.linkpoint.viewer.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.chat.AutoReplaceList
import app.linkpoint.core.chat.DefaultAutoReplaceLists
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class PrefsChatAutoReplaceTest {

    @Test
    fun loadsDefaultListsWhenUnsetAndPersistsCustomListsAndFlag() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val sp = ctx.getSharedPreferences("prefs_auto_replace_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        val prefs = Prefs(sp = sp, defaultContext = ctx)

        assertFalse(prefs.chatAutoReplaceEnabled)
        assertEquals(DefaultAutoReplaceLists.defaults(), prefs.loadChatAutoReplaceLists())

        prefs.chatAutoReplaceEnabled = true
        val custom = listOf(
            AutoReplaceList("Custom", linkedMapOf("omw" to "on my way right now", ":)" to "😊")),
            AutoReplaceList("Fallback", linkedMapOf("omw" to "on my way")),
        )
        prefs.saveChatAutoReplaceLists(custom)

        assertTrue(prefs.chatAutoReplaceEnabled)
        assertEquals(custom, prefs.loadChatAutoReplaceLists())

        // Explicitly saving an empty list persists empty instead of reverting to defaults
        prefs.saveChatAutoReplaceLists(emptyList())
        assertTrue(prefs.loadChatAutoReplaceLists().isEmpty())
    }

    @Test
    fun prefsKeyRegistryIncludesChatAutoReplaceKeysUnderControlsAudio() {
        val enabledSpec = PrefsKeyRegistry.resolve(Prefs.KEY_CHAT_AUTO_REPLACE_ENABLED)
        val listsSpec = PrefsKeyRegistry.resolve(Prefs.KEY_CHAT_AUTO_REPLACE_LISTS_XML)

        assertEquals(SettingsCategory.CONTROLS_AUDIO, enabledSpec?.category)
        assertEquals(PrefValueType.BOOLEAN, enabledSpec?.valueType)
        assertEquals(SettingsCategory.CONTROLS_AUDIO, listsSpec?.category)
        assertEquals(PrefValueType.STRING, listsSpec?.valueType)
    }

    @Test
    fun settingsBackupRoundTripsChatAutoReplaceSettings() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val srcSp = ctx.getSharedPreferences("prefs_backup_src_${System.nanoTime()}", Context.MODE_PRIVATE)
        val dstSp = ctx.getSharedPreferences("prefs_backup_dst_${System.nanoTime()}", Context.MODE_PRIVATE)
        val srcPrefs = Prefs(sp = srcSp, defaultContext = ctx)
        val dstPrefs = Prefs(sp = dstSp, defaultContext = ctx)

        srcPrefs.chatAutoReplaceEnabled = true
        val custom = listOf(AutoReplaceList("My SL List", linkedMapOf("ty" to "thank you kindly")))
        srcPrefs.saveChatAutoReplaceLists(custom)

        val backupDoc = srcPrefs.exportSettingsBackup(appVersion = "2.5.0")
        val encoded = SettingsBackupCodec.encode(backupDoc)
        val decoded = SettingsBackupCodec.decode(encoded) as SettingsBackupParseResult.Success
        val _ = dstPrefs.importSettingsBackup(
            document = decoded.document,
            selectedCategories = setOf(SettingsCategory.CONTROLS_AUDIO),
        )

        assertTrue(dstPrefs.chatAutoReplaceEnabled)
        assertEquals(custom, dstPrefs.loadChatAutoReplaceLists())
    }
}
