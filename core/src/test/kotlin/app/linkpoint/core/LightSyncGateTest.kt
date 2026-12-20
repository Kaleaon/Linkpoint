package app.linkpoint.core

import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Received
import app.linkpoint.core.scene.LightImageParams
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.LightSyncGate
import app.linkpoint.core.scene.MediaEntry
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.parseOverridePayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Pure-Kotlin behavioral tests for [LightSyncGate] dirty-input gating,
 * [SceneStore.lightVersion], and [SceneStore.forEachLightObject] / [SceneStore.hasLights].
 */
class LightSyncGateTest {
    private fun shouldSyncDefault(
        gate: LightSyncGate,
        sceneVersion: Long = 10L,
        camX: Float = 128f,
        camY: Float = 128f,
        camZ: Float = 25f,
        targetX: Float = 128f,
        targetY: Float = 138f,
        targetZ: Float = 25f,
        maxLocalLights: Int = 24,
        maxLightRangeMeters: Float = 96f,
        allowProjectorPrefetch: Boolean = true,
        effectiveSpotShadowDetail: Int = 2,
        effectiveBatterySaver: Boolean = false,
        gpuOverloaded: Boolean = false,
        hasActiveFades: Boolean = false,
        allowPendingProjectorRetry: Boolean = false,
        spotShadowMapSize: Int = 512,
    ): Boolean = gate.shouldSync(
        sceneVersion = sceneVersion,
        camX = camX,
        camY = camY,
        camZ = camZ,
        targetX = targetX,
        targetY = targetY,
        targetZ = targetZ,
        maxLocalLights = maxLocalLights,
        maxLightRangeMeters = maxLightRangeMeters,
        allowProjectorPrefetch = allowProjectorPrefetch,
        effectiveSpotShadowDetail = effectiveSpotShadowDetail,
        effectiveBatterySaver = effectiveBatterySaver,
        gpuOverloaded = gpuOverloaded,
        hasActiveFades = hasActiveFades,
        allowPendingProjectorRetry = allowPendingProjectorRetry,
        spotShadowMapSize = spotShadowMapSize,
    )

    private fun recordDefault(
        gate: LightSyncGate,
        sceneVersion: Long = 10L,
        camX: Float = 128f,
        camY: Float = 128f,
        camZ: Float = 25f,
        targetX: Float = 128f,
        targetY: Float = 138f,
        targetZ: Float = 25f,
        maxLocalLights: Int = 24,
        maxLightRangeMeters: Float = 96f,
        allowProjectorPrefetch: Boolean = true,
        effectiveSpotShadowDetail: Int = 2,
        effectiveBatterySaver: Boolean = false,
        gpuOverloaded: Boolean = false,
        hasPendingProjectorTextures: Boolean = false,
        spotShadowMapSize: Int = 512,
    ) {
        gate.recordSynced(
            sceneVersion = sceneVersion,
            camX = camX,
            camY = camY,
            camZ = camZ,
            targetX = targetX,
            targetY = targetY,
            targetZ = targetZ,
            maxLocalLights = maxLocalLights,
            maxLightRangeMeters = maxLightRangeMeters,
            allowProjectorPrefetch = allowProjectorPrefetch,
            effectiveSpotShadowDetail = effectiveSpotShadowDetail,
            effectiveBatterySaver = effectiveBatterySaver,
            gpuOverloaded = gpuOverloaded,
            hasPendingProjectorTextures = hasPendingProjectorTextures,
            spotShadowMapSize = spotShadowMapSize,
        )
    }

    @Test
    fun stationarySettledFramesAreSkippedAfterInitialSync() {
        val gate = LightSyncGate()
        assertTrue("initial unsynced frame must sync", shouldSyncDefault(gate))
        recordDefault(gate)

        var executedSyncs = 0
        repeat(120) {
            if (shouldSyncDefault(gate)) executedSyncs++
        }
        assertEquals("stationary settled frames must execute zero light syncs", 0, executedSyncs)
    }

