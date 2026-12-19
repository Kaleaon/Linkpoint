package app.linkpoint.viewer.xr

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.view.Surface
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.resolveApplicationLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.PI

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class OpenXrSessionManagerTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    private fun degToRad(deg: Float): Float = (deg * PI / 180.0).toFloat()

    private fun createManager(displayRotation: Int): OpenXrSessionManager = OpenXrSessionManager(
        initialStatus = XrRuntimeStatus(
            openXrDetected = false,
            runtimeName = "Stereo + Hardware IMU",
            hasRotationSensor = true,
            trackingActive = false,
        ),
        hasRotationSensor = true,
        displayRotationProvider = { displayRotation },
    )

    @Test
    fun manifestQueriesDeclaresOpenXrServiceAndAllKnownXrPackages() {
        val manifestFile = resolveAppFile("src/main/AndroidManifest.xml")
        assertTrue("AndroidManifest.xml must exist", manifestFile.exists())

        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)
        val queriesNodes = doc.getElementsByTagName("queries")
        assertTrue("AndroidManifest.xml must contain a <queries> block", queriesNodes.length > 0)

        val declaredPackages = mutableSetOf<String>()
        val declaredActions = mutableSetOf<String>()
        for (i in 0 until queriesNodes.length) {
            val children = queriesNodes.item(i).childNodes
            for (j in 0 until children.length) {
                val node = children.item(j)
                when (node.nodeName) {
                    "package" -> {
                        node.attributes?.getNamedItem("android:name")?.nodeValue?.let { declaredPackages += it }
                    }

                    "intent" -> {
                        val intentChildren = node.childNodes
                        for (k in 0 until intentChildren.length) {
                            val child = intentChildren.item(k)
                            if (child.nodeName == "action") {
                                child.attributes?.getNamedItem("android:name")?.nodeValue?.let { declaredActions += it }
                            }
                        }
                    }
                }
            }
        }

        assertTrue(
            "<queries> must declare org.khronos.openxr.OpenXRRuntimeService intent action",
            "org.khronos.openxr.OpenXRRuntimeService" in declaredActions,
        )
        for (pkg in OpenXrSessionManager.KNOWN_XR_PACKAGES) {
            assertTrue(
                "<queries> must declare <package android:name=\"$pkg\" />",
                pkg in declaredPackages,
            )
        }
    }

    @Test
    fun probeRuntimeReportsNotDetectedWhenNoServiceOrKnownPackageIsInstalled() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val manager = OpenXrSessionManager(app)
        assertFalse(manager.status.value.openXrDetected)
        assertEquals("Stereo Side-by-Side", manager.status.value.runtimeName)
    }

    @Test
    fun probeRuntimeFallbackDetectsInstalledAndroidXrPackage() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val shadowPm = Shadows.shadowOf(app.packageManager)
        shadowPm.installPackage(
            PackageInfo().apply {
                packageName = "com.google.android.xr.runtime"
            },
        )

        val manager = OpenXrSessionManager(app)
        assertTrue(manager.status.value.openXrDetected)
        assertEquals("Android XR OpenXR Runtime", manager.status.value.runtimeName)
    }

    @Test
    fun probeRuntimeFallbackDetectsInstalledMetaXrPackage() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val shadowPm = Shadows.shadowOf(app.packageManager)
        shadowPm.installPackage(
            PackageInfo().apply {
                packageName = "com.meta.xr.runtime"
            },
        )

        val manager = OpenXrSessionManager(app)
        assertTrue(manager.status.value.openXrDetected)
        assertEquals("Meta OpenXR Runtime", manager.status.value.runtimeName)
    }

    @Test
    fun probeRuntimeFallbackDetectsInstalledMonadoPackage() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val shadowPm = Shadows.shadowOf(app.packageManager)
        shadowPm.installPackage(
            PackageInfo().apply {
                packageName = "org.freedesktop.monado.openxr_runtime"
            },
        )

        val manager = OpenXrSessionManager(app)
        assertTrue(manager.status.value.openXrDetected)
        assertEquals("Monado OpenXR Runtime", manager.status.value.runtimeName)
    }

    @Test
    fun resolveApplicationLabelReturnsInstalledLabelAndNullForMissingPackage() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val shadowPm = Shadows.shadowOf(app.packageManager)
        shadowPm.installPackage(
            PackageInfo().apply {
                packageName = "com.example.referrer"
                applicationInfo = ApplicationInfo().apply {
                    packageName = "com.example.referrer"
                    nonLocalizedLabel = "Example Referrer"
                }
            },
        )

        assertEquals("Example Referrer", resolveApplicationLabel(app.packageManager, "com.example.referrer"))
        assertNull(resolveApplicationLabel(app.packageManager, "com.example.missing"))
    }

    @Test
    fun displayRotationRemappingHandlesAllFourSurfaceRotations() {
        // A +25° rotation around device +X (portrait pitch axis).
        val devXRot = Quat.fromAxisAngle(Vec3(1f, 0f, 0f), degToRad(25f))

        data class Case(val rotation: Int, val expectedYawDeg: Float, val expectedPitchDeg: Float)
        val cases = listOf(
            // ROTATION_0 (portrait): device +X == display +X -> +25° pitch.
            Case(Surface.ROTATION_0, expectedYawDeg = 0f, expectedPitchDeg = 25f),
            // ROTATION_90 (landscape CCW): device +X == display +Y -> +25° yaw.
            Case(Surface.ROTATION_90, expectedYawDeg = 25f, expectedPitchDeg = 0f),
            // ROTATION_180 (upside-down portrait): device +X == display -X -> -25° pitch.
            Case(Surface.ROTATION_180, expectedYawDeg = 0f, expectedPitchDeg = -25f),
            // ROTATION_270 (landscape CW): device +X == display -Y -> -25° yaw.
            Case(Surface.ROTATION_270, expectedYawDeg = -25f, expectedPitchDeg = 0f),
        )

        for (c in cases) {
            val manager = createManager(c.rotation)
            var lastPose: Quat? = null
            manager.onHeadPose = { lastPose = it }
            manager.startTracking()

            // First sample establishes baseline.
            manager.handleRawQuaternion(Quat.IDENTITY)
            assertEquals(0f, manager.status.value.headYawDeg, 1e-3f)
            assertEquals(0f, manager.status.value.headPitchDeg, 1e-3f)

            // Second sample applies device-local +25° around +X.
            manager.handleRawQuaternion(devXRot)
            val status = manager.status.value
            assertTrue("trackingActive should be true", status.trackingActive)
            assertEquals("rotation=${c.rotation} headYawDeg", c.expectedYawDeg, status.headYawDeg, 1e-2f)
            assertEquals("rotation=${c.rotation} headPitchDeg", c.expectedPitchDeg, status.headPitchDeg, 1e-2f)

            // Verify emitted camera-local quaternion matches HUD yaw/pitch.
            val pose = lastPose
            assertNotNull("onHeadPose must emit camera-local quaternion", pose)
            val (poseYaw, posePitch) = OpenXrSessionManager.extractHeadYawPitchDeg(pose!!)
            assertEquals("rotation=${c.rotation} poseYaw", c.expectedYawDeg, poseYaw, 1e-2f)
            assertEquals("rotation=${c.rotation} posePitch", c.expectedPitchDeg, posePitch, 1e-2f)
        }
    }

    @Test
    fun recenterZeroesCurrentPoseAndSetsNewBaseline() {
        val manager = createManager(Surface.ROTATION_90)
        var lastPose: Quat? = null
        manager.onHeadPose = { lastPose = it }
        manager.startTracking()

        // Establish baseline at identity, then rotate +30° around device +X (== +30° yaw in ROTATION_90).
        manager.handleRawQuaternion(Quat.IDENTITY)
        val turned = Quat.fromAxisAngle(Vec3(1f, 0f, 0f), degToRad(30f))
        manager.handleRawQuaternion(turned)
        assertEquals(30f, manager.status.value.headYawDeg, 1e-2f)

        // Recenter immediately zeroes emitted pose and HUD telemetry.
        manager.recenter()
        assertEquals(Quat.IDENTITY, lastPose)
        assertEquals(0f, manager.status.value.headYawDeg, 1e-4f)
        assertEquals(0f, manager.status.value.headPitchDeg, 1e-4f)

        // Feeding the same `turned` quaternion again remains zeroed.
        manager.handleRawQuaternion(turned)
        assertEquals(0f, manager.status.value.headYawDeg, 1e-2f)
        assertEquals(0f, manager.status.value.headPitchDeg, 1e-2f)

        // Rotating an additional +15° around device +X produces +15° yaw relative to the new baseline.
        val turnedFurther = (turned * Quat.fromAxisAngle(Vec3(1f, 0f, 0f), degToRad(15f))).normalized()
        manager.handleRawQuaternion(turnedFurther)
        assertEquals(15f, manager.status.value.headYawDeg, 1e-2f)
        assertEquals(0f, manager.status.value.headPitchDeg, 1e-2f)
    }

    @Test
    fun bothRenderersUseStereoFrustumCullerAndHeadTrackedForwardInStereoPreview() {
        val glesSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val filamentSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")

        assertTrue(
            "GlesWorldRenderer must build frustumCuller with FrustumCuller.fromStereoEyes",
            glesSrc.contains("FrustumCuller.fromStereoEyes("),
        )
        assertTrue(
            "WorldRenderer must build frustumCuller with FrustumCuller.fromStereoEyes",
            filamentSrc.contains("FrustumCuller.fromStereoEyes("),
        )
        assertTrue(
            "GlesWorldRenderer must pass head-tracked stereo pose into BackgroundFramePrepWorker.cameraForwardFromPose",
            glesSrc.contains("lastStereoEyes?.first ?: lastCameraPose") &&
                glesSrc.contains("BackgroundFramePrepWorker.cameraForwardFromPose(cullingPose)"),
        )
        assertTrue(
            "WorldRenderer must pass head-tracked stereo pose into BackgroundFramePrepWorker.cameraForwardFromPose",
            filamentSrc.contains("lastStereoEyes?.first ?: lastCameraPose") &&
                filamentSrc.contains("BackgroundFramePrepWorker.cameraForwardFromPose(cullingPose)"),
        )
    }

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(File(relativePath), File("app", relativePath))
        return candidates.first { it.isFile }.readText()
    }
}
