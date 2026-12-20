package app.linkpoint.viewer.ui

import app.linkpoint.core.scene.CameraBookmark
import app.linkpoint.core.scene.CameraMode
import app.linkpoint.core.scene.CameraRig
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.data.CameraBookmarkCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PhototoolsCameraPresetTest {

    @Test
    fun resolveCameraPresetNameSanitizesAndTruncatesCustomInput() {
        val raw = "   Sunset   Portrait\t 50mm   "
        val resolved = resolveCameraPresetName(
            rawInput = raw,
            existingBookmarks = emptyList(),
            fovDeg = 50f,
            rollDeg = 0f,
        )
        assertEquals("Sunset Portrait 50mm", resolved)

        val overlong = "A".repeat(CameraBookmarkCodec.MAX_NAME_LENGTH + 20)
        val truncated = resolveCameraPresetName(
            rawInput = overlong,
            existingBookmarks = emptyList(),
            fovDeg = 60f,
            rollDeg = 0f,
        )
        assertEquals(CameraBookmarkCodec.MAX_NAME_LENGTH, truncated.length)
        assertEquals("A".repeat(CameraBookmarkCodec.MAX_NAME_LENGTH), truncated)
    }

    @Test
    fun resolveCameraPresetNameFallsBackToUniqueShotLabelOnBlankOrWhitespaceInput() {
        val first = resolveCameraPresetName(
            rawInput = "",
            existingBookmarks = emptyList(),
            fovDeg = 60f,
            rollDeg = 0f,
        )
        assertEquals("Shot #1 (60°, 0°)", first)

        val second = resolveCameraPresetName(
            rawInput = "   \t\n  ",
            existingBookmarks = listOf(bookmark(id = "b1", name = first)),
            fovDeg = 60f,
            rollDeg = 0f,
        )
        assertEquals("Shot #2 (60°, 0°)", second)

        val positiveRoll = resolveCameraPresetName(
            rawInput = "  ",
            existingBookmarks = emptyList(),
            fovDeg = 35f,
            rollDeg = 12f,
        )
        assertEquals("Shot #1 (35°, +12°)", positiveRoll)
    }

    @Test
    fun resolveCameraPresetNameAvoidsCollisionAfterDeletingEarlierShot() {
        val shot2 = bookmark(id = "b2", name = "Shot #2 (60°, 0°)")
        val shot1 = bookmark(id = "b1", name = "Shot #1 (60°, 0°)")

        // Simulate saving Shot #1 and Shot #2, then deleting Shot #1:
        val afterDelete = listOf(shot2)
        val next = resolveCameraPresetName(
            rawInput = "",
            existingBookmarks = afterDelete,
            fovDeg = 60f,
            rollDeg = 0f,
        )
        assertNotEquals(shot2.name, next)
        assertEquals("Shot #1 (60°, 0°)", next)

        // When both #1 and #2 exist, picks #3:
        val third = resolveCameraPresetName(
            rawInput = "",
            existingBookmarks = listOf(shot1, shot2),
            fovDeg = 60f,
            rollDeg = 0f,
        )
        assertEquals("Shot #3 (60°, 0°)", third)
    }

    @Test
    fun captureCameraBookmarkPreservesIdAndNameWhenOverwritingPose() {
        val original = CameraBookmark(
            id = "preset-42",
            name = "Hero Close-Up",
            yaw = 0.25f,
            pitch = 0.10f,
            distance = 4.0f,
            fovDegrees = 60f,
            mode = CameraMode.ORBIT,
            rollDegrees = 0f,
        )

        val rig = CameraRig().apply {
            yaw = 1.75f
            pitch = -0.35f
            distance = 2.2f
            fovDegrees = 35f
            rollDegrees = -8f
            selectMode(CameraMode.FREE_PAN)
            freeOffset = Vec3(1f, 2f, 3f)
        }

        val overwritten = captureCameraBookmark(
            cameraRig = rig,
            name = original.name,
            id = original.id,
        )

        assertEquals(original.id, overwritten.id)
        assertEquals(original.name, overwritten.name)
        assertEquals(1.75f, overwritten.yaw, 0.0001f)
        assertEquals(-0.35f, overwritten.pitch, 0.0001f)
        assertEquals(2.2f, overwritten.distance, 0.0001f)
        assertEquals(35f, overwritten.fovDegrees, 0.0001f)
        assertEquals(-8f, overwritten.rollDegrees, 0.0001f)
        assertEquals(CameraMode.FREE_PAN, overwritten.mode)
        assertEquals(Vec3(1f, 2f, 3f), overwritten.freeOffset)

        val persisted = CameraBookmarkCodec.addOrReplace(listOf(original), overwritten)
        assertEquals(1, persisted.size)
        assertEquals(overwritten, persisted.single())
    }

    private fun bookmark(id: String, name: String): CameraBookmark = CameraBookmark(
        id = id,
        name = name,
        yaw = 0f,
        pitch = 0f,
        distance = 3f,
        fovDegrees = 60f,
    )
}
