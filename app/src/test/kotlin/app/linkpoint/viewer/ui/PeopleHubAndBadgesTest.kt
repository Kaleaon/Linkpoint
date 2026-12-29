package app.linkpoint.viewer.ui

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.Friend
import app.linkpoint.viewer.ui.components.formatBadgeCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Unit and source-contract tests for unified PeopleHubScreen, LinkpointBadge,
 * outgoing IM thread title resolution, compact FriendsScreen rows, and 17-shell badge wiring.
 */
class PeopleHubAndBadgesTest {

    private fun uiDir(): File {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer"),
            File("app/src/main/kotlin/app/linkpoint/viewer"),
        )
        return candidates.first { it.isDirectory }
    }

    @Test
    fun formatBadgeCountCapsAt99PlusAndHidesNonPositive() {
        assertNull(formatBadgeCount(-3))
        assertNull(formatBadgeCount(0))
        assertEquals("1", formatBadgeCount(1))
        assertEquals("42", formatBadgeCount(42))
        assertEquals("99", formatBadgeCount(99))
        assertEquals("99+", formatBadgeCount(100))
        assertEquals("99+", formatBadgeCount(512))
    }

    @Test
    fun resolveImThreadTitleUsesRecipientPeerNameInsteadOfSelfName() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val outgoingOnly = listOf(
            ChatEntry(
                id = 1L,
                kind = ChatKind.IM,
                fromId = selfId,
                fromName = "Test Resident",
                text = "Hey, are you online?",
                sessionId = peerId,
                outgoing = true,
                timestampMs = 1000L,
                peerName = "Elena Vance",
            ),
        )
        val resolved = resolveImThreadTitle(
            threadEntries = outgoingOnly,
            otherId = peerId,
            knownNames = emptyMap(),
            friends = emptyList(),
        )
        assertEquals("Elena Vance", resolved)
    }

    @Test
    fun resolveImThreadTitleFallsBackToFriendsAndKnownNames() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val outgoingNoPeerName = listOf(
            ChatEntry(
                id = 2L,
                kind = ChatKind.IM,
                fromId = selfId,
                fromName = "Test Resident",
                text = "Ping",
                sessionId = peerId,
                outgoing = true,
                timestampMs = 1000L,
                peerName = null,
            ),
        )
        assertEquals(
            "Marcus Sterling",
            resolveImThreadTitle(
                threadEntries = outgoingNoPeerName,
                otherId = peerId,
                knownNames = emptyMap(),
                friends = listOf(Friend(id = peerId, name = "Marcus Sterling", online = true, rightsGiven = 0, rightsHas = 0)),
            ),
        )
        assertEquals(
            "Maya Lin",
            resolveImThreadTitle(
                threadEntries = outgoingNoPeerName,
                otherId = peerId,
                knownNames = mapOf(peerId to "Maya Lin"),
                friends = emptyList(),
            ),
        )
    }

    @Test
    fun navigationEnumsRemoveRadarAndDuplicateMoreDestinations() {
        assertEquals(
            listOf("CHAT", "PEOPLE", "MAP", "WORLD", "MORE"),
            NavDestination.entries.map { it.toTelemetryTabName() }.distinct(),
        )
        assertEquals(listOf("FRIENDS", "NEARBY", "GROUPS", "RECENT", "CONTACTS"), PeopleHubTab.entries.map { it.name })
        assertTrue(SplitCockpitPane.entries.any { it.name == "PEOPLE" })
        assertFalse(SplitCockpitPane.entries.any { it.name == "RADAR" })
        val moreSrc = File(uiDir(), "ui/MoreScreens.kt").readText()
        assertTrue(moreSrc.contains("MoreScreen.GROUPS"))
        assertFalse(moreSrc.contains("MoreScreen.CONTACTS"))
    }

    @Test
    fun linkpointBadgeUsesThemeTokensWithZeroHardcodedHexColors() {
        val badgeSrc = File(uiDir(), "ui/components/LinkpointBadge.kt").readText()
        assertTrue(badgeSrc.contains("LocalLinkpoint.current"))
        assertTrue(badgeSrc.contains(".badge"))
        assertTrue(badgeSrc.contains(".onBadge"))
        assertTrue(badgeSrc.contains("SettingsThemeStyle.badgeShape"))
        assertFalse("LinkpointBadge must not hardcode hex colors", badgeSrc.contains("Color(0x"))
    }

    @Test
    fun allShellFilesWireDestinationBadgesAndBadgeComponents() {
        val rootSrc = File(uiDir(), "ui/Root.kt").readText()
        val designPacksSrc = File(uiDir(), "ui/DesignPackShells.kt").readText()
        val classicSrc = File(uiDir(), "ui/ClassicAppShells.kt").readText()
        val canonicalSrc = File(uiDir(), "ui/CanonicalPackShells.kt").readText()

        assertTrue(rootSrc.contains("destinationBadges = destinationBadges"))
        assertTrue(rootSrc.contains("PeopleHubScreen(host)"))
        assertTrue(rootSrc.contains("ShellBadgedTabIcon"))
        assertTrue(rootSrc.contains("LinkpointBadge"))
        assertTrue(designPacksSrc.contains("state.badgeCount(dest)"))
        assertTrue(designPacksSrc.contains("ShellBadgedTabIcon"))
        assertTrue(classicSrc.contains("state.badgeCount(dest)"))
        assertTrue(classicSrc.contains("ShellBadgedTabIcon"))
        assertTrue(canonicalSrc.contains("state.badgeCount(dest)"))
        assertFalse(rootSrc.contains("LocalTabBadges"))
        assertFalse(designPacksSrc.contains("LocalTabBadges"))
        assertFalse(classicSrc.contains("LocalTabBadges"))
        assertFalse(canonicalSrc.contains("LocalTabBadges"))
    }

    @Test
    fun legacyRadarDebugTabMapsToPeopleHubNearby() {
        val mainActivitySrc = File(uiDir(), "MainActivity.kt").readText()
        val rootSrc = File(uiDir(), "ui/Root.kt").readText()
        assertTrue(mainActivitySrc.contains("PeopleHubTab.NEARBY"))
        assertTrue(rootSrc.contains("PeopleHubTab.NEARBY"))
    }

    @Test
    fun compactFriendsRowUsesOverflowSheetAndContactsHasImButton() {
        val peopleSrc = File(uiDir(), "ui/PeopleScreens.kt").readText()
        val moreSrc = File(uiDir(), "ui/ContactsScreen.kt").readText()
        assertTrue(peopleSrc.contains("ThemedBottomSheet"))
        assertTrue(peopleSrc.contains("friend_more_"))
        assertTrue(peopleSrc.contains("people_hub_tab_"))
        assertTrue(moreSrc.contains("contact_im_"))
    }
}
