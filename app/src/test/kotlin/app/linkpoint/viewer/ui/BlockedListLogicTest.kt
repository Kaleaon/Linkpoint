package app.linkpoint.viewer.ui

import app.linkpoint.core.model.DirPeopleResult
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.MuteEntry
import app.linkpoint.core.model.MuteFlags
import app.linkpoint.core.model.MuteListCodec
import app.linkpoint.core.model.MuteType
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.scene.AreaSearchItem
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Unit tests for per-entry mute flag bitmask transitions, resident/object block picker
 * resolution, fallback UUID validation, and BlockedListScreen UI contracts.
 */
class BlockedListLogicTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun toggleMutePropertyFlagFlipsInvertedBitmaskAcrossDefaultIndividualAndAll() {
        // DEFAULT (0L) mutes all four channels.
        var flags = MuteFlags.DEFAULT
        assertTrue(MuteEntry(UUID.randomUUID(), "Alex Mercer", MuteType.AGENT, flags).blocksProperty(MuteFlags.TEXT_CHAT))
        assertTrue(MuteEntry(UUID.randomUUID(), "Alex Mercer", MuteType.AGENT, flags).blocksProperty(MuteFlags.VOICE_CHAT))
        assertTrue(MuteEntry(UUID.randomUUID(), "Alex Mercer", MuteType.AGENT, flags).blocksProperty(MuteFlags.PARTICLES))
        assertTrue(MuteEntry(UUID.randomUUID(), "Alex Mercer", MuteType.AGENT, flags).blocksProperty(MuteFlags.OBJECT_SOUNDS))

        // Unmute particles only -> bit 0x4 set.
        flags = toggleMutePropertyFlag(flags, MuteFlags.PARTICLES)
        assertEquals(MuteFlags.PARTICLES, flags)
        val afterParticles = MuteEntry(UUID.randomUUID(), "Alex Mercer", MuteType.AGENT, flags)
        assertTrue(afterParticles.blocksProperty(MuteFlags.TEXT_CHAT))
        assertTrue(afterParticles.blocksProperty(MuteFlags.VOICE_CHAT))
        assertFalse(afterParticles.blocksProperty(MuteFlags.PARTICLES))
        assertTrue(afterParticles.blocksProperty(MuteFlags.OBJECT_SOUNDS))

        // Unmute remaining three channels -> MuteFlags.ALL (0xF), entry remains active.
        flags = toggleMutePropertyFlag(flags, MuteFlags.TEXT_CHAT)
        flags = toggleMutePropertyFlag(flags, MuteFlags.VOICE_CHAT)
        flags = toggleMutePropertyFlag(flags, MuteFlags.OBJECT_SOUNDS)
        assertEquals(MuteFlags.ALL, flags)
        val allAllowed = MuteEntry(UUID.randomUUID(), "Alex Mercer", MuteType.AGENT, flags)
        assertFalse(allAllowed.blocksProperty(MuteFlags.TEXT_CHAT))
        assertFalse(allAllowed.blocksProperty(MuteFlags.VOICE_CHAT))
        assertFalse(allAllowed.blocksProperty(MuteFlags.PARTICLES))
        assertFalse(allAllowed.blocksProperty(MuteFlags.OBJECT_SOUNDS))
        assertTrue(allAllowed.blocksProperty(0L))

        // Re-mute voice and sounds -> clears 0x2 and 0x8, leaving TEXT_CHAT | PARTICLES allowed.
        flags = toggleMutePropertyFlag(flags, MuteFlags.VOICE_CHAT)
        flags = toggleMutePropertyFlag(flags, MuteFlags.OBJECT_SOUNDS)
        assertEquals(MuteFlags.TEXT_CHAT or MuteFlags.PARTICLES, flags)

