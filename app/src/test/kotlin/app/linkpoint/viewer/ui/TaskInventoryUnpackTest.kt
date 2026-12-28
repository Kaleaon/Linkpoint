package app.linkpoint.viewer.ui

import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.selectRezzedBoxCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class TaskInventoryUnpackTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
            File("../app/src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun selectRezzedBoxCandidateRejectsObjectsOwnedByOtherResidents() {
        val selfId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val otherId = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val otherObjId = UUID.fromString("33333333-3333-4333-8333-333333333333")
        val rezTarget = Vec3(128f, 128f, 30f)

        val strangerBox = SimObject(
            localId = 100L,
            fullId = otherObjId,
            ownerId = otherId,
            position = rezTarget,
        )
        val props = mapOf(
            otherObjId to ObjectPropertiesInfo(
                objectId = otherObjId,
                name = "Cyberpunk Jacket Box",
                ownerId = otherId,
            ),
        )

        val selected = selectRezzedBoxCandidate(
            candidates = listOf(strangerBox),
            selfId = selfId,
            boxName = "Cyberpunk Jacket Box",
            objectProperties = props,
            rezTarget = rezTarget,
        )
        assertNull("Must never select an object owned by another resident", selected)
    }

    @Test
    fun selectRezzedBoxCandidateReturnsNullWhenSelfIdIsUnknownOrOwnedObjectIsFarAndUnnamed() {
        val selfId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val rezTarget = Vec3(128f, 128f, 30f)
        val farOwned = SimObject(
            localId = 101L,
            fullId = UUID.randomUUID(),
            ownerId = selfId,
            position = Vec3(200f, 200f, 30f),
        )

        assertNull(
            selectRezzedBoxCandidate(
                candidates = listOf(farOwned),
                selfId = null,
                boxName = "Starter Box",
                objectProperties = emptyMap(),
                rezTarget = rezTarget,
            ),
        )
        assertNull(
            selectRezzedBoxCandidate(
                candidates = listOf(farOwned),
                selfId = selfId,
                boxName = "Starter Box",
                objectProperties = emptyMap(),
                rezTarget = rezTarget,
            ),
        )
    }

    @Test
    fun selectRezzedBoxCandidateMatchesOwnedObjectByNameOrProximity() {
        val selfId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val otherId = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val rezTarget = Vec3(128f, 128f, 30f)

        val strangerNear = SimObject(localId = 1L, fullId = UUID.randomUUID(), ownerId = otherId, position = rezTarget)
        val ownedNear = SimObject(localId = 2L, fullId = UUID.randomUUID(), ownerId = selfId, position = Vec3(129f, 128f, 30f))
        val ownedNamedFarId = UUID.randomUUID()
        val ownedNamedFar = SimObject(localId = 3L, fullId = ownedNamedFarId, ownerId = selfId, position = Vec3(150f, 150f, 30f))

        // Proximity match when properties have not arrived yet.
        val byProximity = selectRezzedBoxCandidate(
            candidates = listOf(strangerNear, ownedNear),
            selfId = selfId,
            boxName = "My Dress Box",
            objectProperties = emptyMap(),
            rezTarget = rezTarget,
        )
        assertEquals(2L, byProximity?.localId)

        // Exact name match takes precedence among owned objects.
        val props = mapOf(
            ownedNamedFarId to ObjectPropertiesInfo(
                objectId = ownedNamedFarId,
                name = "my dress box",
                ownerId = selfId,
            ),
        )
        val byName = selectRezzedBoxCandidate(
            candidates = listOf(strangerNear, ownedNear, ownedNamedFar),
            selfId = selfId,
            boxName = "My Dress Box",
            objectProperties = props,
            rezTarget = rezTarget,
        )
        assertEquals(3L, byName?.localId)
    }

    @Test
    fun unpackBoxItemNeverCallsDeleteObjectAndSheetsExposeInWorldUnpackActions() {
        val hostSrc = readAppSource("app/linkpoint/viewer/ViewerHost.kt")
        val coordinatorSrc = readAppSource("app/linkpoint/viewer/BoxUnpackCoordinator.kt")
        val unpackBody = hostSrc.substringAfter("fun unpackBoxItem(").substringBefore("fun unpackRezzedObject(")
        assertFalse("unpackBoxItem must never call deleteObject", unpackBody.contains("deleteObject"))
        assertFalse("BoxUnpackCoordinator must never call deleteObject", coordinatorSrc.contains("deleteObject"))
        assertTrue("BoxUnpackCoordinator must use selectRezzedBoxCandidate", coordinatorSrc.contains("selectRezzedBoxCandidate"))

        val buildSrc = readAppSource("app/linkpoint/viewer/ui/BuildStudioSheet.kt")
        assertTrue(buildSrc.contains("world_build_studio_copy_all_to_inventory"))
        assertTrue(buildSrc.contains("contents_copy_to_inventory"))
        assertTrue(buildSrc.contains("contents_copy_item"))
        assertTrue(buildSrc.contains("contents_error_banner"))
        assertTrue(buildSrc.contains("contents_retry"))
        assertTrue(buildSrc.contains("TaskInventoryLoadState.Failed"))

        val worldActionSrc = readAppSource("app/linkpoint/viewer/ui/WorldActionSheet.kt")
        assertTrue(worldActionSrc.contains("world_action_unpack"))
        assertTrue(worldActionSrc.contains("host.unpackRezzedObject("))
        assertTrue(worldActionSrc.contains("host.unpackProgress.collectAsState()"))
        assertTrue(worldActionSrc.contains("enabled = !unpackRunning"))
    }

    @Test
    fun selectRezzedBoxCandidateMatchesNullOwnerObjectOnceObjectPropertiesConfirmSelfOwner() {
        val selfId = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val otherId = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val rezzedFullId = UUID.fromString("44444444-4444-4444-8444-444444444444")
        val rezTarget = Vec3(128f, 128f, 30f)

        // Full ObjectUpdate packets leave SimObject.ownerId == null until ObjectProperties arrives.
        val newlyRezzed = SimObject(
            localId = 200L,
            fullId = rezzedFullId,
            ownerId = null,
            position = rezTarget,
        )

        // Before ObjectProperties arrives, ownership is unverified so selector must not match.
        assertNull(
            selectRezzedBoxCandidate(
                candidates = listOf(newlyRezzed),
                selfId = selfId,
                boxName = "Outfit Box",
                objectProperties = emptyMap(),
                rezTarget = rezTarget,
            ),
        )

        // If ObjectProperties reports another resident as owner, selector must still reject it.
        assertNull(
            selectRezzedBoxCandidate(
                candidates = listOf(newlyRezzed),
                selfId = selfId,
                boxName = "Outfit Box",
                objectProperties = mapOf(
                    rezzedFullId to ObjectPropertiesInfo(
                        objectId = rezzedFullId,
                        name = "Outfit Box",
                        ownerId = otherId,
                    ),
                ),
                rezTarget = rezTarget,
            ),
        )

        // Once ObjectProperties confirms ownerId == selfId, selector matches the box.
        val matched = selectRezzedBoxCandidate(
            candidates = listOf(newlyRezzed),
            selfId = selfId,
            boxName = "Outfit Box",
            objectProperties = mapOf(
                rezzedFullId to ObjectPropertiesInfo(
                    objectId = rezzedFullId,
                    name = "Outfit Box",
                    ownerId = selfId,
                ),
            ),
            rezTarget = rezTarget,
        )
        assertEquals(200L, matched?.localId)
    }

    @Test
    fun unpackLoopsExitEarlyInspectNullOwnerOnceAndGuardUnconfirmedBoxDeletion() {
        val coordinatorSrc = readAppSource("app/linkpoint/viewer/BoxUnpackCoordinator.kt")
        val unpackBoxBody = coordinatorSrc.substringAfter("private suspend fun runInventoryBoxUnpack(")
            .substringBefore("private suspend fun runRezzedObjectUnpack(")
        val unpackRezzedBody = coordinatorSrc.substringAfter("private suspend fun runRezzedObjectUnpack(")
            .substringBefore("private suspend fun loadTaskInventory(")

        assertFalse("unpackBoxItem must not use return@repeat", unpackBoxBody.contains("return@repeat"))
        assertFalse("unpackRezzedObject must not use return@repeat", unpackRezzedBody.contains("return@repeat"))
        assertTrue("unpackBoxItem must inspect null-owner candidates", unpackBoxBody.contains("obj.ownerId == null"))
        assertTrue("unpackBoxItem must deduplicate inspectObject calls", unpackBoxBody.contains("inspectedLocalIds"))
        assertTrue("unpackBoxItem must populate hasNoCopyContents", unpackBoxBody.contains("hasNoCopyContents"))
        assertTrue(
            "unpackRezzedObject must target receivedItemsOrObjectsFolderId",
            unpackRezzedBody.contains("gateway.receivedItemsOrObjectsFolderId()"),
        )
        val takeUnpackedBoxRef: (ViewerHost, Long) -> Unit = ViewerHost::takeUnpackedBox
        assertNotNull("ViewerHost must expose takeUnpackedBox", takeUnpackedBoxRef)

        val shoppingUiSrc = readAppSource("app/linkpoint/viewer/ui/InventoryShoppingToolsUi.kt")
        assertTrue(shoppingUiSrc.contains("inventory_unpack_banner_take_box"))
        assertTrue(shoppingUiSrc.contains("host.takeUnpackedBox("))
        assertTrue(shoppingUiSrc.contains("inventory_unpack_banner_delete_box"))
        assertTrue(shoppingUiSrc.contains("ConfirmDestructiveDialog("))
        assertTrue(shoppingUiSrc.contains("hasNoCopyContents"))
        assertTrue(shoppingUiSrc.contains("host.deleteUnpackedBox("))

        val infoSrc = readAppSource("app/linkpoint/viewer/ui/InfoScreens.kt")
        // Unpack row is disabled while an unpack is running AND when rez is not
        // permitted; pin the exact combined guard, not just the running half.
        val missingInfoMarkers = listOf(
            "inventory_sheet_unpack_box",
            "val unpackEnabled = !unpackRunning && caps.canRez",
            ".audioClickable(enabled = unpackEnabled, role = Role.Button) { onUnpackBox(resolved) }",
        ).filterNot { infoSrc.contains(it) }
        assertTrue(
            "InfoScreens.kt missing expected unpack markers: $missingInfoMarkers",
            missingInfoMarkers.isEmpty(),
        )
    }
}
