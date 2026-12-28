package app.linkpoint.core

import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.Grid
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.GridCapabilityProfile
import app.linkpoint.core.net.GridCapabilitySeparator
import app.linkpoint.core.net.GridPlatform
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.LegacyAlphaMode
import app.linkpoint.core.scene.LegacyMaterialFetcher
import app.linkpoint.core.scene.MaterialFetcher
import app.linkpoint.core.voice.IceServerConfig
import app.linkpoint.core.voice.VoiceAvailability
import app.linkpoint.core.voice.VoiceController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

class GridCapabilityIsolationTest {
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("linkpoint-grid-cap-isolation-test").toFile()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun gridPlatformDetectionAndWantedCapabilitiesAreSeparatedPerGridFamily() {
        assertEquals(GridPlatform.SECOND_LIFE, GridPlatform.detect(Grid.AGNI))
        assertEquals(GridPlatform.SECOND_LIFE, GridPlatform.detect(Grid.ADITI))
        assertEquals(GridPlatform.OPENSIM, GridPlatform.detect(Grid.OSGRID))
        assertEquals(GridPlatform.OPENSIM, GridPlatform.detect(Grid.KITELY))
        assertEquals(GridPlatform.LOCAL, GridPlatform.detect(Grid.LOCAL))
        assertEquals(GridPlatform.LOCAL, GridPlatform.detect(gridKey = Grid.LEGACY_MOCK_KEY))

        val customOpenSim = Grid(
            key = "custom-os",
            label = "Custom OpenSim",
            loginUrl = "http://grid.example.org:8002/",
            gridInfoUrl = "http://grid.example.org:8002/get_grid_info",
        )
        assertEquals(GridPlatform.OPENSIM, GridPlatform.detect(customOpenSim))

        val slWanted = Caps.wantedFor(GridPlatform.SECOND_LIFE)
        val osWanted = Caps.wantedFor(GridPlatform.OPENSIM)
        val localWanted = Caps.wantedFor(GridPlatform.LOCAL)

        assertTrue("SL must request InventoryAPIv3", "InventoryAPIv3" in slWanted)
        assertTrue("SL must request VoiceSignalingRequest", "VoiceSignalingRequest" in slWanted)
        assertTrue("SL must request MapLayer", "MapLayer" in slWanted)
        assertTrue("SL must request ServerReleaseNotes", "ServerReleaseNotes" in slWanted)
        assertTrue("SL must request UploadBakedTexture", "UploadBakedTexture" in slWanted)
        assertTrue("SL must request FetchInventory2", "FetchInventory2" in slWanted)

        assertFalse("OpenSim wanted list should exclude SL-only InventoryAPIv3", "InventoryAPIv3" in osWanted)
        assertFalse("OpenSim wanted list should exclude SL-only VoiceSignalingRequest", "VoiceSignalingRequest" in osWanted)
        assertTrue("OpenSim must still request FetchInventoryDescendents2", "FetchInventoryDescendents2" in osWanted)
        assertTrue("OpenSim must still request ViewerAsset", "ViewerAsset" in osWanted)

        assertFalse("LocalGrid should not request SL voice caps", "ProvisionVoiceAccountRequest" in localWanted)
        assertFalse("LocalGrid should not request NewFileAgentInventory", "NewFileAgentInventory" in localWanted)
        assertTrue("LocalGrid must request EventQueueGet", "EventQueueGet" in localWanted)
    }

