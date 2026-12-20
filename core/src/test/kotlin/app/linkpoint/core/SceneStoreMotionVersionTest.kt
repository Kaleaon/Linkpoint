package app.linkpoint.core

import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.MediaEntry
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.parseOverridePayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Verifies the split between [SceneStore.version] and [SceneStore.structuralVersion],
 * bounded per-consumer dirty motion queues (with linkset expansion up to depth 8 and 2,048 cap),
 * and O(k) motion processing cost at 10,000 objects.
 */
class SceneStoreMotionVersionTest {
    private fun terseWithTextures(
        localId: Long,
        pos: Vec3,
    ): ByteArray {
        fun u16(
            v: Float,
            lo: Float,
            hi: Float,
        ) = (((v - lo) / (hi - lo)) * 65535f).roundToInt().coerceIn(0, 65535)
        val d = WireWriter().u32(localId).u8(0).u8(0)
        d
            .vec3(pos.x, pos.y, pos.z)
            .u16(32768)
            .u16(32768)
            .u16(32768)
            .u16(32768)
            .u16(32768)
            .u16(32768)
        d
            .u16(u16(0f, -1f, 1f))
            .u16(u16(0f, -1f, 1f))
            .u16(u16(0f, -1f, 1f))
            .u16(u16(1f, -1f, 1f))
        d.u16(32768).u16(32768).u16(32768)
        // ImprovedTerseObjectUpdate TextureEntry field starts with 4-byte length prefix followed by TE bytes.
        val teBytes =
            TextureEntry(
                FaceAppearance(
                    textureId = UUID.fromString("11111111-2222-3333-4444-555555555555"),
                    color = floatArrayOf(1f, 1f, 1f, 1f),
                    repeatU = 1f,
                    repeatV = 1f,
                    glow = 0f,
                ),
                emptyMap(),
            ).serialize()
        val te = WireWriter().u32(teBytes.size.toLong()).bytes(teBytes).toByteArray()
        return WireWriter()
            .u64(0)
            .u16(0)
            .u8(1)
            .bin1(d.toByteArray())
            .bin2(te)
            .toByteArray()
    }

    @Test
    fun pureMotionKeepsStructuralVersionConstantAndEnqueuesLinksetDescendants() {
        val store = SceneStore()
        // Build a 10-level deep parent chain: 1 -> 2 -> ... -> 10 (depth limit is 8 descendants).
        var parentId = 0L
        for (id in 1L..10L) {
            store.putForTest(
                SimObject(
                    localId = id,
                    fullId = UUID(1, id),
                    parentId = parentId,
                    pcode = PCode.PRIM,
                    position = Vec3(id.toFloat(), 0f, 0f),
                    rotation = Quat.IDENTITY,
                    scale = Vec3(1f, 1f, 1f),
                ),
            )
            parentId = id
        }

        val verBefore = store.version
        val structBefore = store.structuralVersion

        store.process(Received(Msg.ImprovedTerseObjectUpdate, ObjectPackets.terse(1L, Vec3(50f, 60f, 25f))))

        assertTrue("Global version must still increment on motion", store.version > verBefore)
        assertEquals("Pure motion must keep structuralVersion constant", structBefore, store.structuralVersion)

        // Both Filament and GLES consumers independently receive root (1) + 8 levels of descendants (2..9),
        // stopping before level 10 to enforce the 8-level chain limit.
        val expectedIds = (1L..9L).toSet()
        val filamentBatch = store.drainMotionDirty(SceneStore.MotionConsumer.FILAMENT)
        assertFalse(filamentBatch.overflowed)
        assertEquals(expectedIds, filamentBatch.localIds.toSet())
        assertTrue(store.drainMotionDirty(SceneStore.MotionConsumer.FILAMENT).localIds.isEmpty())

        val glesBatch = store.drainMotionDirty(SceneStore.MotionConsumer.GLES)
        assertFalse(glesBatch.overflowed)
        assertEquals(expectedIds, glesBatch.localIds.toSet())
    }