    @Test
    fun everyTrackedInputChangeTriggersResync() {
        val gate = LightSyncGate()
        recordDefault(gate)

        assertTrue("scene version change must sync", shouldSyncDefault(gate, sceneVersion = 11L))
        assertTrue("camera X change must sync", shouldSyncDefault(gate, camX = 128.5f))
        assertTrue("camera Y change must sync", shouldSyncDefault(gate, camY = 128.5f))
        assertTrue("camera Z change must sync", shouldSyncDefault(gate, camZ = 25.5f))
        assertTrue("target X change must sync", shouldSyncDefault(gate, targetX = 129f))
        assertTrue("target Y change must sync", shouldSyncDefault(gate, targetY = 139f))
        assertTrue("target Z change must sync", shouldSyncDefault(gate, targetZ = 26f))
        assertTrue("maxLocalLights change must sync", shouldSyncDefault(gate, maxLocalLights = 12))
        assertTrue("maxLightRangeMeters change must sync", shouldSyncDefault(gate, maxLightRangeMeters = 64f))
        assertTrue("allowProjectorPrefetch change must sync", shouldSyncDefault(gate, allowProjectorPrefetch = false))
        assertTrue("effectiveSpotShadowDetail change must sync", shouldSyncDefault(gate, effectiveSpotShadowDetail = 0))
        assertTrue("spotShadowMapSize change must sync", shouldSyncDefault(gate, spotShadowMapSize = 256))
        assertTrue("effectiveBatterySaver change must sync", shouldSyncDefault(gate, effectiveBatterySaver = true))
        assertTrue("gpuOverloaded change must sync", shouldSyncDefault(gate, gpuOverloaded = true))
        assertTrue("active fades must sync", shouldSyncDefault(gate, hasActiveFades = true))

        // Unchanged inputs still skip.
        assertFalse("unchanged inputs must skip", shouldSyncDefault(gate))
    }

    @Test
    fun pendingProjectorTexturesRetryOnlyOnThrottledSyncTicks() {
        val gate = LightSyncGate()
        recordDefault(gate, hasPendingProjectorTextures = true)
        assertTrue(gate.hasPendingProjectorTextures)

        assertFalse(
            "non-throttled stationary frame should wait for throttled retry",
            shouldSyncDefault(gate, allowPendingProjectorRetry = false),
        )
        assertTrue(
            "throttled sync tick must re-check pending projector textures",
            shouldSyncDefault(gate, allowPendingProjectorRetry = true),
        )

        // Once decoded and bound, throttled sync ticks no longer trigger resyncs.
        recordDefault(gate, hasPendingProjectorTextures = false)
        assertFalse(gate.hasPendingProjectorTextures)
        assertFalse(shouldSyncDefault(gate, allowPendingProjectorRetry = true))
    }

    @Test
    fun invalidateForcesNextSyncEvenWithIdenticalInputs() {
        val gate = LightSyncGate()
        recordDefault(gate, hasPendingProjectorTextures = true)
        gate.invalidate()
        assertFalse(gate.hasPendingProjectorTextures)
        assertTrue("invalidated gate must force sync", shouldSyncDefault(gate))
    }

    @Test
    fun sceneStoreForEachLightObjectAndHasLightsMatchLightObjects() {
        val store = SceneStore()
        assertFalse(store.hasLights)
        var visited = 0
        store.forEachLightObject { visited++ }
        assertEquals(0, visited)

        val lightParams = LightParams(1f, 0.9f, 0.8f, 1f, 10f, 0.75f, 0f)
        store.putForTest(SimObject(localId = 1L, pcode = PCode.PRIM, position = Vec3(1f, 2f, 3f), light = lightParams))
        store.putForTest(SimObject(localId = 2L, pcode = PCode.PRIM, position = Vec3(4f, 5f, 6f), light = null))
        store.putForTest(SimObject(localId = 3L, pcode = PCode.PRIM, position = Vec3(7f, 8f, 9f), light = lightParams))

        assertTrue(store.hasLights)
        val iteratedIds = HashSet<Long>()
        store.forEachLightObject { iteratedIds += it.localId }
        val snapshotIds = store.lightObjects().map { it.localId }.toSet()
        assertEquals(setOf(1L, 3L), iteratedIds)
        assertEquals(snapshotIds, iteratedIds)

        // Removing light params from object 1 removes it from hasLights / forEachLightObject.
        store.putForTest(SimObject(localId = 1L, pcode = PCode.PRIM, position = Vec3(1f, 2f, 3f), light = null))
        iteratedIds.clear()
        store.forEachLightObject { iteratedIds += it.localId }
        assertEquals(setOf(3L), iteratedIds)
        assertTrue(store.hasLights)

        // Removing the last light clears hasLights.
        store.putForTest(SimObject(localId = 3L, pcode = PCode.PRIM, position = Vec3(7f, 8f, 9f), light = null))
        assertFalse(store.hasLights)
        iteratedIds.clear()
        store.forEachLightObject { iteratedIds += it.localId }
        assertTrue(iteratedIds.isEmpty())
    }