    @Test
    fun capabilitySeparatorIsolatesUrlsFlagsAndLimitsAcrossSecondLifeOpenSimAndLocalGrid() {
        val separator = GridCapabilitySeparator(initialGrid = Grid.AGNI)
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val agniGen = separator.activeGeneration()

        val agniProfile = separator.updateActiveCapabilities(
            expectedGridKey = agniKey,
            expectedGeneration = agniGen,
            seedCapabilityUrl = "https://sim1.agni.lindenlab.com/cap/seed-agni",
            capabilities = mapOf(
                "EventQueueGet" to "https://sim1.agni.lindenlab.com/cap/eq-agni",
                "GetTexture" to "https://sim1.agni.lindenlab.com/cap/tex-agni",
                "GetMesh2" to "https://sim1.agni.lindenlab.com/cap/mesh2-agni",
                "InventoryAPIv3" to "https://sim1.agni.lindenlab.com/cap/ais3-agni",
                "ViewerAsset" to "https://sim1.agni.lindenlab.com/cap/asset-agni",
                "NewFileAgentInventory" to "https://sim1.agni.lindenlab.com/cap/upload-agni",
                "MapLayer" to "https://sim1.agni.lindenlab.com/cap/map-agni",
                "ServerReleaseNotes" to "https://sim1.agni.lindenlab.com/cap/notes-agni",
                "UploadBakedTexture" to "https://sim1.agni.lindenlab.com/cap/bake-agni",
                "ProvisionVoiceAccountRequest" to "https://sim1.agni.lindenlab.com/cap/voice-agni",
                "UpdateAvatarAppearance" to "https://sim1.agni.lindenlab.com/cap/ssa-agni",
                "ExtEnvironment" to "https://sim1.agni.lindenlab.com/cap/env-agni",
                "ReadOfflineMsgs" to "https://sim1.agni.lindenlab.com/cap/offline-agni",
            ),
            simulatorFeatures = mapOf(
                "MaxAgentGroups" to 70,
                "BakesOnMeshEnabled" to true,
                // Even if an unexpected OpenSimExtras key appeared on SL, SL profile must not expose it.
                "OpenSimExtras" to mapOf("export-supported" to "true"),
            ),
        )
        assertNotNull(agniProfile)
        assertEquals(GridPlatform.SECOND_LIFE, agniProfile!!.platform)
        assertTrue(agniProfile.singleUseSeedCapability)
        assertTrue(agniProfile.supportsSlStunDefaults)
        assertTrue(agniProfile.supportsAis3)
        assertTrue(agniProfile.supportsPbrMaterials)
        assertTrue(agniProfile.supportsBakesOnMesh)
        assertTrue(agniProfile.supportsWebRtcVoice)
        assertTrue(agniProfile.supportsNewFileUpload)
        assertTrue(agniProfile.supportsMapLayerCap)
        assertTrue(agniProfile.supportsServerReleaseNotes)
        assertTrue(agniProfile.supportsUploadBakedTexture)
        assertFalse("SL profile must disable legacy UDP inventory folder fetch fallback", agniProfile.supportsUdpInventoryFolderFetch)
        assertFalse("SL profile must not expose OpenSim export flag", agniProfile.supportsOpenSimExport)
        assertTrue("SL profile must not expose OpenSimExtras", agniProfile.openSimExtras.isEmpty())
        assertEquals(70, agniProfile.serverLimits.maxAgentGroups)

        // Switch to OSgrid: all Agni capability URLs, seed URL, limits, and SL flags must reset.
        val osBaseline = separator.switchGrid(Grid.OSGRID)
        assertEquals(GridCacheKey.fromGrid(Grid.OSGRID), osBaseline.gridCacheKey)
        assertEquals(GridPlatform.OPENSIM, osBaseline.platform)
        assertTrue(osBaseline.capabilities.isEmpty())
        assertEquals("", osBaseline.seedCapabilityUrl)
        assertFalse(osBaseline.singleUseSeedCapability)
        assertFalse(osBaseline.supportsSlStunDefaults)
        assertTrue("OpenSim baseline must allow UDP inventory folder fetch fallback", osBaseline.supportsUdpInventoryFolderFetch)
        assertFalse(osBaseline.supportsAis3)
        assertNull(osBaseline.serverLimits.maxAgentGroups)

        // Late async response from Agni must be rejected and never pollute OSgrid.
        val staleReject = separator.updateActiveCapabilities(
            expectedGridKey = agniKey,
            expectedGeneration = agniGen,
            seedCapabilityUrl = "https://sim1.agni.lindenlab.com/cap/late-seed",
            capabilities = mapOf("GetTexture" to "https://sim1.agni.lindenlab.com/cap/late-tex"),
        )
        assertNull("Stale Agni capability update must be rejected after switching to OSgrid", staleReject)
        assertTrue(separator.activeCapabilities().isEmpty())

        // Populate OSgrid capabilities and OpenSimExtras.
        val osGen = separator.activeGeneration()
        val osProfile = separator.updateActiveCapabilities(
            expectedGridKey = GridCacheKey.fromGrid(Grid.OSGRID),
            expectedGeneration = osGen,
            seedCapabilityUrl = "http://region.osgrid.org:9000/CAPS/seed-os",
            capabilities = mapOf(
                "EventQueueGet" to "http://region.osgrid.org:9000/CAPS/eq-os",
                "GetTexture" to "http://region.osgrid.org:9000/CAPS/tex-os",
                "GetMesh" to "http://region.osgrid.org:9000/CAPS/mesh-os",
                "FetchInventory2" to "http://region.osgrid.org:9000/CAPS/inv2-os",
                "ViewerAsset" to "http://region.osgrid.org:9000/CAPS/asset-os",
            ),
            simulatorFeatures = mapOf(
                "MaxAgentGroups" to 42,
                "OpenSimExtras" to mapOf(
                    "export-supported" to "true",
                    "say-range" to "30",
                    "shout-range" to "120",
                    "whisper-range" to "15",
                ),
            ),
        )
        assertNotNull(osProfile)
        assertEquals(GridPlatform.OPENSIM, osProfile!!.platform)
        assertTrue(osProfile.supportsOpenSimExport)
        assertTrue(osProfile.supportsFetchInventory2)
        assertTrue(osProfile.supportsUdpInventoryFolderFetch)
        assertFalse(osProfile.supportsAis3)
        assertFalse(osProfile.supportsSlStunDefaults)
        assertEquals(42, osProfile.serverLimits.maxAgentGroups)
        assertEquals(30f, osProfile.serverLimits.sayRange)
        assertEquals(120f, osProfile.serverLimits.shoutRange)
        assertEquals(15f, osProfile.serverLimits.whisperRange)
        assertEquals("http://region.osgrid.org:9000/CAPS/tex-os", osProfile.capability("GetTexture"))

        // Switch to LocalGrid: OpenSimExtras, limits, and URLs must not bleed into LocalGrid.
        val localBaseline = separator.switchGrid(Grid.LOCAL)
        assertEquals(GridPlatform.LOCAL, localBaseline.platform)
        assertTrue(localBaseline.capabilities.isEmpty())
        assertTrue(localBaseline.openSimExtras.isEmpty())
        assertFalse(localBaseline.supportsOpenSimExport)
        assertFalse(localBaseline.supportsSlStunDefaults)
        assertTrue("LocalGrid must allow UDP inventory folder fetch fallback", localBaseline.supportsUdpInventoryFolderFetch)
        assertTrue(
            "UNKNOWN platform must allow UDP inventory folder fetch fallback",
            GridCapabilityProfile(platform = GridPlatform.UNKNOWN).supportsUdpInventoryFolderFetch,
        )
        assertNull(localBaseline.serverLimits.sayRange)

        // Switching back to Agni resets its previous session's stale capability URLs by default.
        val agniReset = separator.switchGrid(Grid.AGNI)
        assertEquals(GridPlatform.SECOND_LIFE, agniReset.platform)
        assertTrue("Re-entering Agni must not reuse stale session capability URLs", agniReset.capabilities.isEmpty())
        assertEquals("", agniReset.seedCapabilityUrl)
    }