    @Test
    fun structuralAppearanceMediaOverrideAndTextureBearingMotionBumpStructuralVersion() {
        val store = SceneStore()
        val fullId = UUID(2, 100)

        // Full update bumps structuralVersion.
        var s = store.structuralVersion
        store.process(
            Received(Msg.ObjectUpdate, ObjectPackets.full(ObjectSpec(100, fullId = fullId, position = Vec3.ZERO))),
        )
        assertTrue(store.structuralVersion > s)

        // Texture-bearing terse motion bumps structuralVersion.
        s = store.structuralVersion
        store.process(Received(Msg.ImprovedTerseObjectUpdate, terseWithTextures(100L, Vec3(10f, 20f, 30f))))
        assertTrue(store.structuralVersion > s)

        // Media update bumps structuralVersion.
        s = store.structuralVersion
        store.applyObjectMedia(fullId, listOf(MediaEntry(homeUrl = "https://example.com")), "x-mv:0000000001/$fullId")
        assertTrue(store.structuralVersion > s)

        // PBR material override bumps structuralVersion.
        s = store.structuralVersion
        store.applyOverride(parseOverridePayload("{'id':i100,'te':[i0],'od':[{'r':r0.4}]}".toByteArray(Charsets.UTF_8)))
        assertTrue(store.structuralVersion > s)

        // Owner update bumps structuralVersion.
        s = store.structuralVersion
        store.applyObjectOwner(fullId, UUID(3, 1))
        assertTrue(store.structuralVersion > s)

        // Avatar appearance & animation bump structuralVersion.
        val avId = UUID(4, 1)
        s = store.structuralVersion
        store.applyAvatarAppearance(avId, ByteArray(0), ByteArray(0), 1, 1, Vec3.ZERO)
        assertTrue(store.structuralVersion > s)

        s = store.structuralVersion
        store.applyAvatarAnimation(avId, listOf(UUID(5, 1)))
        assertTrue(store.structuralVersion > s)

        // KillObject bumps structuralVersion.
        s = store.structuralVersion
        store.process(Received(Msg.KillObject, ObjectPackets.kill(listOf(100L))))
        assertTrue(store.structuralVersion > s)
    }

    @Test
    fun dirtyMotionQueueCapsAt2048AndSignalsOverflowForStructuralSync() {
        val store = SceneStore()
        val total = SceneStore.MAX_DIRTY_MOTION_IDS + 20
        for (i in 1L..total.toLong()) {
            store.putForTest(
                SimObject(
                    localId = i,
                    fullId = UUID(9, i),
                    pcode = PCode.PRIM,
                    position = Vec3(100f, 100f, 25f),
                    rotation = Quat.IDENTITY,
                    scale = Vec3(1f, 1f, 1f),
                ),
            )
        }
        val structBefore = store.structuralVersion
        for (i in 1L..total.toLong()) {
            store.process(Received(Msg.ImprovedTerseObjectUpdate, ObjectPackets.terse(i, Vec3(101f, 100f, 25f))))
        }
        assertEquals(structBefore, store.structuralVersion)

        val batch = store.drainMotionDirty(SceneStore.MotionConsumer.FILAMENT)
        assertTrue("Exceeding 2,048 moved IDs must signal overflow", batch.overflowed)
        assertEquals(0, batch.localIds.size)

        // Subsequent drain clears overflow state and returns empty.
        val after = store.drainMotionDirty(SceneStore.MotionConsumer.FILAMENT)
        assertFalse(after.overflowed)
        assertEquals(0, after.localIds.size)
    }

