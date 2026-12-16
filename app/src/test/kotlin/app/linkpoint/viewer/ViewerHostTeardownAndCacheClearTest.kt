package app.linkpoint.viewer

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.scene.CameraFocusTarget
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.ParsedLandmarkAsset
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.world.CapturedSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ViewerHostTeardownAndCacheClearTest {

    private fun createHost(name: String): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("teardown_cache_${name}_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        return ViewerHost(app, Prefs(sp, DeviceTierDefaults.STANDARD))
    }

    private fun landmarkCache(host: ViewerHost): Any {
        val field = host.session.javaClass.getDeclaredField("landmarkAssetCache")
        field.isAccessible = true
        return checkNotNull(field.get(host.session))
    }

    private fun putLandmarkCacheEntry(cache: Any, assetId: UUID, entry: ParsedLandmarkAsset) {
        val put = cache.javaClass.getDeclaredMethod("put", Any::class.java, Any::class.java)
        put.isAccessible = true
        val _ = put.invoke(cache, assetId, entry)
    }

    private fun getLandmarkCacheEntry(cache: Any, assetId: UUID): Any? {
        val get = cache.javaClass.getDeclaredMethod("get", Any::class.java)
        get.isAccessible = true
        return get.invoke(cache, assetId)
    }

    private fun seedAllSixTransientUiFlows(host: ViewerHost) {
        val peerId = UUID.randomUUID()
        val itemId = UUID.randomUUID()
        val folderId = UUID.randomUUID()
        host.imTarget.value = peerId to "Prior Grid Resident"
        host.lastCapturedSnapshot.value = CapturedSnapshot(
            jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()),
            width = 64,
            height = 64,
            thumbnailDataUri = "data:image/jpeg;base64,/9j/2Q==",
        )
        host.pendingInventoryReveal.value = PendingInventoryRevealRequest(
            requestId = 1L,
            itemId = itemId,
            fallbackName = "Old Item",
        )
        host.pendingEepEditorSettingsItem.value = InventoryItem(
            id = itemId,
            parentId = folderId,
            name = "Old Sky",
            assetType = 56,
            invType = 25,
            description = "",
            assetId = UUID.randomUUID(),
        )
        host.pendingOpenEepEditor.value = true
        host.focusCameraTarget.value = CameraFocusTarget(fallbackPosition = Vec3(128f, 128f, 30f))
    }

    private fun assertAllSixTransientUiFlowsCleared(host: ViewerHost) {
        assertNull(host.imTarget.value)
        assertNull(host.lastCapturedSnapshot.value)
        assertNull(host.pendingInventoryReveal.value)
        assertNull(host.pendingEepEditorSettingsItem.value)
        assertFalse(host.pendingOpenEepEditor.value)
        assertNull(host.focusCameraTarget.value)
    }

    @Test
    fun logoutResetsAllSixSessionScopedUiFlowsAndClearsDisconnectNotice() {
        val host = createHost("logout_ui_flows")
        seedAllSixTransientUiFlows(host)
        host.lastDisconnectNotice.value = DisconnectNotice(reason = "Timed out", regionName = "Agni")

        host.logout()

        assertAllSixTransientUiFlowsCleared(host)
        assertNull(host.lastDisconnectNotice.value)
    }

    @Test
    fun nonUserInitiatedTransientClearResetsAllSixUiFlowsWhilePreservingDisconnectNotice() {
        val host = createHost("unexpected_disconnect_ui_flows")
        seedAllSixTransientUiFlows(host)
        val notice = DisconnectNotice(reason = "Simulator stopped responding", regionName = "Sandbox")
        host.lastDisconnectNotice.value = notice

        val method = ViewerHost::class.java.getDeclaredMethod("clearSessionTransientState", Boolean::class.javaPrimitiveType)
        method.isAccessible = true
        val _ = method.invoke(host, false)

        assertAllSixTransientUiFlowsCleared(host)
        assertEquals(notice, host.lastDisconnectNotice.value)
    }

    @Test
    fun clearedLastCapturedSnapshotFallsBackSafelyToNullForBugReportAndOutfitCapture() = runBlocking(Dispatchers.IO) {
        val host = createHost("snapshot_null_fallback")
        seedAllSixTransientUiFlows(host)
        host.activeWorldCaptureHook = null

        host.logout()

        assertNull(host.lastCapturedSnapshot.value)
        val bugBundle = host.captureFullSceneForBugReport(includeScene = false, includeSnapshot = true)
        assertNull(bugBundle.snapshot)
        assertNull(host.captureOutfitCandidateBitmap())
    }

    @Test
    fun clearInMemoryAssetCachesClearsLandmarkAssetCache() {
        val host = createHost("clear_in_memory_caches")
        val assetId = UUID.randomUUID()
        val cache = landmarkCache(host)
        putLandmarkCacheEntry(
            cache,
            assetId,
            ParsedLandmarkAsset(
                regionId = UUID.randomUUID(),
                localX = 128,
                localY = 128,
                localZ = 25,
                regionHandle = 42L,
            ),
        )
        assertNotNull(getLandmarkCacheEntry(cache, assetId))

        val method = ViewerHost::class.java.getDeclaredMethod("clearInMemoryAssetCaches", Boolean::class.javaPrimitiveType)
        method.isAccessible = true
        val _ = method.invoke(host, false)

        assertNull(getLandmarkCacheEntry(cache, assetId))
    }

    @Test
    fun clearCacheBucketMeshesAssetsClearsLandmarkAssetCache() = runBlocking(Dispatchers.IO) {
        val host = createHost("clear_meshes_assets_bucket")
        val assetId = UUID.randomUUID()
        val cache = landmarkCache(host)
        putLandmarkCacheEntry(
            cache,
            assetId,
            ParsedLandmarkAsset(
                regionId = UUID.randomUUID(),
                localX = 100,
                localY = 200,
                localZ = 30,
                regionHandle = 99L,
            ),
        )
        assertNotNull(getLandmarkCacheEntry(cache, assetId))

        host.clearCacheBucket(CacheBucket.MESHES_ASSETS)
        val _ = withTimeout(5_000L) {
            host.cacheOperationState.first { it !is CacheOperationState.Idle && it !is CacheOperationState.Running }
        }

        assertNull(getLandmarkCacheEntry(cache, assetId))
    }
}
