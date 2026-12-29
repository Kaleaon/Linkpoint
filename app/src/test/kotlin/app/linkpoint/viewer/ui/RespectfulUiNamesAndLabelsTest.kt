package app.linkpoint.viewer.ui

import app.linkpoint.core.model.DirPeopleResult
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.net.Messages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Behavioral and UI contract tests for Area Search name prefetching, Parcel Admin resident
 * picker / name resolution, and plain viewer labels in WorldScreen and MeshUploadDialog.
 */
class RespectfulUiNamesAndLabelsTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun resolveResidentDisplayNameShowsLoadingResidentInsteadOfBlankOrRawUuid() {
        assertEquals("Loading resident...", resolveResidentDisplayName("", null))
        assertEquals("Loading resident...", resolveResidentDisplayName("   ", "  "))
        assertEquals("Alice Builder", resolveResidentDisplayName("", "Alice Builder"))
        assertEquals("Bob Linden", resolveResidentDisplayName("Bob Linden", "Ignored Name"))
    }

    @Test
    fun parseFallbackUuidAcceptsValidUuidAndRejectsBlankOrNullUuid() {
        val id = UUID.fromString("12345678-1234-1234-1234-123456789abc")
        assertEquals(id, parseFallbackUuid(" 12345678-1234-1234-1234-123456789abc "))
        assertNull(parseFallbackUuid("Alice"))
        assertNull(parseFallbackUuid(""))
        assertNull(parseFallbackUuid(Messages.NULL_UUID.toString()))
    }

    @Test
    fun buildResidentSuggestionsMergesDeduplicatesAndFiltersDirectoryNearbyAndFriends() {
        val selfId = UUID.randomUUID()
        val aliceId = UUID.randomUUID()
        val bobId = UUID.randomUUID()
        val charlieId = UUID.randomUUID()

        val directory = listOf(
            DirPeopleResult(aliceId, "Alice", "Builder", online = true),
            DirPeopleResult(charlieId, "Charlie", "Resident", online = false),
        )
        val nearby = listOf(
            NearbyAvatar(selfId, "Self Avatar", 128, 128, 25, 0.0),
            NearbyAvatar(aliceId, "Alice Builder", 130, 128, 25, 2.0),
            NearbyAvatar(bobId, null, 132, 128, 25, 4.0),
        )
        val friends = listOf(
            Friend(bobId, "Bob Explorer", online = true, rightsGiven = 0, rightsHas = 0),
        )
        val knownNames = mapOf(bobId to "Bob Explorer")

        // Empty query shows nearby and friends (excluding self, deduplicated).
        val defaultSuggestions = buildResidentSuggestions(
            query = "",
            directoryPeople = directory,
            nearbyAvatars = nearby,
            friends = friends,
            knownNames = knownNames,
            selfId = selfId,
        )
        assertEquals(listOf(aliceId, bobId), defaultSuggestions.map { it.agentId })
        assertEquals("Nearby", defaultSuggestions[0].source)
        assertEquals("Bob Explorer", defaultSuggestions[1].name)

        // Query "alice" prioritizes directory result and deduplicates nearby Alice.
        val aliceResults = buildResidentSuggestions(
            query = "alice",
            directoryPeople = directory,
            nearbyAvatars = nearby,
            friends = friends,
            knownNames = knownNames,
            selfId = selfId,
        )
        assertEquals(1, aliceResults.size)
        assertEquals(aliceId, aliceResults[0].agentId)
        assertEquals("Directory · Online", aliceResults[0].source)

        // Query "charlie" finds directory-only resident.
        val charlieResults = buildResidentSuggestions(
            query = "charlie",
            directoryPeople = directory,
            nearbyAvatars = nearby,
            friends = friends,
            knownNames = knownNames,
            selfId = selfId,
        )
        assertEquals(1, charlieResults.size)
        assertEquals("Charlie Resident", charlieResults[0].name)
        assertNotNull(charlieResults[0].agentId)
    }

    @Test
    fun areaSearchPanelPrefetchesObjectNamesAndReactsToKnownNames() {
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/AreaSearchPanel.kt")
        assertTrue("AreaSearchPanel must collect session.knownNames", src.contains("session.knownNames.collectAsState()"))
        assertTrue("AreaSearchPanel must trigger prefetchMissingObjectNames", src.contains("session.prefetchMissingObjectNames"))
        assertTrue("AreaSearchPanel must show resolving count", src.contains("Resolving "))
    }

    @Test
    fun parcelAdminScreenUsesResidentPickerAndResolvesAvatarNames() {
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ParcelAdminScreen.kt")
        val pickerSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/ResidentPicker.kt")
        assertFalse("ParcelAdminScreen must not show raw Owner UUID label", src.contains("Owner UUID:"))
        assertFalse("ParcelAdminScreen must not demand raw Resident UUID to add", src.contains("Resident UUID to add"))
        assertTrue("ParcelAdminScreen must call session.searchPeople", src.contains("host.session.searchPeople("))
        assertTrue("ParcelAdminScreen must call session.requestAvatarNames", src.contains("host.session.requestAvatarNames("))
        assertTrue("ParcelAdminScreen must delegate display names to resolveResidentDisplayName", src.contains("resolveResidentDisplayName("))
        assertTrue("ParcelAdminScreen must delegate suggestions to buildResidentSuggestions", src.contains("buildResidentSuggestions("))
        assertFalse("ParcelAdminScreen must not redeclare ResidentSuggestion", src.contains("class ResidentSuggestion"))
        assertFalse("ParcelAdminScreen must not redeclare buildResidentSuggestions", src.contains("fun buildResidentSuggestions("))
        assertTrue("ResidentPicker must define Loading resident... fallback", pickerSrc.contains("Loading resident..."))
        assertTrue("ParcelAdminScreen must keep advanced UUID fallback", src.contains("parcel_resident_uuid_fallback"))
    }

    @Test
    fun worldScreenAndMeshUploadDialogUsePlainViewerLabels() {
        val worldSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val statsSection = worldSrc.substringAfter("else if (showRenderStats)").substringBefore("AnimatedVisibility(")
        assertTrue(
            "WorldScreen stats must use Shadows label resource",
            statsSection.contains("R.string.world_hud_stats_shadows_suffix"),
        )
        assertTrue(
            "WorldScreen stats must use Particles label resource",
            statsSection.contains("R.string.world_hud_stats_particles"),
        )
        assertFalse("WorldScreen stats must not expose raw CSM token", statsSection.contains("CSM"))
        assertFalse("WorldScreen stats must not expose raw ptcl token", statsSection.contains("ptcl"))

        val uploadSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/MeshUploadDialog.kt")
        val pillSection = uploadSrc.substringAfter("upload_grid_capability_pill").substringBefore("if (initialFolderId != null)")
        assertTrue(
            "MeshUploadDialog must show plain unavailable message",
            pillSection.contains("R.string.upload_grid_no_cap"),
        )
        assertFalse(
            "MeshUploadDialog pill must not display raw NewFileAgentInventory token",
            pillSection.contains("NewFileAgentInventory"),
        )
    }
}
