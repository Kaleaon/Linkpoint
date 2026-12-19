package app.linkpoint.core.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalChatCommandParserTest {

    @Test
    fun parsesPlainTextWithDefaultChatType() {
        assertEquals(
            ParsedLocalChat("Hello world", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
            LocalChatCommandParser.parse("  Hello world  "),
        )
        assertEquals(
            ParsedLocalChat("Attention!", LocalChatCommandParser.CHAT_TYPE_SHOUT, 0),
            LocalChatCommandParser.parse("Attention!", defaultChatType = LocalChatCommandParser.CHAT_TYPE_SHOUT),
        )
        assertEquals(
            ParsedLocalChat("psst", LocalChatCommandParser.CHAT_TYPE_WHISPER, 0),
            LocalChatCommandParser.parse("psst", defaultChatType = LocalChatCommandParser.CHAT_TYPE_WHISPER),
        )
    }

    @Test
    fun parsesPositiveNegativeAndZeroChannels() {
        assertEquals(
            ParsedLocalChat("dance", LocalChatCommandParser.CHAT_TYPE_SAY, 1),
            LocalChatCommandParser.parse("/1 dance"),
        )
        assertEquals(
            ParsedLocalChat("reset hud", LocalChatCommandParser.CHAT_TYPE_SHOUT, -42),
            LocalChatCommandParser.parse("/-42   reset hud  ", defaultChatType = LocalChatCommandParser.CHAT_TYPE_SHOUT),
        )
        assertEquals(
            ParsedLocalChat("public zero", LocalChatCommandParser.CHAT_TYPE_WHISPER, 0),
            LocalChatCommandParser.parse("/0 public zero", defaultChatType = LocalChatCommandParser.CHAT_TYPE_WHISPER),
        )
    }

    @Test
    fun parsesShoutWhisperAndSayRangesCaseInsensitively() {
        assertEquals(
            ParsedLocalChat("hello everyone", LocalChatCommandParser.CHAT_TYPE_SHOUT, 0),
            LocalChatCommandParser.parse("/shout hello everyone", defaultChatType = LocalChatCommandParser.CHAT_TYPE_SAY),
        )
        assertEquals(
            ParsedLocalChat("LOUD", LocalChatCommandParser.CHAT_TYPE_SHOUT, 0),
            LocalChatCommandParser.parse("/SHOUT   LOUD  ", defaultChatType = LocalChatCommandParser.CHAT_TYPE_WHISPER),
        )
        assertEquals(
            ParsedLocalChat("secret", LocalChatCommandParser.CHAT_TYPE_WHISPER, 0),
            LocalChatCommandParser.parse("/whisper secret", defaultChatType = LocalChatCommandParser.CHAT_TYPE_SHOUT),
        )
        assertEquals(
            ParsedLocalChat("normal", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
            LocalChatCommandParser.parse("/Say normal", defaultChatType = LocalChatCommandParser.CHAT_TYPE_SHOUT),
        )
    }

    @Test
    fun keepsEmotesAndUnknownSlashCommandsOnChannelZero() {
        assertEquals(
            ParsedLocalChat("/me waves hello", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
            LocalChatCommandParser.parse("/me waves hello"),
        )
        assertEquals(
            ParsedLocalChat("/me", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
            LocalChatCommandParser.parse("/me"),
        )
        assertEquals(
            ParsedLocalChat("/unknown arg", LocalChatCommandParser.CHAT_TYPE_SHOUT, 0),
            LocalChatCommandParser.parse("/unknown arg", defaultChatType = LocalChatCommandParser.CHAT_TYPE_SHOUT),
        )
        assertEquals(
            ParsedLocalChat("/", LocalChatCommandParser.CHAT_TYPE_SAY, 0),
            LocalChatCommandParser.parse("/"),
        )
    }

    @Test
    fun returnsNullForBlankStringsAndBarePrefixes() {
        assertNull(LocalChatCommandParser.parse(""))
        assertNull(LocalChatCommandParser.parse("   "))
        assertNull(LocalChatCommandParser.parse("/1"))
        assertNull(LocalChatCommandParser.parse("/1   "))
        assertNull(LocalChatCommandParser.parse("/-42"))
        assertNull(LocalChatCommandParser.parse("/0   "))
        assertNull(LocalChatCommandParser.parse("/shout"))
        assertNull(LocalChatCommandParser.parse("/shout   "))
        assertNull(LocalChatCommandParser.parse("/whisper"))
        assertNull(LocalChatCommandParser.parse("/whisper   "))
        assertNull(LocalChatCommandParser.parse("/say"))
        assertNull(LocalChatCommandParser.parse("/SAY   "))
    }
}
