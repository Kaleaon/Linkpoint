package app.linkpoint.viewer.world

import app.linkpoint.core.worlds.LocalWorldSession
import app.linkpoint.core.worlds.PlanetMesh
import app.linkpoint.core.worlds.PlanetParams
import app.linkpoint.core.worlds.Quatd
import app.linkpoint.core.worlds.Vec3d
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Unit tests for [PlanetRenderer]'s backend selection, View quality defaults,
 * lighting configuration, and cubesphere backface-culling winding invariants.
 */
class PlanetRendererTest {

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

    @Test
    fun `resolvePlanetFilamentApi selects Vulkan on eligible devices and falls back to OpenGL ES otherwise`() {
        val eligible = vulkanCapability(major = 1, minor = 3, hardwareLevel = 1, sdkInt = 34)
        assertEquals(FilamentBackendApi.VULKAN, resolvePlanetFilamentApi(eligible))

        val vk10 = vulkanCapability(major = 1, minor = 0, hardwareLevel = 1, sdkInt = 34)
        assertEquals(FilamentBackendApi.OPENGL_ES, resolvePlanetFilamentApi(vk10))

        val denylisted = vulkanCapability(major = 1, minor = 3, gpuRenderer = "SwiftShader Device (Subzero)")
        assertEquals(FilamentBackendApi.OPENGL_ES, resolvePlanetFilamentApi(denylisted))
    }

    @Test
    fun `PlanetRendererConfig aligns DynamicResolution and sun lighting with WorldRenderer`() {
        val resProfile = PlanetRendererConfig.resolveDynamicResolutionProfile()
        assertTrue(resProfile.enabled)
        assertTrue(resProfile.minScale in 0.5f..resProfile.maxScale)
        assertTrue(resProfile.maxScale <= 1.0f)

        val sunDir = PlanetRendererConfig.SUN_DIRECTION
        val sunLen = sqrt(sunDir[0] * sunDir[0] + sunDir[1] * sunDir[1] + sunDir[2] * sunDir[2])
        assertEquals(1.0f, sunLen, 1e-4f)
        assertEquals(3.0f, PlanetRendererConfig.SUN_INTENSITY, 0f)
        assertEquals(3, PlanetRendererConfig.AMBIENT_SH.size)
    }

    @Test
    fun `PlanetMesh triangles are outward-wound CCW for backface culling`() {
        val session = LocalWorldSession(
            params = PlanetParams(name = "Test", seed = 42L, radius = 100.0),
            displayName = "Tester",
        )
        val mesh = PlanetMesh.generate(session, resolution = 8)
        assertTrue(mesh.indices.isNotEmpty())
        assertEquals(0, mesh.indices.size % 3)

        var i = 0
        while (i < mesh.indices.size) {
            val i0 = mesh.indices[i] * 3
            val i1 = mesh.indices[i + 1] * 3
            val i2 = mesh.indices[i + 2] * 3

            val ax = mesh.positions[i0].toDouble()
            val ay = mesh.positions[i0 + 1].toDouble()
            val az = mesh.positions[i0 + 2].toDouble()
            val e1x = mesh.positions[i1] - ax
            val e1y = mesh.positions[i1 + 1] - ay
            val e1z = mesh.positions[i1 + 2] - az
            val e2x = mesh.positions[i2] - ax
            val e2y = mesh.positions[i2 + 1] - ay
            val e2z = mesh.positions[i2 + 2] - az

            val cx = e1y * e2z - e1z * e2y
            val cy = e1z * e2x - e1x * e2z
            val cz = e1x * e2y - e1y * e2x

            val centroidX = (ax + mesh.positions[i1] + mesh.positions[i2]) / 3.0
            val centroidY = (ay + mesh.positions[i1 + 1] + mesh.positions[i2 + 1]) / 3.0
            val centroidZ = (az + mesh.positions[i1 + 2] + mesh.positions[i2 + 2]) / 3.0
            val outwardDot = cx * centroidX + cy * centroidY + cz * centroidZ
            assertTrue("Triangle at index $i must wind outward CCW (dot=$outwardDot)", outwardDot > 0.0)
            i += 3
        }
    }

    @Test
    fun `writeAvatarTransform writes column-major T times R and safely reuses buffer across frames`() {
        val buf = FloatArray(16) { 99f }

        // Frame 1: identity orientation with translation
        writeAvatarTransform(
            position = Vec3d(10.0, 20.0, -5.5),
            orientation = Quatd(0.0, 0.0, 0.0, 1.0),
            out = buf,
        )
        assertArrayEquals(
            floatArrayOf(
                1f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                10f, 20f, -5.5f, 1f,
            ),
            buf,
            1e-6f,
        )

        // Frame 2: 90-degree rotation around Y axis reusing the same buffer
        val halfAngle = PI / 4.0
        writeAvatarTransform(
            position = Vec3d(-3.25, 1.5, 42.0),
            orientation = Quatd(0.0, sin(halfAngle), 0.0, cos(halfAngle)),
            out = buf,
        )
        assertArrayEquals(
            floatArrayOf(
                0f, 0f, -1f, 0f,
                0f, 1f, 0f, 0f,
                1f, 0f, 0f, 0f,
                -3.25f, 1.5f, 42f, 1f,
            ),
            buf,
            1e-6f,
        )
    }
}