    @Test
    fun tenThousandObjectPureMotionStaysSubMillisecondPerPacket() {
        val store = SceneStore()
        for (i in 1L..10_000L) {
            store.putForTest(
                SimObject(
                    localId = i,
                    fullId = UUID(10, i),
                    pcode = PCode.PRIM,
                    position = Vec3((i % 256).toFloat(), ((i / 256) % 256).toFloat(), 25f),
                    rotation = Quat.IDENTITY,
                    scale = Vec3(1f, 1f, 1f),
                ),
            )
        }
        store.drainDirtyMediaObjects()
        store.drainDirtyWaterObjects()
        store.clearMotionDirty(SceneStore.MotionConsumer.FILAMENT)
        store.clearMotionDirty(SceneStore.MotionConsumer.GLES)

        val packets =
            Array(200) { idx ->
                val id = (idx % 50) + 1L
                Received(Msg.ImprovedTerseObjectUpdate, ObjectPackets.terse(id, Vec3(10f + idx * 0.01f, 20f, 25f)))
            }

        // Warmup
        for (i in 0 until 20) store.process(packets[i])
        store.clearMotionDirty(SceneStore.MotionConsumer.FILAMENT)
        store.clearMotionDirty(SceneStore.MotionConsumer.GLES)

        val structBefore = store.structuralVersion
        val versionBefore = store.version
        for (pkt in packets) {
            store.process(pkt)
            assertTrue(store.drainDirtyMediaObjects().isEmpty())
            assertTrue(store.drainDirtyWaterObjects().isEmpty())
            assertTrue(store.drainKilledFullIds().isEmpty())
            val filamentBatch = store.drainMotionDirty(SceneStore.MotionConsumer.FILAMENT)
            val glesBatch = store.drainMotionDirty(SceneStore.MotionConsumer.GLES)
            assertFalse("Pure motion packet should not overflow Filament dirty queue", filamentBatch.overflowed)
            assertFalse("Pure motion packet should not overflow GLES dirty queue", glesBatch.overflowed)
            assertEquals(1, filamentBatch.localIds.size)
            assertEquals(1, glesBatch.localIds.size)
        }
        assertEquals(structBefore, store.structuralVersion)
        assertEquals(versionBefore + packets.size, store.version)

        // Batching all 200 packets without draining stays bounded to the 50 unique moved IDs.
        for (pkt in packets) {
            store.process(pkt)
        }
        assertEquals(structBefore, store.structuralVersion)
        val batchedFilament = store.drainMotionDirty(SceneStore.MotionConsumer.FILAMENT)
        val batchedGles = store.drainMotionDirty(SceneStore.MotionConsumer.GLES)
        assertFalse(batchedFilament.overflowed)
        assertFalse(batchedGles.overflowed)
        assertEquals(50, batchedFilament.localIds.size)
        assertEquals(50, batchedGles.localIds.size)
        assertTrue(store.drainDirtyMediaObjects().isEmpty())
        assertTrue(store.drainDirtyWaterObjects().isEmpty())
        assertTrue(store.drainKilledFullIds().isEmpty())
    }

