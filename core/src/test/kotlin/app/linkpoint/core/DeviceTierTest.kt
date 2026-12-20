package app.linkpoint.core

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.scene.AvatarComplexity
import app.linkpoint.core.scene.GLOW_DEFAULT
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.SHADOW_DETAIL_DEFAULT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTierTest {

    @Test
    fun `isLowRamDevice always classifies as CONSTRAINED even with high RAM or performance class`() {
        val profile = DeviceHardwareProfile(
            isLowRamDevice = true,
            totalRamBytes = 12L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 512,
            largeMemoryClassMb = 1024,
            maxHeapBytes = 1024L * DeviceTierThresholds.BYTES_PER_MIB,
            mediaPerformanceClass = 34,
            glesMajor = 3,
            glesMinor = 2,
            vulkanSupported = true,
            vulkanMajor = 1,
            vulkanMinor = 3,
            gpuRenderer = "Adreno (TM) 740",
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(profile))
    }

    @Test
    fun `totalRamBytes at or below 4 GiB classifies as CONSTRAINED and above 4 GiB as STANDARD`() {
        val exactFourGib = DeviceHardwareProfile(
            totalRamBytes = 4L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 256,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            glesMajor = 3,
            glesMinor = 2,
            vulkanSupported = true,
            vulkanMajor = 1,
            vulkanMinor = 1,
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(exactFourGib))

        val threeGib = DeviceHardwareProfile(
            totalRamBytes = 3L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 256,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(threeGib))

        val justAboveFourGib = DeviceHardwareProfile(
            totalRamBytes = 4L * DeviceTierThresholds.BYTES_PER_GIB + 1L,
            memoryClassMb = 256,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
        )
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(justAboveFourGib))
    }

    @Test
    fun `memoryClassMb at or below 192 MiB classifies as CONSTRAINED even with largeHeap and 6 GiB RAM`() {
        val lowMemoryClassWithLargeHeap = DeviceHardwareProfile(
            isLowRamDevice = false,
            totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 192,
            largeMemoryClassMb = 512,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(lowMemoryClassWithLargeHeap))

        val lowMemoryClassBeatsHighEndSignals = DeviceHardwareProfile(
            isLowRamDevice = false,
            totalRamBytes = 12L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 128,
            largeMemoryClassMb = 512,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            mediaPerformanceClass = 34,
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(lowMemoryClassBeatsHighEndSignals))

        val aboveMemoryClassThreshold = lowMemoryClassWithLargeHeap.copy(memoryClassMb = 193)
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(aboveMemoryClassThreshold))

        val missingMemoryClass = lowMemoryClassWithLargeHeap.copy(memoryClassMb = 0)
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(missingMemoryClass))

        val negativeMemoryClass = lowMemoryClassWithLargeHeap.copy(memoryClassMb = -1)
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(negativeMemoryClass))
    }

    @Test
    fun `maxHeapBytes at or below 256 MiB classifies as CONSTRAINED including 192 MiB bug report`() {
        val bugReport192Mib = DeviceHardwareProfile(
            isLowRamDevice = false,
            totalRamBytes = 4L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 192,
            largeMemoryClassMb = 192,
            maxHeapBytes = 192L * DeviceTierThresholds.BYTES_PER_MIB,
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(bugReport192Mib))

        val exact256Mib = DeviceHardwareProfile(
            totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
            maxHeapBytes = 256L * DeviceTierThresholds.BYTES_PER_MIB,
            mediaPerformanceClass = 34,
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(exact256Mib))

        val justAbove256Mib = DeviceHardwareProfile(
            totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
            maxHeapBytes = 256L * DeviceTierThresholds.BYTES_PER_MIB + 1L,
        )
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(justAbove256Mib))
    }

    @Test
    fun `OpenGL ES 2x and weak or software GPU renderers classify as CONSTRAINED`() {
        val gles2HighRam = DeviceHardwareProfile(
            totalRamBytes = 8L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 512,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            mediaPerformanceClass = 34,
            glesMajor = 2,
            glesMinor = 0,
            vulkanSupported = false,
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(gles2HighRam))

        val weakRenderers = listOf(
            "PowerVR Rogue GE8320",
            "SwiftShader Device (Subzero)",
            "Mali-G72 MP3",
            "Mali-T830",
            "Adreno (TM) 506",
            "Adreno 430",
            "llvmpipe (LLVM 15.0.7)",
        )
        for (renderer in weakRenderers) {
            val profile = DeviceHardwareProfile(
                totalRamBytes = 8L * DeviceTierThresholds.BYTES_PER_GIB,
                memoryClassMb = 512,
                maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
                glesMajor = 3,
                glesMinor = 2,
                vulkanSupported = true,
                vulkanMajor = 1,
                vulkanMinor = 1,
                gpuRenderer = renderer,
            )
            assertEquals("Expected CONSTRAINED for $renderer", DeviceTier.CONSTRAINED, classifyDeviceTier(profile))
        }

        val capableMidRange = DeviceHardwareProfile(
            totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 256,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            glesMajor = 3,
            glesMinor = 2,
            vulkanSupported = true,
            vulkanMajor = 1,
            vulkanMinor = 1,
            gpuRenderer = "Adreno (TM) 642L",
        )
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(capableMidRange))
    }

    @Test
    fun `budget Mali and Adreno GPUs classify 6 GiB and 8 GiB profiles as CONSTRAINED without affecting stronger GPUs`() {
        val budgetRenderers = listOf(
            "Mali-T720 MP2",
            "Mali-G31",
            "Mali-G51",
            "Mali-G52 MC2",
            "Adreno (TM) 308",
            "Adreno 308",
            "Adreno (TM) 610",
            "Adreno 610",
        )
        val ramSizesGib = listOf(6L, 8L)
        for (ramGib in ramSizesGib) {
            for (renderer in budgetRenderers) {
                val profile = DeviceHardwareProfile(
                    totalRamBytes = ramGib * DeviceTierThresholds.BYTES_PER_GIB,
                    memoryClassMb = 256,
                    maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
                    glesMajor = 3,
                    glesMinor = 2,
                    vulkanSupported = true,
                    vulkanMajor = 1,
                    vulkanMinor = 1,
                    gpuRenderer = renderer,
                )
                assertTrue("Expected weak GPU match for $renderer", isWeakOrSoftwareGpuRenderer(renderer))
                assertEquals(
                    "Expected CONSTRAINED for $renderer with $ramGib GiB RAM",
                    DeviceTier.CONSTRAINED,
                    classifyDeviceTier(profile),
                )
            }
        }

        val capableRenderers = listOf(
            "Adreno (TM) 618",
            "Adreno (TM) 619",
            "Adreno 619",
            "Adreno (TM) 650",
            "Mali-G57 MC2",
            "Mali-G68 MC4",
            "Mali-G76",
        )
        for (renderer in capableRenderers) {
            assertFalse("Expected capable GPU not to match weak list: $renderer", isWeakOrSoftwareGpuRenderer(renderer))
            val sixGibProfile = DeviceHardwareProfile(
                totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
                memoryClassMb = 256,
                maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
                glesMajor = 3,
                glesMinor = 2,
                vulkanSupported = true,
                vulkanMajor = 1,
                vulkanMinor = 1,
                gpuRenderer = renderer,
            )
            assertEquals(
                "Expected STANDARD for $renderer with 6 GiB RAM",
                DeviceTier.STANDARD,
                classifyDeviceTier(sixGibProfile),
            )
            val eightGibProfile = sixGibProfile.copy(totalRamBytes = 8L * DeviceTierThresholds.BYTES_PER_GIB)
            assertEquals(
                "Expected HIGH_END for $renderer with 8 GiB RAM",
                DeviceTier.HIGH_END,
                classifyDeviceTier(eightGibProfile),
            )
        }
    }

    @Test
    fun `unsupported Vulkan classifies non-high-end hardware as CONSTRAINED while preserving high-end`() {
        val midRangeNoVulkan = DeviceHardwareProfile(
            totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 256,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            glesMajor = 3,
            glesMinor = 1,
            vulkanSupported = false,
            gpuRenderer = "Adreno (TM) 610",
        )
        assertEquals(DeviceTier.CONSTRAINED, classifyDeviceTier(midRangeNoVulkan))

        val highEndNoVulkan = DeviceHardwareProfile(
            totalRamBytes = 8L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 512,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            glesMajor = 3,
            glesMinor = 2,
            vulkanSupported = false,
            gpuRenderer = "Adreno (TM) 740",
        )
        assertEquals(DeviceTier.HIGH_END, classifyDeviceTier(highEndNoVulkan))

        val perfClassHighEndNoVulkan = DeviceHardwareProfile(
            totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 256,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            mediaPerformanceClass = 33,
            glesMajor = 3,
            glesMinor = 2,
            vulkanSupported = false,
        )
        assertEquals(DeviceTier.HIGH_END, classifyDeviceTier(perfClassHighEndNoVulkan))
    }

    @Test
    fun `mid-range and unpopulated profiles classify as STANDARD`() {
        val midRange = DeviceHardwareProfile(
            isLowRamDevice = false,
            totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
            memoryClassMb = 256,
            largeMemoryClassMb = 512,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            mediaPerformanceClass = 31,
            glesMajor = 3,
            glesMinor = 2,
            vulkanSupported = true,
            vulkanMajor = 1,
            vulkanMinor = 1,
        )
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(midRange))

        val unknownMetrics = DeviceHardwareProfile()
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(unknownMetrics))
    }

    @Test
    fun `8 GiB RAM or mediaPerformanceClass 33 and above classifies as HIGH_END`() {
        val eightGib = DeviceHardwareProfile(
            isLowRamDevice = false,
            totalRamBytes = 8L * DeviceTierThresholds.BYTES_PER_GIB,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            mediaPerformanceClass = 0,
        )
        assertEquals(DeviceTier.HIGH_END, classifyDeviceTier(eightGib))

        val perfClass33 = DeviceHardwareProfile(
            isLowRamDevice = false,
            totalRamBytes = 6L * DeviceTierThresholds.BYTES_PER_GIB,
            maxHeapBytes = 512L * DeviceTierThresholds.BYTES_PER_MIB,
            mediaPerformanceClass = 33,
        )
        assertEquals(DeviceTier.HIGH_END, classifyDeviceTier(perfClass33))

        val perfClass32 = perfClass33.copy(mediaPerformanceClass = 32)
        assertEquals(DeviceTier.STANDARD, classifyDeviceTier(perfClass32))
    }

    @Test
    fun `DeviceTierDefaults provides safe budgets for CONSTRAINED and preserves flagship defaults`() {
        val constrained = DeviceTierDefaults.forTier(DeviceTier.CONSTRAINED)
        assertEquals(DeviceTier.CONSTRAINED, constrained.tier)
        assertEquals(0, constrained.shadowDetail)
        assertEquals("off", constrained.ssaoQualityKey)
        assertFalse(constrained.glowOn)
        assertFalse(constrained.dynamicSkyIbl)
        assertEquals(64f, constrained.drawDistanceMeters, 0.001f)
        assertEquals(350, constrained.maxDrawnObjects)
        assertEquals(64, constrained.vramBudgetMb)
        assertEquals(256, constrained.maxTextureDimension)
        assertEquals(0.75f, constrained.lodFactor, 0.001f)
        assertEquals(35_000, constrained.maxAvatarComplexity)
        assertEquals("none", constrained.antiAliasingModeKey)
        assertEquals(0.5f, constrained.shadowResolutionScale, 0.001f)
        assertEquals("30", constrained.frameRateCapKey)
        assertFalse(constrained.predictiveTexturePreloading)
        assertFalse(constrained.keepWorldSceneInBackground)
        assertFalse(constrained.auroraGodRaysEnabled)
        assertFalse(constrained.auroraSkyEnabled)
        assertFalse(constrained.pbrMaterialsEnabled)
        assertFalse(constrained.crtEffectsEnabled)
        assertFalse(constrained.glassEffectsEnabled)
        assertEquals(512, constrained.cacheTotalLimitMb)
        assertEquals("low", constrained.recommendedGraphicsPresetKey)
        assertEquals(6, constrained.maxFilamentLocalLights)
        assertEquals(2, constrained.maxGlesLocalLights)
        assertEquals(256, constrained.maxParticles)
        assertEquals(256, constrained.maxWeatherDrops)
        assertEquals(128, constrained.mapBlocksCacheCap)
        assertEquals(32, constrained.mapItemsCacheCap)
        assertEquals(16, constrained.taskInventoryCacheCap)
        assertEquals(48, constrained.areaSearchPrefetchMaxRequests)
        assertEquals(24, constrained.worldMapTileBitmapCacheEntries)
        assertEquals(6, constrained.worldMapRenderHalfSpan)
        assertEquals(DeviceTierDefaults.CONSTRAINED_CHAT_LOG_MAX_BYTES, constrained.chatLogMaxBytes)
        assertEquals(DeviceTierDefaults.CONSTRAINED_MAX_CHAT_ENTRIES, constrained.maxChatEntries)
        assertEquals(
            DeviceTierDefaults.CONSTRAINED_MAX_GROUP_CHAT_ENTRIES_PER_SESSION,
            constrained.maxGroupChatEntriesPerSession,
        )
        assertEquals(
            DeviceTierDefaults.CONSTRAINED_MAX_RETAINED_GROUP_CHAT_SESSIONS,
            constrained.maxRetainedGroupChatSessions,
        )
        assertEquals(
            DeviceTierDefaults.CONSTRAINED_MAX_RETAINED_CONFERENCE_CHAT_SESSIONS,
            constrained.maxRetainedConferenceChatSessions,
        )
        assertEquals(
            DeviceTierDefaults.CONSTRAINED_MAX_TOTAL_GROUP_AND_CONFERENCE_CHAT_ENTRIES,
            constrained.maxTotalGroupAndConferenceChatEntries,
        )
        assertFalse(constrained.inventoryAutoCrawlAllFolders)
        assertEquals(DeviceTierDefaults.CONSTRAINED_INVENTORY_MAX_LOADED_ITEMS, constrained.inventoryMaxLoadedItems)
        assertEquals(DeviceTierDefaults.CONSTRAINED_INVENTORY_MAX_LOADED_FOLDERS, constrained.inventoryMaxLoadedFolders)
        assertEquals(DeviceTierDefaults.CONSTRAINED_INVENTORY_MAX_KNOWN_IDS, constrained.inventoryMaxKnownIds)

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            val defaults = DeviceTierDefaults.forTier(tier)
            val expectedShadowDetail = if (tier == DeviceTier.STANDARD) 1 else SHADOW_DETAIL_DEFAULT
            val expectedShadowScale = if (tier == DeviceTier.STANDARD) 0.75f else 1.0f
            assertEquals(tier, defaults.tier)
            assertEquals(expectedShadowDetail, defaults.shadowDetail)
            assertEquals("medium", defaults.ssaoQualityKey)
            assertEquals(GLOW_DEFAULT, defaults.glowOn)
            assertTrue(defaults.dynamicSkyIbl)
            assertEquals(128f, defaults.drawDistanceMeters, 0.001f)
            assertEquals(1000, defaults.maxDrawnObjects)
            assertEquals(256, defaults.vramBudgetMb)
            assertEquals(512, defaults.maxTextureDimension)
            assertEquals(1.25f, defaults.lodFactor, 0.001f)
            assertEquals(AvatarComplexity.DEFAULT_MAX_COMPLEXITY, defaults.maxAvatarComplexity)
            assertEquals("fxaa", defaults.antiAliasingModeKey)
            assertEquals(expectedShadowScale, defaults.shadowResolutionScale, 0.001f)
            assertEquals("auto", defaults.frameRateCapKey)
            assertTrue(defaults.predictiveTexturePreloading)
            assertTrue(defaults.keepWorldSceneInBackground)
            assertTrue(defaults.auroraGodRaysEnabled)
            assertTrue(defaults.auroraSkyEnabled)
            assertTrue(defaults.pbrMaterialsEnabled)
            assertTrue(defaults.crtEffectsEnabled)
            assertTrue(defaults.glassEffectsEnabled)
            assertEquals(AssetCacheManager.DEFAULT_TOTAL_CACHE_MB, defaults.cacheTotalLimitMb)
            assertEquals(64, defaults.worldMapTileBitmapCacheEntries)
            assertEquals(12, defaults.worldMapRenderHalfSpan)
            assertTrue(defaults.mapBlocksCacheCap > constrained.mapBlocksCacheCap)
            assertTrue(defaults.mapItemsCacheCap > constrained.mapItemsCacheCap)
            assertTrue(defaults.taskInventoryCacheCap > constrained.taskInventoryCacheCap)
            assertTrue(defaults.areaSearchPrefetchMaxRequests > constrained.areaSearchPrefetchMaxRequests)
            assertEquals(DeviceTierDefaults.DEFAULT_CHAT_LOG_MAX_BYTES, defaults.chatLogMaxBytes)
            assertEquals(DeviceTierDefaults.DEFAULT_MAX_CHAT_ENTRIES, defaults.maxChatEntries)
            assertEquals(
                DeviceTierDefaults.DEFAULT_MAX_GROUP_CHAT_ENTRIES_PER_SESSION,
                defaults.maxGroupChatEntriesPerSession,
            )
            assertEquals(
                DeviceTierDefaults.DEFAULT_MAX_RETAINED_GROUP_CHAT_SESSIONS,
                defaults.maxRetainedGroupChatSessions,
            )
            assertEquals(
                DeviceTierDefaults.DEFAULT_MAX_RETAINED_CONFERENCE_CHAT_SESSIONS,
                defaults.maxRetainedConferenceChatSessions,
            )
            assertEquals(
                DeviceTierDefaults.DEFAULT_MAX_TOTAL_GROUP_AND_CONFERENCE_CHAT_ENTRIES,
                defaults.maxTotalGroupAndConferenceChatEntries,
            )
            assertTrue(defaults.inventoryAutoCrawlAllFolders)
        }
        assertEquals("mid", DeviceTierDefaults.STANDARD.recommendedGraphicsPresetKey)
        assertEquals(16, DeviceTierDefaults.STANDARD.maxFilamentLocalLights)
        assertEquals(6, DeviceTierDefaults.STANDARD.maxGlesLocalLights)
        assertEquals(1024, DeviceTierDefaults.STANDARD.maxParticles)
        assertEquals(640, DeviceTierDefaults.STANDARD.maxWeatherDrops)

        assertEquals("high", DeviceTierDefaults.HIGH_END.recommendedGraphicsPresetKey)
        assertEquals(24, DeviceTierDefaults.HIGH_END.maxFilamentLocalLights)
        assertEquals(8, DeviceTierDefaults.HIGH_END.maxGlesLocalLights)
        assertEquals(1536, DeviceTierDefaults.HIGH_END.maxParticles)
        assertEquals(1024, DeviceTierDefaults.HIGH_END.maxWeatherDrops)
        assertTrue(DeviceTierDefaults.CONSTRAINED.inventoryMaxLoadedItems < DeviceTierDefaults.STANDARD.inventoryMaxLoadedItems)
        assertTrue(DeviceTierDefaults.STANDARD.inventoryMaxLoadedItems < DeviceTierDefaults.HIGH_END.inventoryMaxLoadedItems)
        assertTrue(DeviceTierDefaults.CONSTRAINED.inventoryMaxLoadedFolders < DeviceTierDefaults.STANDARD.inventoryMaxLoadedFolders)
        assertTrue(DeviceTierDefaults.STANDARD.inventoryMaxLoadedFolders < DeviceTierDefaults.HIGH_END.inventoryMaxLoadedFolders)
        assertTrue(DeviceTierDefaults.CONSTRAINED.inventoryMaxKnownIds < DeviceTierDefaults.STANDARD.inventoryMaxKnownIds)
        assertTrue(DeviceTierDefaults.STANDARD.inventoryMaxKnownIds < DeviceTierDefaults.HIGH_END.inventoryMaxKnownIds)

        assertEquals(DeviceTierDefaults.CONSTRAINED_MAX_WEBVIEW_PROFILES, DeviceTierDefaults.CONSTRAINED.maxWebViewProfiles)
        assertEquals(DeviceTierDefaults.STANDARD_MAX_WEBVIEW_PROFILES, DeviceTierDefaults.STANDARD.maxWebViewProfiles)
        assertEquals(DeviceTierDefaults.HIGH_END_MAX_WEBVIEW_PROFILES, DeviceTierDefaults.HIGH_END.maxWebViewProfiles)
        assertTrue(DeviceTierDefaults.CONSTRAINED.maxWebViewProfiles < DeviceTierDefaults.STANDARD.maxWebViewProfiles)
        assertTrue(DeviceTierDefaults.STANDARD.maxWebViewProfiles < DeviceTierDefaults.HIGH_END.maxWebViewProfiles)

        assertEquals(DeviceTierDefaults.CONSTRAINED_MAX_TRANSLATION_MODELS, DeviceTierDefaults.CONSTRAINED.maxTranslationModels)
        assertEquals(DeviceTierDefaults.STANDARD_MAX_TRANSLATION_MODELS, DeviceTierDefaults.STANDARD.maxTranslationModels)
        assertEquals(DeviceTierDefaults.HIGH_END_MAX_TRANSLATION_MODELS, DeviceTierDefaults.HIGH_END.maxTranslationModels)
        assertTrue(DeviceTierDefaults.CONSTRAINED.maxTranslationModels < DeviceTierDefaults.STANDARD.maxTranslationModels)
        assertTrue(DeviceTierDefaults.STANDARD.maxTranslationModels < DeviceTierDefaults.HIGH_END.maxTranslationModels)

        assertEquals(
            DeviceTierDefaults.CONSTRAINED_MIN_FREE_DISK_FOR_MODEL_DOWNLOAD_MB,
            DeviceTierDefaults.CONSTRAINED.minFreeDiskForModelDownloadMb,
        )
        assertEquals(
            DeviceTierDefaults.STANDARD_MIN_FREE_DISK_FOR_MODEL_DOWNLOAD_MB,
            DeviceTierDefaults.STANDARD.minFreeDiskForModelDownloadMb,
        )
        assertEquals(
            DeviceTierDefaults.HIGH_END_MIN_FREE_DISK_FOR_MODEL_DOWNLOAD_MB,
            DeviceTierDefaults.HIGH_END.minFreeDiskForModelDownloadMb,
        )
        assertTrue(DeviceTierDefaults.CONSTRAINED.minFreeDiskForModelDownloadMb > DeviceTierDefaults.STANDARD.minFreeDiskForModelDownloadMb)
        assertTrue(DeviceTierDefaults.STANDARD.minFreeDiskForModelDownloadMb > DeviceTierDefaults.HIGH_END.minFreeDiskForModelDownloadMb)

        assertFalse(DeviceTierDefaults.CONSTRAINED.systemSearchIndexingEnabled)
        assertTrue(DeviceTierDefaults.STANDARD.systemSearchIndexingEnabled)
        assertTrue(DeviceTierDefaults.HIGH_END.systemSearchIndexingEnabled)
        assertEquals(DeviceTierDefaults.CONSTRAINED_APPSEARCH_MAX_LANDMARKS, DeviceTierDefaults.CONSTRAINED.appSearchMaxLandmarks)
        assertEquals(DeviceTierDefaults.STANDARD_APPSEARCH_MAX_LANDMARKS, DeviceTierDefaults.STANDARD.appSearchMaxLandmarks)
        assertEquals(DeviceTierDefaults.HIGH_END_APPSEARCH_MAX_LANDMARKS, DeviceTierDefaults.HIGH_END.appSearchMaxLandmarks)
        assertTrue(DeviceTierDefaults.CONSTRAINED.appSearchMaxLandmarks < DeviceTierDefaults.STANDARD.appSearchMaxLandmarks)
        assertTrue(DeviceTierDefaults.STANDARD.appSearchMaxLandmarks < DeviceTierDefaults.HIGH_END.appSearchMaxLandmarks)
        assertEquals(DeviceTierDefaults.CONSTRAINED_APPSEARCH_MAX_FRIENDS, DeviceTierDefaults.CONSTRAINED.appSearchMaxFriends)
        assertEquals(DeviceTierDefaults.STANDARD_APPSEARCH_MAX_FRIENDS, DeviceTierDefaults.STANDARD.appSearchMaxFriends)
        assertEquals(DeviceTierDefaults.HIGH_END_APPSEARCH_MAX_FRIENDS, DeviceTierDefaults.HIGH_END.appSearchMaxFriends)
        assertTrue(DeviceTierDefaults.CONSTRAINED.appSearchMaxFriends < DeviceTierDefaults.STANDARD.appSearchMaxFriends)
        assertTrue(DeviceTierDefaults.STANDARD.appSearchMaxFriends < DeviceTierDefaults.HIGH_END.appSearchMaxFriends)
    }

    @Test
    fun `DeviceTierDefaults defines constrained Phototools capture caps and preserves STANDARD and HIGH_END ceilings`() {
        val constrained = DeviceTierDefaults.forTier(DeviceTier.CONSTRAINED)
        val standard = DeviceTierDefaults.forTier(DeviceTier.STANDARD)
        val highEnd = DeviceTierDefaults.forTier(DeviceTier.HIGH_END)

        assertFalse(constrained.allowHiRes2kSnapshot)
        assertEquals(DeviceTierDefaults.CONSTRAINED_PANORAMA_FACE_SIZE_PX, constrained.panoramaFaceSizePx)
        assertEquals(DeviceTierDefaults.CONSTRAINED_PANORAMA_OUTPUT_WIDTH, constrained.panoramaOutputWidth)
        assertEquals(DeviceTierDefaults.CONSTRAINED_PANORAMA_OUTPUT_HEIGHT, constrained.panoramaOutputHeight)
        assertEquals(256, constrained.panoramaFaceSizePx)
        assertEquals(1024, constrained.panoramaOutputWidth)
        assertEquals(512, constrained.panoramaOutputHeight)
        assertEquals(DeviceTierDefaults.CONSTRAINED_MAX_VIDEO_PRESET_KEY, constrained.maxVideoPresetKey)
        assertEquals(DeviceTierDefaults.CONSTRAINED_VIDEO_MAX_FPS, constrained.videoMaxFps)
        assertEquals(DeviceTierDefaults.CONSTRAINED_VIDEO_MAX_DURATION_MS, constrained.videoMaxDurationMs)
        assertEquals(DeviceTierDefaults.CONSTRAINED_VIDEO_MAX_TEMP_FILE_BYTES, constrained.videoMaxTempFileBytes)
        assertEquals(DeviceTierDefaults.DEFAULT_VIDEO_MIN_FREE_DISK_MB, constrained.videoMinFreeDiskMb)

        for (defaults in listOf(standard, highEnd)) {
            assertTrue(defaults.allowHiRes2kSnapshot)
            assertEquals(512, defaults.panoramaFaceSizePx)
            assertEquals(2048, defaults.panoramaOutputWidth)
            assertEquals(1024, defaults.panoramaOutputHeight)
            assertEquals("1080p", defaults.maxVideoPresetKey)
            assertEquals(30, defaults.videoMaxFps)
            assertTrue(defaults.videoMaxDurationMs > constrained.videoMaxDurationMs)
            assertTrue(defaults.videoMaxTempFileBytes > constrained.videoMaxTempFileBytes)
            assertTrue(defaults.videoMinFreeDiskMb > 0)
        }
        assertTrue(highEnd.videoMaxDurationMs >= standard.videoMaxDurationMs)
        assertTrue(highEnd.videoMaxTempFileBytes >= standard.videoMaxTempFileBytes)
    }

    @Test
    fun `RenderTierPolicy caps PBR terrain arrays and slice cache on CONSTRAINED and preserves STANDARD and HIGH_END`() {
        val constrained = RenderTierPolicy.forTier(DeviceTier.CONSTRAINED)
        val standard = RenderTierPolicy.forTier(DeviceTier.STANDARD)
        val highEnd = RenderTierPolicy.forTier(DeviceTier.HIGH_END)

        assertEquals(256, constrained.terrainPbrArrayDimension)
        assertEquals(4, constrained.maxTerrainPbrSliceCacheEntries)
        assertEquals(
            RenderTierPolicy.CONSTRAINED_TERRAIN_PBR_ARRAY_DIMENSION,
            constrained.terrainPbrArrayDimension,
        )
        assertEquals(
            RenderTierPolicy.CONSTRAINED_MAX_TERRAIN_PBR_SLICE_CACHE_ENTRIES,
            constrained.maxTerrainPbrSliceCacheEntries,
        )

        for (policy in listOf(standard, highEnd)) {
            assertEquals(512, policy.terrainPbrArrayDimension)
            assertEquals(8, policy.maxTerrainPbrSliceCacheEntries)
            assertEquals(
                RenderTierPolicy.STANDARD_TERRAIN_PBR_ARRAY_DIMENSION,
                policy.terrainPbrArrayDimension,
            )
            assertEquals(
                RenderTierPolicy.STANDARD_MAX_TERRAIN_PBR_SLICE_CACHE_ENTRIES,
                policy.maxTerrainPbrSliceCacheEntries,
            )
        }
    }

    @Test
    fun `DeviceTierDefaults defines tier-aware group roster and initial name lookup caps`() {
        val constrained = DeviceTierDefaults.forTier(DeviceTier.CONSTRAINED)
        val standard = DeviceTierDefaults.forTier(DeviceTier.STANDARD)
        val highEnd = DeviceTierDefaults.forTier(DeviceTier.HIGH_END)

        assertEquals(2, constrained.groupRosterCacheGroupsCap)
        assertEquals(4, standard.groupRosterCacheGroupsCap)
        assertEquals(8, highEnd.groupRosterCacheGroupsCap)

        assertEquals(1_000, constrained.groupRosterMaxMembersPerGroup)
        assertEquals(2_500, standard.groupRosterMaxMembersPerGroup)
        assertEquals(5_000, highEnd.groupRosterMaxMembersPerGroup)

        assertEquals(50, constrained.groupRosterInitialNameLookupCap)
        assertEquals(50, standard.groupRosterInitialNameLookupCap)
        assertEquals(50, highEnd.groupRosterInitialNameLookupCap)
    }

    @Test
    fun `DeviceTierDefaults defines tighter app-private disk caps on CONSTRAINED and preserves STANDARD and HIGH_END`() {
        val constrained = DeviceTierDefaults.forTier(DeviceTier.CONSTRAINED)
        val standard = DeviceTierDefaults.forTier(DeviceTier.STANDARD)
        val highEnd = DeviceTierDefaults.forTier(DeviceTier.HIGH_END)

        assertEquals(DeviceTierDefaults.CONSTRAINED_BUG_REPORTS_MAX_BYTES, constrained.bugReportsMaxBytes)
        assertEquals(
            DeviceTierDefaults.CONSTRAINED_INBOUND_SHARE_BATCH_MAX_BYTES,
            constrained.inboundShareBatchMaxBytes,
        )
        assertEquals(40L * 1024L * 1024L, constrained.inboundShareBatchMaxBytes)
        assertEquals(DeviceTierDefaults.CONSTRAINED_FILAMAT_CACHE_MAX_BYTES, constrained.filamatCacheMaxBytes)
        assertEquals(DeviceTierDefaults.CONSTRAINED_OUTFIT_LOOKBOOK_MAX_BYTES, constrained.outfitLookbookMaxBytes)
        assertEquals(
            DeviceTierDefaults.CONSTRAINED_OUTFIT_LOOKBOOK_MAX_FILES_PER_ACCOUNT,
            constrained.outfitLookbookMaxFilesPerAccount,
        )
        assertEquals(DeviceTierDefaults.CONSTRAINED_CHAT_LOG_GLOBAL_MAX_BYTES, constrained.chatLogGlobalMaxBytes)

        for (defaults in listOf(standard, highEnd)) {
            assertEquals(DeviceTierDefaults.DEFAULT_BUG_REPORTS_MAX_BYTES, defaults.bugReportsMaxBytes)
            assertEquals(
                DeviceTierDefaults.DEFAULT_INBOUND_SHARE_BATCH_MAX_BYTES,
                defaults.inboundShareBatchMaxBytes,
            )
            assertEquals(100L * 1024L * 1024L, defaults.inboundShareBatchMaxBytes)
            assertEquals(DeviceTierDefaults.DEFAULT_FILAMAT_CACHE_MAX_BYTES, defaults.filamatCacheMaxBytes)
            assertEquals(DeviceTierDefaults.DEFAULT_OUTFIT_LOOKBOOK_MAX_BYTES, defaults.outfitLookbookMaxBytes)
            assertEquals(
                DeviceTierDefaults.DEFAULT_OUTFIT_LOOKBOOK_MAX_FILES_PER_ACCOUNT,
                defaults.outfitLookbookMaxFilesPerAccount,
            )
            assertEquals(DeviceTierDefaults.DEFAULT_CHAT_LOG_GLOBAL_MAX_BYTES, defaults.chatLogGlobalMaxBytes)
            assertTrue(defaults.bugReportsMaxBytes > constrained.bugReportsMaxBytes)
            assertTrue(defaults.inboundShareBatchMaxBytes > constrained.inboundShareBatchMaxBytes)
            assertTrue(defaults.filamatCacheMaxBytes > constrained.filamatCacheMaxBytes)
            assertTrue(defaults.outfitLookbookMaxBytes > constrained.outfitLookbookMaxBytes)
            assertTrue(defaults.outfitLookbookMaxFilesPerAccount > constrained.outfitLookbookMaxFilesPerAccount)
            assertTrue(defaults.chatLogGlobalMaxBytes > constrained.chatLogGlobalMaxBytes)
        }
    }

    @Test
    fun `DeviceTierDefaults defines tier-scaled caps for live rosters, land accounting, and auxiliary session maps`() {
        val constrained = DeviceTierDefaults.forTier(DeviceTier.CONSTRAINED)
        val standard = DeviceTierDefaults.forTier(DeviceTier.STANDARD)
        val highEnd = DeviceTierDefaults.forTier(DeviceTier.HIGH_END)

        val caps = listOf(
            Triple(constrained.groupSessionRosterGroupsCap, standard.groupSessionRosterGroupsCap, highEnd.groupSessionRosterGroupsCap),
            Triple(
                constrained.groupSessionRosterMaxParticipantsPerGroup,
                standard.groupSessionRosterMaxParticipantsPerGroup,
                highEnd.groupSessionRosterMaxParticipantsPerGroup,
            ),
            Triple(
                constrained.groupLandAccountingCacheGroupsCap,
                standard.groupLandAccountingCacheGroupsCap,
                highEnd.groupLandAccountingCacheGroupsCap,
            ),
            Triple(constrained.avatarGroupsCacheCap, standard.avatarGroupsCacheCap, highEnd.avatarGroupsCacheCap),
            Triple(constrained.experienceSummaryCacheCap, standard.experienceSummaryCacheCap, highEnd.experienceSummaryCacheCap),
            Triple(constrained.groupProfilesCacheCap, standard.groupProfilesCacheCap, highEnd.groupProfilesCacheCap),
            Triple(constrained.groupTitlesCacheCap, standard.groupTitlesCacheCap, highEnd.groupTitlesCacheCap),
            Triple(
                constrained.groupNoticeSummariesCacheCap,
                standard.groupNoticeSummariesCacheCap,
                highEnd.groupNoticeSummariesCacheCap,
            ),
            Triple(constrained.scriptRunningStatesCacheCap, standard.scriptRunningStatesCacheCap, highEnd.scriptRunningStatesCacheCap),
        )

        for ((c, s, h) in caps) {
            assertTrue("CONSTRAINED cap must be positive", c > 0)
            assertTrue("Expected CONSTRAINED ($c) < STANDARD ($s)", c < s)
            assertTrue("Expected STANDARD ($s) < HIGH_END ($h)", s < h)
        }
    }

    @Test
    fun `DeviceTierDefaults defines tier-aware server DM prefetch and retention caps`() {
        val constrained = DeviceTierDefaults.forTier(DeviceTier.CONSTRAINED)
        val standard = DeviceTierDefaults.forTier(DeviceTier.STANDARD)
        val highEnd = DeviceTierDefaults.forTier(DeviceTier.HIGH_END)

        assertEquals(
            DeviceTierDefaults.CONSTRAINED_SERVER_DM_INITIAL_PREFETCH_THREADS,
            constrained.serverDmInitialPrefetchThreads,
        )
        assertEquals(DeviceTierDefaults.CONSTRAINED_SERVER_DM_PAGE_LIMIT, constrained.serverDmPageLimit)
        assertEquals(
            DeviceTierDefaults.CONSTRAINED_SERVER_DM_MAX_RETAINED_PEERS,
            constrained.serverDmMaxRetainedPeers,
        )
        assertEquals(
            DeviceTierDefaults.CONSTRAINED_SERVER_DM_MAX_MESSAGES_PER_PEER,
            constrained.serverDmMaxMessagesPerPeer,
        )
        assertEquals(
            DeviceTierDefaults.CONSTRAINED_SERVER_DM_MAX_TOTAL_MESSAGES,
            constrained.serverDmMaxTotalMessages,
        )

        assertTrue(constrained.serverDmInitialPrefetchThreads < standard.serverDmInitialPrefetchThreads)
        assertTrue(constrained.serverDmPageLimit < standard.serverDmPageLimit)
        assertTrue(constrained.serverDmMaxRetainedPeers < standard.serverDmMaxRetainedPeers)
        assertTrue(constrained.serverDmMaxMessagesPerPeer < standard.serverDmMaxMessagesPerPeer)
        assertTrue(constrained.serverDmMaxTotalMessages < standard.serverDmMaxTotalMessages)

        assertTrue(standard.serverDmInitialPrefetchThreads <= highEnd.serverDmInitialPrefetchThreads)
        assertTrue(standard.serverDmPageLimit <= highEnd.serverDmPageLimit)
        assertTrue(standard.serverDmMaxRetainedPeers < highEnd.serverDmMaxRetainedPeers)
        assertTrue(standard.serverDmMaxMessagesPerPeer < highEnd.serverDmMaxMessagesPerPeer)
        assertTrue(standard.serverDmMaxTotalMessages < highEnd.serverDmMaxTotalMessages)

        for (defaults in listOf(constrained, standard, highEnd)) {
            assertTrue(defaults.serverDmInitialPrefetchThreads <= defaults.serverDmMaxRetainedPeers)
            assertTrue(defaults.serverDmPageLimit <= defaults.serverDmMaxMessagesPerPeer)
        }
    }

    @Test
    fun `DeviceTierDefaults defines tier-scaled live translator, translation cache, and message state caps`() {
        val constrained = DeviceTierDefaults.forTier(DeviceTier.CONSTRAINED)
        val standard = DeviceTierDefaults.forTier(DeviceTier.STANDARD)
        val highEnd = DeviceTierDefaults.forTier(DeviceTier.HIGH_END)

        assertEquals(2, constrained.maxLiveTranslators)
        assertEquals(4, standard.maxLiveTranslators)
        assertEquals(6, highEnd.maxLiveTranslators)

        assertEquals(64, constrained.translationCacheMaxEntries)
        assertEquals(128, standard.translationCacheMaxEntries)
        assertEquals(256, highEnd.translationCacheMaxEntries)

        assertEquals(300, constrained.maxTranslationMessageStates)
        assertEquals(1_000, standard.maxTranslationMessageStates)
        assertEquals(1_000, highEnd.maxTranslationMessageStates)
        assertEquals(constrained.maxChatEntries, constrained.maxTranslationMessageStates)
        assertEquals(standard.maxChatEntries, standard.maxTranslationMessageStates)
        assertEquals(highEnd.maxChatEntries, highEnd.maxTranslationMessageStates)
    }

    @Test
    fun `DeviceTierDefaults gates native ML Kit chat AI off on CONSTRAINED and scales tracked-thread caps`() {
        val constrained = DeviceTierDefaults.forTier(DeviceTier.CONSTRAINED)
        val standard = DeviceTierDefaults.forTier(DeviceTier.STANDARD)
        val highEnd = DeviceTierDefaults.forTier(DeviceTier.HIGH_END)

        assertFalse(constrained.chatAiNativeMlKitEnabled)
        assertTrue(standard.chatAiNativeMlKitEnabled)
        assertTrue(highEnd.chatAiNativeMlKitEnabled)

        assertEquals(DeviceTierDefaults.CONSTRAINED_CHAT_AI_MAX_TRACKED_THREADS, constrained.chatAiMaxTrackedThreads)
        assertEquals(DeviceTierDefaults.STANDARD_CHAT_AI_MAX_TRACKED_THREADS, standard.chatAiMaxTrackedThreads)
        assertEquals(DeviceTierDefaults.HIGH_END_CHAT_AI_MAX_TRACKED_THREADS, highEnd.chatAiMaxTrackedThreads)
        assertTrue(constrained.chatAiMaxTrackedThreads > 0)
        assertTrue(constrained.chatAiMaxTrackedThreads < standard.chatAiMaxTrackedThreads)
        assertTrue(standard.chatAiMaxTrackedThreads < highEnd.chatAiMaxTrackedThreads)
    }
}