    @Test
    fun nonLightMotionAndSceneUpdatesKeepLightVersionConstantAndSkipLightSyncGate() {
        val store = SceneStore()
        val gate = LightSyncGate()
        val lightParams = LightParams(1f, 0.9f, 0.8f, 1f, 10f, 0.75f, 0f)
        val avatarId = UUID(1, 10)
        val propId = UUID(1, 20)
        val lightId = UUID(1, 30)

        store.putForTest(SimObject(localId = 10L, fullId = avatarId, pcode = PCode.AVATAR, position = Vec3(10f, 10f, 25f)))
        store.putForTest(SimObject(localId = 20L, fullId = propId, pcode = PCode.PRIM, position = Vec3(20f, 10f, 25f)))
        store.putForTest(
            SimObject(
                localId = 30L,
                fullId = lightId,
                pcode = PCode.PRIM,
                position = Vec3(30f, 10f, 25f),
                light = lightParams,
            ),
        )

        val initialLightVersion = store.lightVersion
        val initialVersion = store.version
        assertTrue("initial frame must sync", shouldSyncDefault(gate, sceneVersion = initialLightVersion))
        recordDefault(gate, sceneVersion = initialLightVersion)

        // 60 Hz avatar + non-light object motion packets increment SceneStore.version but not lightVersion.
        var executedSyncs = 0
        for (i in 1..60) {
            val _ = store.process(
                Received(
                    Msg.ImprovedTerseObjectUpdate,
                    ObjectPackets.terse(10L, Vec3(10f + i * 0.1f, 10f, 25f), avatar = true),
                ),
            )
            val _ = store.process(
                Received(
                    Msg.ImprovedTerseObjectUpdate,
                    ObjectPackets.terse(20L, Vec3(20f + i * 0.1f, 10f, 25f)),
                ),
            )
            if (shouldSyncDefault(gate, sceneVersion = store.lightVersion)) {
                executedSyncs++
            }
        }
        assertEquals("non-light motion must not trigger LightSyncGate", 0, executedSyncs)
        assertEquals("lightVersion must stay constant across non-light motion", initialLightVersion, store.lightVersion)
        assertTrue("global version must advance on motion", store.version >= initialVersion + 120L)

        // Non-light structural, appearance, animation, media, override, owner, and kill updates do not bump lightVersion.
        val _ = store.process(
            Received(
                Msg.ObjectUpdate,
                ObjectPackets.full(ObjectSpec(localId = 40L, fullId = UUID(1, 40), position = Vec3(40f, 10f, 25f))),
            ),
        )
        store.applyObjectOwner(propId, UUID(2, 1))
        val _ = store.applyAvatarAppearance(avatarId, ByteArray(0), ByteArray(0), 1, 1, Vec3.ZERO)
        store.setAvatarHoverHeight(avatarId, 0.25f)
        store.applyAvatarAnimation(avatarId, listOf(UUID(3, 1)))
        store.applyObjectAnimation(propId, listOf(UUID(3, 2)))
        store.applyObjectMedia(propId, listOf(MediaEntry(homeUrl = "https://example.com")), "x-mv:0000000001/$propId")
        store.applyOverride(parseOverridePayload("{'id':i20,'te':[i0],'od':[{'r':r0.4}]}".toByteArray(Charsets.UTF_8)))
        val _ = store.process(Received(Msg.KillObject, ObjectPackets.kill(listOf(40L))))

        // Updating only non-light metadata on an existing light prim also keeps lightVersion constant.
        store.updateObjectLocal(30L) { it.copy(text = "Lamp") }

        assertEquals("non-light scene updates must keep lightVersion constant", initialLightVersion, store.lightVersion)
        assertFalse(
            "LightSyncGate must skip sync when lightVersion is unchanged",
            shouldSyncDefault(gate, sceneVersion = store.lightVersion),
        )
    }

