package app.linkpoint.viewer

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.tools.PresenceAutoReplyDecision
import app.linkpoint.core.tools.PresenceAutoReplyMode
import app.linkpoint.core.tools.PresenceConfig
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.tools.PresenceTransitionReason
import app.linkpoint.viewer.data.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class PresenceLocalizationTest {

    private fun localizedContext(base: Context, languageTag: String): Context {
        val config = Configuration(base.resources.configuration)
        config.setLocale(Locale.forLanguageTag(languageTag))
        return base.createConfigurationContext(config)
    }

    @Test
    @Config(qualifiers = "de")
    fun prefsResolvesLocalizedDefaultsWhenUncustomizedAndPreservesCustomOverrides() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val prefs = Prefs(app)
        prefs.sp.edit().clear().commit()

        assertEquals(
            app.getString(R.string.social_presence_default_away_message),
            prefs.awayMessage,
        )
        assertNotEquals(PresenceConfig.DEFAULT_AWAY_MESSAGE, prefs.awayMessage)
        assertEquals(
            app.getString(R.string.social_presence_default_busy_message),
            prefs.busyMessage,
        )
        assertNotEquals(PresenceConfig.DEFAULT_BUSY_MESSAGE, prefs.busyMessage)
        assertEquals(
            app.getString(R.string.social_presence_default_auto_response_message),
            prefs.autoResponseMessage,
        )
        assertNotEquals(PresenceConfig.DEFAULT_AUTO_RESPONSE_MESSAGE, prefs.autoResponseMessage)
        assertEquals(
            app.getString(R.string.social_presence_default_auto_response_non_friends_message),
            prefs.autoResponseNonFriendsMessage,
        )
        assertNotEquals(PresenceConfig.DEFAULT_AUTO_RESPONSE_NON_FRIENDS_MESSAGE, prefs.autoResponseNonFriendsMessage)
        assertEquals(
            app.getString(R.string.social_presence_default_auto_response_muted_message),
            prefs.autoResponseMutedMessage,
        )
        assertNotEquals(PresenceConfig.DEFAULT_AUTO_RESPONSE_MUTED_MESSAGE, prefs.autoResponseMutedMessage)

        // Saving untouched localized default does not lock it into SharedPreferences
        prefs.awayMessage = prefs.awayMessage
        assertTrue(!prefs.hasPersistedKey("presence_away_message"))

        // Saving a custom override persists and survives locale changes
        prefs.awayMessage = "Bin kurz im Meeting"
        assertTrue(prefs.hasPersistedKey("presence_away_message"))
        assertEquals("Bin kurz im Meeting", prefs.awayMessage)

        val jaContext = localizedContext(app, "ja")
        val jaPrefs = Prefs(sp = prefs.sp, defaultContext = jaContext)
        assertEquals("Bin kurz im Meeting", jaPrefs.awayMessage)
        assertEquals(
            jaContext.getString(R.string.social_presence_default_busy_message),
            jaPrefs.busyMessage,
        )
    }

    @Test
    @Config(qualifiers = "de")
    fun androidPresenceNoticeFormatterFormatsTransitionsAndAutoReplyEchoesInActiveLocale() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val formatter = AndroidPresenceNoticeFormatter(app)

        assertEquals(
            app.getString(
                R.string.social_presence_notice_status_set,
                PresenceStatus.BUSY.localizedLabel(app),
            ),
            formatter.formatStatusTransition(PresenceStatus.BUSY, PresenceTransitionReason.MANUAL),
        )
        assertEquals(
            app.getString(R.string.social_presence_notice_auto_away_inactivity),
            formatter.formatStatusTransition(PresenceStatus.AWAY, PresenceTransitionReason.AUTO_AWAY_INACTIVITY),
        )
        assertEquals(
            app.getString(R.string.social_presence_notice_auto_away_background),
            formatter.formatStatusTransition(PresenceStatus.AWAY, PresenceTransitionReason.AUTO_AWAY_BACKGROUND),
        )
        assertEquals(
            app.getString(R.string.social_presence_notice_auto_restore_online),
            formatter.formatStatusTransition(PresenceStatus.ONLINE, PresenceTransitionReason.AUTO_RESTORE_ONLINE),
        )

        for (mode in PresenceAutoReplyMode.entries) {
            val expectedModeLabel = mode.localizedLabel(app)
            val echo = formatter.formatAutoReplyEcho(
                PresenceAutoReplyDecision(mode = mode, message = "Hallo"),
            )
            assertEquals(
                app.getString(R.string.social_presence_auto_reply_echo_format, expectedModeLabel, "Hallo"),
                echo,
            )
            assertTrue("Echo should not leak English [Auto-Reply prefix: $echo", !echo.startsWith("[Auto-Reply"))
        }

        assertEquals(
            app.getString(R.string.social_chat_group_roster_status_you),
            formatter.fallbackSelfSenderName(),
        )
        assertNotEquals("You", formatter.fallbackSelfSenderName())
    }

    @Test
    fun presenceEnumLocalizedLabelsResolveInJapanese() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val ja = localizedContext(app, "ja")

        for (status in PresenceStatus.entries) {
            assertNotEquals(status.label, status.localizedLabel(ja))
            assertNotEquals(status.shortLabel, status.localizedShortLabel(ja))
        }
        for (mode in PresenceAutoReplyMode.entries) {
            assertNotEquals(mode.label, mode.localizedLabel(ja))
        }
    }
}