    @Test
    fun voiceStunDefaultsAndControllerResetIsolateNonSecondLifeGrids() = runBlocking {
        assertEquals(3, IceServerConfig.defaultStunServers("agni").size)
        assertEquals(2, IceServerConfig.defaultStunServers("aditi").size)
        assertTrue("OSgrid must not use Second Life STUN defaults", IceServerConfig.defaultStunServers("osgrid").isEmpty())
        assertTrue("Kitely must not use Second Life STUN defaults", IceServerConfig.defaultStunServers("kitely").isEmpty())
        assertTrue("LocalGrid must not use Second Life STUN defaults", IceServerConfig.defaultStunServers("local").isEmpty())
        assertTrue("Custom grid must not use Second Life STUN defaults", IceServerConfig.defaultStunServers("custom-mygrid").isEmpty())

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val voice = VoiceController(http, scope) { emptyMap() }
            voice.gridKey = Grid.AGNI.key
            voice.onRegionEntered(
                seedUrl = "https://sim.agni.lindenlab.com/cap/seed",
                prefetchedFeatures = mapOf("VoiceServerType" to "webrtc"),
                seedAlreadyFetched = true,
            )
            assertEquals(VoiceAvailability.WebRtc, voice.availability.value)

            voice.resetForGridSwitch(Grid.OSGRID.key)
            assertEquals(Grid.OSGRID.key, voice.gridKey)
            assertEquals(VoiceAvailability.Unknown, voice.availability.value)
            assertNull(voice.parcelVoice.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun inFlightMaterialSoundAndLegacyMaterialFetchesDoNotLeakAcrossGridSwitch() = runBlocking {
        val caches = AssetCacheManager(
            initialRootDir = File(tempRoot, "inflight-fetchers"),
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            initialGridKey = GridCacheKey.fromGrid(Grid.AGNI),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val sharedAssetId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
            val activeAssetCap = AtomicReference("https://agni.example/cap/viewer-asset")
            val activeRenderMatCap = AtomicReference("https://agni.example/cap/render-materials")
            val agniStarted = CompletableDeferred<Unit>()
            val releaseAgni = CompletableDeferred<Unit>()
            val soundAgniStarted = CompletableDeferred<Unit>()
            val releaseSoundAgni = CompletableDeferred<Unit>()
            val legacyAgniStarted = CompletableDeferred<Unit>()
            val releaseLegacyAgni = CompletableDeferred<Unit>()
            val requestedUrls = CopyOnWriteArrayList<String>()

            val matAgniBytes = materialAssetBytes(0.95f)
            val matOsgridBytes = materialAssetBytes(0.15f)
            val oggAgniBytes = minimalOggVorbisBytes(44100)
            val oggOsgridBytes = minimalOggVorbisBytes(22050)
            val legacyAgniBody = Llsd.toXml(
                listOf(
                    mapOf(
                        "ID" to sharedAssetId.toString(),
                        "Material" to mapOf("DiffuseAlphaMode" to LegacyAlphaMode.MASK.wireValue, "AlphaMaskCutoff" to 100),
                    ),
                ),
            ).toByteArray(Charsets.UTF_8)
            val legacyOsgridBody = Llsd.toXml(
                listOf(
                    mapOf(
                        "ID" to sharedAssetId.toString(),
                        "Material" to mapOf("DiffuseAlphaMode" to LegacyAlphaMode.BLEND.wireValue, "AlphaMaskCutoff" to 220),
                    ),
                ),
            ).toByteArray(Charsets.UTF_8)

            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                    requestedUrls += url
                    return when {
                        url.startsWith("https://agni.example/cap/viewer-asset") && "material_id=" in url -> {
                            agniStarted.complete(Unit)
                            releaseAgni.await()
                            HttpResponse(200, matAgniBytes)
                        }

                        url.startsWith("http://osgrid.example/cap/viewer-asset") && "material_id=" in url ->
                            HttpResponse(200, matOsgridBytes)

                        url.startsWith("https://agni.example/cap/viewer-asset") && "sound_id=" in url -> {
                            soundAgniStarted.complete(Unit)
                            releaseSoundAgni.await()
                            HttpResponse(200, oggAgniBytes)
                        }

                        url.startsWith("http://osgrid.example/cap/viewer-asset") && "sound_id=" in url ->
                            HttpResponse(200, oggOsgridBytes)

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }

                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                    requestedUrls += url
                    return when {
                        url.startsWith("https://agni.example/cap/render-materials") -> {
                            legacyAgniStarted.complete(Unit)
                            releaseLegacyAgni.await()
                            HttpResponse(200, legacyAgniBody)
                        }

                        url.startsWith("http://osgrid.example/cap/render-materials") ->
                            HttpResponse(200, legacyOsgridBody)

                        else -> HttpResponse(404, ByteArray(0))
                    }
                }
            }

            val materials = MaterialFetcher(http, scope, { activeAssetCap.get() }, diskCache = caches.gltfAssets)
            val sounds = SoundFetcher(http, scope, { activeAssetCap.get() }, diskCache = caches.sounds)
            val legacyMaterials = LegacyMaterialFetcher(http, scope, { activeRenderMatCap.get() }, batchDelayMs = 0L)

            // Start in-flight requests on Agni.
            materials.request(sharedAssetId)
            sounds.request(sharedAssetId)
            legacyMaterials.request(sharedAssetId)

            withTimeout(5_000) {
                agniStarted.await()
                soundAgniStarted.await()
                legacyAgniStarted.await()
            }

            // Switch to OSgrid while all three Agni requests are in-flight.
            materials.clear()
            sounds.clear()
            legacyMaterials.clear()
            caches.switchGrid(GridCacheKey.fromGrid(Grid.OSGRID))
            activeAssetCap.set("http://osgrid.example/cap/viewer-asset")
            activeRenderMatCap.set("http://osgrid.example/cap/render-materials")

            // Release the delayed Agni HTTP responses.
            releaseAgni.complete(Unit)
            releaseSoundAgni.complete(Unit)
            releaseLegacyAgni.complete(Unit)
            // Join every job on the fetchers' dedicated scope instead of a delay(50)
            // negative window: the leak assertions below then see settled state,
            // whether each stale Agni job was cancelled by clear() or discarded
            // its late response on the generation check.
            scope.awaitIdle(
                timeoutMs = 5_000L,
                what = "stale Agni material/sound/legacy jobs to settle after grid switch",
            )

            // Verify zero Agni data leaked into OSgrid's memory or disk caches.
            assertNull("Agni material must not leak into OSgrid memory", materials.peek(sharedAssetId))
            assertNull("Agni sound must not leak into OSgrid memory", sounds.peek(sharedAssetId))
            assertNull("Agni legacy material must not leak into OSgrid memory", legacyMaterials.peek(sharedAssetId))
            assertNull("Agni material must not leak into OSgrid disk cache", caches.gltfAssets.get("mat_$sharedAssetId"))
            assertNull("Agni sound must not leak into OSgrid disk cache", caches.sounds.get("sound_$sharedAssetId"))

            // Now fetch on OSgrid and confirm OSgrid's own payloads are returned.
            val osMat = withTimeout(5_000) { materials.request(sharedAssetId)!!.await().getOrThrow() }
            assertEquals(0.15f, osMat.metallicFactor, 0.001f)

            sounds.request(sharedAssetId)
            // fetch() joins the in-flight OSgrid download and suspends on its
            // result Deferred instead of polling peek(). Same 5_000ms guard,
            // now labelled with sounds.failure(id).
            val osSound = try {
                withTimeout(5_000L) { sounds.fetch(sharedAssetId).getOrThrow() }
            } catch (e: TimeoutCancellationException) {
                throw AssertionError(
                    "OSgrid sound fetch did not complete for $sharedAssetId (failure=${sounds.failure(sharedAssetId)})",
                    e,
                )
            }
            assertEquals(22050, osSound.info.sampleRate)

            legacyMaterials.request(sharedAssetId)
            // completionVersionFlow increments when a batch is stored (and on
            // clear); awaitStateValue re-checks peek() on each increment instead
            // of polling it. Same 5_000ms guard, labelled with the last version.
            val osLegacy = legacyMaterials.completionVersionFlow.awaitStateValue(
                timeoutMs = 5_000L,
                what = "OSgrid legacy material for $sharedAssetId",
            ) { legacyMaterials.peek(sharedAssetId) }
            assertEquals(LegacyAlphaMode.BLEND, osLegacy.diffuseAlphaMode)
            assertEquals(220, osLegacy.alphaMaskCutoff)
            assertTrue(requestedUrls.any { it.startsWith("http://osgrid.example/cap/viewer-asset") })
            assertTrue(requestedUrls.any { it.startsWith("http://osgrid.example/cap/render-materials") })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun textureFetcherCancelsInFlightRequestOnGridSwitchWithoutPollutingNewGridDiskCache() = runBlocking {
        val caches = AssetCacheManager(
            initialRootDir = File(tempRoot, "inflight-texture"),
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            initialGridKey = GridCacheKey.fromGrid(Grid.AGNI),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val texId = UUID.fromString("11111111-2222-3333-4444-555555555555")
            val activeCap = AtomicReference("https://agni.example/cap/get-texture")
            val agniStarted = CompletableDeferred<Unit>()
            val releaseAgni = CompletableDeferred<Unit>()

            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                    if (url.startsWith("https://agni.example/")) {
                        agniStarted.complete(Unit)
                        releaseAgni.await()
                        return HttpResponse(200, "agni-j2k-bytes".toByteArray())
                    }
                    return HttpResponse(404, ByteArray(0))
                }
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
            }

            val textures = TextureFetcher(http, scope, { activeCap.get() }, diskCache = caches.textures)
            assertTrue(textures.request(texId))
            withTimeout(5_000) { agniStarted.await() }

            textures.clear()
            caches.switchGrid(GridCacheKey.fromGrid(Grid.OSGRID))
            activeCap.set("http://osgrid.example/cap/get-texture")

            releaseAgni.complete(Unit)
            // Join the texture fetcher's dedicated scope instead of a delay(50)
            // negative window, so the leak assertions see the settled state.
            scope.awaitIdle(
                timeoutMs = 5_000L,
                what = "stale Agni texture job to settle after grid switch",
            )

            assertNull("Agni texture bytes must not leak into OSgrid disk cache", caches.textures.get("tex_$texId"))
            assertNull("Agni texture must not leak into OSgrid memory", textures.peekBest(texId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun viewerSessionSetActiveGridResetsCapabilityProfileAndVoiceGridKey() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val http = object : Http {
                override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
                override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val session = ViewerSession(http, scope)

            session.setActiveGrid(Grid.AGNI)
            assertEquals(GridCacheKey.fromGrid(Grid.AGNI), session.gridCapabilityProfile.value.gridCacheKey)
            assertEquals(GridPlatform.SECOND_LIFE, session.gridCapabilityProfile.value.platform)
            assertTrue(session.gridCapabilityProfile.value.supportsSlStunDefaults)
            assertEquals(Grid.AGNI.key, session.voice.gridKey)
            assertTrue(session.capabilities.value.isEmpty())

            session.setActiveGrid(Grid.OSGRID)
            assertEquals(GridCacheKey.fromGrid(Grid.OSGRID), session.gridCapabilityProfile.value.gridCacheKey)
            assertEquals(GridPlatform.OPENSIM, session.gridCapabilityProfile.value.platform)
            assertFalse(session.gridCapabilityProfile.value.supportsSlStunDefaults)
            assertFalse(session.gridCapabilityProfile.value.singleUseSeedCapability)
            assertEquals(Grid.OSGRID.key, session.voice.gridKey)
            assertTrue(session.capabilities.value.isEmpty())

            session.setActiveGrid(Grid.LOCAL)
            assertEquals(GridCacheKey.fromGrid(Grid.LOCAL), session.gridCapabilityProfile.value.gridCacheKey)
            assertEquals(GridPlatform.LOCAL, session.gridCapabilityProfile.value.platform)
            assertFalse(session.gridCapabilityProfile.value.supportsSlStunDefaults)
            assertEquals(Grid.LOCAL.key, session.voice.gridKey)
        } finally {
            scope.cancel()
        }
    }

    private fun materialAssetBytes(metallic: Float): ByteArray {
        val gltf = """{"asset":{"version":"2.0"},"materials":[{"pbrMetallicRoughness":{"metallicFactor":$metallic}}]}"""
        return "{'version':'1.1','type':'GLTF 2.0','data':'$gltf'}".toByteArray(Charsets.UTF_8)
    }

    private fun minimalOggVorbisBytes(sampleRate: Int): ByteArray {
        val vorbisId = ByteArray(30)
        vorbisId[0] = 1
        "vorbis".toByteArray(Charsets.US_ASCII).copyInto(vorbisId, 1)
        vorbisId[11] = 1
        vorbisId[12] = (sampleRate and 0xFF).toByte()
        vorbisId[13] = ((sampleRate ushr 8) and 0xFF).toByte()
        vorbisId[14] = ((sampleRate ushr 16) and 0xFF).toByte()
        vorbisId[15] = ((sampleRate ushr 24) and 0xFF).toByte()

        val page = ByteArrayOutputStream()
        page.write("OggS".toByteArray(Charsets.US_ASCII))
        page.write(0)
        page.write(2)
        page.write(ByteArray(8))
        page.write(ByteArray(4))
        page.write(ByteArray(4))
        page.write(ByteArray(4))
        page.write(1)
        page.write(vorbisId.size)
        page.write(vorbisId)
        return page.toByteArray()
    }
}