    @Test
    fun lightLifecycleAndPropertyChangesBumpLightVersionAndTriggerLightSyncGate() {
        val store = SceneStore()
        val gate = LightSyncGate()
        val baseLight = LightParams(1f, 0.9f, 0.8f, 1f, 10f, 0.75f, 0f)
        val dimLight = baseLight.copy(intensity = 0.5f)
        val spotImage = LightImageParams(texture = UUID(4, 1), fov = 1.2f, focus = 0.5f, ambiance = 0.1f)
        val updatedSpotImage = spotImage.copy(fov = 0.8f)

        recordDefault(gate, sceneVersion = store.lightVersion)

        fun assertBumped(label: String, action: () -> Unit) {
            val before = store.lightVersion
            action()
            assertTrue("$label must increment lightVersion", store.lightVersion > before)
            assertTrue("$label must trigger LightSyncGate", shouldSyncDefault(gate, sceneVersion = store.lightVersion))
            recordDefault(gate, sceneVersion = store.lightVersion)
        }

        // 1. Adding a light object via ObjectUpdate.
        assertBumped("adding light via ObjectUpdate") {
            val _ = store.process(
                Received(
                    Msg.ObjectUpdate,
                    ObjectPackets.full(
                        ObjectSpec(
                            localId = 100L,
                            fullId = UUID(5, 100),
                            position = Vec3(5f, 6f, 7f),
                            light = baseLight,
                        ),
                    ),
                ),
            )
        }

        // 2. Changing LightParams via updateObjectLocal.
        assertBumped("updating LightParams locally") {
            store.updateObjectLocal(100L) { it.copy(light = dimLight) }
        }

        // 3. Adding, modifying, and removing LightImageParams (spotlight/projector).
        assertBumped("adding LightImageParams") {
            store.updateObjectLocal(100L) { it.copy(lightImage = spotImage) }
        }
        assertBumped("modifying LightImageParams") {
            store.updateObjectLocal(100L) { it.copy(lightImage = updatedSpotImage) }
        }
        assertBumped("changing light scale (projector size)") {
            store.updateObjectLocal(100L) { it.copy(scale = Vec3(2f, 2f, 2f)) }
        }
        assertBumped("removing LightImageParams") {
            store.updateObjectLocal(100L) { it.copy(lightImage = null) }
        }

        // 4. Moving a light via ImprovedTerseObjectUpdate.
        assertBumped("moving light via terse motion") {
            val _ = store.process(
                Received(
                    Msg.ImprovedTerseObjectUpdate,
                    ObjectPackets.terse(100L, Vec3(8f, 6f, 7f)),
                ),
            )
        }

        // 5. Stationary keepalive terse packet (same position and rotation) must not bump lightVersion.
        val settledLightVersion = store.lightVersion
        val currentPos = store.get(100L)!!.position
        val _ = store.process(
            Received(
                Msg.ImprovedTerseObjectUpdate,
                ObjectPackets.terse(100L, currentPos),
            ),
        )
        assertEquals("stationary keepalive motion must not bump lightVersion", settledLightVersion, store.lightVersion)
        assertFalse(shouldSyncDefault(gate, sceneVersion = store.lightVersion))

        // 6. Removing light params from the object.
        assertBumped("removing light params") {
            store.updateObjectLocal(100L) { it.copy(light = null) }
        }

        // 7. Re-enabling light and killing the light object directly.
        assertBumped("re-enabling light") {
            store.updateObjectLocal(100L) { it.copy(light = baseLight) }
        }
        assertBumped("killing light object") {
            val _ = store.process(Received(Msg.KillObject, ObjectPackets.kill(listOf(100L))))
        }

        // 8. Clearing the scene.
        assertBumped("clearing SceneStore") {
            store.clear()
        }
    }

