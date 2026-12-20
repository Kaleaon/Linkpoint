package app.linkpoint.viewer.world

import androidx.compose.ui.graphics.Color
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.core.scene.WaterPrim
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.ui.HOVER_TEXT_COLOR_CACHE_MAX_ENTRIES
import app.linkpoint.viewer.ui.HOVER_TEXT_PILL_ALPHA
import app.linkpoint.viewer.ui.HoverTextColorCache
import app.linkpoint.viewer.ui.PROJECTED_LABEL_TEXT_CACHE_SIZE
import app.linkpoint.viewer.ui.resolveHoverTextColor
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
import app.linkpoint.viewer.world.shared.ProjectedWorldLabelKind
import app.linkpoint.viewer.world.shared.SharedHudPassCoordinator
import app.linkpoint.viewer.world.shared.SharedProjectedWorldLabelCoordinator
import app.linkpoint.viewer.world.shared.WorldLabelProjector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.UUID

class ProjectedWorldLabelsTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun `projectWorldPoint projects center, right, up, and rejects behind camera`() {
        val pose = CameraPose(
            eye = Vec3(0f, 0f, 2f),
            center = Vec3(10f, 0f, 2f),
            up = Vec3(0f, 0f, 1f),
        )

        val center = WorldLabelProjector.projectWorldPoint(
            worldPoint = Vec3(10f, 0f, 2f),
            pose = pose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            width = 1000,
            height = 2000,
        )
        assertNotNull(center)
        assertEquals(500f, center!!.x, 0.5f)
        assertEquals(1000f, center.y, 0.5f)

        val rightAndUp = WorldLabelProjector.projectWorldPoint(
            worldPoint = Vec3(10f, -2f, 4f),
            pose = pose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            width = 1000,
            height = 2000,
        )
        assertNotNull(rightAndUp)
        assertTrue("Point to the right should have x > center", rightAndUp!!.x > 500f)
        assertTrue("Point above eye should have y < center", rightAndUp.y < 1000f)

