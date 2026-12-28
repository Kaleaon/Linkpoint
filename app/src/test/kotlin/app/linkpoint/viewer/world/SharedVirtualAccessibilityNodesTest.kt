package app.linkpoint.viewer.world

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.GlesSceneDiagnostics
import app.linkpoint.viewer.world.shared.SharedSceneDiagnostics
import app.linkpoint.viewer.world.shared.VirtualAccessibilityTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.math.tan

class SharedVirtualAccessibilityNodesTest {

    private val stubHttp = object : Http {
        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(501, ByteArray(0))

        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(501, ByteArray(0))
    }

    private fun withSession(block: (ViewerSession) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val session = ViewerSession(stubHttp, scope)
        try {
            block(session)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `filament preselected path and gles projection produce identical virtual nodes and labels`() = withSession { session ->
        val selfAvatar = SimObject(
            localId = 1L,
            fullId = UUID.randomUUID(),
            pcode = PCode.AVATAR,
            position = Vec3(0f, 0f, 0f),
            scale = Vec3(0.5f, 0.5f, 1.8f),
        )
        val otherAvatar = SimObject(
            localId = 2L,
            fullId = UUID.randomUUID(),
            pcode = PCode.AVATAR,
            position = Vec3(6f, 0.5f, 0f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.5f, 0.5f, 1.8f),
            text = "Alice",
        )
        val scriptedPrim = SimObject(
            localId = 3L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(10f, -1f, 0f),
            rotation = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (PI / 4.0).toFloat()),
            scale = Vec3(1.2f, 0.8f, 1.5f),
            text = "Teleport Pad\nClick to go",
            updateFlags = SharedSceneDiagnostics.FLAG_OBJECT_INTERACTIVE,
        )
        val namedStaticPrim = SimObject(
            localId = 4L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(15f, 1.5f, 0f),
            rotation = Quat.IDENTITY,
            scale = Vec3(1f, 1f, 1f),
            text = "Welcome Sign",
        )
        val unnamedFallbackPrim = SimObject(
            localId = 5L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(8f, 0f, 0.5f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.5f, 0.5f, 0.5f),
        )
        val childPrim = SimObject(
            localId = 6L,
            fullId = UUID.randomUUID(),
            parentId = 3L,
            pcode = PCode.PRIM,
            position = Vec3(0.2f, 0f, 0f),
            scale = Vec3(0.3f, 0.3f, 0.3f),
            text = "Child Button",
        )
        val attachmentPrim = SimObject(
            localId = 7L,
            fullId = UUID.randomUUID(),
            parentId = 2L,
            pcode = PCode.PRIM,
            attachmentPoint = 1, // Chest
            position = Vec3(0f, 0f, 0f),
            scale = Vec3(0.2f, 0.2f, 0.2f),
            text = "Attached Badge",
        )
        val farPrim = SimObject(
            localId = 8L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(70f, 0f, 0f),
            scale = Vec3(2f, 2f, 2f),
            text = "Far Tower",
        )
        val behindCameraPrim = SimObject(
            localId = 9L,
            fullId = UUID.randomUUID(),
            pcode = PCode.PRIM,
            position = Vec3(-5f, 0f, 0f),
            scale = Vec3(1f, 1f, 1f),
            text = "Behind Camera",
        )

        listOf(
            selfAvatar,
            otherAvatar,
            scriptedPrim,
            namedStaticPrim,
            unnamedFallbackPrim,
            childPrim,
            attachmentPrim,
            farPrim,
            behindCameraPrim,
        ).forEach(session.scene::putForTest)

        val pose = CameraPose(
            eye = Vec3(0f, 0f, 0f),
            center = Vec3(1f, 0f, 0f),
            up = Vec3(0f, 0f, 1f),
        )
        val fov = 60f
        val width = 1080
        val height = 1920

        // Simulate WorldRenderer's preselected targets (sorted by distance, prioritized then fallback).
        val visibleRootObjects = listOf(otherAvatar, unnamedFallbackPrim, scriptedPrim, namedStaticPrim)
        val prioritized = ArrayList<VirtualAccessibilityTarget>()
        val fallback = ArrayList<VirtualAccessibilityTarget>()
        for (o in visibleRootObjects) {
            val wt = session.scene.worldTransform(o)!!
            val d = (wt.first - pose.eye).length()
            val (target, isPrioritized) = SharedSceneDiagnostics.resolveVirtualAccessibilityTarget(
                session = session,
                obj = o,
                worldPos = wt.first,
                worldRot = wt.second,
                distMeters = d,
            )
            if (isPrioritized) prioritized += target else fallback += target
        }
        prioritized.addAll(fallback)

        val filamentNodes = SharedSceneDiagnostics.buildVirtualAccessibilityNodes(
            session = session,
            pose = pose,
            fovDegrees = fov,
            nearPlane = 0.1f,
            farPlane = 1100f,
            selfLocalId = selfAvatar.localId,
            width = width,
            height = height,
            maxNodes = SharedSceneDiagnostics.DEFAULT_MAX_VIRTUAL_SCENE_NODES,
            viewportOffsetX = 0,
            viewportWidth = width,
            maxDistanceMeters = SharedSceneDiagnostics.DEFAULT_MAX_A11Y_SCENE_DISTANCE,
            preselectedTargets = prioritized,
        )

        val glesNodes = GlesSceneDiagnostics.projectVirtualWorldNodes(
            session = session,
            pose = pose,
            fovDegrees = fov,
            selfLocalId = selfAvatar.localId,
            width = width,
            height = height,
            viewportOffsetX = 0,
            viewportWidth = width,
        )

        assertEquals("Filament and GLES must return identical node counts", filamentNodes.size, glesNodes.size)
        assertEquals(4, glesNodes.size)
        assertEquals(listOf(2L, 3L, 4L, 5L), glesNodes.map { it.localId })

        for (i in filamentNodes.indices) {
            val f = filamentNodes[i]
            val g = glesNodes[i]
            assertEquals("virtualId mismatch at index $i", f.virtualId, g.virtualId)
            assertEquals("localId mismatch at index $i", f.localId, g.localId)
            assertEquals("label mismatch at index $i", f.label, g.label)
            assertEquals("roleDescription mismatch at index $i", f.roleDescription, g.roleDescription)
            assertEquals("isHudPrim mismatch at index $i", f.isHudPrim, g.isHudPrim)
            assertEquals("centerXPx mismatch at index $i", f.centerXPx, g.centerXPx, 1e-4f)
            assertEquals("centerYPx mismatch at index $i", f.centerYPx, g.centerYPx, 1e-4f)
            assertEquals("hitPriority mismatch at index $i", f.hitPriority, g.hitPriority, 1e-4f)
        }

        // Verify role descriptions and labels match WCAG 4.1.2 conventions.
        assertEquals("Resident", glesNodes[0].roleDescription)
        assertTrue(glesNodes[0].label.startsWith("Alice, Resident, "))
        assertEquals("Interactive object", glesNodes[1].roleDescription)
        assertTrue(glesNodes[1].label.startsWith("Teleport Pad, Interactive object, "))
        assertEquals("Object", glesNodes[2].roleDescription)
        assertTrue(glesNodes[2].label.startsWith("Welcome Sign, Object, "))
        assertEquals("Object", glesNodes[3].roleDescription)
        assertTrue(glesNodes[3].label.startsWith("Object #5, Object, "))
        assertFalse(glesNodes.any { it.isHudPrim })
    }

    @Test
    fun `projectTargetBounds enforces 48px minimum touch target and stereo sub-viewport clamping`() {
        val eye = Vec3(0f, 0f, 0f)
        val fwd = Vec3(1f, 0f, 0f)
        val up = Vec3(0f, 0f, 1f)
        val right = fwd.cross(up).normalized(1e-6f, Vec3(0f, -1f, 0f))
        val camUp = right.cross(fwd).normalized(1e-6f, Vec3(0f, 0f, 1f))
        val tanHalfFov = tan(Math.toRadians(30.0)).toFloat()

        // 1. Small distant prim must be expanded to at least 48x48 px.
        val tinyDistantPrim = SimObject(
            localId = 10L,
            pcode = PCode.PRIM,
            position = Vec3(40f, 0f, 0f),
            scale = Vec3(0.2f, 0.2f, 0.2f),
        )
        val monoWidth = 1080
        val height = 1920
        val monoAspect = monoWidth.toFloat() / height
        val tinyBounds = SharedSceneDiagnostics.projectTargetBounds(
            obj = tinyDistantPrim,
            worldPos = tinyDistantPrim.position,
            worldRot = Quat.IDENTITY,
            eye = eye,
            fwd = fwd,
            right = right,
            camUp = camUp,
            tanHalfFov = tanHalfFov,
            safeAspect = monoAspect,
            nearPlane = 0.1f,
            farPlane = 1000f,
            minBoundX = 0,
            maxBoundX = monoWidth,
            height = height,
            minTargetPx = SharedSceneDiagnostics.MIN_VIRTUAL_TOUCH_TARGET_PX,
        )
        assertNotNull(tinyBounds)
        assertEquals(48, tinyBounds!!.width)
        assertEquals(48, tinyBounds.height)
        assertEquals(540f, tinyBounds.centerXPx, 1e-2f)
        assertEquals(960f, tinyBounds.centerYPx, 1e-2f)

        // 2. Large nearby rotated OBB must project wider than 48 px and reflect rotation.
        val wideBox = SimObject(
            localId = 11L,
            pcode = PCode.PRIM,
            position = Vec3(5f, 0f, 0f),
            scale = Vec3(0.4f, 4.0f, 1.0f),
        )
        val unrotatedBounds = SharedSceneDiagnostics.projectTargetBounds(
            obj = wideBox,
            worldPos = wideBox.position,
            worldRot = Quat.IDENTITY,
            eye = eye,
            fwd = fwd,
            right = right,
            camUp = camUp,
            tanHalfFov = tanHalfFov,
            safeAspect = monoAspect,
            nearPlane = 0.1f,
            farPlane = 1000f,
            minBoundX = 0,
            maxBoundX = monoWidth,
            height = height,
            minTargetPx = SharedSceneDiagnostics.MIN_VIRTUAL_TOUCH_TARGET_PX,
        )!!
        val rotated90Z = SharedSceneDiagnostics.projectTargetBounds(
            obj = wideBox,
            worldPos = wideBox.position,
            worldRot = Quat.fromAxisAngle(Vec3(0f, 0f, 1f), (PI / 2.0).toFloat()),
            eye = eye,
            fwd = fwd,
            right = right,
            camUp = camUp,
            tanHalfFov = tanHalfFov,
            safeAspect = monoAspect,
            nearPlane = 0.1f,
            farPlane = 1000f,
            minBoundX = 0,
            maxBoundX = monoWidth,
            height = height,
            minTargetPx = SharedSceneDiagnostics.MIN_VIRTUAL_TOUCH_TARGET_PX,
        )!!
        assertTrue(
            "Unrotated wide box along Y (${unrotatedBounds.width}px) must project wider horizontally than when rotated 90 deg along X (${rotated90Z.width}px)",
            unrotatedBounds.width > rotated90Z.width && unrotatedBounds.width > 48,
        )

        // 3. Stereo right-eye sub-viewport [540, 1080] clamps bounds and center strictly inside right half.
        val stereoVpWidth = 540
        val stereoAspect = (stereoVpWidth.toFloat() / height).coerceAtLeast(0.2f)
        val rightEyeBounds = SharedSceneDiagnostics.projectTargetBounds(
            obj = tinyDistantPrim,
            worldPos = tinyDistantPrim.position,
            worldRot = Quat.IDENTITY,
            eye = eye,
            fwd = fwd,
            right = right,
            camUp = camUp,
            tanHalfFov = tanHalfFov,
            safeAspect = stereoAspect,
            nearPlane = 0.1f,
            farPlane = 1000f,
            minBoundX = 540,
            maxBoundX = 1080,
            height = height,
            minTargetPx = SharedSceneDiagnostics.MIN_VIRTUAL_TOUCH_TARGET_PX,
        )
        assertNotNull(rightEyeBounds)
        assertTrue("Right-eye left bound must be >= 540", rightEyeBounds!!.left >= 540)
        assertTrue("Right-eye right bound must be <= 1080", rightEyeBounds.right <= 1080)
        assertEquals(48, rightEyeBounds.width)
        assertEquals(48, rightEyeBounds.height)
        assertEquals(810f, rightEyeBounds.centerXPx, 1e-2f)

        // 4. Object behind near plane or beyond far plane returns null.
        val behindBounds = SharedSceneDiagnostics.projectTargetBounds(
            obj = tinyDistantPrim,
            worldPos = Vec3(-2f, 0f, 0f),
            worldRot = Quat.IDENTITY,
            eye = eye,
            fwd = fwd,
            right = right,
            camUp = camUp,
            tanHalfFov = tanHalfFov,
            safeAspect = monoAspect,
            nearPlane = 0.1f,
            farPlane = 1000f,
            minBoundX = 0,
            maxBoundX = monoWidth,
            height = height,
            minTargetPx = SharedSceneDiagnostics.MIN_VIRTUAL_TOUCH_TARGET_PX,
        )
        assertNull(behindBounds)
    }

    @Test
    fun `stereo viewportOffsetX shifts projected centers identically for both backends`() = withSession { session ->
        val prim = SimObject(
            localId = 42L,
            pcode = PCode.PRIM,
            position = Vec3(10f, 0f, 0f),
            scale = Vec3(0.5f, 0.5f, 0.5f),
            text = "Stereo Target",
            updateFlags = 0x00000080L, // FLAG_HANDLE_TOUCH
        )
        session.scene.putForTest(prim)
        val pose = CameraPose(eye = Vec3.ZERO, center = Vec3(1f, 0f, 0f))

        val leftEyeNodes = GlesSceneDiagnostics.projectVirtualWorldNodes(
            session = session,
            pose = pose,
            fovDegrees = 60f,
            selfLocalId = null,
            width = 1080,
            height = 1920,
            viewportOffsetX = 0,
            viewportWidth = 540,
        )
        val rightEyeNodes = GlesSceneDiagnostics.projectVirtualWorldNodes(
            session = session,
            pose = pose,
            fovDegrees = 60f,
            selfLocalId = null,
            width = 1080,
            height = 1920,
            viewportOffsetX = 540,
            viewportWidth = 540,
        )

        assertEquals(1, leftEyeNodes.size)
        assertEquals(1, rightEyeNodes.size)
        assertEquals("Interactive object", leftEyeNodes[0].roleDescription)
        assertEquals(270f, leftEyeNodes[0].centerXPx, 1e-2f)
        assertEquals(810f, rightEyeNodes[0].centerXPx, 1e-2f)
        assertEquals(leftEyeNodes[0].label, rightEyeNodes[0].label)
        assertEquals(sqrt(100f), -leftEyeNodes[0].hitPriority, 1e-4f)
    }

    @Test
    fun `resolveVirtualAccessibilityTarget formats distance and TalkBack templates per locale`() = withSession { session ->
        val avatar = SimObject(
            localId = 101L,
            pcode = PCode.AVATAR,
            position = Vec3(4.5f, 0f, 0f),
        )
        val prim = SimObject(
            localId = 102L,
            pcode = PCode.PRIM,
            position = Vec3(12.5f, 0f, 0f),
            updateFlags = 0x00000080L,
        )

        val enAvatar = SharedSceneDiagnostics.resolveVirtualAccessibilityTarget(
            session = session,
            obj = avatar,
            worldPos = avatar.position,
            worldRot = Quat.IDENTITY,
            distMeters = 4.5f,
            strings = app.linkpoint.viewer.world.shared.VirtualAccessibilityStrings.DEFAULT,
            locale = java.util.Locale.US,
        ).first
        assertEquals("Resident", enAvatar.roleDescription)
        assertEquals("Resident #101, Resident, 4.5 meters", enAvatar.label)

        val deStrings = app.linkpoint.viewer.world.shared.VirtualAccessibilityStrings(
            residentRole = "Bewohner",
            interactiveObjectRole = "Interaktives Objekt",
            objectRole = "Objekt",
            residentFallbackTemplate = "Bewohner #%1\$d",
            objectFallbackTemplate = "Objekt #%1\$d",
            targetLabelTemplate = "%1\$s, %2\$s, %3\$s",
            distanceMetersTemplate = "%1\$s Meter",
        )
        val dePrim = SharedSceneDiagnostics.resolveVirtualAccessibilityTarget(
            session = session,
            obj = prim,
            worldPos = prim.position,
            worldRot = Quat.IDENTITY,
            distMeters = 12.5f,
            strings = deStrings,
            locale = java.util.Locale.GERMANY,
        ).first
        assertEquals("Interaktives Objekt", dePrim.roleDescription)
        assertEquals("Objekt #102, Interaktives Objekt, 12,5 Meter", dePrim.label)

        val arStrings = app.linkpoint.viewer.world.shared.VirtualAccessibilityStrings(
            residentRole = "مقيم",
            interactiveObjectRole = "كائن تفاعلي",
            objectRole = "كائن",
            residentFallbackTemplate = "مقيم #%1\$d",
            objectFallbackTemplate = "كائن #%1\$d",
            targetLabelTemplate = "%1\$s، %2\$s، %3\$s",
            distanceMetersTemplate = "%1\$s متر",
        )
        val arLocale = java.util.Locale.forLanguageTag("ar-EG")
        val arAvatar = SharedSceneDiagnostics.resolveVirtualAccessibilityTarget(
            session = session,
            obj = avatar,
            worldPos = avatar.position,
            worldRot = Quat.IDENTITY,
            distMeters = 4.5f,
            strings = arStrings,
            locale = arLocale,
        ).first
        assertEquals("مقيم", arAvatar.roleDescription)
        assertTrue(arAvatar.label.contains("مقيم"))
        assertTrue(arAvatar.label.contains("متر"))
    }
}
