package app.linkpoint.viewer.world

import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaterPrim
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
import app.linkpoint.viewer.world.shared.ProjectedWorldLabelKind
import app.linkpoint.viewer.world.shared.WorldLabelProjector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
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
    fun `projectLabels filters blank, zero-alpha, water markers, attachments, local avatar, and blacklisted items`() {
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
        // Worn attachment with hover text (must be excluded)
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

        assertEquals(2, labels.size)
        val nameplate = labels[0]
        assertEquals(ProjectedWorldLabelKind.AVATAR_NAMEPLATE, nameplate.kind)
        assertEquals(2L, nameplate.localId)
        assertEquals("Aria Vance", nameplate.text)
        assertEquals("10.0 m", nameplate.secondaryText)

        val hover = labels[1]
        assertEquals(ProjectedWorldLabelKind.HOVER_TEXT, hover.kind)
        assertEquals(10L, hover.localId)
        assertEquals("Cyber Jacket · L\$250\nTap to buy", hover.text)
        assertEquals(goldArgb, hover.textColorArgb)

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
        assertEquals(listOf(10L), rlvaRestricted.map { it.localId })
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
        val screen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val quickPrefs = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/QuickPrefsDrawer.kt")
        val prefs = readAppSource("src/main/kotlin/app/linkpoint/viewer/data/Prefs.kt")
        val host = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")

        assertTrue(engine.contains("val projectedWorldLabels: StateFlow<List<ProjectedWorldLabel>>"))
        assertTrue(filament.contains("WorldLabelProjector.projectLabels("))
        assertTrue(gles.contains("WorldLabelProjector.projectLabels("))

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
}