        val behind = WorldLabelProjector.projectWorldPoint(
            worldPoint = Vec3(-5f, 0f, 2f),
            pose = pose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            width = 1000,
            height = 2000,
        )
        assertNull(behind)
    }

    @Test
    fun `projectLabels filters blank, zero-alpha, water markers, HUD attachments, local avatar, and blacklisted items`() {
        val store = SceneStore()
        val selfId = UUID(1L, 1L)
        val friendId = UUID(1L, 2L)
        val blockedAvId = UUID(1L, 3L)
        val vendorId = UUID(2L, 10L)
        val blockedObjId = UUID(2L, 11L)

        // Local avatar (must be excluded)
        store.putForTest(
            SimObject(
                localId = 1L,
                fullId = selfId,
                pcode = PCode.AVATAR,
                position = Vec3(8f, 0f, 2f),
                scale = Vec3(0.5f, 0.5f, 1.8f),
            ),
        )
        // Nearby friend avatar (must be included with resolved name & distance)
        store.putForTest(
            SimObject(
                localId = 2L,
                fullId = friendId,
                pcode = PCode.AVATAR,
                position = Vec3(10f, 0f, 2f),
                scale = Vec3(0.5f, 0.5f, 1.8f),
            ),
        )
        // Derendered avatar (must be excluded)
        store.putForTest(
            SimObject(
                localId = 3L,
                fullId = blockedAvId,
                pcode = PCode.AVATAR,
                position = Vec3(11f, 0f, 2f),
                scale = Vec3(0.5f, 0.5f, 1.8f),
            ),
        )
        // Visible multi-line colored vendor hover text
        val goldArgb = 0xFFFFC640.toInt()
        store.putForTest(
            SimObject(
                localId = 10L,
                fullId = vendorId,
                pcode = PCode.PRIM,
                position = Vec3(12f, -1f, 2f),
                scale = Vec3(1f, 1f, 1f),
                text = "Cyber Jacket · L\$250\nTap to buy",
                textColor = goldArgb,
            ),
        )
        // Zero-alpha hover text (must be excluded)
        store.putForTest(
            SimObject(
                localId = 11L,
                fullId = UUID(2L, 12L),
                pcode = PCode.PRIM,
                position = Vec3(12f, 1f, 2f),
                text = "Zero alpha",
                textColor = 0x00FFFFFF,
            ),
        )
        // Water-prim U+2800 marker (must be excluded)
        store.putForTest(
            SimObject(
                localId = 12L,
                fullId = UUID(2L, 13L),
                pcode = PCode.PRIM,
                position = Vec3(13f, 0f, 2f),
                text = WaterPrim.MARKER.toString(),
                textColor = SimObject.DEFAULT_TEXT_COLOR,
            ),
        )
        // Blank hover text (must be excluded)
        store.putForTest(
            SimObject(
                localId = 13L,
                fullId = UUID(2L, 14L),
                pcode = PCode.PRIM,
                position = Vec3(13f, 1f, 2f),
                text = "   ",
                textColor = SimObject.DEFAULT_TEXT_COLOR,
            ),
        )
        // Worn body attachment with hover text (must be projected via owner avatar bone transform)
        store.putForTest(
            SimObject(
                localId = 14L,
                fullId = UUID(2L, 15L),
                parentId = 2L,
                attachmentPoint = 2,
                pcode = PCode.PRIM,
                position = Vec3(0f, 0f, 0.2f),
                text = "Worn title",
                textColor = SimObject.DEFAULT_TEXT_COLOR,
            ),
        )
        // Worn HUD attachment with hover text (must be excluded from world projection; handled by HUD pass)
        store.putForTest(
            SimObject(
                localId = 16L,
                fullId = UUID(2L, 17L),
                parentId = 1L,
                attachmentPoint = AttachmentPoint.HUD_CENTER,
                pcode = PCode.PRIM,
                position = Vec3.ZERO,
                text = "HUD status",
                textColor = SimObject.DEFAULT_TEXT_COLOR,
            ),
        )
        // Derendered object with hover text (must be excluded)
        store.putForTest(
            SimObject(
                localId = 15L,
                fullId = blockedObjId,
                pcode = PCode.PRIM,
                position = Vec3(14f, 0f, 2f),
                text = "Blacklisted vendor",
                textColor = SimObject.DEFAULT_TEXT_COLOR,
            ),
        )

        val pose = CameraPose(eye = Vec3(0f, 0f, 2.5f), center = Vec3(10f, 0f, 2.5f), up = Vec3(0f, 0f, 1f))
        val names = mapOf(friendId to "Aria Vance", selfId to "Local Resident")

        val labels = WorldLabelProjector.projectLabels(
            scene = store,
            selfAvatarId = selfId,
            knownNameProvider = names::get,
            pose = pose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = 1L,
            width = 1080,
            height = 2400,
            showHoverText = true,
            showAvatarNameplates = true,
            allowAvatarNames = true,
            derenderedIds = setOf(blockedAvId, blockedObjId),
        )

        assertEquals(3, labels.size)
        val byId = labels.associateBy { it.localId }
        val nameplate = byId.getValue(2L)
        assertEquals(ProjectedWorldLabelKind.AVATAR_NAMEPLATE, nameplate.kind)
        assertEquals("Aria Vance", nameplate.text)
        assertEquals(WorldLabelProjector.formatDistanceMeters(10f), nameplate.secondaryText)

        val wornTitle = byId.getValue(14L)
        assertEquals(ProjectedWorldLabelKind.HOVER_TEXT, wornTitle.kind)
        assertEquals("Worn title", wornTitle.text)

        val hover = byId.getValue(10L)
        assertEquals(ProjectedWorldLabelKind.HOVER_TEXT, hover.kind)
        assertEquals("Cyber Jacket · L\$250\nTap to buy", hover.text)
        assertEquals(goldArgb, hover.textColorArgb)
        assertFalse("HUD attachment must be excluded from world label projection", byId.containsKey(16L))

        // When RLVa disables names (allowAvatarNames = false), avatar nameplates disappear immediately while hover text remains.
        val rlvaRestricted = WorldLabelProjector.projectLabels(
            scene = store,
            selfAvatarId = selfId,
            knownNameProvider = names::get,
            pose = pose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = 1L,
            width = 1080,
            height = 2400,
            showHoverText = true,
            showAvatarNameplates = true,
            allowAvatarNames = false,
            derenderedIds = setOf(blockedAvId, blockedObjId),
        )
        assertEquals(listOf(14L, 10L), rlvaRestricted.map { it.localId })
    }

    @Test
    fun `projectLabels enforces 40m distance cutoff and 32 closest label cap`() {
        val store = SceneStore()
        for (i in 1..45) {
            store.putForTest(
                SimObject(
                    localId = i.toLong(),
                    fullId = UUID(9L, i.toLong()),
                    pcode = PCode.PRIM,
                    position = Vec3(3f + i * 0.6f, 0f, 2f),
                    text = "Vendor #$i",
                    textColor = SimObject.DEFAULT_TEXT_COLOR,
                ),
            )
        }
        // Beyond 40m cutoff
        store.putForTest(
            SimObject(
                localId = 999L,
                fullId = UUID(9L, 999L),
                pcode = PCode.PRIM,
                position = Vec3(45f, 0f, 2f),
                text = "Too Far",
                textColor = SimObject.DEFAULT_TEXT_COLOR,
            ),
        )

        val pose = CameraPose(eye = Vec3(0f, 0f, 2f), center = Vec3(10f, 0f, 2f), up = Vec3(0f, 0f, 1f))
        val labels = WorldLabelProjector.projectLabels(
            scene = store,
            selfAvatarId = null,
            knownNameProvider = { null },
            pose = pose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = null,
            width = 1080,
            height = 2400,
            showHoverText = true,
            showAvatarNameplates = true,
            allowAvatarNames = true,
        )

        assertEquals(WorldLabelProjector.MAX_VISIBLE_LABELS, labels.size)
        assertEquals(1L, labels.first().localId)
        assertEquals(32L, labels.last().localId)
        assertFalse(labels.any { it.localId == 999L })
    }

    @Test
    fun `labelsChanged suppresses sub-pixel jitter and detects text or color updates`() {
        val base = listOf(
            ProjectedWorldLabel(
                localId = 10L,
                kind = ProjectedWorldLabelKind.HOVER_TEXT,
                text = "Tip Jar",
                textColorArgb = 0xFF2FD9F4.toInt(),
                screenX = 500f,
                screenY = 800f,
                distanceMeters = 5f,
            ),
        )
        val jitter = listOf(base[0].copy(screenX = 500.2f, screenY = 799.8f))
        assertFalse(WorldLabelProjector.labelsChanged(base, jitter))

        val moved = listOf(base[0].copy(screenX = 502.0f))
        assertTrue(WorldLabelProjector.labelsChanged(base, moved))

        val recolored = listOf(base[0].copy(textColorArgb = 0xFFFFC640.toInt()))
        assertTrue(WorldLabelProjector.labelsChanged(base, recolored))
    }

    @Test
    fun `dual-backend parity, overlay layering, RLVa enforcement, and QuickPrefs toggles are wired`() {
        val engine = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderEngine.kt")
        val filament = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val gles = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val coordinator = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/shared/SharedProjectedWorldLabelCoordinator.kt")
        val screen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val quickPrefs = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/QuickPrefsDrawer.kt")
        val prefs = readAppSource("src/main/kotlin/app/linkpoint/viewer/data/Prefs.kt")
        val host = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")

        assertTrue(engine.contains("val projectedWorldLabels: StateFlow<List<ProjectedWorldLabel>>"))
        assertTrue(filament.contains("SharedProjectedWorldLabelCoordinator"))
        assertTrue(gles.contains("SharedProjectedWorldLabelCoordinator"))
        assertTrue(coordinator.contains("WorldLabelProjector.projectLabels("))

        // Overlay must be layered above WorldSurfaceView and beneath RLVa vision-sphere and WorldCenterReticle.
        val surfaceIdx = screen.indexOf("world_surface_view")
        val overlayIdx = screen.indexOf("ProjectedWorldLabelOverlay(")
        val rlvaSphereIdx = screen.indexOf("rlva_vision_sphere_overlay")
        val reticleIdx = screen.indexOf("WorldCenterReticle(")
        assertTrue("ProjectedWorldLabelOverlay must follow WorldSurfaceView", surfaceIdx in 0 until overlayIdx)
        assertTrue("ProjectedWorldLabelOverlay must precede RLVa vision sphere", overlayIdx < rlvaSphereIdx)
        assertTrue("ProjectedWorldLabelOverlay must precede WorldCenterReticle", overlayIdx < reticleIdx)
        assertTrue("WorldScreen must gate avatar names with RLVa canShowNames()", screen.contains("host.session.rlva.canShowNames()"))
        assertTrue("WorldScreen must hide overlay in Zen Mode and 360 capture", screen.contains("!zenMode && !capturing360"))

        // Quick-Prefs persisted toggles using ThemedSwitchRow and string resources.
        assertTrue(prefs.contains("var showHoverText: Boolean"))
        assertTrue(prefs.contains("var showAvatarNameplates: Boolean"))
        assertTrue(host.contains("fun setShowHoverText("))
        assertTrue(host.contains("fun setShowAvatarNameplates("))
        assertTrue(quickPrefs.contains("R.string.world_quick_prefs_hover_text"))
        assertTrue(quickPrefs.contains("R.string.world_quick_prefs_avatar_nameplates"))
        assertTrue(quickPrefs.contains("quick_prefs_hover_text"))
        assertTrue(quickPrefs.contains("quick_prefs_avatar_nameplates"))
    }

    @Test
    fun `coordinator throttles updates within MIN_UPDATE_INTERVAL_NANOS and projects after interval`() {
        val store = SceneStore()
        store.putForTest(
            SimObject(
                localId = 10L,
                fullId = UUID(3L, 10L),
                pcode = PCode.PRIM,
                position = Vec3(10f, 0f, 2f),
                text = "First Sign",
                textColor = SimObject.DEFAULT_TEXT_COLOR,
            ),
        )
        val pose = CameraPose(eye = Vec3(0f, 0f, 2f), center = Vec3(10f, 0f, 2f), up = Vec3(0f, 0f, 1f))
        val coordinator = SharedProjectedWorldLabelCoordinator()
        val t0 = 1_000_000_000L

        coordinator.update(
            scene = store,
            selfAvatarId = null,
            knownNameProvider = { null },
            pose = pose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = null,
            viewportWidth = 1000,
            viewportHeight = 2000,
            nowNanos = t0,
            destroyed = false,
            cubemapPoseOverride = null,
            stereoPreviewEnabled = false,
            lastStereoEyes = null,
        )
        assertEquals(listOf("First Sign"), coordinator.projectedWorldLabels.value.map { it.text })

        // Add a second object and update within the throttle window: must be skipped.
        store.putForTest(
            SimObject(
                localId = 11L,
                fullId = UUID(3L, 11L),
                pcode = PCode.PRIM,
                position = Vec3(12f, 0f, 2f),
                text = "Second Sign",
                textColor = SimObject.DEFAULT_TEXT_COLOR,
            ),
        )
        coordinator.update(
            scene = store,
            selfAvatarId = null,
            knownNameProvider = { null },
            pose = pose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = null,
            viewportWidth = 1000,
            viewportHeight = 2000,
            nowNanos = t0 + WorldLabelProjector.MIN_UPDATE_INTERVAL_NANOS - 1L,
            destroyed = false,
            cubemapPoseOverride = null,
            stereoPreviewEnabled = false,
            lastStereoEyes = null,
        )
        assertEquals(listOf("First Sign"), coordinator.projectedWorldLabels.value.map { it.text })

        // Once the throttle interval elapses, the new label is projected.
        coordinator.update(
            scene = store,
            selfAvatarId = null,
            knownNameProvider = { null },
            pose = pose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = null,
            viewportWidth = 1000,
            viewportHeight = 2000,
            nowNanos = t0 + WorldLabelProjector.MIN_UPDATE_INTERVAL_NANOS,
            destroyed = false,
            cubemapPoseOverride = null,
            stereoPreviewEnabled = false,
            lastStereoEyes = null,
        )
        assertEquals(listOf("First Sign", "Second Sign"), coordinator.projectedWorldLabels.value.map { it.text })
    }

    @Test
    fun `coordinator prunes disabled label kinds immediately and resets throttle on flag toggle`() {
        val store = SceneStore()
        val friendId = UUID(4L, 2L)
        store.putForTest(
            SimObject(
                localId = 2L,
                fullId = friendId,
                pcode = PCode.AVATAR,
                position = Vec3(10f, 0f, 2f),
                scale = Vec3(0.5f, 0.5f, 1.8f),
            ),
        )
        store.putForTest(
            SimObject(
                localId = 10L,
                fullId = UUID(4L, 10L),
                pcode = PCode.PRIM,
                position = Vec3(12f, 0f, 2f),
                text = "Shop Info",
                textColor = SimObject.DEFAULT_TEXT_COLOR,
            ),
        )
        val pose = CameraPose(eye = Vec3(0f, 0f, 2.5f), center = Vec3(10f, 0f, 2.5f), up = Vec3(0f, 0f, 1f))
        val names = mapOf(friendId to "Nova Lin")
        val coordinator = SharedProjectedWorldLabelCoordinator()
        val t0 = 2_000_000_000L

        fun runUpdate(nowNanos: Long) {
            coordinator.update(
                scene = store,
                selfAvatarId = null,
                knownNameProvider = names::get,
                pose = pose,
                fovDegrees = 60f,
                nearPlane = 0.1f,
                farPlane = 128f,
                selfLocalId = null,
                viewportWidth = 1080,
                viewportHeight = 2400,
                nowNanos = nowNanos,
                destroyed = false,
                cubemapPoseOverride = null,
                stereoPreviewEnabled = false,
                lastStereoEyes = null,
            )
        }

        runUpdate(t0)
        assertEquals(
            listOf(ProjectedWorldLabelKind.AVATAR_NAMEPLATE, ProjectedWorldLabelKind.HOVER_TEXT),
            coordinator.projectedWorldLabels.value.map { it.kind },
        )

        // Disabling hover text prunes HOVER_TEXT immediately without waiting for the next frame.
        coordinator.showHoverTextLabels = false
        assertEquals(
            listOf(ProjectedWorldLabelKind.AVATAR_NAMEPLATE),
            coordinator.projectedWorldLabels.value.map { it.kind },
        )

        // Re-enabling resets the throttle timer so the very next update projects immediately.
        coordinator.showHoverTextLabels = true
        runUpdate(t0 + 1_000_000L)
        assertEquals(
            listOf(ProjectedWorldLabelKind.AVATAR_NAMEPLATE, ProjectedWorldLabelKind.HOVER_TEXT),
            coordinator.projectedWorldLabels.value.map { it.kind },
        )

        // Disabling avatar nameplates via Quick Prefs prunes AVATAR_NAMEPLATE immediately.
        coordinator.showAvatarNameplateLabels = false
        assertEquals(
            listOf(ProjectedWorldLabelKind.HOVER_TEXT),
            coordinator.projectedWorldLabels.value.map { it.kind },
        )

        coordinator.showAvatarNameplateLabels = true
        runUpdate(t0 + 2_000_000L)
        assertEquals(2, coordinator.projectedWorldLabels.value.size)

        // RLVa restriction (allowAvatarNameplateLabels = false) prunes AVATAR_NAMEPLATE immediately.
        coordinator.allowAvatarNameplateLabels = false
        assertEquals(
            listOf(ProjectedWorldLabelKind.HOVER_TEXT),
            coordinator.projectedWorldLabels.value.map { it.kind },
        )

        // Disabling hover text as well empties the list immediately.
        coordinator.showHoverTextLabels = false
        assertTrue(coordinator.projectedWorldLabels.value.isEmpty())
    }

    @Test
    fun `coordinator projects stereo mode using left eye pose and half viewport width`() {
        val store = SceneStore()
        // Object at (10, 0, 2) with scale.z = 1 -> hover anchor at (10, 0, 2.75)
        store.putForTest(
            SimObject(
                localId = 20L,
                fullId = UUID(5L, 20L),
                pcode = PCode.PRIM,
                position = Vec3(10f, 0f, 2f),
                scale = Vec3(1f, 1f, 1f),
                text = "Stereo Target",
                textColor = SimObject.DEFAULT_TEXT_COLOR,
            ),
        )
        val monoPose = CameraPose(eye = Vec3(0f, 5f, 2.75f), center = Vec3(10f, 5f, 2.75f), up = Vec3(0f, 0f, 1f))
        val leftEyePose = CameraPose(eye = Vec3(0f, 0f, 2.75f), center = Vec3(10f, 0f, 2.75f), up = Vec3(0f, 0f, 1f))
        val rightEyePose = CameraPose(eye = Vec3(0f, -2f, 2.75f), center = Vec3(10f, -2f, 2.75f), up = Vec3(0f, 0f, 1f))
        val coordinator = SharedProjectedWorldLabelCoordinator()

        coordinator.update(
            scene = store,
            selfAvatarId = null,
            knownNameProvider = { null },
            pose = monoPose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = null,
            viewportWidth = 1000,
            viewportHeight = 2000,
            nowNanos = 3_000_000_000L,
            destroyed = false,
            cubemapPoseOverride = null,
            stereoPreviewEnabled = true,
            lastStereoEyes = leftEyePose to rightEyePose,
        )

        val labels = coordinator.projectedWorldLabels.value
        assertEquals(1, labels.size)
        // Centered on the left eye half-viewport [0, 500] -> screenX ≈ 250f.
        assertEquals(250f, labels[0].screenX, 0.5f)
        assertEquals(1000f, labels[0].screenY, 0.5f)
    }

    @Test
    fun `coordinator clears labels on destroyed, cubemap capture, non-positive viewport, and reset`() {
        val store = SceneStore()
        store.putForTest(
            SimObject(
                localId = 30L,
                fullId = UUID(6L, 30L),
                pcode = PCode.PRIM,
                position = Vec3(10f, 0f, 2f),
                text = "Visible Sign",
                textColor = SimObject.DEFAULT_TEXT_COLOR,
            ),
        )
        val pose = CameraPose(eye = Vec3(0f, 0f, 2f), center = Vec3(10f, 0f, 2f), up = Vec3(0f, 0f, 1f))
        val coordinator = SharedProjectedWorldLabelCoordinator()
        var now = 4_000_000_000L

        fun runUpdate(
            destroyed: Boolean = false,
            cubemapPoseOverride: CameraPose? = null,
            viewportWidth: Int = 1000,
            viewportHeight: Int = 2000,
        ) {
            coordinator.update(
                scene = store,
                selfAvatarId = null,
                knownNameProvider = { null },
                pose = pose,
                fovDegrees = 60f,
                nearPlane = 0.1f,
                farPlane = 128f,
                selfLocalId = null,
                viewportWidth = viewportWidth,
                viewportHeight = viewportHeight,
                nowNanos = now,
                destroyed = destroyed,
                cubemapPoseOverride = cubemapPoseOverride,
                stereoPreviewEnabled = false,
                lastStereoEyes = null,
            )
        }

        // Initial projection
        runUpdate()
        assertEquals(1, coordinator.projectedWorldLabels.value.size)

        // destroyed = true clears labels immediately
        runUpdate(destroyed = true)
        assertTrue(coordinator.projectedWorldLabels.value.isEmpty())

        // Re-populate after throttle window
        now += WorldLabelProjector.MIN_UPDATE_INTERVAL_NANOS
        runUpdate()
        assertEquals(1, coordinator.projectedWorldLabels.value.size)

        // cubemapPoseOverride != null clears labels immediately
        runUpdate(cubemapPoseOverride = pose)
        assertTrue(coordinator.projectedWorldLabels.value.isEmpty())

        // Re-populate after throttle window
        now += WorldLabelProjector.MIN_UPDATE_INTERVAL_NANOS
        runUpdate()
        assertEquals(1, coordinator.projectedWorldLabels.value.size)

        // Non-positive viewport clears labels immediately
        runUpdate(viewportWidth = 0)
        assertTrue(coordinator.projectedWorldLabels.value.isEmpty())

        // Re-populate after throttle window, then verify reset() clears labels and throttle state
        now += WorldLabelProjector.MIN_UPDATE_INTERVAL_NANOS
        runUpdate()
        assertEquals(1, coordinator.projectedWorldLabels.value.size)

        coordinator.reset()
        assertTrue(coordinator.projectedWorldLabels.value.isEmpty())

        // Immediately after reset(), an update within MIN_UPDATE_INTERVAL_NANOS succeeds.
        now += 1_000_000L
        runUpdate()
        assertEquals(1, coordinator.projectedWorldLabels.value.size)
    }

    @Test
    fun `visible HUD prim hovertext projects with decoded RGBA color and hides when HUD hides or stereo preview enables`() {
        val store = SceneStore()
        val selfAv = SimObject(
            localId = 1L,
            fullId = UUID(1L, 1L),
            pcode = PCode.AVATAR,
            position = Vec3(0f, 0f, 2f),
        )
        val emeraldArgb = 0xFF2CE58B.toInt()
        val hudRoot = SimObject(
            localId = 500L,
            fullId = UUID(5L, 500L),
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = AttachmentPoint.HUD_CENTER,
            position = Vec3.ZERO,
            rotation = Quat.IDENTITY,
            scale = Vec3(0.05f, 0.3f, 0.15f),
            text = "HP: 100 / 100",
            textColor = emeraldArgb,
        )
        val bodyAttachment = SimObject(
            localId = 501L,
            fullId = UUID(5L, 501L),
            parentId = 1L,
            pcode = PCode.PRIM,
            attachmentPoint = 2, // Skull (non-HUD)
            position = Vec3(0f, 0f, 0.2f),
            text = "Body Attachment Title",
            textColor = SimObject.DEFAULT_TEXT_COLOR,
        )
        store.putForTest(selfAv)
        store.putForTest(hudRoot)
        store.putForTest(bodyAttachment)

        val hudPass = SharedHudPassCoordinator(
            scene = store,
            knownName = { null },
            touchObject = { _, _, _, _, _, _, _ -> },
            requestMesh = {},
            peekMesh = { _, _ -> null },
            hasMeshFailure = { false },
            requestSculpt = { false },
            peekSculpt = { null },
            hasSculptFailure = { false },
            lodFactorProvider = { 2f },
            geometrySignature = { 0 },
        )
        val labelCoordinator = SharedProjectedWorldLabelCoordinator()
        val pose = CameraPose(eye = Vec3(0f, 0f, 2f), center = Vec3(10f, 0f, 2f), up = Vec3(0f, 0f, 1f))
        var visibleHudIds = listOf(500L)
        var now = 1_000_000_000L

        fun tick(stereo: Boolean = false, hideSelfAttachments: Boolean = true) {
            now += WorldLabelProjector.MIN_UPDATE_INTERVAL_NANOS
            labelCoordinator.update(
                scene = store,
                selfAvatarId = selfAv.fullId,
                knownNameProvider = { null },
                pose = pose,
                fovDegrees = 60f,
                nearPlane = 0.1f,
                farPlane = 128f,
                selfLocalId = selfAv.localId,
                viewportWidth = 1000,
                viewportHeight = 1000,
                nowNanos = now,
                destroyed = false,
                cubemapPoseOverride = null,
                stereoPreviewEnabled = stereo,
                lastStereoEyes = null,
                hudHoverLabelsProvider = {
                    hudPass.projectedHoverLabels(visibleHudIds, { HudLayoutTransform() }, 1000, 1000)
                },
                hideSelfAttachments = hideSelfAttachments,
            )
        }

        // Visible HUD prim produces screen-space label with decoded RGBA color without duplicating HUD in world pass.
        tick(stereo = false)
        val labels = labelCoordinator.projectedWorldLabels.value
        assertEquals(1, labels.size)
        val hudLabel = labels[0]
        assertEquals(500L, hudLabel.localId)
        assertEquals(ProjectedWorldLabelKind.HOVER_TEXT, hudLabel.kind)
        assertEquals("HP: 100 / 100", hudLabel.text)
        assertEquals(emeraldArgb, hudLabel.textColorArgb)
        assertEquals(500f, hudLabel.screenX, 1f)
        assertTrue("Expected HUD hovertext above prim top edge", hudLabel.screenY in 0f..500f)

        // Turning on stereo preview hides HUD hovertext.
        tick(stereo = true)
        assertTrue("HUD hovertext must disappear in stereo preview", labelCoordinator.projectedWorldLabels.value.isEmpty())

        // Returning from stereo restores HUD hovertext.
        tick(stereo = false)
        assertEquals(1, labelCoordinator.projectedWorldLabels.value.size)

        // Hiding the HUD (e.g. during snapshot suppression) removes its hovertext.
        visibleHudIds = emptyList()
        tick(stereo = false)
        assertTrue("HUD hovertext must disappear when HUD is hidden", labelCoordinator.projectedWorldLabels.value.isEmpty())

        // Restoring HUD and disabling showHoverTextLabels hides HUD hovertext immediately.
        visibleHudIds = listOf(500L)
        tick(stereo = false)
        assertEquals(1, labelCoordinator.projectedWorldLabels.value.size)
        labelCoordinator.showHoverTextLabels = false
        assertTrue(labelCoordinator.projectedWorldLabels.value.isEmpty())
    }

    @Test
    fun `body attachment hovertext projects across body points and excludes all HUD points`() {
        val store = SceneStore()
        val residentId = UUID(7L, 1L)
        store.putForTest(
            SimObject(
                localId = 100L,
                fullId = residentId,
                pcode = PCode.AVATAR,
                position = Vec3(10f, 0f, 2f),
                scale = Vec3(0.5f, 0.5f, 1.8f),
            ),
        )
        val bodyPoints = listOf(1, 2, 39, 40, 44, 55)
        for ((idx, point) in bodyPoints.withIndex()) {
            store.putForTest(
                SimObject(
                    localId = 200L + idx,
                    fullId = UUID(7L, 200L + idx),
                    parentId = 100L,
                    attachmentPoint = point,
                    pcode = PCode.PRIM,
                    position = Vec3(0f, 0f, 0.05f),
                    scale = Vec3(0.2f, 0.2f, 0.2f),
                    text = "Body #$point",
                    textColor = SimObject.DEFAULT_TEXT_COLOR,
                ),
            )
        }
        val hudPoints = (AttachmentPoint.HUD_CENTER_2..AttachmentPoint.HUD_BOTTOM_RIGHT).toList()
        for ((idx, point) in hudPoints.withIndex()) {
            store.putForTest(
                SimObject(
                    localId = 300L + idx,
                    fullId = UUID(7L, 300L + idx),
                    parentId = 100L,
                    attachmentPoint = point,
                    pcode = PCode.PRIM,
                    position = Vec3.ZERO,
                    scale = Vec3(0.2f, 0.2f, 0.2f),
                    text = "HUD #$point",
                    textColor = SimObject.DEFAULT_TEXT_COLOR,
                ),
            )
        }

        val pose = CameraPose(eye = Vec3(0f, 0f, 2f), center = Vec3(10f, 0f, 2f), up = Vec3(0f, 0f, 1f))
        val labels = WorldLabelProjector.projectLabels(
            scene = store,
            selfAvatarId = null,
            knownNameProvider = { null },
            pose = pose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = null,
            width = 1080,
            height = 2400,
            showHoverText = true,
            showAvatarNameplates = false,
            allowAvatarNames = false,
        )

        val projectedTexts = labels.map { it.text }.toSet()
        for (point in bodyPoints) {
            assertTrue("Expected body attachment point $point to project", "Body #$point" in projectedTexts)
        }
        for (point in hudPoints) {
            assertFalse("Expected HUD attachment point $point to be excluded", "HUD #$point" in projectedTexts)
        }
    }

    @Test
    fun `body attachment hovertext tracks avatarPoseProvider bone transforms and falls back to AvatarRig`() {
        val store = SceneStore()
        val avPos = Vec3(10f, 0f, 2f)
        val avRot = Quat.IDENTITY
        val ownerAv = SimObject(
            localId = 101L,
            fullId = UUID(8L, 1L),
            pcode = PCode.AVATAR,
            position = avPos,
            rotation = avRot,
            scale = Vec3(0.5f, 0.5f, 1.8f),
        )
        val titler = SimObject(
            localId = 201L,
            fullId = UUID(8L, 2L),
            parentId = ownerAv.localId,
            attachmentPoint = 2, // Skull
            pcode = PCode.PRIM,
            position = Vec3(0f, 0f, 0.25f),
            scale = Vec3(0.1f, 0.1f, 0.2f),
            text = "Roleplay Titler",
            textColor = SimObject.DEFAULT_TEXT_COLOR,
        )
        store.putForTest(ownerAv)
        store.putForTest(titler)

        val cameraPose = CameraPose(eye = Vec3(0f, 0f, 2.5f), center = Vec3(10f, 0f, 2.5f), up = Vec3(0f, 0f, 1f))

        // Fallback pose when avatarPoseProvider returns null matches AvatarRig.computePose(ownerAv.scale.z)
        val fallbackLabels = WorldLabelProjector.projectLabels(
            scene = store,
            selfAvatarId = null,
            knownNameProvider = { null },
            pose = cameraPose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = null,
            width = 1000,
            height = 2000,
            showHoverText = true,
            showAvatarNameplates = false,
            allowAvatarNames = false,
        )
        assertEquals(1, fallbackLabels.size)

        val defaultRigPose = AvatarRig.computePose(ownerAv.scale.z)
        val (defBonePos, defBoneRot) = defaultRigPose.attachmentTransform(titler.attachmentPoint)
        val expectedDefWorld = avPos + avRot.rotate(defBonePos + defBoneRot.rotate(titler.position))
        val expectedDefAnchor = Vec3(expectedDefWorld.x, expectedDefWorld.y, expectedDefWorld.z + 0.1f + 0.25f)
        val expectedDefScreen = WorldLabelProjector.projectWorldPoint(
            worldPoint = expectedDefAnchor,
            pose = cameraPose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            width = 1000,
            height = 2000,
        )!!
        assertEquals(expectedDefScreen.x, fallbackLabels[0].screenX, 0.5f)
        assertEquals(expectedDefScreen.y, fallbackLabels[0].screenY, 0.5f)

        // Elevated custom pose via avatarPoseProvider shifts projected screenY upward (smaller Y)
        val elevatedPose = AvatarRig.computePose(ownerAv.scale.z, hoverZ = 0.8f)
        val elevatedLabels = WorldLabelProjector.projectLabels(
            scene = store,
            selfAvatarId = null,
            knownNameProvider = { null },
            pose = cameraPose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = null,
            width = 1000,
            height = 2000,
            showHoverText = true,
            showAvatarNameplates = false,
            allowAvatarNames = false,
            avatarPoseProvider = { id -> if (id == ownerAv.localId) elevatedPose else null },
        )
        assertEquals(1, elevatedLabels.size)
        assertTrue(
            "Elevated avatarPoseProvider must move projected label higher on screen (smaller Y)",
            elevatedLabels[0].screenY < fallbackLabels[0].screenY - 20f,
        )
    }

    @Test
    fun `multi-prim body attachment child prim applies relativeTransform to attachment bone`() {
        val store = SceneStore()
        val avPos = Vec3(10f, 0f, 2f)
        val avRot = Quat.IDENTITY
        val ownerAv = SimObject(
            localId = 102L,
            fullId = UUID(8L, 10L),
            pcode = PCode.AVATAR,
            position = avPos,
            rotation = avRot,
            scale = Vec3(0.5f, 0.5f, 1.8f),
        )
        val attachRoot = SimObject(
            localId = 202L,
            fullId = UUID(8L, 11L),
            parentId = ownerAv.localId,
            attachmentPoint = 1, // Chest
            pcode = PCode.PRIM,
            position = Vec3(0f, 0.1f, 0.1f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.2f, 0.2f, 0.2f),
        )
        val childPrim = SimObject(
            localId = 203L,
            fullId = UUID(8L, 12L),
            parentId = attachRoot.localId,
            pcode = PCode.PRIM,
            position = Vec3(0f, -0.6f, 0.5f),
            rotation = Quat.IDENTITY,
            scale = Vec3(0.2f, 0.2f, 0.4f),
            text = "Combat Meter Child",
            textColor = SimObject.DEFAULT_TEXT_COLOR,
        )
        store.putForTest(ownerAv)
        store.putForTest(attachRoot)
        store.putForTest(childPrim)

        val pose = AvatarRig.computePose(ownerAv.scale.z)
        val cameraPose = CameraPose(eye = Vec3(0f, 0f, 2.5f), center = Vec3(10f, 0f, 2.5f), up = Vec3(0f, 0f, 1f))
        val labels = WorldLabelProjector.projectLabels(
            scene = store,
            selfAvatarId = null,
            knownNameProvider = { null },
            pose = cameraPose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = null,
            width = 1000,
            height = 2000,
            showHoverText = true,
            showAvatarNameplates = false,
            allowAvatarNames = false,
            avatarPoseProvider = { pose },
        )

        assertEquals(1, labels.size)
        assertEquals(childPrim.localId, labels[0].localId)

        val (bonePos, boneRot) = pose.attachmentTransform(attachRoot.attachmentPoint)
        val (relPos, _) = store.relativeTransform(childPrim, attachRoot)!!
        val expectedWorld = avPos + avRot.rotate(bonePos + boneRot.rotate(relPos))
        val expectedAnchor = Vec3(expectedWorld.x, expectedWorld.y, expectedWorld.z + 0.2f + 0.25f)
        val expectedScreen = WorldLabelProjector.projectWorldPoint(
            worldPoint = expectedAnchor,
            pose = cameraPose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            width = 1000,
            height = 2000,
        )!!
        assertEquals(expectedScreen.x, labels[0].screenX, 0.5f)
        assertEquals(expectedScreen.y, labels[0].screenY, 0.5f)
    }

    @Test
    fun `derendering wearing avatar or attachment root suppresses worn body attachment hovertext`() {
        val store = SceneStore()
        val avId = UUID(8L, 20L)
        val rootId = UUID(8L, 21L)
        val childId = UUID(8L, 22L)
        val ownerAv = SimObject(
            localId = 103L,
            fullId = avId,
            pcode = PCode.AVATAR,
            position = Vec3(10f, 0f, 2f),
            scale = Vec3(0.5f, 0.5f, 1.8f),
        )
        val attachRoot = SimObject(
            localId = 204L,
            fullId = rootId,
            parentId = ownerAv.localId,
            attachmentPoint = 2,
            pcode = PCode.PRIM,
            position = Vec3(0f, 0f, 0.2f),
            text = "Root Titler",
            textColor = SimObject.DEFAULT_TEXT_COLOR,
        )
        val attachChild = SimObject(
            localId = 205L,
            fullId = childId,
            parentId = attachRoot.localId,
            pcode = PCode.PRIM,
            position = Vec3(0f, 0f, 0.1f),
            text = "Child Titler",
            textColor = SimObject.DEFAULT_TEXT_COLOR,
        )
        store.putForTest(ownerAv)
        store.putForTest(attachRoot)
        store.putForTest(attachChild)

        val cameraPose = CameraPose(eye = Vec3(0f, 0f, 2.5f), center = Vec3(10f, 0f, 2.5f), up = Vec3(0f, 0f, 1f))

        // Baseline: both root and child hovertext project.
        val visible = WorldLabelProjector.projectLabels(
            scene = store,
            selfAvatarId = null,
            knownNameProvider = { null },
            pose = cameraPose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = null,
            width = 1000,
            height = 2000,
            showHoverText = true,
            showAvatarNameplates = false,
            allowAvatarNames = false,
        )
        assertEquals(setOf(204L, 205L), visible.map { it.localId }.toSet())

        // Derendering the wearing avatar suppresses both root and child attachment hovertext.
        val avatarDerendered = WorldLabelProjector.projectLabels(
            scene = store,
            selfAvatarId = null,
            knownNameProvider = { null },
            pose = cameraPose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = null,
            width = 1000,
            height = 2000,
            showHoverText = true,
            showAvatarNameplates = false,
            allowAvatarNames = false,
            derenderedIds = setOf(avId),
        )
        assertTrue("Derendered avatar must suppress worn attachment hovertext", avatarDerendered.isEmpty())

        // Derendering the attachment root suppresses both root and child hovertext.
        val rootDerendered = WorldLabelProjector.projectLabels(
            scene = store,
            selfAvatarId = null,
            knownNameProvider = { null },
            pose = cameraPose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = null,
            width = 1000,
            height = 2000,
            showHoverText = true,
            showAvatarNameplates = false,
            allowAvatarNames = false,
            derenderedIds = setOf(rootId),
        )
        assertTrue("Derendered attachment root must suppress root and child hovertext", rootDerendered.isEmpty())
    }

    @Test
    fun `local avatar worn attachment hovertext shows in third-person and hides in mouselook`() {
        val store = SceneStore()
        val selfUuid = UUID(8L, 30L)
        val otherUuid = UUID(8L, 31L)
        val selfAv = SimObject(
            localId = 1L,
            fullId = selfUuid,
            pcode = PCode.AVATAR,
            position = Vec3(8f, 0f, 2f),
            scale = Vec3(0.5f, 0.5f, 1.8f),
        )
        val otherAv = SimObject(
            localId = 2L,
            fullId = otherUuid,
            pcode = PCode.AVATAR,
            position = Vec3(12f, 0f, 2f),
            scale = Vec3(0.5f, 0.5f, 1.8f),
        )
        val selfTitler = SimObject(
            localId = 301L,
            fullId = UUID(8L, 32L),
            parentId = selfAv.localId,
            attachmentPoint = 2,
            pcode = PCode.PRIM,
            position = Vec3(0f, 0f, 0.2f),
            text = "My Titler",
            textColor = SimObject.DEFAULT_TEXT_COLOR,
        )
        val otherTitler = SimObject(
            localId = 302L,
            fullId = UUID(8L, 33L),
            parentId = otherAv.localId,
            attachmentPoint = 2,
            pcode = PCode.PRIM,
            position = Vec3(0f, 0f, 0.2f),
            text = "Friend Titler",
            textColor = SimObject.DEFAULT_TEXT_COLOR,
        )
        store.putForTest(selfAv)
        store.putForTest(otherAv)
        store.putForTest(selfTitler)
        store.putForTest(otherTitler)

        val cameraPose = CameraPose(eye = Vec3(0f, 0f, 2.5f), center = Vec3(10f, 0f, 2.5f), up = Vec3(0f, 0f, 1f))
        val coordinator = SharedProjectedWorldLabelCoordinator()
        coordinator.showAvatarNameplateLabels = false
        var now = 5_000_000_000L

        // Third-person (hideSelfAttachments = false): both self and friend titlers project.
        coordinator.update(
            scene = store,
            selfAvatarId = selfUuid,
            knownNameProvider = { null },
            pose = cameraPose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = selfAv.localId,
            viewportWidth = 1000,
            viewportHeight = 2000,
            nowNanos = now,
            destroyed = false,
            cubemapPoseOverride = null,
            stereoPreviewEnabled = false,
            lastStereoEyes = null,
            avatarPoseProvider = { id -> AvatarRig.computePose(if (id == selfAv.localId) 1.8f else 1.8f) },
            hideSelfAttachments = false,
        )
        assertEquals(
            listOf(301L, 302L),
            coordinator.projectedWorldLabels.value.map { it.localId },
        )

        // Mouselook with hideSelfAttachments = true: self titler hides, friend titler remains.
        now += WorldLabelProjector.MIN_UPDATE_INTERVAL_NANOS
        coordinator.update(
            scene = store,
            selfAvatarId = selfUuid,
            knownNameProvider = { null },
            pose = cameraPose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = selfAv.localId,
            viewportWidth = 1000,
            viewportHeight = 2000,
            nowNanos = now,
            destroyed = false,
            cubemapPoseOverride = null,
            stereoPreviewEnabled = false,
            lastStereoEyes = null,
            avatarPoseProvider = { id -> AvatarRig.computePose(if (id == selfAv.localId) 1.8f else 1.8f) },
            hideSelfAttachments = true,
        )
        assertEquals(
            listOf(302L),
            coordinator.projectedWorldLabels.value.map { it.localId },
        )
    }

    private fun compositeSrgbOverOpaque(fg: Color, bg: Color): Color {
        val a = fg.alpha.coerceIn(0f, 1f)
        val inv = 1f - a
        return Color(
            red = fg.red * a + bg.red * inv,
            green = fg.green * a + bg.green * inv,
            blue = fg.blue * a + bg.blue * inv,
            alpha = 1f,
        )
    }

    @Test
    fun `resolveHoverTextColor enforces WCAG AA contrast across all palettes for white, black, saturated, and low-alpha inputs`() {
        val testColors = listOf(
            "default_white" to SimObject.DEFAULT_TEXT_COLOR,
            "pure_black" to 0xFF000000.toInt(),
            "saturated_red" to 0xFFFF0000.toInt(),
            "saturated_green" to 0xFF00FF00.toInt(),
            "saturated_blue" to 0xFF0000FF.toInt(),
            "saturated_yellow" to 0xFFFFFF00.toInt(),
            "saturated_cyan" to 0xFF00FFFF.toInt(),
            "saturated_magenta" to 0xFFFF00FF.toInt(),
            "vendor_gold" to 0xFFFFC640.toInt(),
            "low_alpha_white" to 0x10FFFFFF,
            "low_alpha_black" to 0x10000000,
            "low_alpha_gold" to 0x20FFC640,
            "min_nonzero_alpha_white" to 0x01FFFFFF,
        )

        for (palette in Palettes.ALL) {
            val cs = buildLinkpointColorScheme(palette)
            val pillFill = cs.surfaceContainer.copy(alpha = HOVER_TEXT_PILL_ALPHA)
            val bgOverBlack = compositeSrgbOverOpaque(pillFill, Color.Black)
            val bgOverWhite = compositeSrgbOverOpaque(pillFill, Color.White)

            for ((label, argb) in testColors) {
                val resolved = resolveHoverTextColor(argb, pillFill)
                assertTrue(
                    "Palette '${palette.key}' color '$label' must stay visible (alpha > 0)",
                    resolved.alpha > 0f,
                )
                val effectiveOverBlack = compositeSrgbOverOpaque(resolved, bgOverBlack)
                val effectiveOverWhite = compositeSrgbOverOpaque(resolved, bgOverWhite)
                val ratioBlack = ColorContrast.contrastRatio(effectiveOverBlack, bgOverBlack)
                val ratioWhite = ColorContrast.contrastRatio(effectiveOverWhite, bgOverWhite)

                assertTrue(
                    "Palette '${palette.key}' color '$label' over black scene bleed had contrast $ratioBlack (< ${ColorContrast.WCAG_AA_TEXT})",
                    ratioBlack >= ColorContrast.WCAG_AA_TEXT,
                )
                assertTrue(
                    "Palette '${palette.key}' color '$label' over white scene bleed had contrast $ratioWhite (< ${ColorContrast.WCAG_AA_TEXT})",
                    ratioWhite >= ColorContrast.WCAG_AA_TEXT,
                )
            }
        }
    }

    @Test
    fun `resolveHoverTextColor preserves zero-alpha invisibility and untouched high-contrast colors`() {
        val darkPill = buildLinkpointColorScheme(Palettes.byKey("ink")).surfaceContainer.copy(alpha = HOVER_TEXT_PILL_ALPHA)
        val lightPill = buildLinkpointColorScheme(Palettes.byKey("retro_os")).surfaceContainer.copy(alpha = HOVER_TEXT_PILL_ALPHA)

        assertEquals(0f, resolveHoverTextColor(0x00FFFFFF, darkPill).alpha, 0f)
        assertEquals(0f, resolveHoverTextColor(0x00000000, lightPill).alpha, 0f)

        // Default white on dark Ink Terminal pill already exceeds 4.5:1 and remains pure white.
        val whiteOnDark = resolveHoverTextColor(SimObject.DEFAULT_TEXT_COLOR, darkPill)
        assertEquals(Color.White, whiteOnDark)

        // Pure black on light Retro OS pill already exceeds 4.5:1 and remains pure black.
        val blackOnLight = resolveHoverTextColor(0xFF000000.toInt(), lightPill)
        assertEquals(Color.Black, blackOnLight)

        // Saturated cyan on light pill is darkened while preserving its blue/green dominance over red.
        val cyanOnLight = resolveHoverTextColor(0xFF00FFFF.toInt(), lightPill)
        assertTrue("Adjusted cyan should keep blue/green channels above red", cyanOnLight.blue > cyanOnLight.red && cyanOnLight.green > cyanOnLight.red)
    }

    @Test
    fun `formatDistanceMeters uses active locale for German, French, Arabic, and default locale`() {
        val arLocale = Locale.forLanguageTag("ar")
        val arEgLocale = Locale.forLanguageTag("ar-EG")

        assertEquals("10.5 m", WorldLabelProjector.formatDistanceMeters(10.5f, Locale.US))
        assertEquals("10,5 m", WorldLabelProjector.formatDistanceMeters(10.5f, Locale.GERMANY))
        assertEquals("10,5 m", WorldLabelProjector.formatDistanceMeters(10.5f, Locale.FRANCE))
        assertEquals("0,0 m", WorldLabelProjector.formatDistanceMeters(-3.2f, Locale.GERMANY))
        assertEquals(String.format(arLocale, "%.1f m", 10.5f), WorldLabelProjector.formatDistanceMeters(10.5f, arLocale))
        assertEquals(String.format(arEgLocale, "%.1f m", 10.5f), WorldLabelProjector.formatDistanceMeters(10.5f, arEgLocale))

        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("12,3 m", WorldLabelProjector.formatDistanceMeters(12.3f))
            Locale.setDefault(Locale.FRANCE)
            assertEquals("12,3 m", WorldLabelProjector.formatDistanceMeters(12.3f))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `HoverTextColorCache matches resolveHoverTextColor across all palettes and serves cache hits`() {
        val testColors = listOf(
            SimObject.DEFAULT_TEXT_COLOR,
            0xFF000000.toInt(),
            0xFFFF0000.toInt(),
            0xFF00FF00.toInt(),
            0xFF0000FF.toInt(),
            0xFFFFFF00.toInt(),
            0xFF00FFFF.toInt(),
            0xFFFF00FF.toInt(),
            0xFFFFC640.toInt(),
            0x10FFFFFF,
            0x10000000,
            0x20FFC640,
            0x01FFFFFF,
        )

        for (palette in Palettes.ALL) {
            val pillFill = buildLinkpointColorScheme(palette).surfaceContainer.copy(alpha = HOVER_TEXT_PILL_ALPHA)
            var misses = 0
            val cache = HoverTextColorCache(pillFill = pillFill) { argb, fill ->
                misses++
                resolveHoverTextColor(argb, fill)
            }

            // First pass populates the cache and must match resolveHoverTextColor exactly.
            for (argb in testColors) {
                assertEquals(
                    "Palette '${palette.key}' first lookup mismatch for 0x${Integer.toHexString(argb)}",
                    resolveHoverTextColor(argb, pillFill),
                    cache.resolve(argb),
                )
            }
            assertEquals(testColors.size, misses)
            assertEquals(testColors.size, cache.size)

            // Second pass must hit the cache with zero additional resolver invocations.
            for (argb in testColors) {
                assertEquals(
                    "Palette '${palette.key}' cached lookup mismatch for 0x${Integer.toHexString(argb)}",
                    resolveHoverTextColor(argb, pillFill),
                    cache.resolve(argb),
                )
            }
            assertEquals(testColors.size, misses)
        }
    }

    @Test
    fun `HoverTextColorCache preserves zero-alpha transparency without consuming cache entries`() {
        val darkPill = buildLinkpointColorScheme(Palettes.byKey("ink")).surfaceContainer.copy(alpha = HOVER_TEXT_PILL_ALPHA)
        var misses = 0
        val cache = HoverTextColorCache(pillFill = darkPill) { argb, fill ->
            misses++
            resolveHoverTextColor(argb, fill)
        }

        assertEquals(Color.Transparent, cache.resolve(0x00FFFFFF))
        assertEquals(Color.Transparent, cache.resolve(0x00000000))
        assertEquals(Color.Transparent, cache.resolve(0x00123456))
        assertEquals(0, misses)
        assertEquals(0, cache.size)
    }

    @Test
    fun `HoverTextColorCache enforces bounded LRU eviction under animated colors`() {
        val darkPill = buildLinkpointColorScheme(Palettes.byKey("ink")).surfaceContainer.copy(alpha = HOVER_TEXT_PILL_ALPHA)
        var misses = 0
        val smallCache = HoverTextColorCache(pillFill = darkPill, maxEntries = 4) { argb, fill ->
            misses++
            resolveHoverTextColor(argb, fill)
        }

        val c1 = 0xFFFF0001.toInt()
        val c2 = 0xFFFF0002.toInt()
        val c3 = 0xFFFF0003.toInt()
        val c4 = 0xFFFF0004.toInt()
        val c5 = 0xFFFF0005.toInt()

        val _ = smallCache.resolve(c1)
        val _ = smallCache.resolve(c2)
        val _ = smallCache.resolve(c3)
        val _ = smallCache.resolve(c4)
        assertEquals(4, smallCache.size)
        assertEquals(4, misses)

        // Touch c1 so c2 becomes the least-recently-used entry.
        assertEquals(resolveHoverTextColor(c1, darkPill), smallCache.resolve(c1))
        assertEquals(4, misses)

        // Inserting c5 must evict c2 while keeping c1 resident.
        val _ = smallCache.resolve(c5)
        assertEquals(4, smallCache.size)
        assertEquals(5, misses)

        // c1 is still a cache hit.
        assertEquals(resolveHoverTextColor(c1, darkPill), smallCache.resolve(c1))
        assertEquals(5, misses)

        // c2 was evicted and must re-invoke the resolver.
        assertEquals(resolveHoverTextColor(c2, darkPill), smallCache.resolve(c2))
        assertEquals(6, misses)
        assertEquals(4, smallCache.size)

        // Default cache capacity stays bounded under 500 distinct animated colors.
        val defaultCache = HoverTextColorCache(pillFill = darkPill)
        for (i in 0 until 500) {
            val animatedArgb = (0xFF shl 24) or (i * 0x000103)
            val _ = defaultCache.resolve(animatedArgb)
        }
        assertEquals(HOVER_TEXT_COLOR_CACHE_MAX_ENTRIES, defaultCache.size)
    }

    @Test
    fun `HoverTextColorCache resolves distinct contrast colors for different theme pillFills`() {
        val darkPill = buildLinkpointColorScheme(Palettes.byKey("ink")).surfaceContainer.copy(alpha = HOVER_TEXT_PILL_ALPHA)
        val lightPill = buildLinkpointColorScheme(Palettes.byKey("retro_os")).surfaceContainer.copy(alpha = HOVER_TEXT_PILL_ALPHA)

        val darkCache = HoverTextColorCache(pillFill = darkPill)
        val lightCache = HoverTextColorCache(pillFill = lightPill)

        val cyanArgb = 0xFF00FFFF.toInt()
        val darkResolved = darkCache.resolve(cyanArgb)
        val lightResolved = lightCache.resolve(cyanArgb)

        assertEquals(resolveHoverTextColor(cyanArgb, darkPill), darkResolved)
        assertEquals(resolveHoverTextColor(cyanArgb, lightPill), lightResolved)
        assertNotEquals(
            "Theme switch to a new pillFill must produce a distinct contrast-adjusted color",
            darkResolved,
            lightResolved,
        )
    }

    @Test
    fun `projected label text measurer cache size has headroom beyond 32 two-line avatar nameplates`() {
        assertTrue(
            "PROJECTED_LABEL_TEXT_CACHE_SIZE must be at least 128",
            PROJECTED_LABEL_TEXT_CACHE_SIZE >= 128,
        )
        assertTrue(
            "PROJECTED_LABEL_TEXT_CACHE_SIZE must exceed two layouts per MAX_VISIBLE_LABELS",
            PROJECTED_LABEL_TEXT_CACHE_SIZE > WorldLabelProjector.MAX_VISIBLE_LABELS * 2,
        )
    }

    @Test
    fun `HoverTextColorCache avoids repeated contrast math across 32-label frames`() {
        val lightPill = buildLinkpointColorScheme(Palettes.byKey("retro_os")).surfaceContainer.copy(alpha = HOVER_TEXT_PILL_ALPHA)
        val frameColors = IntArray(WorldLabelProjector.MAX_VISIBLE_LABELS) { i ->
            val alpha = 0x18 + (i * 5)
            val r = (i * 73) and 0xFF
            val g = (i * 151) and 0xFF
            val b = (i * 211) and 0xFF
            (alpha shl 24) or (r shl 16) or (g shl 8) or b
        }

        val frames = 120
        var uncachedCalls = 0
        var uncachedChecksum = 0L
        repeat(frames) {
            for (argb in frameColors) {
                uncachedCalls++
                uncachedChecksum += resolveHoverTextColor(argb, lightPill).value.toLong()
            }
        }

        var cachedResolverCalls = 0
        val cache = HoverTextColorCache(pillFill = lightPill) { argb, fill ->
            cachedResolverCalls++
            resolveHoverTextColor(argb, fill)
        }
        var cachedChecksum = 0L
        repeat(frames) {
            for (argb in frameColors) {
                cachedChecksum += cache.resolve(argb).value.toLong()
            }
        }

        assertEquals("Cached frames must produce identical colors to uncached frames", uncachedChecksum, cachedChecksum)
        assertEquals(frames * frameColors.size, uncachedCalls)
        assertEquals(frameColors.size, cachedResolverCalls)
        assertTrue(
            "Expected cached resolver calls ($cachedResolverCalls) to be far fewer than uncached ($uncachedCalls)",
            cachedResolverCalls < uncachedCalls,
        )
    }

    @Test
    fun `avatar nameplate projection combines Grid Hover and Shape Hover with clamping`() {
        val store = SceneStore()
        val remoteId = UUID(9L, 99L)
        val hoverSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == VisualParams.PARAM_ID_HOVER }
        val avatarPos = Vec3(10f, 0f, 2f)
        val avatarHeight = 1.8f
        store.putForTest(
            SimObject(
                localId = 200L,
                fullId = remoteId,
                pcode = PCode.AVATAR,
                position = avatarPos,
                scale = Vec3(0.5f, 0.5f, avatarHeight),
            ),
        )

        val pose = CameraPose(eye = Vec3(0f, 0f, 3f), center = Vec3(10f, 0f, 3f), up = Vec3(0f, 0f, 1f))
        fun projectNameplateY(): Float = WorldLabelProjector.projectLabels(
            scene = store,
            selfAvatarId = null,
            knownNameProvider = { "Hover Resident" },
            pose = pose,
            fovDegrees = 60f,
            nearPlane = 0.1f,
            farPlane = 128f,
            selfLocalId = null,
            width = 1080,
            height = 2400,
            showHoverText = false,
            showAvatarNameplates = true,
            allowAvatarNames = true,
        ).single().screenY

        val neutralParams = VisualParams.defaultParams()
        fun baselineScreenYForPureGridHover(gridHoverZ: Float): Float {
            val _ = store.applyAvatarAppearance(
                avatarId = remoteId,
                textureEntryBytes = ByteArray(0),
                visualParams = neutralParams,
                appearanceVersion = 100,
                cofVersion = 100,
                hoverHeight = Vec3(0f, 0f, gridHoverZ),
            )
            return projectNameplateY()
        }

        val neutralY = baselineScreenYForPureGridHover(0f)

        // Shape Hover only (Grid Hover = 0) must project identically to an equivalent pure Grid Hover.
        val shapeParams = VisualParams.writeSlider(neutralParams, hoverSpec, 0.75f)
        val shapeHoverZ = VisualParams.hoverHeightZ(shapeParams)
        val expectedShapeOnlyY = baselineScreenYForPureGridHover(shapeHoverZ)
        val _ = store.applyAvatarAppearance(
            avatarId = remoteId,
            textureEntryBytes = ByteArray(0),
            visualParams = shapeParams,
            appearanceVersion = 101,
            cofVersion = 101,
            hoverHeight = Vec3.ZERO,
        )
        val actualShapeOnlyY = projectNameplateY()
        assertTrue("Positive Shape Hover must raise nameplate (smaller screenY)", actualShapeOnlyY < neutralY)
        assertEquals(expectedShapeOnlyY, actualShapeOnlyY, 0.5f)

        // Grid Hover + Shape Hover combined additively.
        val expectedCombinedY = baselineScreenYForPureGridHover(0.35f + shapeHoverZ)
        val _ = store.applyAvatarAppearance(
            avatarId = remoteId,
            textureEntryBytes = ByteArray(0),
            visualParams = shapeParams,
            appearanceVersion = 102,
            cofVersion = 102,
            hoverHeight = Vec3(0f, 0f, 0.35f),
        )
        assertEquals(expectedCombinedY, projectNameplateY(), 0.5f)

        // Clamped to +2.0f when Grid Hover + Shape Hover exceeds +2.0m.
        val expectedClampedY = baselineScreenYForPureGridHover(2.0f)
        val maxShapeParams = VisualParams.writeSlider(neutralParams, hoverSpec, 1.0f)
        val _ = store.applyAvatarAppearance(
            avatarId = remoteId,
            textureEntryBytes = ByteArray(0),
            visualParams = maxShapeParams,
            appearanceVersion = 103,
            cofVersion = 103,
            hoverHeight = Vec3(0f, 0f, 1.50f),
        )
        assertEquals(expectedClampedY, projectNameplateY(), 0.5f)
    }
}