        // Re-mute text and particles -> returns to MuteFlags.DEFAULT (0L).
        flags = toggleMutePropertyFlag(flags, MuteFlags.TEXT_CHAT)
        flags = toggleMutePropertyFlag(flags, MuteFlags.PARTICLES)
        assertEquals(MuteFlags.DEFAULT, flags)
    }

    @Test
    fun resolveBlockTargetUsesSelectedResidentFromPickerSuggestions() {
        val selfId = UUID.randomUUID()
        val mayaId = UUID.randomUUID()
        val vanceId = UUID.randomUUID()

        val suggestions = buildResidentSuggestions(
            query = "Maya",
            directoryPeople = listOf(
                DirPeopleResult(vanceId, "Maya", "Vance", online = true),
            ),
            nearbyAvatars = listOf(
                NearbyAvatar(selfId, "Self Resident", 128, 128, 25, 0.0),
                NearbyAvatar(mayaId, "Maya Lin", 130, 128, 25, 2.0),
            ),
            friends = listOf(
                Friend(mayaId, "Maya Lin", online = true, rightsGiven = 0, rightsHas = 0),
            ),
            knownNames = emptyMap(),
            selfId = selfId,
        )
        assertEquals(2, suggestions.size)
        val picked = suggestions.first { it.agentId == mayaId }

        val resolved = resolveBlockTarget(
            type = MuteType.AGENT,
            query = "Maya",
            uuidInput = "",
            selectedResident = picked,
            selectedObject = null,
            knownNames = emptyMap(),
            selfId = selfId,
        )
        assertEquals(mayaId, resolved.uuid)
        assertEquals("Maya Lin", resolved.name)
        assertNull(resolved.nameErrorRes)
        assertNull(resolved.uuidErrorRes)
    }

    @Test
    fun resolveBlockTargetUsesSelectedNearbyObject() {
        val objectId = UUID.randomUUID()
        val obj = AreaSearchItem(
            localId = 42L,
            fullId = objectId,
            name = "Noisy Greeting Bot",
            hoverText = null,
            ownerName = "Alex Mercer",
            isAvatar = false,
            isAttachment = false,
            isScripted = true,
            isLight = false,
            worldPos = Vec3(128f, 128f, 30f),
            distanceMeters = 5.4f,
        )

        val resolved = resolveBlockTarget(
            type = MuteType.OBJECT,
            query = "Noisy",
            uuidInput = "",
            selectedResident = null,
            selectedObject = obj,
            knownNames = emptyMap(),
            selfId = null,
        )
        assertEquals(objectId, resolved.uuid)
        assertEquals("Noisy Greeting Bot", resolved.name)
        assertNull(resolved.nameErrorRes)
        assertNull(resolved.uuidErrorRes)
    }

    @Test
    fun resolveBlockTargetValidatesFallbackUuidAndRejectsNullOrSelfUuid() {
        val selfId = UUID.randomUUID()
        val targetId = UUID.fromString("12345678-1234-1234-1234-123456789abc")

        // Valid trimmed fallback UUID resolves known name.
        val valid = resolveBlockTarget(
            type = MuteType.AGENT,
            query = "",
            uuidInput = "  $targetId  ",
            selectedResident = null,
            selectedObject = null,
            knownNames = mapOf(targetId to "Known Resident"),
            selfId = selfId,
        )
        assertEquals(targetId, valid.uuid)
        assertEquals("Known Resident", valid.name)
        assertNull(valid.nameErrorRes)
        assertNull(valid.uuidErrorRes)

        // Malformed UUID in fallback input reports UUID error.
        val malformed = resolveBlockTarget(
            type = MuteType.AGENT,
            query = "Maya",
            uuidInput = "not-a-uuid",
            selectedResident = null,
            selectedObject = null,
            knownNames = emptyMap(),
            selfId = selfId,
        )
        assertNull(malformed.uuid)
        assertEquals(R.string.shell_more_block_error_invalid_uuid, malformed.uuidErrorRes)

        // Null UUID in fallback input is rejected.
        val nullUuid = resolveBlockTarget(
            type = MuteType.OBJECT,
            query = "",
            uuidInput = MuteListCodec.NULL_UUID.toString(),
            selectedResident = null,
            selectedObject = null,
            knownNames = emptyMap(),
            selfId = selfId,
        )
        assertNull(nullUuid.uuid)
        assertEquals(R.string.shell_more_block_error_invalid_uuid, nullUuid.uuidErrorRes)

        // Self UUID is rejected in Resident mode.
        val selfBlock = resolveBlockTarget(
            type = MuteType.AGENT,
            query = "",
            uuidInput = selfId.toString(),
            selectedResident = null,
            selectedObject = null,
            knownNames = emptyMap(),
            selfId = selfId,
        )
        assertNull(selfBlock.uuid)
        assertEquals(R.string.shell_more_block_error_self, selfBlock.uuidErrorRes)

        // By-name mode requires non-blank name and returns null UUID.
        val emptyByName = resolveBlockTarget(
            type = MuteType.BY_NAME,
            query = "   ",
            uuidInput = "",
            selectedResident = null,
            selectedObject = null,
            knownNames = emptyMap(),
            selfId = selfId,
        )
        assertEquals(R.string.shell_more_block_error_empty_name, emptyByName.nameErrorRes)

        val validByName = resolveBlockTarget(
            type = MuteType.BY_NAME,
            query = " SpammerAlt ",
            uuidInput = "",
            selectedResident = null,
            selectedObject = null,
            knownNames = emptyMap(),
            selfId = selfId,
        )
        assertNull(validByName.uuid)
        assertEquals("SpammerAlt", validByName.name)
        assertNull(validByName.nameErrorRes)
    }

    @Test
    fun blockedListScreenAndAddDialogFollowPickerAndMuteFlagContracts() {
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/BlockedListScreen.kt")
        val blockedSection = src.substringAfter("internal fun BlockedListScreen(")
        assertTrue("BlockedListScreen must render MuteFlagChipsRow", blockedSection.contains("MuteFlagChipsRow("))
        assertTrue("BlockedListScreen must hide flag chips on BY_NAME entries", blockedSection.contains("entry.type != MuteType.BY_NAME"))
        assertTrue("AddBlockDialog must reuse buildResidentSuggestions", blockedSection.contains("buildResidentSuggestions("))
        assertTrue("AddBlockDialog must debounce host.session.searchPeople", blockedSection.contains("host.session.searchPeople("))
        assertTrue("AddBlockDialog must search nearby objects with AreaSearchEngine.search", blockedSection.contains("AreaSearchEngine.search("))
        assertTrue("AddBlockDialog must keep block_uuid_input fallback", blockedSection.contains("block_uuid_input"))
    }
}
