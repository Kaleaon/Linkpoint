package app.linkpoint.viewer.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChatTranslationUiContractTest {

    private fun readUiSource(fileName: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/$fileName"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/$fileName"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not find $fileName in ${candidates.map { it.absolutePath }}")
        return file.readText()
    }

    @Test
    fun chatMessageActionSheetExposesTranslateAndShowOriginalAction() {
        val source = readUiSource("ChatRichContent.kt")
        assertTrue(source.contains("chat_message_action_translate"))
        assertTrue(source.contains("social_chat_translate_action"))
        assertTrue(source.contains("social_chat_show_original"))
        assertTrue(source.contains("ThemedButton"))
    }

    @Test
    fun chatScreenWiresAutoTranslateChipsInlineFooterAndOutgoingPreview() {
        val source = readUiSource("ChatScreen.kt")
        assertTrue(source.contains("AutoTranslateHeaderChip"))
        assertTrue(source.contains("local_chat_auto_translate_chip"))
        assertTrue(source.contains("im_auto_translate_chip"))
        assertTrue(source.contains("group_auto_translate_chip"))
        assertTrue(source.contains("InlineTranslationFooter"))
        assertTrue(source.contains("OutgoingTranslationPreviewStrip"))
        assertTrue(source.contains("ModelDownloadConfirmationDialog"))
    }

    @Test
    fun worldChatBarWiresMiniFeedInlineTranslationAndOutgoingPreview() {
        val source = readUiSource("WorldChatBar.kt")
        assertTrue(source.contains("world_chat_translate_toggle"))
        assertTrue(source.contains("world_chat_feed_translated_"))
        assertTrue(source.contains("OutgoingTranslationPreviewStrip"))
        assertTrue(source.contains("rememberOutgoingTranslationPreview"))
    }

    @Test
    fun settingsScreenIncludesOfflineLanguagePackPanel() {
        val settingsScreen = readUiSource("SettingsScreen.kt")
        val settingsPanel = readUiSource("ChatTranslationSettingsSection.kt")
        assertTrue(settingsScreen.contains("settings_chat_translation_panel"))
        assertTrue(settingsScreen.contains("ChatTranslationSettingsPanel"))
        assertTrue(settingsPanel.contains("OfflineLanguagePacksSheet"))
        assertTrue(settingsPanel.contains("settings_chat_translation_manage_packs"))
        assertTrue(settingsPanel.contains("ThemedSwitchRow"))
    }
}
