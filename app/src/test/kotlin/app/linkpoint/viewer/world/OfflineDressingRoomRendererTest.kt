package app.linkpoint.viewer.world

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.viewer.data.OutfitAppearanceSnapshot
import app.linkpoint.viewer.data.SnapshotAttachment
import app.linkpoint.viewer.data.SnapshotQuat
import app.linkpoint.viewer.data.SnapshotVec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID
import kotlin.math.sqrt

class OfflineDressingRoomRendererTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun evaluateDressingRoomPreFlightHandlesVulkanGles3Gles2AndInitError() {
        val noVulkan = VulkanCapabilityInfo(
            supported = false,
            hardwareLevel = -1,
            sdkInt = 34,
        )
        val okDecision = evaluateDressingRoomPreFlight(
            vulkanCapability = noVulkan,
            glesMajor = 3,
            glesMinor = 2,
            filamentInitError = null,
        )
        assertTrue(okDecision.isFilamentSupported)

        val unsupportedDecision = evaluateDressingRoomPreFlight(
            vulkanCapability = noVulkan,
            glesMajor = 2,
            glesMinor = 0,
            filamentInitError = null,
        )
        assertFalse(unsupportedDecision.isFilamentSupported)
        assertNotNull(unsupportedDecision.fallbackReason)

