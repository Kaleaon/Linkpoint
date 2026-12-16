package app.linkpoint.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordAlertMatcherTest {

    @Test
    fun `parseKeywords splits commas and newlines trims blanks and deduplicates case-insensitively`() {
        val parsed = KeywordAlertMatcher.parseKeywords("  Kalea, music , , \n event\r\nMUSIC,\n  teleport  ")
        assertEquals(listOf("Kalea", "music", "event", "teleport"), parsed)
        assertTrue(KeywordAlertMatcher.parseKeywords("   , \n ,  ").isEmpty())
        assertTrue(KeywordAlertMatcher.parseKeywords("").isEmpty())
    }

    @Test
    fun `matches case-insensitively with whole-word boundaries and punctuation adjacency`() {
        val matcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "event, music, teleport",
                includeAvatarName = false,
                wholeWordsOnly = true,
            ),
        )

        assertTrue(matcher.matches("The EVENT! starts soon", KeywordAlertScope.LOCAL_CHAT))
        assertTrue(matcher.matches("Live (Music) tonight", KeywordAlertScope.LOCAL_CHAT))
        assertTrue(matcher.matches("Ready to teleport?", KeywordAlertScope.LOCAL_CHAT))
        assertFalse(matcher.matches("Eventually we will arrive", KeywordAlertScope.LOCAL_CHAT))
        assertFalse(matcher.matches("Musical chairs", KeywordAlertScope.LOCAL_CHAT))
        assertFalse(matcher.matches("Teleporting now", KeywordAlertScope.LOCAL_CHAT))
    }

    @Test
    fun `substring matching works when wholeWordsOnly is false`() {
        val matcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "music, tele",
                includeAvatarName = false,
                wholeWordsOnly = false,
            ),
        )

        assertTrue(matcher.matches("Musical chairs", KeywordAlertScope.GROUP_CHAT))
        assertTrue(matcher.matches("Teleporting now", KeywordAlertScope.GROUP_CHAT))
    }

    @Test
    fun `avatar name matching supports legacy Resident suffix and respects toggle`() {
        val enabledMatcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "",
                includeAvatarName = true,
                wholeWordsOnly = true,
            ),
            avatarName = "Kalea Resident",
        )

        assertTrue(enabledMatcher.matches("Hey Kalea, are you here?", KeywordAlertScope.LOCAL_CHAT))
        assertTrue(enabledMatcher.matches("Welcome Kalea Resident!", KeywordAlertScope.LOCAL_CHAT))
        assertFalse(enabledMatcher.matches("Hey Kaleidoscope!", KeywordAlertScope.LOCAL_CHAT))

        val disabledAvatarMatcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "",
                includeAvatarName = false,
                wholeWordsOnly = true,
            ),
            avatarName = "Kalea Resident",
        )
        assertFalse(disabledAvatarMatcher.matches("Hey Kalea!", KeywordAlertScope.LOCAL_CHAT))
    }

    @Test
    fun `scope toggles gate local chat private IM and group chat independently`() {
        val matcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "plaza",
                includeAvatarName = false,
                watchLocalChat = true,
                watchPrivateIm = false,
                watchGroupChat = false,
            ),
        )

        assertTrue(matcher.matches("Meet at the plaza", KeywordAlertScope.LOCAL_CHAT))
        assertFalse(matcher.matches("Meet at the plaza", KeywordAlertScope.PRIVATE_IM))
        assertFalse(matcher.matches("Meet at the plaza", KeywordAlertScope.GROUP_CHAT))

        val disabledMatcher = KeywordAlertMatcher.compile(
            matcher.config.copy(enabled = false),
        )
        assertFalse(disabledMatcher.matches("Meet at the plaza", KeywordAlertScope.LOCAL_CHAT))
        assertTrue(disabledMatcher.findMatches("Meet at the plaza", KeywordAlertScope.LOCAL_CHAT).isEmpty())
        assertEquals(1, disabledMatcher.findMatchesForPreview("Meet at the plaza").size)
    }

    @Test
    fun `escapes regex metacharacters and extracts non-overlapping spans`() {
        val matcher = KeywordAlertMatcher.compile(
            KeywordAlertConfig(
                enabled = true,
                rawKeywords = "L$100, [VIP], live music, music",
                includeAvatarName = false,
                wholeWordsOnly = true,
            ),
        )

        assertTrue(matcher.matches("Prize is L$100 today", KeywordAlertScope.LOCAL_CHAT))
        assertTrue(matcher.matches("Welcome [VIP] guest", KeywordAlertScope.LOCAL_CHAT))
        assertFalse(matcher.matches("Welcome VIP guest", KeywordAlertScope.LOCAL_CHAT))

        val text = "Hey, the live music and more music!"
        val spans = matcher.findMatches(text, KeywordAlertScope.LOCAL_CHAT)
        assertEquals(2, spans.size)
        assertEquals("live music", text.substring(spans[0].start, spans[0].end))
        assertEquals("music", text.substring(spans[1].start, spans[1].end))
    }
}
