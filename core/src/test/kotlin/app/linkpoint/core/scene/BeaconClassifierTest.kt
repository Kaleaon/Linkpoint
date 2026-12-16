package app.linkpoint.core.scene

import app.linkpoint.core.diagnostics.RenderDebugFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class BeaconClassifierTest {
    private fun sampleParticles(): ParticleParams = ParticleParams(
        partFlags = 0L,
        pattern = 1,
        maxAge = 5f,
        startAge = 0f,
        innerAngle = 0f,
        outerAngle = 0.5f,
        burstRate = 0.1f,
        burstRadius = 0.2f,
        burstSpeedMin = 0.5f,
        burstSpeedMax = 1.0f,
        burstPartCount = 4,
        angularVelocity = Vec3.ZERO,
        partAcceleration = Vec3.ZERO,
        textureId = FaceAppearance.NULL_ID,
        targetId = FaceAppearance.NULL_ID,
        dataFlags = 0L,
        partMaxAge = 2f,
        startColor = floatArrayOf(1f, 1f, 1f, 1f),
        endColor = floatArrayOf(1f, 1f, 1f, 0f),
        startScaleX = 0.2f,
        startScaleY = 0.2f,
        endScaleX = 0.4f,
        endScaleY = 0.4f,
    )

    @Test
    fun classifiesAllSixObjectCategories() {
        val scripted = SimObject(localId = 1L, updateFlags = BeaconClassifier.FLAG_SCRIPTED)
        val touchScripted = SimObject(localId = 2L, updateFlags = BeaconClassifier.FLAG_HANDLE_TOUCH)
        val physical = SimObject(localId = 3L, updateFlags = BeaconClassifier.FLAG_PHYSICAL)
        val sound = SimObject(
            localId = 4L,
            sound = ObjectSound(soundId = UUID.randomUUID(), gain = 0.8f, flags = SoundFlags.LOOP, radius = 10f),
        )
        val particles = SimObject(localId = 5L, particles = sampleParticles())
        val mediaByTexture = SimObject(localId = 6L, mediaTextureIds = listOf(UUID.randomUUID()))
        val mediaByEntry = SimObject(localId = 7L, mediaEntries = listOf(MediaEntry(homeUrl = "https://example.com")))
        val mediaByVersion = SimObject(localId = 8L, mediaVersion = "x-mv:0000000001/${UUID.randomUUID()}")
        val plain = SimObject(localId = 9L)

        assertEquals(setOf(BeaconCategory.SCRIPTED), BeaconClassifier.classify(scripted))
        assertEquals(setOf(BeaconCategory.TOUCH_SCRIPTED), BeaconClassifier.classify(touchScripted))
        assertEquals(setOf(BeaconCategory.PHYSICAL), BeaconClassifier.classify(physical))
        assertEquals(setOf(BeaconCategory.SOUND), BeaconClassifier.classify(sound))
        assertEquals(setOf(BeaconCategory.PARTICLE), BeaconClassifier.classify(particles))
        assertEquals(setOf(BeaconCategory.MEDIA), BeaconClassifier.classify(mediaByTexture))
        assertEquals(setOf(BeaconCategory.MEDIA), BeaconClassifier.classify(mediaByEntry))
        assertEquals(setOf(BeaconCategory.MEDIA), BeaconClassifier.classify(mediaByVersion))
        assertTrue(BeaconClassifier.classify(plain).isEmpty())
    }

    @Test
    fun excludesStoppedSoundsAndNullMediaTextures() {
        val stoppedSound = SimObject(
            localId = 10L,
            sound = ObjectSound(
                soundId = UUID.randomUUID(),
                gain = 1f,
                flags = SoundFlags.STOP,
                radius = 5f,
            ),
        )
        val nullMediaOnly = SimObject(
            localId = 11L,
            mediaTextureIds = listOf(FaceAppearance.NULL_ID),
            mediaEntries = listOf(null),
            mediaVersion = "   ",
        )

        assertFalse(BeaconCategory.SOUND in BeaconClassifier.classify(stoppedSound))
        assertFalse(BeaconCategory.MEDIA in BeaconClassifier.classify(nullMediaOnly))
    }

    @Test
    fun excludesHudAttachmentsAndAvatars() {
        val scene = SceneStore()
        val avatar = SimObject(localId = 100L, pcode = PCode.AVATAR, position = Vec3(10f, 10f, 20f))
        val hudRoot = SimObject(
            localId = 101L,
            parentId = 100L,
            attachmentPoint = 31, // HUD Center 2
            updateFlags = BeaconClassifier.FLAG_SCRIPTED or BeaconClassifier.FLAG_HANDLE_TOUCH,
            position = Vec3.ZERO,
        )
        val hudChild = SimObject(
            localId = 102L,
            parentId = 101L,
            updateFlags = BeaconClassifier.FLAG_SCRIPTED,
            position = Vec3(0.1f, 0f, 0f),
        )
        val worldObj = SimObject(
            localId = 103L,
            updateFlags = BeaconClassifier.FLAG_SCRIPTED,
            position = Vec3(12f, 10f, 20f),
        )
        scene.putForTest(avatar)
        scene.putForTest(hudRoot)
        scene.putForTest(hudChild)
        scene.putForTest(worldObj)

        val collected = BeaconClassifier.collectCategoryBeacons(
            scene = scene,
            cameraPos = Vec3(10f, 10f, 20f),
            enabledCategories = setOf(BeaconCategory.SCRIPTED, BeaconCategory.TOUCH_SCRIPTED),
        )

        assertEquals(listOf(103L), collected.map { it.localId })
    }

    @Test
    fun sortsByDistanceAndCapsAtMaxBeaconsAndRange() {
        val scene = SceneStore()
        for (i in 1..80) {
            scene.putForTest(
                SimObject(
                    localId = i.toLong(),
                    updateFlags = BeaconClassifier.FLAG_PHYSICAL,
                    position = Vec3(i.toFloat(), 0f, 0f),
                ),
            )
        }

        val capped = BeaconClassifier.collectCategoryBeacons(
            scene = scene,
            cameraPos = Vec3.ZERO,
            enabledCategories = setOf(BeaconCategory.PHYSICAL),
            maxRangeMeters = 256f,
            maxBeacons = BeaconClassifier.DEFAULT_MAX_BEACONS,
        )
        assertEquals(BeaconClassifier.DEFAULT_MAX_BEACONS, capped.size)
        assertEquals(1L, capped.first().localId)
        assertEquals(64L, capped.last().localId)

        val ranged = BeaconClassifier.collectCategoryBeacons(
            scene = scene,
            cameraPos = Vec3.ZERO,
            enabledCategories = setOf(BeaconCategory.PHYSICAL),
            maxRangeMeters = 10f,
            maxBeacons = BeaconClassifier.DEFAULT_MAX_BEACONS,
        )
        assertEquals(10, ranged.size)
        assertEquals(10L, ranged.last().localId)
    }

    @Test
    fun renderDebugFilterTracksBeaconAndHighlightOverrides() {
        val base = RenderDebugFilter()
        assertFalse(base.hasActiveOverrides)
        assertFalse(base.hasActiveCategoryBeacons)
        assertFalse(base.hasActiveDiagnosticOverlays)

        val withSound = base.withBeaconCategory(BeaconCategory.SOUND, true)
        assertTrue(withSound.hasActiveOverrides)
        assertTrue(withSound.hasActiveCategoryBeacons)
        assertTrue(withSound.hasActiveDiagnosticOverlays)
        assertTrue(withSound.isBeaconCategoryEnabled(BeaconCategory.SOUND))
        assertEquals(setOf(BeaconCategory.SOUND), withSound.enabledBeaconCategories)

        val withHighlight = base.copy(highlightTransparent = true)
        assertTrue(withHighlight.hasActiveOverrides)
        assertFalse(withHighlight.hasActiveCategoryBeacons)
        assertTrue(withHighlight.hasActiveDiagnosticOverlays)

        val cleared = withSound.copy(highlightTransparent = true, hideSelfInMouselook = false).clearDiagnosticOverlays()
        assertFalse(cleared.hasActiveCategoryBeacons)
        assertFalse(cleared.hasActiveDiagnosticOverlays)
        assertFalse(cleared.hideSelfInMouselook)
    }
}