        val erroredDecision = evaluateDressingRoomPreFlight(
            vulkanCapability = noVulkan,
            glesMajor = 3,
            glesMinor = 2,
            filamentInitError = IllegalStateException("EGL init failed"),
        )
        assertFalse(erroredDecision.isFilamentSupported)
        assertNotNull(erroredDecision.fallbackReason)
    }

    @Test
    fun cameraStateOrbitsClampsPitchAndZoomAndResetsCleanly() {
        val initial = DressingRoomCameraState()
        val initialEye = initial.eyePosition()
        assertTrue(initialEye.z > 0f)

        val pitchedUp = initial.orbit(deltaX = 50f, deltaY = 10_000f)
        assertTrue(pitchedUp.pitchDeg <= DressingRoomCameraState.MAX_PITCH_DEG + 1e-4f)

        val pitchedDown = pitchedUp.orbit(deltaX = 0f, deltaY = -20_000f)
        assertTrue(pitchedDown.pitchDeg >= DressingRoomCameraState.MIN_PITCH_DEG - 1e-4f)

        val zoomedIn = initial.zoom(100f)
        assertEquals(DressingRoomCameraState.MIN_DISTANCE_METERS, zoomedIn.distanceMeters, 1e-4f)

        val zoomedOut = initial.zoom(0.01f)
        assertEquals(DressingRoomCameraState.MAX_DISTANCE_METERS, zoomedOut.distanceMeters, 1e-4f)

        val invalidZoom = initial.zoom(Float.NaN)
        assertEquals(initial.distanceMeters, invalidZoom.distanceMeters, 1e-5f)
    }

    @Test
    fun poseAndLightingPresetsExposeValidRigOverridesAndStudioLighting() {
        assertTrue(DressingRoomPosePreset.NEUTRAL.resolveBoneOverrides().isEmpty())
        for (preset in DressingRoomPosePreset.entries) {
            val overrides = preset.resolveBoneOverrides()
            if (preset != DressingRoomPosePreset.NEUTRAL) {
                assertTrue("Pose ${preset.name} should provide bone overrides", overrides.isNotEmpty())
            }
        }

        for (light in DressingRoomLightingPreset.entries) {
            assertEquals(3, light.keyDirection.size)
            assertEquals(3, light.fillDirection.size)
            assertEquals(3, light.rimDirection.size)
            assertEquals(4, light.backdropRgba.size)
            assertTrue(light.keyIntensity > 0f)
            assertTrue(light.fillIntensity > 0f)
            assertTrue(light.rimIntensity > 0f)
            val keyLen = sqrt(
                light.keyDirection[0] * light.keyDirection[0] +
                    light.keyDirection[1] * light.keyDirection[1] +
                    light.keyDirection[2] * light.keyDirection[2],
            )
            assertEquals(1f, keyLen, 0.05f)
        }
    }

    @Test
    fun assetLoaderAuditsAndLoadsCachedAssetsStrictlyFromDiskWithoutGridSwitching() {
        val cache = AssetCacheManager(tempFolder.newFolder("asset_cache"), initialGridKey = "agni")
        val cachedTexId = UUID.randomUUID()
        val missingTexId = UUID.randomUUID()
        val missingMeshId = UUID.randomUUID()
        val missingMatId = UUID.randomUUID()

        // Encode a tiny 4x4 RGBA J2K texture into grid "aditi", then switch active grid back to "agni".
        val rgba = ByteArray(4 * 4 * 4) { 0x7F.toByte() }
        val j2kBytes = J2kEncoder.encode(width = 4, height = 4, components = 4, pixels = rgba).bytes
        val _ = cache.switchGrid("aditi")
        cache.textures.put("tex_$cachedTexId", j2kBytes)
        val _ = cache.switchGrid("agni")
        assertEquals("agni", cache.activeGridKey())

        val snapshot = OutfitAppearanceSnapshot(
            folderId = UUID.randomUUID(),
            gridKey = "aditi",
            capturedAtMs = 1_700_000_000_000L,
            avatarId = UUID.randomUUID(),
            avatarScale = SnapshotVec3(0.45f, 0.6f, 1.8f),
            hoverHeight = SnapshotVec3(0f, 0f, 0f),
            visualParams = ByteArray(0),
            bakedSlotTextures = mapOf(
                AvatarTextureSlots.HEAD_BAKED to cachedTexId,
                AvatarTextureSlots.UPPER_BAKED to missingTexId,
            ),
            attachments = listOf(
                SnapshotAttachment(
                    localId = 100L,
                    parentId = 0L,
                    fullId = UUID.randomUUID(),
                    attachmentPoint = 1,
                    position = SnapshotVec3(0f, 0f, 0f),
                    rotation = SnapshotQuat(0f, 0f, 0f, 1f),
                    scale = SnapshotVec3(1f, 1f, 1f),
                    sculptAssetId = missingMeshId,
                    sculptType = 5,
                    textureEntryBytes = TextureEntry(
                        default = FaceAppearance(
                            textureId = FaceAppearance.NULL_ID,
                            color = floatArrayOf(1f, 1f, 1f, 1f),
                            repeatU = 1f,
                            repeatV = 1f,
                            glow = 0f,
                        ),
                        faces = emptyMap(),
                    ).serialize(),
                    materialIds = listOf(missingMatId),
                    primParams = PrimParams(),
                ),
            ),
        )

        // Active grid must remain "agni" after reading from "aditi".
        val audit = OfflineDressingRoomAssetLoader.auditSnapshot(snapshot, "aditi", cache)
        assertEquals("agni", cache.activeGridKey())
        assertEquals(1, audit.totalMeshes)
        assertEquals(0, audit.cachedMeshes)
        assertEquals(2, audit.totalTextures)
        assertEquals(1, audit.cachedTextures)
        assertEquals(1, audit.totalMaterials)
        assertEquals(0, audit.cachedMaterials)
        assertTrue(audit.hasMissingAssets)
        assertEquals(1, audit.totalCached)

        val loaded = OfflineDressingRoomAssetLoader.loadDecodedAssets(snapshot, "aditi", cache, maxTextureDim = 64)
        assertEquals("agni", cache.activeGridKey())
        assertEquals(1, loaded.textures.size)
        assertNotNull(loaded.textures[cachedTexId])
        assertEquals(4, loaded.textures[cachedTexId]?.width)
        assertEquals(4, loaded.textures[cachedTexId]?.height)

        // Reading a snapshot scoped to "agni" must not see "aditi"'s cached texture.
        val agniAudit = OfflineDressingRoomAssetLoader.auditSnapshot(snapshot.copy(gridKey = "agni"), "agni", cache)
        assertEquals(0, agniAudit.cachedTextures)
    }
}
