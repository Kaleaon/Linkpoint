package app.linkpoint.viewer.world

import android.content.SharedPreferences
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.scene.FilamentEngineArenaBudget
import app.linkpoint.core.scene.FilamentEngineWorkload
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.PrefsKeyRegistry
import com.google.android.filament.Engine
import com.google.android.filament.Texture
import com.google.android.filament.filamat.MaterialBuilder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * Unit tests covering Filament Vulkan backend capability probing, driver denylist filtering,
 * user preference overrides (`Auto`, `Vulkan`, `OpenGL ES`), native Vulkan -> OpenGL ES fallback,
 * `WorldStats.engineLabel` reporting, and `MobileMaterialCompiler` disk cache key isolation
 * between `TargetApi.VULKAN` and `TargetApi.OPENGL`.
 */
class FilamentVulkanBackendTest {

    @Before
    fun setUp() {
        RenderBackendProbe.resetGpuRendererCacheForTests()
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
                if (value == null) {
                    removals += key
                } else {
                    removals -= key
                    staged[key] = value
                }
            }

            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (values == null) {
                    removals += key
                } else {
                    removals -= key
                    staged[key] = values.toSet()
                }
            }

            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply {
                removals -= key
                staged[key] = value
            }

            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply {
                removals -= key
                staged[key] = value
            }

            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply {
                removals -= key
                staged[key] = value
            }

            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply {
                removals -= key
                staged[key] = value
            }

            override fun remove(key: String): SharedPreferences.Editor = apply {
                staged.remove(key)
                removals += key
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
                staged.clear()
                removals.clear()
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                for (k in removals) data.remove(k)
                data.putAll(staged)
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }

    private fun vkVersion(major: Int, minor: Int, patch: Int = 0): Int = (major shl 22) or (minor shl 12) or patch

    private fun vulkanCapability(
        major: Int,
        minor: Int,
        patch: Int = 0,
        hardwareLevel: Int = 1,
        sdkInt: Int = 33,
        gpuRenderer: String = "Adreno (TM) 740",
        deviceModel: String = "Pixel 8",
        board: String = "shiba",
    ): VulkanCapabilityInfo = VulkanCapabilityInfo(
        supported = major > 0,
        versionRaw = if (major > 0) vkVersion(major, minor, patch) else 0,
        major = major,
        minor = minor,
        patch = patch,
        hardwareLevel = hardwareLevel,
        sdkInt = sdkInt,
        gpuRenderer = gpuRenderer,
        deviceModel = deviceModel,
        board = board,
    )

    private fun sampleMatSource(name: String): String = """
        material {
            name : $name,
            shadingModel : unlit,
            blending : opaque,
        }
        fragment {
            void material(inout MaterialInputs material) {
                prepareMaterial(material);
                material.baseColor = vec4(1.0);
            }
        }
    """.trimIndent()

    @Test
    fun `decodeVulkanVersion unpacks VK_MAKE_VERSION major minor patch accurately`() {
        assertEquals(Triple(1, 0, 0), RenderBackendProbe.decodeVulkanVersion(vkVersion(1, 0, 0)))
        assertEquals(Triple(1, 1, 0), RenderBackendProbe.decodeVulkanVersion(RenderBackendProbe.VULKAN_1_1_VERSION))
        assertEquals(Triple(1, 3, 250), RenderBackendProbe.decodeVulkanVersion(vkVersion(1, 3, 250)))
        assertEquals(Triple(0, 0, 0), RenderBackendProbe.decodeVulkanVersion(0))
        assertEquals(Triple(0, 0, 0), RenderBackendProbe.decodeVulkanVersion(-1))
    }

    @Test
    fun `evaluatePreFlight selects Vulkan in Auto mode on verified Vulkan 1_1+ Android 11+ devices`() {
        val vk11 = vulkanCapability(major = 1, minor = 1, hardwareLevel = 0, sdkInt = 30)
        val status11 = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            vulkanCapability = vk11,
        )
        assertEquals(RenderEngineBackend.FILAMENT, status11.activeBackend)
        assertEquals(FilamentBackendApi.VULKAN, status11.activeFilamentApi)
        assertEquals("Filament (Vulkan)", status11.activeGraphicsApiLabel)
        assertFalse(status11.fallbackOccurred)
        assertNull(status11.fallbackReason)
        assertTrue(status11.detectedGpuLabel.contains("Vulkan 1.1.0"))

        val vk13 = vulkanCapability(major = 1, minor = 3, hardwareLevel = 1, sdkInt = 35)
        val status13 = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            vulkanCapability = vk13,
        )
        assertEquals(FilamentBackendApi.VULKAN, status13.activeFilamentApi)
        assertFalse(status13.fallbackOccurred)
    }

    @Test
    fun `evaluatePreFlight stays on OpenGL ES in Auto mode for Vulkan 1_0, Android 10 or older, and missing hardware level`() {
        // Vulkan 1.0 device -> OpenGL ES
        val vk10 = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            vulkanCapability = vulkanCapability(major = 1, minor = 0, hardwareLevel = 1, sdkInt = 33),
        )
        assertEquals(RenderEngineBackend.FILAMENT, vk10.activeBackend)
        assertEquals(FilamentBackendApi.OPENGL_ES, vk10.activeFilamentApi)
        assertEquals("Filament (OpenGL ES)", vk10.activeGraphicsApiLabel)
        assertFalse(vk10.fallbackOccurred)
        assertNull(vk10.fallbackReason)

        // Vulkan 1.1 on Android 10 (API 29 < API 30) -> OpenGL ES in Auto mode
        val api29 = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            vulkanCapability = vulkanCapability(major = 1, minor = 1, hardwareLevel = 1, sdkInt = 29),
        )
        assertEquals(FilamentBackendApi.OPENGL_ES, api29.activeFilamentApi)
        assertFalse(api29.fallbackOccurred)

        // Vulkan 1.1 without verified hardware level -> OpenGL ES
        val noLevel = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            vulkanCapability = vulkanCapability(major = 1, minor = 1, hardwareLevel = -1, sdkInt = 33),
        )
        assertEquals(FilamentBackendApi.OPENGL_ES, noLevel.activeFilamentApi)
        assertFalse(noLevel.fallbackOccurred)
    }

    @Test
    fun `evaluatePreFlight blocks denylisted Vulkan drivers in Auto mode`() {
        val denylistedConfigs = listOf(
            vulkanCapability(major = 1, minor = 1, gpuRenderer = "Mali-G71 MP20"),
            vulkanCapability(major = 1, minor = 1, gpuRenderer = "Mali-G72"),
            vulkanCapability(major = 1, minor = 1, gpuRenderer = "PowerVR Rogue GE8320"),
            vulkanCapability(major = 1, minor = 1, gpuRenderer = "Adreno (TM) 530"),
            vulkanCapability(major = 1, minor = 3, gpuRenderer = "SwiftShader Device (Subzero)"),
            vulkanCapability(major = 1, minor = 3, gpuRenderer = "", deviceModel = "sdk_gphone64_x86_64", board = "goldfish_x86_64"),
        )
        for (cap in denylistedConfigs) {
            assertTrue("Expected denylisted: $cap", RenderBackendProbe.isVulkanDriverDenylisted(cap))
            val status = RenderBackendProbe.evaluatePreFlight(
                requested = RenderEngineBackend.FILAMENT,
                glesMajor = 3,
                glesMinor = 2,
                filamentApiPreference = FilamentGraphicsApi.AUTO,
                vulkanCapability = cap,
            )
            assertEquals("Denylisted driver must select OpenGL ES in Auto mode: $cap", FilamentBackendApi.OPENGL_ES, status.activeFilamentApi)
            assertFalse(status.fallbackOccurred)
        }
    }

    @Test
    fun `evaluatePreFlight honors forced OpenGL ES override and handles explicit Vulkan on unsupported hardware`() {
        val vk13 = vulkanCapability(major = 1, minor = 3, hardwareLevel = 1, sdkInt = 35)
        val forcedGles = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.OPENGL_ES,
            vulkanCapability = vk13,
        )
        assertEquals(RenderEngineBackend.FILAMENT, forcedGles.activeBackend)
        assertEquals(FilamentBackendApi.OPENGL_ES, forcedGles.activeFilamentApi)
        assertEquals("Filament (OpenGL ES)", forcedGles.activeGraphicsApiLabel)
        assertFalse(forcedGles.fallbackOccurred)
        assertNull(forcedGles.fallbackReason)

        // Explicit Vulkan preference on Vulkan 1.0 device falls back cleanly with VulkanUnsupported
        val forcedVkOn10 = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.VULKAN,
            vulkanCapability = vulkanCapability(major = 1, minor = 0, hardwareLevel = 0, sdkInt = 33),
        )
        assertEquals(RenderEngineBackend.FILAMENT, forcedVkOn10.activeBackend)
        assertEquals(FilamentBackendApi.OPENGL_ES, forcedVkOn10.activeFilamentApi)
        assertTrue(forcedVkOn10.fallbackOccurred)
        assertEquals(RenderFallbackReason.VulkanUnsupported(1, 0), forcedVkOn10.fallbackReason)
    }

    @Test
    fun `createFilamentEngineWithFallback initializes Vulkan and falls back cleanly to OpenGL ES on native init error`() {
        val attempts = mutableListOf<FilamentBackendApi>()
        val okVulkan = createFilamentEngineWithFallback(
            requestedApi = FilamentBackendApi.VULKAN,
            createEngine = { api ->
                attempts += api
                "engine-${api.name}"
            },
        )
        assertEquals("engine-VULKAN", okVulkan.engine)
        assertEquals(FilamentBackendApi.VULKAN, okVulkan.activeApi)
        assertEquals("Filament (Vulkan)", okVulkan.activeApi.engineLabel)
        assertNull(okVulkan.fallbackReason)
        assertEquals(listOf(FilamentBackendApi.VULKAN), attempts)

        attempts.clear()
        var loggedError: Throwable? = null
        val fallback = createFilamentEngineWithFallback(
            requestedApi = FilamentBackendApi.VULKAN,
            createEngine = { api ->
                attempts += api
                if (api == FilamentBackendApi.VULKAN) {
                    throw IllegalStateException("VK_ERROR_INCOMPATIBLE_DRIVER")
                }
                "engine-OPENGL_ES"
            },
            onVulkanInitFailed = { loggedError = it },
        )
        assertEquals("engine-OPENGL_ES", fallback.engine)
        assertEquals(FilamentBackendApi.OPENGL_ES, fallback.activeApi)
        assertEquals("Filament (OpenGL ES)", fallback.activeApi.engineLabel)
        assertEquals(RenderFallbackReason.VulkanInitFailed("VK_ERROR_INCOMPATIBLE_DRIVER"), fallback.fallbackReason)
        assertEquals(listOf(FilamentBackendApi.VULKAN, FilamentBackendApi.OPENGL_ES), attempts)
        assertNotNull(loggedError)
    }

    @Test
    fun `MobileMaterialCompiler isolates filamat_cache keys and files between TargetApi VULKAN and OPENGL`() {
        val cacheDir = Files.createTempDirectory("filamat_vulkan_cache_isolation").toFile()
        try {
            val matSrc = sampleMatSource("prim_lit")
            val openglCacheName = MobileMaterialCompiler.cacheFileName("prim_lit", MaterialBuilder.TargetApi.OPENGL.name, matSrc)
            val vulkanCacheName = MobileMaterialCompiler.cacheFileName("prim_lit", MaterialBuilder.TargetApi.VULKAN.name, matSrc)
            assertNotEquals("Cache filenames must differ between OPENGL and VULKAN", openglCacheName, vulkanCacheName)
            assertTrue("OpenGL cache filename should include opengl tag: $openglCacheName", openglCacheName.contains("_opengl_"))
            assertTrue("Vulkan cache filename should include vulkan tag: $vulkanCacheName", vulkanCacheName.contains("_vulkan_"))

            val openglBytes = ByteArray(80) { 0x11 }
            val vulkanBytes = ByteArray(96) { 0x22 }
            val openglCompiles = AtomicInteger(0)
            val vulkanCompiles = AtomicInteger(0)

            // 1. Cold compile for OpenGL ES
            val coldGl = MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                name = "prim_lit",
                targetApiName = MaterialBuilder.TargetApi.OPENGL.name,
                cacheDir = cacheDir,
                readAssetBytes = { null },
                readAssetText = { matSrc },
                compileSource = {
                    openglCompiles.incrementAndGet()
                    openglBytes
                },
            )
            assertEquals(MobileMaterialCompiler.SOURCE_MOBILE_COMPILED, coldGl.source)
            assertEquals(MaterialBuilder.TargetApi.OPENGL.name, coldGl.targetApiName)
            assertArrayEquals(openglBytes, coldGl.bytes)

            // 2. Cold compile for Vulkan — must NOT delete the OpenGL ES cache file
            val coldVk = MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                name = "prim_lit",
                targetApiName = MaterialBuilder.TargetApi.VULKAN.name,
                cacheDir = cacheDir,
                readAssetBytes = { null },
                readAssetText = { matSrc },
                compileSource = {
                    vulkanCompiles.incrementAndGet()
                    vulkanBytes
                },
            )
            assertEquals(MobileMaterialCompiler.SOURCE_MOBILE_COMPILED, coldVk.source)
            assertEquals(MaterialBuilder.TargetApi.VULKAN.name, coldVk.targetApiName)
            assertArrayEquals(vulkanBytes, coldVk.bytes)
            assertNotEquals(coldGl.cacheFilePath, coldVk.cacheFilePath)
            assertTrue("OpenGL cache file must still exist after Vulkan compile", File(coldGl.cacheFilePath!!).isFile)
            assertTrue("Vulkan cache file must exist on disk", File(coldVk.cacheFilePath!!).isFile)

            // 3. Warm lookup for both APIs hits their respective isolated cache files with zero recompiles
            val warmGl = MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                name = "prim_lit",
                targetApiName = MaterialBuilder.TargetApi.OPENGL.name,
                cacheDir = cacheDir,
                readAssetBytes = { null },
                readAssetText = { matSrc },
                compileSource = { error("OpenGL cache should have hit") },
            )
            val warmVk = MobileMaterialCompiler.prepareMaterialPayloadWithProvider(
                name = "prim_lit",
                targetApiName = MaterialBuilder.TargetApi.VULKAN.name,
                cacheDir = cacheDir,
                readAssetBytes = { null },
                readAssetText = { matSrc },
                compileSource = { error("Vulkan cache should have hit") },
            )
            assertEquals(MobileMaterialCompiler.SOURCE_MOBILE_CACHE, warmGl.source)
            assertArrayEquals(openglBytes, warmGl.bytes)
            assertEquals(MobileMaterialCompiler.SOURCE_MOBILE_CACHE, warmVk.source)
            assertArrayEquals(vulkanBytes, warmVk.bytes)
            assertEquals(1, openglCompiles.get())
            assertEquals(1, vulkanCompiles.get())
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `FilamentGraphicsApi key lookup defaults to AUTO and resolves all entries`() {
        assertEquals(FilamentGraphicsApi.AUTO, FilamentGraphicsApi.byKey(null))
        assertEquals(FilamentGraphicsApi.AUTO, FilamentGraphicsApi.byKey("unknown"))
        assertEquals(FilamentGraphicsApi.AUTO, FilamentGraphicsApi.byKey("auto"))
        assertEquals(FilamentGraphicsApi.VULKAN, FilamentGraphicsApi.byKey("vulkan"))
        assertEquals(FilamentGraphicsApi.OPENGL_ES, FilamentGraphicsApi.byKey("opengl_es"))
    }

    @Test
    fun `resolveGpuRenderer caches probed renderer in memory and Prefs across subsequent calls`() {
        val prefs = Prefs(InMemorySharedPreferences())
        val probeCalls = AtomicInteger(0)
        val fingerprint = "vendor/budget_phone/12/SP1A.210812.016:user/release-keys"

        // 1. Cold miss invokes probe and persists to Prefs
        val cold = RenderBackendProbe.resolveGpuRenderer(
            prefs = prefs,
            buildFingerprint = fingerprint,
            allowEglProbe = true,
            eglProbe = {
                probeCalls.incrementAndGet()
                "  PowerVR Rogue GE8320  "
            },
        )
        assertEquals("PowerVR Rogue GE8320", cold)
        assertEquals(1, probeCalls.get())
        assertEquals("PowerVR Rogue GE8320", prefs.cachedGpuRenderer)
        assertEquals(fingerprint, prefs.cachedGpuRendererFingerprint)

        // 2. Warm in-memory cache hit does not invoke probe
        val memHit = RenderBackendProbe.resolveGpuRenderer(
            prefs = prefs,
            buildFingerprint = fingerprint,
            allowEglProbe = true,
            eglProbe = { error("In-memory cache should have hit") },
        )
        assertEquals("PowerVR Rogue GE8320", memHit)
        assertEquals(1, probeCalls.get())

        // 3. After clearing in-memory cache, Prefs cache hit avoids re-probing EGL
        RenderBackendProbe.resetGpuRendererCacheForTests()
        val prefsHit = RenderBackendProbe.resolveGpuRenderer(
            prefs = prefs,
            buildFingerprint = fingerprint,
            allowEglProbe = true,
            eglProbe = { error("Prefs cache should have hit") },
        )
        assertEquals("PowerVR Rogue GE8320", prefsHit)
        assertEquals(1, probeCalls.get())
    }

    @Test
    fun `resolveGpuRenderer invalidates cached renderer when Build fingerprint changes`() {
        val prefs = Prefs(InMemorySharedPreferences())
        prefs.cachedGpuRenderer = "PowerVR Rogue GE8320"
        prefs.cachedGpuRendererFingerprint = "vendor/device/build-v1"
        val probeCalls = AtomicInteger(0)

        val updated = RenderBackendProbe.resolveGpuRenderer(
            prefs = prefs,
            buildFingerprint = "vendor/device/build-v2",
            allowEglProbe = true,
            eglProbe = {
                probeCalls.incrementAndGet()
                "Adreno (TM) 740"
            },
        )
        assertEquals("Adreno (TM) 740", updated)
        assertEquals(1, probeCalls.get())
        assertEquals("Adreno (TM) 740", prefs.cachedGpuRenderer)
        assertEquals("vendor/device/build-v2", prefs.cachedGpuRendererFingerprint)
    }

    @Test
    fun `resolveGpuRenderer falls back to empty string on failed or blank probe without poisoning cache`() {
        val prefs = Prefs(InMemorySharedPreferences())
        val fingerprint = "vendor/device/build-v1"

        val threw = RenderBackendProbe.resolveGpuRenderer(
            prefs = prefs,
            buildFingerprint = fingerprint,
            allowEglProbe = true,
            eglProbe = { throw IllegalStateException("EGL_NOT_INITIALIZED") },
        )
        assertEquals("", threw)
        assertEquals("", prefs.cachedGpuRenderer)
        assertEquals("", prefs.cachedGpuRendererFingerprint)

        val blank = RenderBackendProbe.resolveGpuRenderer(
            prefs = prefs,
            buildFingerprint = fingerprint,
            allowEglProbe = true,
            eglProbe = { "   " },
        )
        assertEquals("", blank)
        assertEquals("", prefs.cachedGpuRenderer)

        val recovered = RenderBackendProbe.resolveGpuRenderer(
            prefs = prefs,
            buildFingerprint = fingerprint,
            allowEglProbe = true,
            eglProbe = { "Mali-G71 MP20" },
        )
        assertEquals("Mali-G71 MP20", recovered)
        assertEquals("Mali-G71 MP20", prefs.cachedGpuRenderer)
        assertEquals(fingerprint, prefs.cachedGpuRendererFingerprint)
    }

    @Test
    fun `resolveGpuRenderer respects allowEglProbe false on cold start while serving cached metadata`() {
        val prefs = Prefs(InMemorySharedPreferences())
        val fingerprint = "vendor/device/build-v1"

        val coldNonBlocking = RenderBackendProbe.resolveGpuRenderer(
            prefs = prefs,
            buildFingerprint = fingerprint,
            allowEglProbe = false,
            eglProbe = { error("Must not probe EGL when allowEglProbe is false") },
        )
        assertEquals("", coldNonBlocking)

        prefs.cachedGpuRenderer = "Mali-G72"
        prefs.cachedGpuRendererFingerprint = fingerprint
        val warmNonBlocking = RenderBackendProbe.resolveGpuRenderer(
            prefs = prefs,
            buildFingerprint = fingerprint,
            allowEglProbe = false,
            eglProbe = { error("Must not probe EGL when cached value is available") },
        )
        assertEquals("Mali-G72", warmNonBlocking)
    }

    @Test
    fun `resolveGpuRenderer populates denylist selection in evaluatePreFlight and excludes keys from backup`() {
        assertTrue(PrefsKeyRegistry.isExcludedKey(Prefs.KEY_CACHED_GPU_RENDERER))
        assertTrue(PrefsKeyRegistry.isExcludedKey(Prefs.KEY_CACHED_GPU_RENDERER_FINGERPRINT))
        assertNull(PrefsKeyRegistry.resolve(Prefs.KEY_CACHED_GPU_RENDERER))
        assertNull(PrefsKeyRegistry.resolve(Prefs.KEY_CACHED_GPU_RENDERER_FINGERPRINT))

        val denylistedPrefs = Prefs(InMemorySharedPreferences())
        val denylistedRenderer = RenderBackendProbe.resolveGpuRenderer(
            prefs = denylistedPrefs,
            buildFingerprint = "budget/phone/v1",
            allowEglProbe = true,
            eglProbe = { "PowerVR Rogue GE8320" },
        )
        val denylistedCap = vulkanCapability(
            major = 1,
            minor = 1,
            hardwareLevel = 0,
            sdkInt = 31,
            gpuRenderer = denylistedRenderer,
            deviceModel = "BudgetPhone",
            board = "mt6765",
        )
        val autoDenylisted = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            vulkanCapability = denylistedCap,
        )
        assertEquals(FilamentBackendApi.OPENGL_ES, autoDenylisted.activeFilamentApi)
        assertFalse(autoDenylisted.fallbackOccurred)

        val forcedVulkan = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.VULKAN,
            vulkanCapability = denylistedCap,
        )
        assertEquals(FilamentBackendApi.VULKAN, forcedVulkan.activeFilamentApi)

        RenderBackendProbe.resetGpuRendererCacheForTests()
        val flagshipPrefs = Prefs(InMemorySharedPreferences())
        val flagshipRenderer = RenderBackendProbe.resolveGpuRenderer(
            prefs = flagshipPrefs,
            buildFingerprint = "flagship/phone/v1",
            allowEglProbe = true,
            eglProbe = { "Adreno (TM) 740" },
        )
        val flagshipCap = vulkanCapability(
            major = 1,
            minor = 3,
            hardwareLevel = 1,
            sdkInt = 34,
            gpuRenderer = flagshipRenderer,
            deviceModel = "Pixel 8",
            board = "shiba",
        )
        val autoFlagship = RenderBackendProbe.evaluatePreFlight(
            requested = RenderEngineBackend.FILAMENT,
            glesMajor = 3,
            glesMinor = 2,
            filamentApiPreference = FilamentGraphicsApi.AUTO,
            vulkanCapability = flagshipCap,
        )
        assertEquals(FilamentBackendApi.VULKAN, autoFlagship.activeFilamentApi)
    }

    @Test
    fun `localProbeCapturePass cubemap usage includes GEN_MIPMAPPABLE for Vulkan generateMipmaps`() {
        val usage = LocalProbeCapturePass.CUBEMAP_USAGE
        assertTrue(
            "LocalProbeCapturePass cubemap must include COLOR_ATTACHMENT",
            (usage and Texture.Usage.COLOR_ATTACHMENT) != 0,
        )
        assertTrue(
            "LocalProbeCapturePass cubemap must include SAMPLEABLE",
            (usage and Texture.Usage.SAMPLEABLE) != 0,
        )
        assertTrue(
            "LocalProbeCapturePass cubemap must include GEN_MIPMAPPABLE for Vulkan generateMipmaps()",
            (usage and Texture.Usage.GEN_MIPMAPPABLE) != 0,
        )
    }

    @Test
    fun `mobileMaterialCompiler filamentVersion matches pinned Filament 1_81_1 runtime`() {
        assertEquals("1.81.1", MobileMaterialCompiler.FILAMENT_VERSION)
    }

    @Test
    fun `FilamentEngineConfigFactory maps FilamentEngineArenaBudget to Engine Config accurately`() {
        val defaultProfile = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 512L * 1024L * 1024L,
            totalDeviceRamBytes = 8L * 1024L * 1024L * 1024L,
            isLowRamDevice = false,
        )
        val baseline = Engine.Config()

        for (tier in listOf(DeviceTier.STANDARD, DeviceTier.HIGH_END)) {
            for (workload in FilamentEngineWorkload.entries) {
                val budget = FilamentEngineConfigFactory.resolveArenaBudget(tier, defaultProfile, workload)
                val cfg = FilamentEngineConfigFactory.createEngineConfig(budget)
                assertEquals(baseline.resourceAllocatorCacheSizeMB, cfg.resourceAllocatorCacheSizeMB)
                assertEquals(baseline.driverHandleArenaSizeMB, cfg.driverHandleArenaSizeMB)
                assertEquals(baseline.commandBufferSizeMB, cfg.commandBufferSizeMB)
                assertEquals(baseline.perRenderPassArenaSizeMB, cfg.perRenderPassArenaSizeMB)
                assertEquals(baseline.perFrameCommandsSizeMB, cfg.perFrameCommandsSizeMB)
                assertEquals(baseline.minCommandBufferSizeMB, cfg.minCommandBufferSizeMB)
            }
        }

        val constrainedProfile = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 256L * 1024L * 1024L,
            totalDeviceRamBytes = 2L * 1024L * 1024L * 1024L,
            isLowRamDevice = true,
        )
        val worldCfg = FilamentEngineConfigFactory.createEngineConfig(
            FilamentEngineConfigFactory.resolveArenaBudget(
                deviceTier = DeviceTier.CONSTRAINED,
                memoryBudgetProfile = constrainedProfile,
                workload = FilamentEngineWorkload.WORLD,
            ),
        )
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_WORLD.resourceAllocatorCacheSizeMB, worldCfg.resourceAllocatorCacheSizeMB)
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_WORLD.driverHandleArenaSizeMB, worldCfg.driverHandleArenaSizeMB)
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_WORLD.commandBufferSizeMB, worldCfg.commandBufferSizeMB)
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_WORLD.perRenderPassArenaSizeMB, worldCfg.perRenderPassArenaSizeMB)
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_WORLD.perFrameCommandsSizeMB, worldCfg.perFrameCommandsSizeMB)
        assertTrue(worldCfg.commandBufferSizeMB >= worldCfg.minCommandBufferSizeMB)

        val planetCfg = FilamentEngineConfigFactory.createEngineConfig(
            FilamentEngineConfigFactory.resolveArenaBudget(
                deviceTier = DeviceTier.CONSTRAINED,
                memoryBudgetProfile = constrainedProfile,
                workload = FilamentEngineWorkload.PLANET,
            ),
        )
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_PLANET.resourceAllocatorCacheSizeMB, planetCfg.resourceAllocatorCacheSizeMB)
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_PLANET.driverHandleArenaSizeMB, planetCfg.driverHandleArenaSizeMB)
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_PLANET.commandBufferSizeMB, planetCfg.commandBufferSizeMB)
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_PLANET.perRenderPassArenaSizeMB, planetCfg.perRenderPassArenaSizeMB)
        assertEquals(FilamentEngineArenaBudget.CONSTRAINED_PLANET.perFrameCommandsSizeMB, planetCfg.perFrameCommandsSizeMB)
        assertTrue(planetCfg.resourceAllocatorCacheSizeMB < worldCfg.resourceAllocatorCacheSizeMB)
        assertTrue(planetCfg.commandBufferSizeMB >= planetCfg.minCommandBufferSizeMB)
    }

    @Test
    fun `FilamentEngineConfigFactory falls back to default Engine create if custom config or builder throws`() {
        val constrainedProfile = MemoryBudgetProfile.forDevice(
            maxHeapBytes = 256L * 1024L * 1024L,
            totalDeviceRamBytes = 3L * 1024L * 1024L * 1024L,
            isLowRamDevice = false,
        )

        // 1. Custom Engine.Config construction throws -> falls back to default Engine.create on same API.
        var configFallbackError: Throwable? = null
        val defaultAttempts = mutableListOf<FilamentBackendApi>()
        val configErrorResult = FilamentEngineConfigFactory.createConfiguredEngineWithFallbackInternal(
            requestedApi = FilamentBackendApi.VULKAN,
            deviceTier = DeviceTier.CONSTRAINED,
            memoryBudgetProfile = constrainedProfile,
            workload = FilamentEngineWorkload.WORLD,
            buildConfig = { throw IllegalStateException("Engine.Config unavailable") },
            buildConfiguredEngine = { _, _ -> error("Should not call builder when buildConfig throws") },
            createDefaultEngine = { api ->
                defaultAttempts += api
                "default-${api.name}"
            },
            onConfigFallback = { configFallbackError = it },
        )
        assertEquals("default-VULKAN", configErrorResult.engine)
        assertEquals(FilamentBackendApi.VULKAN, configErrorResult.activeApi)
        assertNull(configErrorResult.fallbackReason)
        assertEquals(listOf(FilamentBackendApi.VULKAN), defaultAttempts)
        assertNotNull(configFallbackError)

        // 2. Engine.Builder.build() throws on Vulkan and default Vulkan also throws -> falls back to configured OpenGL ES with VulkanInitFailed.
        val configuredApis = mutableListOf<Pair<FilamentBackendApi, Long>>()
        defaultAttempts.clear()
        var vulkanError: Throwable? = null
        val vulkanFallback = FilamentEngineConfigFactory.createConfiguredEngineWithFallbackInternal(
            requestedApi = FilamentBackendApi.VULKAN,
            deviceTier = DeviceTier.CONSTRAINED,
            memoryBudgetProfile = constrainedProfile,
            workload = FilamentEngineWorkload.PLANET,
            buildConfiguredEngine = { api, cfg ->
                configuredApis += api to cfg.resourceAllocatorCacheSizeMB
                if (api == FilamentBackendApi.VULKAN) {
                    throw IllegalStateException("VK_ERROR_INITIALIZATION_FAILED")
                }
                "configured-${api.name}-${cfg.resourceAllocatorCacheSizeMB}"
            },
            createDefaultEngine = { api ->
                defaultAttempts += api
                if (api == FilamentBackendApi.VULKAN) {
                    throw IllegalStateException("VK_ERROR_INCOMPATIBLE_DRIVER")
                }
                "default-${api.name}"
            },
            onVulkanInitFailed = { vulkanError = it },
        )
        assertEquals(
            "configured-OPENGL_ES-${FilamentEngineArenaBudget.CONSTRAINED_PLANET.resourceAllocatorCacheSizeMB}",
            vulkanFallback.engine,
        )
        assertEquals(FilamentBackendApi.OPENGL_ES, vulkanFallback.activeApi)
        assertEquals(
            RenderFallbackReason.VulkanInitFailed("VK_ERROR_INCOMPATIBLE_DRIVER"),
            vulkanFallback.fallbackReason,
        )
        assertEquals(
            listOf(
                FilamentBackendApi.VULKAN to FilamentEngineArenaBudget.CONSTRAINED_PLANET.resourceAllocatorCacheSizeMB,
                FilamentBackendApi.OPENGL_ES to FilamentEngineArenaBudget.CONSTRAINED_PLANET.resourceAllocatorCacheSizeMB,
            ),
            configuredApis,
        )
        assertEquals(listOf(FilamentBackendApi.VULKAN), defaultAttempts)
        assertNotNull(vulkanError)

        // 3. Backend enum mapping covers both APIs.
        assertEquals(Engine.Backend.VULKAN, FilamentEngineConfigFactory.toFilamentBackend(FilamentBackendApi.VULKAN))
        assertEquals(Engine.Backend.OPENGL, FilamentEngineConfigFactory.toFilamentBackend(FilamentBackendApi.OPENGL_ES))
    }
}
