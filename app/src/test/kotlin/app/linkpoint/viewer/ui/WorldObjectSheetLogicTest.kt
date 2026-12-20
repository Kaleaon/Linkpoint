package app.linkpoint.viewer.ui

import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class WorldObjectSheetLogicTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun resolveObjectOwnerNameShowsEmDashWhenUnknownOrZeroUuid() {
        val objNoOwner = SimObject(localId = 12L, fullId = UUID(1, 12), ownerId = null)
        assertEquals("—", resolveObjectOwnerName(objNoOwner, props = null, knownNames = emptyMap()))

        val zeroOwner = UUID(0L, 0L)
        val propsZero = ObjectPropertiesInfo(objectId = UUID(1, 12), ownerId = zeroOwner)
        assertEquals("—", resolveObjectOwnerName(objNoOwner, props = propsZero, knownNames = mapOf(zeroOwner to "Ignored")))

        val realOwner = UUID(0xCAFE, 0xBABE)
        val propsKnown = ObjectPropertiesInfo(objectId = UUID(1, 12), ownerId = realOwner)
        // Before UUIDNameReply arrives, still "—" (never fabricated)
        assertEquals("—", resolveObjectOwnerName(objNoOwner, props = propsKnown, knownNames = emptyMap()))
        // Once UUIDNameReply arrives, shows resolved resident name
        assertEquals("Ada Lovelace", resolveObjectOwnerName(objNoOwner, props = propsKnown, knownNames = mapOf(realOwner to "Ada Lovelace")))
    }

    @Test
    fun resolveObjectDisplayNamePrioritizesSimulatorPropertiesThenKnownNamesThenHoverText() {
        val fullId = UUID(0x1111, 2222L)
        val obj = SimObject(localId = 77L, fullId = fullId, text = "Click to open door\nSecond line")

        assertEquals("Click to open door", resolveObjectDisplayName(obj, props = null, knownNames = emptyMap()))
        assertEquals("Cached Door", resolveObjectDisplayName(obj, props = null, knownNames = mapOf(fullId to "Cached Door")))

        val props = ObjectPropertiesInfo(objectId = fullId, name = "Sci-Fi Airlock")
        assertEquals("Sci-Fi Airlock", resolveObjectDisplayName(obj, props = props, knownNames = mapOf(fullId to "Cached Door")))

        val bare = SimObject(localId = 88L)
        assertEquals("Unnamed object", resolveObjectDisplayName(bare, props = null, knownNames = emptyMap()))
    }

    @Test
    fun geometryKindLabelDistinguishesPrimMeshAndSculpt() {
        assertEquals("Prim", objectGeometryKindLabel(SimObject(localId = 1L, pcode = PCode.PRIM)))
        assertEquals(
            "Mesh",
            objectGeometryKindLabel(SimObject(localId = 2L, pcode = PCode.PRIM, sculpt = SculptInfo(UUID(1, 1), type = 5))),
        )
        assertEquals(
            "Sculpt",
            objectGeometryKindLabel(SimObject(localId = 3L, pcode = PCode.PRIM, sculpt = SculptInfo(UUID(1, 2), type = 1))),
        )
        assertEquals("Object", objectGeometryKindLabel(SimObject(localId = 4L, pcode = 250)))
    }

    @Test
    fun standUpFeedbackChecksBooleanResultAndShowsRlvaBlockedMessage() {
        val actionSheetSrc = readAppSource("app/linkpoint/viewer/ui/WorldActionSheet.kt")
        val standBlockedCountInSheet = Regex("""R\.string\.world_action_stand_blocked_rlva""").findAll(actionSheetSrc).count()
        assertEquals(
            "Both WorldActionSheet and ObjectDetailsDialog must show localized 'Stand blocked by RLVa' when standUp() returns false",
            2,
            standBlockedCountInSheet,
        )
        assertTrue(
            "WorldActionSheet and ObjectDetailsDialog must pass local sit offset derived from hit",
            Regex("""WorldPicker\.localSitOffset\(hit,\s*session\.scene\)""").findAll(actionSheetSrc).count() >= 2,
        )

        val areaSearchSrc = readAppSource("app/linkpoint/viewer/ui/AreaSearchPanel.kt")
        assertTrue(
            "AreaSearchPanel Stand action must show localized 'Stand blocked by RLVa' resource when standUp() returns false",
            areaSearchSrc.contains("R.string.world_action_stand_blocked_rlva"),
        )

        val worldScreenSrc = readAppSource("app/linkpoint/viewer/ui/WorldScreen.kt")
        assertTrue(
            "WorldScreen SIT_OR_STAND must pass local sit offset derived from hit",
            worldScreenSrc.contains("WorldPicker.localSitOffset(hit, host.session.scene)"),
        )
    }
}
