package app.linkpoint.viewer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.TextureMemoryTier
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AssetStreamingTier
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ViewerHostAssetStreamingTierTest {
    private val stubHttp = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))
    }

    private fun buildHost(tierDefaults: DeviceTierDefaults, prefsName: String): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val sp = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val prefs = Prefs(sp, deviceTierDefaults = tierDefaults)
        return ViewerHost(
            app = app,
            prefs = prefs,
            httpOverride = stubHttp,
        )
    }

    @Test
    fun viewerHostWiresAllNonTextureFetchersForConstrainedDeviceTier() {
        val host = buildHost(DeviceTierDefaults.CONSTRAINED, "asset_streaming_constrained")
        try {
            assertEquals(DeviceTier.CONSTRAINED, host.deviceTier)
            assertEquals(TextureMemoryTier.CONSTRAINED, host.textureMemoryTier)
            assertEquals(AssetStreamingTier.CONSTRAINED, host.assetStreamingTier)

            assertEquals(2, host.meshes.maxConcurrent)
            assertEquals(1, host.meshes.maxPriorityConcurrent)
            assertEquals(1, host.meshes.maxDecodeConcurrent)
            assertEquals(1, host.meshes.maxPriorityDecodeConcurrent)
            assertEquals(16 * 1024 * 1024, host.meshes.maxResponseBytes)
            assertEquals(16 * 1024 * 1024, host.meshes.maxInflatedBytes)

            assertEquals(1, host.sculpts.maxConcurrent)
            assertEquals(1, host.sculpts.maxPriorityConcurrent)
            assertEquals(16 * 1024 * 1024, host.sculpts.maxResponseBytes)
            assertEquals(J2kDecoder.CONSTRAINED_MAX_SOURCE_PIXELS, host.sculpts.maxSourcePixels)

            assertEquals(2, host.materials.maxConcurrent)
            assertEquals(1, host.materials.maxPriorityConcurrent)
            assertEquals(8 * 1024 * 1024, host.materials.maxResponseBytes)

            assertEquals(1, host.legacyMaterials.maxConcurrent)
            assertEquals(32, host.legacyMaterials.maxBatchSize)
            assertEquals(512 * 1024, host.legacyMaterials.maxResponseBytes)

            assertEquals(2, host.animations.maxConcurrent)
            assertEquals(1, host.animations.maxPriorityConcurrent)
            assertEquals(4 * 1024 * 1024, host.animations.maxResponseBytes)

            assertEquals(2, host.sounds.maxConcurrent)
            assertEquals(2 * 1024 * 1024, host.sounds.maxBytesPerSound)
        } finally {
            host.scope.cancel()
        }
    }

    @Test
    fun viewerHostWiresAllNonTextureFetchersForStandardAndHighEndDeviceTiers() {
        val tiers = listOf(
            DeviceTierDefaults.STANDARD to "asset_streaming_standard",
            DeviceTierDefaults.HIGH_END to "asset_streaming_high_end",
        )
        for ((tierDefaults, prefsName) in tiers) {
            val host = buildHost(tierDefaults, prefsName)
            try {
                assertEquals(tierDefaults.tier, host.deviceTier)
                assertEquals(TextureMemoryTier.STANDARD, host.textureMemoryTier)
                assertEquals(AssetStreamingTier.STANDARD, host.assetStreamingTier)

                assertEquals(6, host.meshes.maxConcurrent)
                assertEquals(3, host.meshes.maxPriorityConcurrent)
                assertEquals(4, host.meshes.maxDecodeConcurrent)
                assertEquals(2, host.meshes.maxPriorityDecodeConcurrent)
                assertEquals(32 * 1024 * 1024, host.meshes.maxResponseBytes)
                assertEquals(32 * 1024 * 1024, host.meshes.maxInflatedBytes)

                assertEquals(2, host.sculpts.maxConcurrent)
                assertEquals(2, host.sculpts.maxPriorityConcurrent)
                assertEquals(32 * 1024 * 1024, host.sculpts.maxResponseBytes)
                assertEquals(J2kDecoder.DEFAULT_MAX_SOURCE_PIXELS, host.sculpts.maxSourcePixels)

                assertEquals(4, host.materials.maxConcurrent)
                assertEquals(2, host.materials.maxPriorityConcurrent)
                assertEquals(Http.DEFAULT_MAX_RESPONSE_BYTES, host.materials.maxResponseBytes)

                assertEquals(2, host.legacyMaterials.maxConcurrent)
                assertEquals(64, host.legacyMaterials.maxBatchSize)
                assertEquals(Caps.MAX_CAPABILITY_RESPONSE_BYTES, host.legacyMaterials.maxResponseBytes)

                assertEquals(4, host.animations.maxConcurrent)
                assertEquals(2, host.animations.maxPriorityConcurrent)
                assertEquals(Http.DEFAULT_MAX_RESPONSE_BYTES, host.animations.maxResponseBytes)

                assertEquals(4, host.sounds.maxConcurrent)
                assertEquals(4 * 1024 * 1024, host.sounds.maxBytesPerSound)
            } finally {
                host.scope.cancel()
            }
        }
    }

    @Test
    fun runtimeReclassificationUpdatesAllSixNonTextureFetchersToConstrainedTier() {
        val host = buildHost(DeviceTierDefaults.STANDARD, "asset_streaming_reclassify_to_constrained")
        try {
            assertEquals(DeviceTier.STANDARD, host.deviceTier)
            assertEquals(6, host.meshes.maxConcurrent)
            assertEquals(4, host.meshes.maxDecodeConcurrent)
            assertEquals(2, host.sculpts.maxConcurrent)
            assertEquals(4, host.materials.maxConcurrent)
            assertEquals(2, host.legacyMaterials.maxConcurrent)
            assertEquals(64, host.legacyMaterials.maxBatchSize)
            assertEquals(4, host.animations.maxConcurrent)
            assertEquals(4, host.sounds.maxConcurrent)

            host.applyRuntimeDeviceTierReclassification(DeviceTier.CONSTRAINED)

            assertEquals(DeviceTier.CONSTRAINED, host.deviceTier)
            assertEquals(AssetStreamingTier.CONSTRAINED, host.assetStreamingTier)
            assertEquals(DeviceTier.CONSTRAINED, host.memoryBudgetProfile.deviceTier)

            assertEquals(2, host.meshes.maxConcurrent)
            assertEquals(1, host.meshes.maxPriorityConcurrent)
            assertEquals(1, host.meshes.maxDecodeConcurrent)
            assertEquals(1, host.meshes.maxPriorityDecodeConcurrent)
            assertEquals(16 * 1024 * 1024, host.meshes.maxResponseBytes)
            assertEquals(16 * 1024 * 1024, host.meshes.maxInflatedBytes)

            assertEquals(1, host.sculpts.maxConcurrent)
            assertEquals(1, host.sculpts.maxPriorityConcurrent)
            assertEquals(16 * 1024 * 1024, host.sculpts.maxResponseBytes)
            assertEquals(J2kDecoder.CONSTRAINED_MAX_SOURCE_PIXELS, host.sculpts.maxSourcePixels)

            assertEquals(2, host.materials.maxConcurrent)
            assertEquals(1, host.materials.maxPriorityConcurrent)
            assertEquals(8 * 1024 * 1024, host.materials.maxResponseBytes)

            assertEquals(1, host.legacyMaterials.maxConcurrent)
            assertEquals(32, host.legacyMaterials.maxBatchSize)
            assertEquals(512 * 1024, host.legacyMaterials.maxResponseBytes)

            assertEquals(2, host.animations.maxConcurrent)
            assertEquals(1, host.animations.maxPriorityConcurrent)
            assertEquals(4 * 1024 * 1024, host.animations.maxResponseBytes)

            assertEquals(2, host.sounds.maxConcurrent)
            assertEquals(2 * 1024 * 1024, host.sounds.maxBytesPerSound)
        } finally {
            host.scope.cancel()
        }
    }
}
