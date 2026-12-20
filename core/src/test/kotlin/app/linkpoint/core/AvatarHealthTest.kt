package app.linkpoint.core

import app.linkpoint.core.model.ScriptControlState
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.net.AgentControl
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.Received
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AnimationPlayer
import app.linkpoint.core.scene.AvatarPoseWorkspace
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class AvatarHealthTest {

    @Test
    fun revokePermissionsPacketRoundTripMatchesMessageTemplate() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val objectId = UUID.randomUUID()
        val perms = ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION or ScriptPermissionPrompt.PERM_TAKE_CONTROLS

        val wire193 = 0xFFFF00C1L.toInt()
        assertEquals(wire193, Msg.RevokePermissions)

        val out = Messages.revokePermissions(agentId, sessionId, objectId, perms)
        assertEquals(Msg.RevokePermissions, out.id)
        assertTrue(out.reliable)

        val encoded = PacketCodec.encode(7, 0, out.id, out.body)
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x00, 0xC1.toByte()),
            encoded.copyOfRange(6, 10),
        )
        val decoded = PacketCodec.decode(encoded)
        assertEquals(Msg.RevokePermissions, decoded.messageId)

        val r = WireReader(decoded.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(objectId, r.uuid())
        assertEquals(perms.toLong() and 0xFFFFFFFFL, r.u32())
        assertEquals(0, r.remaining)

        // Default bitmask uses ALL_REVOCABLE_PERMISSIONS
        val defaultOut = Messages.revokePermissions(agentId, sessionId, objectId)
        val rDefault = WireReader(defaultOut.body)
        rDefault.uuid()
        rDefault.uuid()
        rDefault.uuid()
        assertEquals(ScriptPermissionPrompt.ALL_REVOCABLE_PERMISSIONS.toLong() and 0xFFFFFFFFL, rDefault.u32())
    }

    @Test
    fun avatarAnimationDecodesAnimationSourceListAndHandlesEmptyOrTruncatedSources() {
        val avatarId = UUID.randomUUID()
        val anim1 = UUID.randomUUID()
        val anim2 = UUID.randomUUID()
        val source1 = UUID.randomUUID()
        val source2 = UUID.randomUUID()

        // Full packet with two animations and two animating source objects
        val wFull = WireWriter()
            .uuid(avatarId)
            .u8(2)
            .uuid(anim1).s32(1)
            .uuid(anim2).s32(2)
            .u8(2)
            .uuid(source1)
            .uuid(source2)
            .u8(0) // PhysicalAvatarEventList
        val parsedFull = Messages.parse(Msg.AvatarAnimation, wFull.toByteArray()) as Incoming.AvatarAnimation
        assertEquals(avatarId, parsedFull.avatarId)
        assertEquals(listOf(anim1, anim2), parsedFull.animations)
        assertEquals(listOf(source1, source2), parsedFull.animationSources)

        // Packet with empty AnimationSourceList
        val wEmpty = WireWriter()
            .uuid(avatarId)
            .u8(1)
            .uuid(anim1).s32(1)
            .u8(0)
            .u8(0)
        val parsedEmpty = Messages.parse(Msg.AvatarAnimation, wEmpty.toByteArray()) as Incoming.AvatarAnimation
        assertEquals(listOf(anim1), parsedEmpty.animations)
        assertTrue(parsedEmpty.animationSources.isEmpty())

        // Packet omitting AnimationSourceList completely (legacy/short payload)
        val wShort = WireWriter()
            .uuid(avatarId)
            .u8(1)
            .uuid(anim1).s32(1)
        val parsedShort = Messages.parse(Msg.AvatarAnimation, wShort.toByteArray()) as Incoming.AvatarAnimation
        assertEquals(listOf(anim1), parsedShort.animations)
        assertTrue(parsedShort.animationSources.isEmpty())
    }

    @Test
    fun sceneStoreStoresDeduplicatedNonNullAnimationSourcesAndBumpsRevision() {
        val store = SceneStore()
        val avatarId = UUID.randomUUID()
        val animId = UUID.randomUUID()
        val objA = UUID.randomUUID()
        val objB = UUID.randomUUID()

        val rev0 = store.appearanceRevision.value
        store.applyAvatarAnimation(
            avatarId = avatarId,
            animations = listOf(animId),
            animationSources = listOf(objA, Messages.NULL_UUID, objA, objB),
        )
        val state = store.avatarAppearance(avatarId)!!
        assertEquals(listOf(animId), state.animations)
        assertEquals(listOf(objA, objB), state.animationSources)
        assertTrue(store.appearanceRevision.value > rev0)

        // Updating only sources still bumps appearanceRevision
        val rev1 = store.appearanceRevision.value
        store.applyAvatarAnimation(
            avatarId = avatarId,
            animations = listOf(animId),
            animationSources = listOf(objB),
        )
        assertEquals(listOf(objB), store.avatarAppearance(avatarId)!!.animationSources)
        assertTrue(store.appearanceRevision.value > rev1)
    }

    @Test
    fun coordinatorStopAndRevokeSendsStopAnimsRevokePermissionsAndReleasesControls() {
        val store = SceneStore()
        val selfId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val anim1 = UUID.randomUUID()
        val anim2 = UUID.randomUUID()
        val animSourceObj = UUID.randomUUID()
        val grantedScriptObj = UUID.randomUUID()

        store.applyAvatarAnimation(selfId, listOf(anim1, anim2), listOf(animSourceObj))
        // Seed self avatar and 2 worn attachments in SceneStore
        store.putForTest(
            SimObject(
                localId = 100L,
                fullId = selfId,
                parentId = 0L,
                pcode = PCode.AVATAR,
                position = Vec3(128f, 128f, 25f),
                rotation = Quat.IDENTITY,
                scale = Vec3(0.45f, 0.6f, 1.8f),
            ),
        )
        store.putForTest(
            SimObject(
                localId = 201L,
                fullId = UUID.randomUUID(),
                parentId = 100L,
                pcode = 9,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(0.2f, 0.2f, 0.2f),
            ),
        )
        store.putForTest(
            SimObject(
                localId = 202L,
                fullId = UUID.randomUUID(),
                parentId = 100L,
                pcode = 9,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(0.2f, 0.2f, 0.2f),
            ),
        )

        val sentPackets = mutableListOf<Outgoing>()
        val sentAnimBatches = mutableListOf<List<Pair<UUID, Boolean>>>()
        var releasedControls = 0
        var rebaked = 0
        var syncedAttachments = 0
        var connected = true
        val controls = ScriptControlState(capturedMask = AgentControl.AT_POS or AgentControl.ML_LBUTTON_DOWN)

        val coordinator = AvatarHealthCoordinator(
            scene = store,
            isConnected = { connected },
            agentIdProvider = { selfId },
            sessionIdProvider = { sessionId },
            scriptControlsProvider = { controls },
            sendPacket = { sentPackets += it },
            sendAnimations = { sentAnimBatches += it },
            releaseScriptControls = { releasedControls++ },
            rebakeAvatarTextures = { rebaked++ },
            syncWornAttachments = { syncedAttachments++ },
            logSystem = {},
        )
        coordinator.recordGrantedScriptObject(grantedScriptObj)

        val snap = coordinator.snapshot()
        assertEquals(2, snap.activeAnimationCount)
        assertEquals(1, snap.animatingObjectCount)
        assertEquals(2, snap.capturedControlCount)
        assertEquals(1, snap.grantedScriptObjectCount)

        // 1. Stop Avatar Animations
        val stopRes = coordinator.stopAvatarAnimations()
        assertTrue(stopRes.success)
        assertEquals(2, stopRes.stoppedAnimations)
        assertEquals(listOf(anim1 to false, anim2 to false), sentAnimBatches.last())

        // 2. Stop Animations & Revoke Permissions
        val revokeRes = coordinator.stopAnimationsAndRevokePermissions()
        assertTrue(revokeRes.success)
        assertEquals(2, revokeRes.stoppedAnimations)
        assertEquals(2, revokeRes.revokedObjects)
        assertTrue(revokeRes.releasedControls)
        assertEquals(1, releasedControls)

        val revokePackets = sentPackets.filter { it.id == Msg.RevokePermissions }
        assertEquals(2, revokePackets.size)
        val revokedIds = revokePackets.map { pkt ->
            val r = WireReader(pkt.body)
            assertEquals(selfId, r.uuid())
            assertEquals(sessionId, r.uuid())
            r.uuid()
        }.toSet()
        assertEquals(setOf(animSourceObj, grantedScriptObj), revokedIds)

        // 3. Refresh Attachments
        val attachRes = coordinator.refreshAttachments()
        assertTrue(attachRes.success)
        assertEquals(2, attachRes.refreshedAttachments)
        assertEquals(1, syncedAttachments)
        assertTrue(sentPackets.any { it.id == Msg.RequestMultipleObjects })

        // 4. Force Appearance Update
        val bakeRes = coordinator.forceAppearanceUpdate()
        assertTrue(bakeRes.success)
        assertTrue(bakeRes.rebakedAppearance)
        assertEquals(1, rebaked)

        // 5. Full Avatar Reset runs all steps including skeleton callback
        var skeletonResetCalls = 0
        val fullRes = coordinator.fullAvatarReset { skeletonResetCalls++ }
        assertTrue(fullRes.success)
        assertEquals(1, skeletonResetCalls)
        assertEquals(2, releasedControls)
        assertEquals(2, rebaked)

        // 6. Offline safety: never crashes and reports offline clearly
        connected = false
        val offlineStop = coordinator.stopAvatarAnimations()
        assertFalse(offlineStop.success)
        assertTrue(offlineStop.offline)
        val offlineRevoke = coordinator.stopAnimationsAndRevokePermissions()
        assertFalse(offlineRevoke.success)
        assertTrue(offlineRevoke.offline)
        val offlineFull = coordinator.fullAvatarReset { skeletonResetCalls++ }
        assertFalse(offlineFull.success)
        assertTrue(offlineFull.offline)
        assertEquals(2, skeletonResetCalls)
    }

    @Test
    fun animationPlayerClearAndAvatarRigResetWorkspaceRestoreRestBindPose() {
        val player = AnimationPlayer()
        val animId = UUID.randomUUID()
        player.syncActive(listOf(animId), nowSec = 1.0f)
        assertEquals(setOf(animId), player.trackIds())
        player.clear()
        assertTrue(player.trackIds().isEmpty())

        val ws = AvatarPoseWorkspace()
        val deformed = AvatarRig.computePoseInto(
            workspace = ws,
            avatarScaleZ = 1.8f,
            jointPosOverrides = mapOf("mHead" to Vec3(0f, 0f, 0.9f)),
            poserOverrides = mapOf("mChest" to Quat.fromAxisAngle(Vec3(0f, 0f, 1f), 1.0f)),
        )
        val deformedHead = deformed.jointPosition("mHead")

        val reset = AvatarRig.resetWorkspaceToBindPose(workspace = ws, avatarScaleZ = 1.8f)
        val restHead = reset.jointPosition("mHead")
        val baselineWs = AvatarPoseWorkspace()
        val baseline = AvatarRig.computePoseInto(workspace = baselineWs, avatarScaleZ = 1.8f)
        val baselineHead = baseline.jointPosition("mHead")

        assertTrue(
            "Deformed head Z (${deformedHead.z}) should differ from rest head Z (${restHead.z})",
            kotlin.math.abs(deformedHead.z - restHead.z) > 0.1f,
        )
        assertEquals(baselineHead.x, restHead.x, 1e-4f)
        assertEquals(baselineHead.y, restHead.y, 1e-4f)
        assertEquals(baselineHead.z, restHead.z, 1e-4f)
    }

    @Test
    fun sceneStorePreservesPerAnimationSourcePairingAndTracksBounded100EntryHistory() {
        val store = SceneStore()
        val avatarId = UUID.randomUUID()
        val animA = UUID.randomUUID()
        val animB = UUID.randomUUID()
        val animC = UUID.randomUUID()
        val objA = UUID.randomUUID()
        val objB = UUID.randomUUID()

        // Duplicate source object across two animations + one animation with missing/null source
        store.applyAvatarAnimation(
            avatarId = avatarId,
            animations = listOf(animA, animB, animC),
            animationSources = listOf(objA, objA, Messages.NULL_UUID),
            animationSequences = listOf(animA to 10, animB to 11, animC to 12),
            timestampMs = 1_000L,
        )
        val appearance = store.avatarAppearance(avatarId)!!
        assertEquals(3, appearance.animationEntries.size)
        assertEquals(animA, appearance.animationEntries[0].animationId)
        assertEquals(10, appearance.animationEntries[0].sequenceId)
        assertEquals(objA, appearance.animationEntries[0].sourceObjectId)
        assertEquals(animB, appearance.animationEntries[1].animationId)
        assertEquals(objA, appearance.animationEntries[1].sourceObjectId)
        assertEquals(animC, appearance.animationEntries[2].animationId)
        assertEquals(null, appearance.animationEntries[2].sourceObjectId)
        // Deduplicated sources list remains preserved for aggregate callers
        assertEquals(listOf(objA), appearance.animationSources)

        val history1 = store.recentAvatarAnimations(avatarId)
        assertEquals(3, history1.size)
        assertTrue(history1.all { it.active && it.startedAtMs == 1_000L })

        // Follow-up packet stops animA, keeps animB active, and starts a new anim from objB
        val animD = UUID.randomUUID()
        store.applyAvatarAnimation(
            avatarId = avatarId,
            animations = listOf(animB, animD),
            animationSources = listOf(objA, objB),
            animationSequences = listOf(animB to 11, animD to 13),
            timestampMs = 2_500L,
        )
        val history2 = store.recentAvatarAnimations(avatarId)
        assertEquals(4, history2.size)
        // Newest-first: animD should be at index 0
        assertEquals(animD, history2[0].animationId)
        assertEquals(objB, history2[0].sourceObjectId)
        assertEquals(2_500L, history2[0].startedAtMs)
        assertTrue(history2[0].active)

        val byId = history2.associateBy { it.animationId }
        assertFalse(byId.getValue(animA).active)
        assertEquals(objA, byId.getValue(animA).sourceObjectId)
        assertTrue(byId.getValue(animB).active)
        assertEquals(1_000L, byId.getValue(animB).startedAtMs)
        assertFalse(byId.getValue(animC).active)

        // Eviction beyond 100 entries drops oldest entries and preserves newest 100
        val freshStore = SceneStore()
        val ids = (1..120).map { UUID.randomUUID() }
        for ((idx, id) in ids.withIndex()) {
            freshStore.applyAvatarAnimation(
                avatarId = avatarId,
                animations = listOf(id),
                animationSources = listOf(objA),
                animationSequences = listOf(id to (idx + 1)),
                timestampMs = 10_000L + idx * 100L,
            )
        }
        val bounded = freshStore.recentAvatarAnimations(avatarId)
        assertEquals(SceneStore.MAX_RECENT_ANIMATION_HISTORY, bounded.size)
        assertEquals(ids.last(), bounded.first().animationId)
        assertTrue(bounded.first().active)
        assertEquals(ids[20], bounded.last().animationId)
        assertFalse(bounded.last().active)
        assertTrue("Oldest 20 entries must be evicted", bounded.none { it.animationId == ids.first() })
    }

    @Test
    fun coordinatorSingleItemStopAndRevokeTargetsOnlySelectedAnimationAndSource() {
        val store = SceneStore()
        val selfId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val aoAnim = UUID.randomUUID()
        val stuckAnim = UUID.randomUUID()
        val aoObj = UUID.randomUUID()
        val danceBallObj = UUID.randomUUID()
        val otherGrantedObj = UUID.randomUUID()

        store.applyAvatarAnimation(
            avatarId = selfId,
            animations = listOf(aoAnim, stuckAnim),
            animationSources = listOf(aoObj, danceBallObj),
            animationSequences = listOf(aoAnim to 1, stuckAnim to 2),
            timestampMs = 5_000L,
        )

        val sentPackets = mutableListOf<Outgoing>()
        val sentAnimBatches = mutableListOf<List<Pair<UUID, Boolean>>>()
        var releasedControls = 0
        var connected = true

        val coordinator = AvatarHealthCoordinator(
            scene = store,
            isConnected = { connected },
            agentIdProvider = { selfId },
            sessionIdProvider = { sessionId },
            scriptControlsProvider = { ScriptControlState() },
            sendPacket = { sentPackets += it },
            sendAnimations = { sentAnimBatches += it },
            releaseScriptControls = { releasedControls++ },
            rebakeAvatarTextures = {},
            syncWornAttachments = {},
            logSystem = {},
        )
        coordinator.recordGrantedScriptObject(danceBallObj)
        coordinator.recordGrantedScriptObject(otherGrantedObj)

        // 1. stopSingleAnimation stops only stuckAnim and leaves aoAnim active
        val stopRes = coordinator.stopSingleAnimation(stuckAnim)
        assertTrue(stopRes.success)
        assertEquals(1, stopRes.stoppedAnimations)
        assertEquals(0, stopRes.revokedObjects)
        assertEquals(listOf(listOf(stuckAnim to false)), sentAnimBatches)
        assertTrue(sentPackets.isEmpty())
        assertEquals(0, releasedControls)

        val afterStop = store.recentAvatarAnimations(selfId).associateBy { it.animationId }
        assertFalse(afterStop.getValue(stuckAnim).active)
        assertTrue("Unrelated AO animation must remain active", afterStop.getValue(aoAnim).active)

        // 2. stopAndRevokeAnimationSource revokes ONLY danceBallObj and leaves otherGrantedObj intact
        sentAnimBatches.clear()
        val revokeRes = coordinator.stopAndRevokeAnimationSource(stuckAnim, danceBallObj)
        assertTrue(revokeRes.success)
        assertEquals(1, revokeRes.stoppedAnimations)
        assertEquals(1, revokeRes.revokedObjects)
        assertEquals(listOf(listOf(stuckAnim to false)), sentAnimBatches)
        assertEquals(1, sentPackets.size)
        assertEquals(Msg.RevokePermissions, sentPackets[0].id)
        val r = WireReader(sentPackets[0].body)
        assertEquals(selfId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(danceBallObj, r.uuid())
        assertEquals(0, releasedControls)
        assertEquals(1, coordinator.snapshot().grantedScriptObjectCount)

        // 3. stopAndRevokeAnimationSource with null source stops animation without sending RevokePermissions
        sentAnimBatches.clear()
        sentPackets.clear()
        val unknownSourceRes = coordinator.stopAndRevokeAnimationSource(aoAnim, null)
        assertTrue(unknownSourceRes.success)
        assertEquals(1, unknownSourceRes.stoppedAnimations)
        assertEquals(0, unknownSourceRes.revokedObjects)
        assertEquals(listOf(listOf(aoAnim to false)), sentAnimBatches)
        assertTrue(sentPackets.isEmpty())

        // 4. Offline safety
        connected = false
        sentAnimBatches.clear()
        sentPackets.clear()
        val offlineStop = coordinator.stopSingleAnimation(stuckAnim)
        assertFalse(offlineStop.success)
        assertTrue(offlineStop.offline)
        val offlineRevoke = coordinator.stopAndRevokeAnimationSource(stuckAnim, danceBallObj)
        assertFalse(offlineRevoke.success)
        assertTrue(offlineRevoke.offline)
        assertTrue(sentAnimBatches.isEmpty())
        assertTrue(sentPackets.isEmpty())
    }

    @Test
    fun applyAvatarAnimationSkipsHistoryWhenRecordHistoryFalse() {
        val store = SceneStore()
        val remoteId = UUID.randomUUID()
        val animA = UUID.randomUUID()
        val animB = UUID.randomUUID()
        val sourceObj = UUID.randomUUID()

        store.applyAvatarAnimation(
            avatarId = remoteId,
            animations = listOf(animA, animB),
            animationSources = listOf(sourceObj, Messages.NULL_UUID),
            animationSequences = listOf(animA to 7, animB to 8),
            timestampMs = 4_000L,
            recordHistory = false,
        )

        val appearance = store.avatarAppearance(remoteId)
        assertNotNull("Active appearance must still update when recordHistory is false", appearance)
        assertEquals(listOf(animA, animB), appearance!!.animations)
        assertEquals(listOf(sourceObj), appearance.animationSources)
        assertEquals(2, appearance.animationEntries.size)
        assertEquals(7, appearance.animationEntries[0].sequenceId)
        assertEquals(sourceObj, appearance.animationEntries[0].sourceObjectId)
        assertTrue(
            "recentAvatarAnimations must remain empty when recordHistory is false",
            store.recentAvatarAnimations(remoteId).isEmpty(),
        )
    }

    @Test
    fun killObjectEvictsDepartedAvatarRecentAnimationHistory() {
        val store = SceneStore()
        val departedLocalId = 42L
        val departedId = UUID.randomUUID()
        val selfLocalId = 43L
        val selfId = UUID.randomUUID()
        val animA = UUID.randomUUID()
        val animB = UUID.randomUUID()

        store.putForTest(
            SimObject(
                localId = departedLocalId,
                fullId = departedId,
                pcode = PCode.AVATAR,
            ),
        )
        store.putForTest(
            SimObject(
                localId = selfLocalId,
                fullId = selfId,
                pcode = PCode.AVATAR,
            ),
        )
        store.applyAvatarAnimation(avatarId = departedId, animations = listOf(animA), timestampMs = 1_000L)
        store.applyAvatarAnimation(avatarId = selfId, animations = listOf(animB), timestampMs = 1_000L)
        assertEquals(1, store.recentAvatarAnimations(departedId).size)
        assertEquals(1, store.recentAvatarAnimations(selfId).size)

        val revBeforeKill = store.appearanceRevision.value
        val killBody = WireWriter().u8(1).u32(departedLocalId).toByteArray()
        val _ = store.process(Received(Msg.KillObject, killBody))

        assertNull(store.get(departedLocalId))
        assertNull(store.avatarAppearance(departedId))
        assertTrue(
            "ObjectChange.Killed must remove departed avatar's recent animation history",
            store.recentAvatarAnimations(departedId).isEmpty(),
        )
        assertTrue("Killing avatar with animation state must bump appearanceRevision", store.appearanceRevision.value > revBeforeKill)
        assertEquals(1, store.recentAvatarAnimations(selfId).size)
    }

    @Test
    fun clearRecentAvatarAnimationsClearsHistoryAndBumpsRevision() {
        val store = SceneStore()
        val selfId = UUID.randomUUID()
        val otherId = UUID.randomUUID()
        val animA = UUID.randomUUID()
        val animB = UUID.randomUUID()

        store.applyAvatarAnimation(avatarId = selfId, animations = listOf(animA), timestampMs = 1_000L)
        store.applyAvatarAnimation(avatarId = otherId, animations = listOf(animB), timestampMs = 1_000L)
        assertEquals(1, store.recentAvatarAnimations(selfId).size)
        assertEquals(1, store.recentAvatarAnimations(otherId).size)

        val revBefore = store.appearanceRevision.value
        store.clearRecentAvatarAnimations()

        assertTrue(store.recentAvatarAnimations(selfId).isEmpty())
        assertTrue(store.recentAvatarAnimations(otherId).isEmpty())
        assertTrue(
            "clearRecentAvatarAnimations must increment appearanceRevision",
            store.appearanceRevision.value > revBefore,
        )
        assertNotNull("Clearing history must keep active avatarAppearance intact", store.avatarAppearance(selfId))
    }

    @Test
    fun trimRecentAvatarAnimationsRetainsActiveAndEvictsInactive() {
        val store = SceneStore()
        val selfId = UUID.randomUUID()
        val otherId = UUID.randomUUID()
        val activeAnim = UUID.randomUUID()
        val stoppedAnim = UUID.randomUUID()
        val otherStoppedAnim = UUID.randomUUID()

        store.applyAvatarAnimation(
            avatarId = selfId,
            animations = listOf(activeAnim, stoppedAnim),
            timestampMs = 1_000L,
        )
        store.applyAvatarAnimation(
            avatarId = selfId,
            animations = listOf(activeAnim),
            timestampMs = 2_000L,
        )
        store.applyAvatarAnimation(
            avatarId = otherId,
            animations = listOf(otherStoppedAnim),
            timestampMs = 1_000L,
        )
        store.applyAvatarAnimation(
            avatarId = otherId,
            animations = emptyList(),
            timestampMs = 2_000L,
        )

        assertEquals(2, store.recentAvatarAnimations(selfId).size)
        assertEquals(1, store.recentAvatarAnimations(otherId).size)

        val revBeforeTrim = store.appearanceRevision.value
        store.trimRecentAvatarAnimations()

        val selfAfterTrim = store.recentAvatarAnimations(selfId)
        assertEquals(1, selfAfterTrim.size)
        assertEquals(activeAnim, selfAfterTrim.single().animationId)
        assertTrue(selfAfterTrim.single().active)
        assertTrue(
            "All-inactive avatar history must be evicted on aggressive trim",
            store.recentAvatarAnimations(otherId).isEmpty(),
        )
        assertTrue(
            "trimRecentAvatarAnimations must increment appearanceRevision when inactive entries are removed",
            store.appearanceRevision.value > revBeforeTrim,
        )
        assertNotNull("Trimming history must keep active avatarAppearance intact", store.avatarAppearance(selfId))

        val revAfterFirstTrim = store.appearanceRevision.value
        store.trimRecentAvatarAnimations()
        assertEquals(
            "trimRecentAvatarAnimations must not bump appearanceRevision when no entries are removed",
            revAfterFirstTrim,
            store.appearanceRevision.value,
        )
        assertEquals(listOf(activeAnim), store.recentAvatarAnimations(selfId).map { it.animationId })
    }
}