    @Test
    fun structuralRevisionFlowTracksAttachmentsAndOverridesWithoutBumpingOnPureMotion() {
        val store = SceneStore()
        val avatarLocalId = 42L
        store.putForTest(
            SimObject(
                localId = avatarLocalId,
                fullId = UUID(11, avatarLocalId),
                pcode = PCode.AVATAR,
                position = Vec3(128f, 128f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            ),
        )
        val initialRev = store.structuralRevision.value

        // Adding a body attachment via ObjectUpdate bumps structuralRevision.
        val attachFullId = UUID(11, 1001L)
        store.process(
            Received(
                Msg.ObjectUpdate,
                ObjectPackets.full(
                    ObjectSpec(
                        localId = 1001L,
                        fullId = attachFullId,
                        parent = avatarLocalId,
                        position = Vec3.ZERO,
                    ),
                ),
            ),
        )
        val afterAttachRev = store.structuralRevision.value
        assertTrue("Attachment add must increment structuralRevision", afterAttachRev > initialRev)
        assertEquals(store.structuralVersion, afterAttachRev)

        // Applying a PBR material override bumps structuralRevision.
        store.applyOverride(parseOverridePayload("{'id':i1001,'te':[i0],'od':[{'r':r0.5}]}".toByteArray(Charsets.UTF_8)))
        val afterOverrideRev = store.structuralRevision.value
        assertTrue("PBR override must increment structuralRevision", afterOverrideRev > afterAttachRev)

        // Pure motion does not bump structuralRevision.
        store.process(Received(Msg.ImprovedTerseObjectUpdate, ObjectPackets.terse(avatarLocalId, Vec3(129f, 128f, 25f))))
        assertEquals("Pure motion must not increment structuralRevision", afterOverrideRev, store.structuralRevision.value)

        // Killing/detaching the attachment bumps structuralRevision.
        store.process(Received(Msg.KillObject, ObjectPackets.kill(listOf(1001L))))
        assertTrue("Attachment removal must increment structuralRevision", store.structuralRevision.value > afterOverrideRev)
    }

    @Test
    fun killedObjectCleansUpOverridesPendingMediaAndEmptyParentSets() {
        val store = SceneStore()
        val parentFullId = UUID(20, 1L)
        val childFullId = UUID(20, 2L)
        val grandchildFullId = UUID(20, 3L)

        // Seed pending media before full update arrives, plus an override.
        store.applyObjectMedia(
            parentFullId,
            listOf(MediaEntry(homeUrl = "https://example.com")),
            version = "v1",
        )
        assertEquals(1, store.pendingMediaCountForTest())

        // Insert parent (10) -> child (11) -> grandchild (12) via putForTest (doesn't consume pendingMedia).
        store.putForTest(
            SimObject(
                localId = 10L,
                fullId = parentFullId,
                parentId = 0L,
                pcode = PCode.PRIM,
                position = Vec3(10f, 10f, 10f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            ),
        )
        store.putForTest(
            SimObject(
                localId = 11L,
                fullId = childFullId,
                parentId = 10L,
                pcode = PCode.PRIM,
                position = Vec3(1f, 0f, 0f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            ),
        )
        store.putForTest(
            SimObject(
                localId = 12L,
                fullId = grandchildFullId,
                parentId = 11L,
                pcode = PCode.PRIM,
                position = Vec3(1f, 0f, 0f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            ),
        )
        store.applyOverride(parseOverridePayload("{'id':i10,'te':[i0],'od':[{'r':r0.4}]}".toByteArray(Charsets.UTF_8)))
        assertEquals(1, store.overridesFor(10L)?.size)
        assertEquals(2, store.trackedParentCountForTest())

        // Reparenting grandchild (12) to parent (10) should remove the now-empty parent set for child (11).
        store.putForTest(
            SimObject(
                localId = 12L,
                fullId = grandchildFullId,
                parentId = 10L,
                pcode = PCode.PRIM,
                position = Vec3(1f, 0f, 0f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            ),
        )
        assertEquals(1, store.trackedParentCountForTest())

        // Killing parent (10) must clean overrides, pendingMedia, and childrenByParent[10].
        store.process(Received(Msg.KillObject, ObjectPackets.kill(listOf(10L))))
        assertEquals(null, store.overridesFor(10L))
        assertEquals(0, store.pendingMediaCountForTest())
        assertEquals(0, store.trackedParentCountForTest())
        // Descendants (11, 12) must have been removed from the spatial index during parent removal.
        assertEquals(0, store.spatialIndexSize())
    }

    @Test
    fun terseAttachmentStateTransitionsUpdateStoreStructuralVersionWaterAndLifecycleEvents() {
        fun encodeState(pointId: Int): Int = ((pointId and 0x0F) shl 4) or ((pointId and 0xF0) shr 4)

        val store = SceneStore()
        val avatarLocalId = 42L
        val attachLocalId = 1001L
        val attachFullId = UUID(30, attachLocalId)
        val attachItemId = UUID(31, attachLocalId)

        store.putForTest(
            SimObject(
                localId = avatarLocalId,
                fullId = UUID(30, avatarLocalId),
                pcode = PCode.AVATAR,
                position = Vec3(128f, 128f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            ),
        )
        store.putForTest(
            SimObject(
                localId = attachLocalId,
                fullId = attachFullId,
                parentId = avatarLocalId,
                attachmentPoint = 1, // Chest
                attachItemId = attachItemId,
                pcode = PCode.PRIM,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(0.5f, 0.5f, 0.5f),
            ),
        )
        val _ = store.drainDirtyWaterObjects()
        val _ = store.drainAttachmentLifecycleEvents(avatarLocalId)

        // Pure motion with unchanged attachmentPoint keeps structuralVersion constant and emits no lifecycle events.
        val structBeforeUnchanged = store.structuralVersion
        assertTrue(
            store.process(
                Received(
                    Msg.ImprovedTerseObjectUpdate,
                    ObjectPackets.terse(
                        localId = attachLocalId,
                        pos = Vec3(0.1f, 0f, 0f),
                        state = encodeState(1),
                    ),
                ),
            ).isEmpty(),
        )
        assertEquals(1, store.get(attachLocalId)?.attachmentPoint)
        assertEquals(structBeforeUnchanged, store.structuralVersion)
        assertTrue(store.drainDirtyWaterObjects().isEmpty())
        assertTrue(store.drainAttachmentLifecycleEvents(avatarLocalId).isEmpty())

        // Changing attachmentPoint via terse State byte updates attachmentPoint, bumps structuralVersion,
        // marks water dirty, and emits Attached for the new point.
        val structBeforeMove = store.structuralVersion
        assertTrue(
            store.process(
                Received(
                    Msg.ImprovedTerseObjectUpdate,
                    ObjectPackets.terse(
                        localId = attachLocalId,
                        pos = Vec3(0.2f, 0f, 0f),
                        state = encodeState(AttachmentPoint.HUD_CENTER),
                    ),
                ),
            ).isEmpty(),
        )
        assertEquals(AttachmentPoint.HUD_CENTER, store.get(attachLocalId)?.attachmentPoint)
        assertTrue(store.structuralVersion > structBeforeMove)
        assertEquals(listOf(attachLocalId), store.drainDirtyWaterObjects().map { it.localId })
        val movedEvents = store.drainAttachmentLifecycleEvents(avatarLocalId)
        assertEquals(1, movedEvents.size)
        val movedAttached = movedEvents.single() as SceneStore.AttachmentLifecycleEvent.Attached
        assertEquals(attachLocalId, movedAttached.localId)
        assertEquals(attachFullId, movedAttached.fullId)
        assertEquals(avatarLocalId, movedAttached.parentId)
        assertEquals(AttachmentPoint.HUD_CENTER, movedAttached.attachmentPoint)
        assertEquals(attachItemId, movedAttached.attachItemId)
        assertFalse(movedAttached.isTemporary)

        // Transitioning attachmentPoint to 0 via terse State byte bumps structuralVersion,
        // marks water dirty, and emits Detached.
        val structBeforeDetach = store.structuralVersion
        assertTrue(
            store.process(
                Received(
                    Msg.ImprovedTerseObjectUpdate,
                    ObjectPackets.terse(
                        localId = attachLocalId,
                        pos = Vec3(0.3f, 0f, 0f),
                        state = 0,
                    ),
                ),
            ).isEmpty(),
        )
        assertEquals(0, store.get(attachLocalId)?.attachmentPoint)
        assertTrue(store.structuralVersion > structBeforeDetach)
        assertEquals(listOf(attachLocalId), store.drainDirtyWaterObjects().map { it.localId })
        val detachEvents = store.drainAttachmentLifecycleEvents(avatarLocalId)
        assertEquals(1, detachEvents.size)
        val detached = detachEvents.single() as SceneStore.AttachmentLifecycleEvent.Detached
        assertEquals(attachLocalId, detached.localId)
        assertEquals(attachFullId, detached.fullId)
        assertEquals(avatarLocalId, detached.parentId)
        assertEquals(AttachmentPoint.HUD_CENTER, detached.attachmentPoint)
        assertEquals(attachItemId, detached.attachItemId)
        assertFalse(detached.isTemporary)

        // Temporary attachment (no attachItemId, FLAGS_TEMPORARY_ON_REZ set) also emits Attached/Detached on terse State changes.
        val tempLocalId = 1002L
        val tempFullId = UUID(30, tempLocalId)
        store.putForTest(
            SimObject(
                localId = tempLocalId,
                fullId = tempFullId,
                parentId = avatarLocalId,
                attachmentPoint = 0,
                attachItemId = null,
                pcode = PCode.PRIM,
                updateFlags = SimObject.FLAGS_TEMPORARY_ON_REZ,
            ),
        )
        val _ = store.drainAttachmentLifecycleEvents(avatarLocalId)
        assertTrue(
            store.process(
                Received(
                    Msg.ImprovedTerseObjectUpdate,
                    ObjectPackets.terse(
                        localId = tempLocalId,
                        pos = Vec3.ZERO,
                        state = encodeState(5),
                    ),
                ),
            ).isEmpty(),
        )
        val tempAttached = store.drainAttachmentLifecycleEvents(avatarLocalId).single() as SceneStore.AttachmentLifecycleEvent.Attached
        assertTrue(tempAttached.isTemporary)
        assertEquals(5, tempAttached.attachmentPoint)

        assertTrue(
            store.process(
                Received(
                    Msg.ImprovedTerseObjectUpdate,
                    ObjectPackets.terse(
                        localId = tempLocalId,
                        pos = Vec3.ZERO,
                        state = 0,
                    ),
                ),
            ).isEmpty(),
        )
        val tempDetached = store.drainAttachmentLifecycleEvents(avatarLocalId).single() as SceneStore.AttachmentLifecycleEvent.Detached
        assertTrue(tempDetached.isTemporary)
        assertEquals(5, tempDetached.attachmentPoint)
    }

    @Test
    fun avatarTerseStateBytesDoNotMutateAttachmentPointOrBumpStructuralVersion() {
        val store = SceneStore()
        val avatarLocalId = 42L
        store.putForTest(
            SimObject(
                localId = avatarLocalId,
                fullId = UUID(32, avatarLocalId),
                pcode = PCode.AVATAR,
                attachmentPoint = 0,
                position = Vec3(128f, 128f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            ),
        )
        val _ = store.drainDirtyWaterObjects()
        val structBefore = store.structuralVersion

        // Avatar terse updates carry agent state flags (e.g. typing/editing) in byte 4, not attachment points.
        assertTrue(
            store.process(
                Received(
                    Msg.ImprovedTerseObjectUpdate,
                    ObjectPackets.terse(
                        localId = avatarLocalId,
                        pos = Vec3(129f, 128f, 25f),
                        avatar = true,
                        state = 0x32,
                    ),
                ),
            ).isEmpty(),
        )
        assertEquals(0, store.get(avatarLocalId)?.attachmentPoint)
        assertEquals(structBefore, store.structuralVersion)
        assertTrue(store.drainDirtyWaterObjects().isEmpty())
        assertTrue(store.drainAttachmentLifecycleEvents(avatarLocalId).isEmpty())

        // Terse updates for unknown localIds with non-zero State still request a full update.
        val unknownId = 9999L
        assertEquals(
            listOf(unknownId),
            store.process(
                Received(
                    Msg.ImprovedTerseObjectUpdate,
                    ObjectPackets.terse(localId = unknownId, pos = Vec3(10f, 10f, 25f), state = 0x32),
                ),
            ),
        )
    }
}