    @Test
    fun ancestorMotionArrivalAndKillForLightDescendantsBumpLightVersion() {
        val store = SceneStore()
        val gate = LightSyncGate()
        val lightParams = LightParams(1f, 1f, 0.9f, 1f, 12f, 0.75f, 0f)

        // Out-of-order arrival: child light arrives before its non-light parent.
        val _ = store.process(
            Received(
                Msg.ObjectUpdate,
                ObjectPackets.full(
                    ObjectSpec(
                        localId = 201L,
                        fullId = UUID(6, 201),
                        parent = 200L,
                        position = Vec3(0f, 1f, 0f),
                        light = lightParams,
                    ),
                ),
            ),
        )
        recordDefault(gate, sceneVersion = store.lightVersion)

        // Non-light parent arrives: child light's worldTransform now resolves, so lightVersion must bump.
        val beforeParentArrival = store.lightVersion
        val _ = store.process(
            Received(
                Msg.ObjectUpdate,
                ObjectPackets.full(
                    ObjectSpec(
                        localId = 200L,
                        fullId = UUID(6, 200),
                        pcode = PCode.AVATAR,
                        position = Vec3(50f, 50f, 25f),
                    ),
                ),
            ),
        )
        assertTrue("parent arrival for light child must bump lightVersion", store.lightVersion > beforeParentArrival)
        assertTrue(shouldSyncDefault(gate, sceneVersion = store.lightVersion))
        recordDefault(gate, sceneVersion = store.lightVersion)

        // Moving the avatar wearing the light attachment bumps lightVersion.
        val beforeAvatarMove = store.lightVersion
        val _ = store.process(
            Received(
                Msg.ImprovedTerseObjectUpdate,
                ObjectPackets.terse(200L, Vec3(51f, 50f, 25f), avatar = true),
            ),
        )
        assertTrue("moving ancestor of light must bump lightVersion", store.lightVersion > beforeAvatarMove)
        assertTrue(shouldSyncDefault(gate, sceneVersion = store.lightVersion))
        recordDefault(gate, sceneVersion = store.lightVersion)

        // Rotating the parent via ObjectUpdate bumps lightVersion.
        val beforeParentRotate = store.lightVersion
        val _ = store.process(
            Received(
                Msg.ObjectUpdate,
                ObjectPackets.full(
                    ObjectSpec(
                        localId = 200L,
                        fullId = UUID(6, 200),
                        pcode = PCode.AVATAR,
                        position = Vec3(51f, 50f, 25f),
                        rotation = Quat(0f, 0f, 0.70710677f, 0.70710677f),
                    ),
                ),
            ),
        )
        assertTrue("rotating ancestor of light must bump lightVersion", store.lightVersion > beforeParentRotate)
        recordDefault(gate, sceneVersion = store.lightVersion)

        // An unrelated avatar wearing a non-light attachment moving does NOT bump lightVersion.
        store.putForTest(SimObject(localId = 300L, fullId = UUID(6, 300), pcode = PCode.AVATAR, position = Vec3(80f, 80f, 25f)))
        store.putForTest(SimObject(localId = 301L, fullId = UUID(6, 301), parentId = 300L, pcode = PCode.PRIM, position = Vec3(0f, 0.5f, 0f)))
        val beforeUnrelatedMove = store.lightVersion
        val _ = store.process(
            Received(
                Msg.ImprovedTerseObjectUpdate,
                ObjectPackets.terse(300L, Vec3(82f, 80f, 25f), avatar = true),
            ),
        )
        assertEquals("moving unrelated avatar with non-light attachment must not bump lightVersion", beforeUnrelatedMove, store.lightVersion)
        assertFalse(shouldSyncDefault(gate, sceneVersion = store.lightVersion))

        // Killing the non-light parent of a light descendant bumps lightVersion.
        val beforeParentKill = store.lightVersion
        val _ = store.process(Received(Msg.KillObject, ObjectPackets.kill(listOf(200L))))
        assertTrue("killing parent of light descendant must bump lightVersion", store.lightVersion > beforeParentKill)
        assertTrue(shouldSyncDefault(gate, sceneVersion = store.lightVersion))
    }
}
