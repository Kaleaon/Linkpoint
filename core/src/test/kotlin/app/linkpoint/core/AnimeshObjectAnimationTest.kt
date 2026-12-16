package app.linkpoint.core

import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class AnimeshObjectAnimationTest {

    @Test
    fun objectAnimationHigh30DecodesObjectIdAnimationsAndSequences() {
        val objectId = UUID.fromString("11111111-2222-4333-8444-555555555555")
        val animA = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111111")
        val animB = UUID.fromString("bbbbbbbb-2222-4222-8222-222222222222")

        val body = WireWriter().apply {
            uuid(objectId)
            u8(2)
            uuid(animA)
            s32(7)
            uuid(animB)
            s32(42)
        }.toByteArray()

        val parsed = Messages.parse(Msg.ObjectAnimation, body)
        assertTrue("Expected Incoming.ObjectAnimation, got $parsed", parsed is Incoming.ObjectAnimation)
        val msg = parsed as Incoming.ObjectAnimation
        assertEquals(objectId, msg.objectId)
        assertEquals(listOf(animA, animB), msg.animations)
        assertEquals(listOf(animA to 7, animB to 42), msg.animationSequences)
    }

    @Test
    fun objectAnimationHigh30DecodesEmptyList() {
        val objectId = UUID.randomUUID()
        val body = WireWriter().apply {
            uuid(objectId)
            u8(0)
        }.toByteArray()

        val msg = Messages.parse(Msg.ObjectAnimation, body) as Incoming.ObjectAnimation
        assertEquals(objectId, msg.objectId)
        assertTrue(msg.animations.isEmpty())
        assertTrue(msg.animationSequences.isEmpty())
    }

    @Test
    fun sceneStoreApplyObjectAnimationUpdatesAndClearsOnKillAndReset() {
        val scene = SceneStore()
        val objFullId = UUID.randomUUID()
        val animA = UUID.randomUUID()
        val animB = UUID.randomUUID()
        val obj = SimObject(
            localId = 100L,
            fullId = objFullId,
            pcode = PCode.PRIM,
            isAnimesh = true,
            sculpt = SculptInfo(UUID.randomUUID(), type = 5),
            position = Vec3(128f, 128f, 25f),
        )
        scene.putForTest(obj)

        val v0 = scene.version
        scene.applyObjectAnimation(objFullId, listOf(animA), listOf(animA to 1))
        assertTrue(scene.version > v0)
        val st1 = scene.objectAnimation(objFullId)
        assertNotNull(st1)
        assertEquals(listOf(animA), st1!!.animations)
        assertEquals(listOf(animA to 1), st1.animationSequences)
        assertEquals(1L, st1.revision)

        // Identical update is a no-op.
        val v1 = scene.version
        scene.applyObjectAnimation(objFullId, listOf(animA), listOf(animA to 1))
        assertEquals(v1, scene.version)

        // Updated sequence increments revision.
        scene.applyObjectAnimation(objFullId, listOf(animA, animB), listOf(animA to 2, animB to 3))
        val st2 = scene.objectAnimation(objFullId)!!
        assertEquals(listOf(animA to 2, animB to 3), st2.animationSequences)
        assertEquals(2L, st2.revision)

        // KillObject removes animation state for the killed object.
        val _ = scene.process(Received(Msg.KillObject, WireWriter().u8(1).u32(100L).toByteArray()))
        assertNull(scene.objectAnimation(objFullId))

        // Scene reset clears any pending object animation state.
        val orphanId = UUID.randomUUID()
        scene.applyObjectAnimation(orphanId, listOf(animB), listOf(animB to 9))
        assertNotNull(scene.objectAnimation(orphanId))
        scene.clear()
        assertNull(scene.objectAnimation(orphanId))
    }

    @Test
    fun sceneStoreAnimeshRootAndIndexingHandlesRezzedAttachedHudAndOutOfOrderArrival() {
        val scene = SceneStore()
        val meshAsset = UUID.randomUUID()

        // 1. Rezzed multi-prim Animesh linkset (non-mesh root + rigged mesh child).
        val rezzedRoot = SimObject(
            localId = 10L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            isAnimesh = true,
            position = Vec3(128f, 132f, 25f),
        )
        val rezzedChild = SimObject(
            localId = 11L,
            fullId = UUID.randomUUID(),
            parentId = 10L,
            pcode = PCode.PRIM,
            isAnimesh = false,
            sculpt = SculptInfo(meshAsset, type = 5),
            position = Vec3(0f, 0f, 0.5f),
        )
        // Out-of-order: child arrives before root.
        scene.putForTest(rezzedChild)
        assertNull(scene.animeshRoot(rezzedChild))
        scene.putForTest(rezzedRoot)
        assertEquals(10L, scene.animeshRoot(rezzedRoot)?.localId)
        assertEquals(10L, scene.animeshRoot(rezzedChild)?.localId)
        assertTrue(scene.animeshObjects().any { it.localId == 10L })
        assertFalse(scene.animeshObjects().any { it.localId == 11L })

        // 2. Attached non-HUD multi-prim Animesh linkset (out-of-order: child -> root -> avatar).
        val avatar = SimObject(
            localId = 20L,
            fullId = UUID.randomUUID(),
            pcode = PCode.AVATAR,
            position = Vec3(128f, 134f, 25f),
        )
        val attachedRoot = SimObject(
            localId = 21L,
            fullId = UUID.randomUUID(),
            parentId = 20L,
            attachmentPoint = 4, // Right Shoulder
            pcode = PCode.PRIM,
            isAnimesh = true,
            sculpt = SculptInfo(meshAsset, type = 5),
            position = Vec3(0.2f, 0f, 0.1f),
        )
        val attachedChild = SimObject(
            localId = 22L,
            fullId = UUID.randomUUID(),
            parentId = 21L,
            pcode = PCode.PRIM,
            isAnimesh = false,
            sculpt = SculptInfo(meshAsset, type = 5),
            position = Vec3(0f, 0.1f, 0f),
        )
        scene.putForTest(attachedChild)
        scene.putForTest(attachedRoot)
        scene.putForTest(avatar)

        assertEquals(21L, scene.animeshRoot(attachedRoot)?.localId)
        assertEquals(21L, scene.animeshRoot(attachedChild)?.localId)
        assertTrue(
            "Attached non-HUD Animesh root must be retained in animeshObjects()",
            scene.animeshObjects().any { it.localId == 21L },
        )
        assertFalse(scene.animeshObjects().any { it.localId == 22L })

        // Attached Animesh must stay out of worldSpatialIndex while rezzed Animesh stays in it.
        val visibleOut = ArrayList<SimObject>()
        scene.queryVisibleWorldObjects(
            camX = 128f,
            camY = 128f,
            camZ = 25f,
            maxDistanceMeters = 64f,
            culler = null,
            outObjects = visibleOut,
        )
        val visibleWorld = visibleOut.map { it.localId }.toSet()
        assertTrue("Rezzed Animesh root should be in worldSpatialIndex", 10L in visibleWorld)
        assertFalse("Attached Animesh root must NOT be in worldSpatialIndex", 21L in visibleWorld)
        assertFalse("Attached Animesh child must NOT be in worldSpatialIndex", 22L in visibleWorld)

        // 3. HUD Animesh must remain excluded.
        val hudAnimesh = SimObject(
            localId = 23L,
            fullId = UUID.randomUUID(),
            parentId = 20L,
            attachmentPoint = AttachmentPoint.HUD_CENTER,
            pcode = PCode.PRIM,
            isAnimesh = true,
            sculpt = SculptInfo(meshAsset, type = 5),
        )
        scene.putForTest(hudAnimesh)
        assertNull("HUD Animesh must return null from animeshRoot()", scene.animeshRoot(hudAnimesh))
        assertFalse("HUD Animesh must not appear in animeshObjects()", scene.animeshObjects().any { it.localId == 23L })
    }
}
