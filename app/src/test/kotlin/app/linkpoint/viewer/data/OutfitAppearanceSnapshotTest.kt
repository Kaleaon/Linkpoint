package app.linkpoint.viewer.data

import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PrimParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SculptKind
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class OutfitAppearanceSnapshotTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var prefs: Prefs
    private lateinit var store: OutfitLookbookStore

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        prefs = Prefs(app)
        store = OutfitLookbookStore(tempFolder.newFolder("lookbook_snapshots"), prefs)
    }

    @Test
    fun snapshotCodecRoundTripsShapeBakedSlotsAttachmentsAndPbrMaterials() {
        val folderId = UUID.randomUUID()
        val avatarId = UUID.randomUUID()
        val headTexId = UUID.randomUUID()
        val upperTexId = UUID.randomUUID()
        val meshAssetId = UUID.randomUUID()
        val pbrMatId = UUID.randomUUID()
        val faceTexId = UUID.randomUUID()
        val animId = UUID.randomUUID()
        val attFullId = UUID.randomUUID()

        val faceTe = TextureEntry(
            default = FaceAppearance(
                textureId = faceTexId,
                color = floatArrayOf(0.8f, 0.4f, 0.2f, 1.0f),
                repeatU = 2f,
                repeatV = 3f,
                glow = 0.05f,
            ),
            faces = emptyMap(),
        )

        val original = OutfitAppearanceSnapshot(
            folderId = folderId,
            gridKey = Grid.AGNI.key,
            capturedAtMs = 1_700_000_123_456L,
            avatarId = avatarId,
            avatarScale = SnapshotVec3(0.45f, 0.6f, 1.88f),
            appearanceVersion = 7,
            cofVersion = 19,
            hoverHeight = SnapshotVec3(0f, 0f, 0.04f),
            visualParams = byteArrayOf(120, 42, -10, 0, 127),
            persistedVisualParams = byteArrayOf(120, 42, -10, 0, 127),
            textureEntryBytes = byteArrayOf(1, 2, 3, 4),
            bakedSlotTextures = mapOf(
                AvatarTextureSlots.HEAD_BAKED to headTexId,
                AvatarTextureSlots.UPPER_BAKED to upperTexId,
            ),
            animations = listOf(animId),
            attachments = listOf(
                SnapshotAttachment(
                    localId = 1001L,
                    parentId = 0L,
                    fullId = attFullId,
                    attachmentPoint = 2, // Skull
                    position = SnapshotVec3(0.01f, -0.02f, 0.15f),
                    rotation = SnapshotQuat(0f, 0f, 0.7071f, 0.7071f),
                    scale = SnapshotVec3(0.3f, 0.3f, 0.35f),
                    sculptAssetId = meshAssetId,
                    sculptType = 5, // SCULPT_TYPE_MESH
                    textureEntryBytes = faceTe.serialize(),
                    materialIds = listOf(pbrMatId),
                    primParams = PrimParams(),
                ),
            ),
        )

        val encoded = OutfitAppearanceSnapshotCodec.encode(original)
        val decoded = OutfitAppearanceSnapshotCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(original.folderId, decoded!!.folderId)
        assertEquals(original.gridKey, decoded.gridKey)
        assertEquals(original.capturedAtMs, decoded.capturedAtMs)
        assertEquals(original.avatarId, decoded.avatarId)
        assertEquals(original.avatarScale, decoded.avatarScale)
        assertEquals(original.hoverHeight, decoded.hoverHeight)
        assertArrayEquals(original.visualParams, decoded.visualParams)
        assertArrayEquals(original.persistedVisualParams, decoded.persistedVisualParams)
        assertArrayEquals(original.textureEntryBytes, decoded.textureEntryBytes)
        assertEquals(original.appearanceVersion, decoded.appearanceVersion)
        assertEquals(original.cofVersion, decoded.cofVersion)
        assertEquals(original.bakedSlotTextures, decoded.bakedSlotTextures)
        assertEquals(original.animations, decoded.animations)
        assertEquals(1, decoded.attachments.size)
        assertEquals(meshAssetId, decoded.attachments[0].sculptInfo?.assetId)
        assertEquals(SculptKind.MESH, decoded.attachments[0].sculptInfo?.kind)
        assertEquals(listOf(pbrMatId), decoded.attachments[0].materialIds)

        val refs = decoded.referencedAssets()
        assertTrue(meshAssetId in refs.meshIds)
        assertTrue(pbrMatId in refs.materialIds)
        assertTrue(headTexId in refs.textureIds)
        assertTrue(upperTexId in refs.textureIds)
        assertTrue(faceTexId in refs.textureIds)
        assertTrue(animId in refs.animationIds)
    }

    @Test
    fun captureFromSceneFiltersHudAttachmentsAndHydratesIsolatedSceneStore() {
        val sourceScene = SceneStore()
        val avatarId = UUID.randomUUID()
        val folderId = UUID.randomUUID()
        val headTexId = UUID.randomUUID()
        val jacketMeshId = UUID.randomUUID()
        val hudMeshId = UUID.randomUUID()

        val avatarTe = TextureEntry(
            default = FaceAppearance(
                textureId = FaceAppearance.NULL_ID,
                color = floatArrayOf(1f, 1f, 1f, 1f),
                repeatU = 1f,
                repeatV = 1f,
                glow = 0f,
            ),
            faces = mapOf(
                AvatarTextureSlots.HEAD_BAKED to FaceAppearance(
                    textureId = headTexId,
                    color = floatArrayOf(1f, 1f, 1f, 1f),
                    repeatU = 1f,
                    repeatV = 1f,
                    glow = 0f,
                ),
            ),
        )
        val avatarObj = SimObject(
            localId = 10L,
            fullId = avatarId,
            parentId = 0L,
            pcode = PCode.AVATAR,
            position = Vec3(128f, 128f, 25f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.45f, 0.6f, 1.92f),
            textures = avatarTe,
        )
        sourceScene.putObject(avatarObj)
        val _ = sourceScene.applyAvatarAppearance(
            avatarId = avatarId,
            textureEntryBytes = avatarTe.serialize(),
            visualParams = byteArrayOf(10, 20, 30),
            appearanceVersion = 4,
            cofVersion = 8,
            hoverHeight = Vec3(0f, 0f, 0.02f),
        )

        // Worn chest attachment (attachmentPoint = 1 -> non-HUD, must be captured).
        val chestAttachment = SimObject(
            localId = 20L,
            fullId = UUID.randomUUID(),
            parentId = 10L,
            position = Vec3(0f, 0f, 0.1f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.5f, 0.5f, 0.5f),
            attachmentPoint = 1,
            sculpt = SculptInfo(jacketMeshId, 5),
        )
        // Child prim of the chest attachment (must also be captured).
        val jacketButton = SimObject(
            localId = 21L,
            fullId = UUID.randomUUID(),
            parentId = 20L,
            position = Vec3(0.1f, 0f, 0.05f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.02f, 0.02f, 0.02f),
        )
        // HUD attachment (attachmentPoint = 31 -> HUD Center 2, must be filtered out).
        val hudAttachment = SimObject(
            localId = 30L,
            fullId = UUID.randomUUID(),
            parentId = 10L,
            position = Vec3.ZERO,
            rotation = Quat.IDENTITY,
            scale = Vec3(0.1f, 0.1f, 0.1f),
            attachmentPoint = 31,
            sculpt = SculptInfo(hudMeshId, 5),
        )
        sourceScene.putObject(chestAttachment)
        sourceScene.putObject(jacketButton)
        sourceScene.putObject(hudAttachment)

        val snapshot = OutfitAppearanceSnapshot.captureFromScene(
            folderId = folderId,
            gridKey = Grid.AGNI.key,
            scene = sourceScene,
            selfAvatar = avatarObj,
            appearance = sourceScene.avatarAppearance(avatarId),
            capturedAtMs = 1_700_000_000_000L,
        )
        assertNotNull(snapshot)
        assertEquals(2, snapshot!!.attachments.size)
        assertTrue(snapshot.attachments.none { it.sculptInfo?.assetId == hudMeshId })
        assertTrue(snapshot.attachments.any { it.sculptInfo?.assetId == jacketMeshId })
        assertEquals(headTexId, snapshot.bakedSlotTextures[AvatarTextureSlots.HEAD_BAKED])

        // Hydrate into a fresh, isolated SceneStore.
        val offlineScene = SceneStore()
        val hydrated = snapshot.hydrateIntoScene(offlineScene)
        val hydratedAvatar = offlineScene.get(hydrated.avatarLocalId)
        assertNotNull(hydratedAvatar)
        assertTrue(hydratedAvatar!!.isAvatar)
        assertEquals(1.92f, hydratedAvatar.scale.z, 1e-4f)
        assertEquals(2, hydrated.attachmentLocalIds.size)
        assertNotNull(offlineScene.avatarAppearance(hydrated.avatarFullId))
        assertArrayEquals(byteArrayOf(10, 20, 30), offlineScene.avatarAppearance(hydrated.avatarFullId)?.visualParams)
    }

    @Test
    fun outfitLookbookStorePersistsIsolatesAndEvictsAppearanceSnapshotsByAccountScope() {
        val cappedStore = OutfitLookbookStore(
            rootDir = tempFolder.newFolder("lookbook_snapshot_caps"),
            prefs = prefs,
            maxTotalBytes = 10_000L,
            maxFilesPerAccount = 2,
        )
        val customGrid = Grid(
            key = "custom_dressing_grid",
            label = "Dressing Grid",
            loginUrl = "https://dressing.example.test/login",
        )
        val _ = prefs.addCustomGrid(customGrid)
        val scopeA = prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")
        val scopeB = prefs.canonicalAccountScope(customGrid.key, "Bob Resident")

        val pinnedOutfit = UUID.randomUUID()
        val unpinnedOld = UUID.randomUUID()
        val unpinnedNew = UUID.randomUUID()
        val bobOutfit = UUID.randomUUID()

        fun makeSnapshot(folderId: UUID, gridKey: String): OutfitAppearanceSnapshot = OutfitAppearanceSnapshot(
            folderId = folderId,
            gridKey = gridKey,
            capturedAtMs = 1_700_000_000_000L,
            avatarId = UUID.randomUUID(),
            avatarScale = SnapshotVec3(0.45f, 0.6f, 1.8f),
            hoverHeight = SnapshotVec3(0f, 0f, 0f),
            visualParams = byteArrayOf(1, 2, 3),
        )

        val _ = cappedStore.setPinned(scopeA, pinnedOutfit, pinned = true)
        assertTrue(cappedStore.saveAppearanceSnapshot(scopeA, makeSnapshot(pinnedOutfit, Grid.AGNI.key)))
        val _ = cappedStore.appearanceSnapshotFile(scopeA, pinnedOutfit).setLastModified(1_000L)

        assertTrue(cappedStore.saveAppearanceSnapshot(scopeA, makeSnapshot(unpinnedOld, Grid.AGNI.key)))
        val _ = cappedStore.appearanceSnapshotFile(scopeA, unpinnedOld).setLastModified(2_000L)

        // Third snapshot exceeds per-account cap of 2 -> unpinnedOld evicted, pinnedOutfit survives.
        assertTrue(cappedStore.saveAppearanceSnapshot(scopeA, makeSnapshot(unpinnedNew, Grid.AGNI.key)))
        assertTrue(cappedStore.hasAppearanceSnapshot(scopeA, pinnedOutfit))
        assertFalse(cappedStore.hasAppearanceSnapshot(scopeA, unpinnedOld))
        assertTrue(cappedStore.hasAppearanceSnapshot(scopeA, unpinnedNew))

        // Account isolation: scopeB cannot see scopeA's snapshots.
        assertFalse(cappedStore.hasAppearanceSnapshot(scopeB, pinnedOutfit))
        assertTrue(cappedStore.saveAppearanceSnapshot(scopeB, makeSnapshot(bobOutfit, customGrid.key)))
        assertNotNull(cappedStore.loadAppearanceSnapshot(scopeB, bobOutfit))

        // loadOfflineOutfits surfaces hasAppearanceSnapshot accurately.
        val offlineA = cappedStore.loadOfflineOutfits(scopeA)
        assertTrue(offlineA.any { it.folderId == pinnedOutfit && it.hasAppearanceSnapshot })
        assertTrue(offlineA.any { it.folderId == unpinnedNew && it.hasAppearanceSnapshot })

        // clearAccount / clearGrid remove snapshot files cleanly.
        assertTrue(cappedStore.clearAccount(scopeA))
        assertFalse(cappedStore.hasAppearanceSnapshot(scopeA, pinnedOutfit))
        assertTrue(cappedStore.hasAppearanceSnapshot(scopeB, bobOutfit))

        val gridCacheKey = GridCacheKey.fromGrid(customGrid)
        assertEquals(1, cappedStore.clearGrid(gridCacheKey))
        assertFalse(cappedStore.hasAppearanceSnapshot(scopeB, bobOutfit))
    }
}
