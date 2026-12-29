package app.linkpoint.core.scene

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.diagnostics.MouselookSelfVisibility
import app.linkpoint.core.diagnostics.RenderDebugFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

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

        val cleared = withSound
            .copy(highlightTransparent = true, mouselookSelfVisibility = MouselookSelfVisibility.SHOW_ALL)
            .clearDiagnosticOverlays()
        assertFalse(cleared.hasActiveCategoryBeacons)
        assertFalse(cleared.hasActiveDiagnosticOverlays)
        assertEquals(MouselookSelfVisibility.SHOW_ALL, cleared.mouselookSelfVisibility)
        assertFalse(cleared.hideSelfInMouselook)
    }

    @Test
    fun renderDebugFilterCachesEnabledBeaconCategoriesAndBitmask() {
        val filter = RenderDebugFilter(showScriptedBeacons = true, showMediaBeacons = true)
        assertEquals(BeaconCategory.SCRIPTED.bit or BeaconCategory.MEDIA.bit, filter.enabledBeaconCategoryMask)
        val first = filter.enabledBeaconCategories
        val second = filter.enabledBeaconCategories
        assertSame(first, second)
        assertEquals(setOf(BeaconCategory.SCRIPTED, BeaconCategory.MEDIA), first)

        val empty = RenderDebugFilter()
        assertEquals(0, empty.enabledBeaconCategoryMask)
        assertSame(empty.enabledBeaconCategories, empty.enabledBeaconCategories)
        assertTrue(empty.enabledBeaconCategories.isEmpty())
    }

    @Test
    fun renderTierPolicyDefinesCategoryBeaconCeilingsPerTier() {
        assertEquals(
            RenderTierPolicy.CONSTRAINED_MAX_CATEGORY_BEACONS,
            RenderTierPolicy.forTier(DeviceTier.CONSTRAINED).maxCategoryBeacons,
        )
        assertEquals(
            BeaconClassifier.DEFAULT_MAX_BEACONS,
            RenderTierPolicy.forTier(DeviceTier.STANDARD).maxCategoryBeacons,
        )
        assertEquals(
            BeaconClassifier.DEFAULT_MAX_BEACONS,
            RenderTierPolicy.forTier(DeviceTier.HIGH_END).maxCategoryBeacons,
        )
        assertTrue(
            RenderTierPolicy.forTier(DeviceTier.CONSTRAINED).maxCategoryBeacons <
                RenderTierPolicy.forTier(DeviceTier.STANDARD).maxCategoryBeacons,
        )
    }

    @Test
    fun sceneStoreWorldPositionMatchesWorldTransformWithoutAllocatingPair() {
        val scene = SceneStore()
        val halfAngle = (PI / 4.0).toFloat() // 90 deg around Z
        val rootRot = Quat(0f, 0f, sin(halfAngle), cos(halfAngle))
        val root = SimObject(
            localId = 10L,
            position = Vec3(100f, 50f, 20f),
            rotation = rootRot,
        )
        val child = SimObject(
            localId = 11L,
            parentId = 10L,
            position = Vec3(2f, 0f, 3f),
        )
        val orphan = SimObject(
            localId = 12L,
            parentId = 999L,
            position = Vec3(1f, 2f, 3f),
        )
        scene.putForTest(root)
        scene.putForTest(child)
        scene.putForTest(orphan)

        val out = FloatArray(3)
        assertTrue(scene.worldPosition(child, out))
        val expected = scene.worldTransform(child)!!.first
        assertEquals(expected.x, out[0], 1e-4f)
        assertEquals(expected.y, out[1], 1e-4f)
        assertEquals(expected.z, out[2], 1e-4f)
        assertFalse(scene.worldPosition(orphan, out))
    }

    @Test
    fun collectCategoryBeaconsFrustumCullsOffScreenColumns() {
        val scene = SceneStore()
        scene.putForTest(
            SimObject(
                localId = 1L,
                updateFlags = BeaconClassifier.FLAG_SCRIPTED,
                position = Vec3(25f, 0f, 0f), // directly ahead
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 2L,
                updateFlags = BeaconClassifier.FLAG_SCRIPTED,
                position = Vec3(-15f, 0f, 0f), // behind camera
            ),
        )
        scene.putForTest(
            SimObject(
                localId = 3L,
                updateFlags = BeaconClassifier.FLAG_SCRIPTED,
                position = Vec3(25f, 0f, -20f), // base below frustum bottom, but 48m column enters frustum
            ),
        )
        val pose = CameraPose(
            eye = Vec3(0f, 0f, 10f),
            center = Vec3(10f, 0f, 10f),
            up = Vec3(0f, 0f, 1f),
            fovYDegrees = 60f,
        )
        val culler = FrustumCuller.fromCamera(pose = pose, aspect = 1.5f, near = 0.1f, far = 128f)

        val visible = BeaconClassifier.collectCategoryBeacons(
            scene = scene,
            cameraPos = pose.eye,
            enabledCategories = setOf(BeaconCategory.SCRIPTED),
            maxRangeMeters = 128f,
            maxBeacons = 64,
            frustumCuller = culler,
            columnHeightMeters = 48f,
            columnHalfWidthMeters = 0.22f,
        )
        assertEquals(listOf(1L, 3L), visible.map { it.localId })
    }

    private fun referenceFullScan(
        scene: SceneStore,
        cameraPos: Vec3,
        enabledCategories: Set<BeaconCategory>,
        maxRangeMeters: Float,
        maxBeacons: Int,
    ): List<CategoryBeacon> {
        val maxDistSq = if (maxRangeMeters.isFinite()) maxRangeMeters * maxRangeMeters else Float.POSITIVE_INFINITY
        val matches = ArrayList<CategoryBeacon>()
        scene.forEachObject { obj ->
            if (obj.isAvatar) return@forEachObject
            if (BeaconClassifier.isHudAttachment(scene, obj)) return@forEachObject
            val cat = BeaconClassifier.primaryCategory(obj, enabledCategories) ?: return@forEachObject
            val pos = scene.worldTransform(obj)?.first ?: return@forEachObject
            val dx = pos.x - cameraPos.x
            val dy = pos.y - cameraPos.y
            val dz = pos.z - cameraPos.z
            val distSq = dx * dx + dy * dy + dz * dz
            if (distSq > maxDistSq) return@forEachObject
            matches.add(CategoryBeacon(obj.localId, cat, pos, distSq))
        }
        matches.sortWith(compareBy<CategoryBeacon> { it.distanceSq }.thenBy { it.localId })
        return if (matches.size > maxBeacons) matches.subList(0, maxBeacons).toList() else matches
    }

    @Test
    fun indexedPathsMatchFullScanIncludingBodyAttachmentsAndSoundParticleDedup() {
        val scene = SceneStore()
        val avatar = SimObject(localId = 100L, pcode = PCode.AVATAR, position = Vec3(10f, 10f, 20f))
        val bodyAttachRoot = SimObject(
            localId = 101L,
            parentId = 100L,
            attachmentPoint = 2, // Skull (non-HUD body attachment)
            updateFlags = BeaconClassifier.FLAG_SCRIPTED,
            position = Vec3(0f, 0f, 0.5f),
        )
        val bodyAttachChild = SimObject(
            localId = 102L,
            parentId = 101L,
            updateFlags = BeaconClassifier.FLAG_PHYSICAL,
            position = Vec3(0.2f, 0f, 0f),
        )
        val hudRoot = SimObject(
            localId = 103L,
            parentId = 100L,
            attachmentPoint = 31, // HUD Center 2
            updateFlags = BeaconClassifier.FLAG_SCRIPTED,
            sound = ObjectSound(soundId = UUID.randomUUID(), gain = 1f, flags = SoundFlags.LOOP, radius = 10f),
            particles = sampleParticles(),
            position = Vec3.ZERO,
        )
        val hudChild = SimObject(
            localId = 104L,
            parentId = 103L,
            updateFlags = BeaconClassifier.FLAG_PHYSICAL,
            position = Vec3(0.1f, 0f, 0f),
        )
        val worldRoot = SimObject(
            localId = 200L,
            updateFlags = BeaconClassifier.FLAG_SCRIPTED,
            position = Vec3(20f, 10f, 20f),
        )
        val worldChild = SimObject(
            localId = 201L,
            parentId = 200L,
            updateFlags = BeaconClassifier.FLAG_PHYSICAL,
            position = Vec3(1f, 2f, 0f),
        )
        val activeSoundAndParticles = SimObject(
            localId = 202L,
            sound = ObjectSound(soundId = UUID.randomUUID(), gain = 0.8f, flags = SoundFlags.LOOP, radius = 15f),
            particles = sampleParticles(),
            position = Vec3(15f, 10f, 20f),
        )
        val stoppedSoundAndParticles = SimObject(
            localId = 203L,
            sound = ObjectSound(soundId = UUID.randomUUID(), gain = 0.8f, flags = SoundFlags.STOP, radius = 15f),
            particles = sampleParticles(),
            position = Vec3(18f, 10f, 20f),
        )
        val soundOnly = SimObject(
            localId = 204L,
            sound = ObjectSound(soundId = UUID.randomUUID(), gain = 0.9f, flags = SoundFlags.LOOP, radius = 12f),
            position = Vec3(25f, 10f, 20f),
        )
        val particleOnly = SimObject(
            localId = 205L,
            particles = sampleParticles(),
            position = Vec3(30f, 10f, 20f),
        )
        val mediaObj = SimObject(
            localId = 206L,
            mediaVersion = "x-mv:0000000001/${UUID.randomUUID()}",
            position = Vec3(35f, 10f, 20f),
        )
        val outOfRangeObj = SimObject(
            localId = 207L,
            updateFlags = BeaconClassifier.FLAG_SCRIPTED,
            sound = ObjectSound(soundId = UUID.randomUUID(), gain = 1f, flags = SoundFlags.LOOP, radius = 10f),
            particles = sampleParticles(),
            position = Vec3(150f, 10f, 20f),
        )

        for (obj in listOf(
            avatar,
            bodyAttachRoot,
            bodyAttachChild,
            hudRoot,
            hudChild,
            worldRoot,
            worldChild,
            activeSoundAndParticles,
            stoppedSoundAndParticles,
            soundOnly,
            particleOnly,
            mediaObj,
            outOfRangeObj,
        )) {
            scene.putForTest(obj)
        }

        val cam = Vec3(10f, 10f, 20f)
        val scenarios = listOf(
            Triple(setOf(BeaconCategory.SOUND), 60f, 64),
            Triple(setOf(BeaconCategory.PARTICLE), 60f, 64),
            Triple(setOf(BeaconCategory.SOUND, BeaconCategory.PARTICLE), 60f, 64),
            Triple(setOf(BeaconCategory.SCRIPTED, BeaconCategory.PHYSICAL, BeaconCategory.MEDIA), 60f, 64),
            Triple(BeaconCategory.entries.toSet(), 60f, 5),
            Triple(BeaconCategory.entries.toSet(), Float.POSITIVE_INFINITY, 5),
        )

        for ((categories, range, cap) in scenarios) {
            val expected = referenceFullScan(scene, cam, categories, range, cap)
            val actual = BeaconClassifier.collectCategoryBeacons(
                scene = scene,
                cameraPos = cam,
                enabledCategories = categories,
                maxRangeMeters = range,
                maxBeacons = cap,
            )
            assertEquals("Mismatch for categories=$categories range=$range cap=$cap", expected, actual)
            assertEquals(actual.map { it.localId }.distinct().size, actual.size)
        }

        // Verify sound+particle dedup specifically emits activeSoundAndParticles once as SOUND
        // and stoppedSoundAndParticles once as PARTICLE.
        val soundAndParticle = BeaconClassifier.collectCategoryBeacons(
            scene = scene,
            cameraPos = cam,
            enabledCategories = setOf(BeaconCategory.SOUND, BeaconCategory.PARTICLE),
            maxRangeMeters = 60f,
        ).associateBy { it.localId }
        assertEquals(BeaconCategory.SOUND, soundAndParticle[202L]?.category)
        assertEquals(BeaconCategory.PARTICLE, soundAndParticle[203L]?.category)
        assertEquals(setOf(202L, 203L, 204L, 205L), soundAndParticle.keys)
    }

    @Test
    fun boundedTopKHeapHandlesUnsortedCandidatesTiesAndSingleCap() {
        val scene = SceneStore()
        // Insert 200 physical objects in reverse distance order plus equal-distance ties.
        for (i in 200 downTo 1) {
            val dist = ((i * 37) % 100 + 1).toFloat()
            scene.putForTest(
                SimObject(
                    localId = i.toLong(),
                    updateFlags = BeaconClassifier.FLAG_PHYSICAL,
                    position = Vec3(dist, 0f, 0f),
                ),
            )
        }
        val cam = Vec3.ZERO
        val categories = setOf(BeaconCategory.PHYSICAL)
        for (cap in listOf(1, 10, BeaconClassifier.DEFAULT_MAX_BEACONS)) {
            val expected = referenceFullScan(scene, cam, categories, 200f, cap)
            val actual = BeaconClassifier.collectCategoryBeacons(
                scene = scene,
                cameraPos = cam,
                enabledCategories = categories,
                maxRangeMeters = 200f,
                maxBeacons = cap,
            )
            assertEquals("Mismatch for cap=$cap", expected, actual)
        }
    }

    @Test
    fun cachedCollectorMatchesFullScanAndReusesSingleCollectionAcrossSixtyFrames() {
        val scene = SceneStore()
        val avatar = SimObject(localId = 1L, pcode = PCode.AVATAR, position = Vec3(128f, 128f, 25f))
        scene.putForTest(avatar)
        val soundSample = ObjectSound(soundId = UUID.randomUUID(), gain = 0.7f, flags = SoundFlags.LOOP, radius = 15f)
        val particlesSample = sampleParticles()

        for (i in 2..3000) {
            val angle = i * 0.37f
            val radius = 5f + (i % 180).toFloat()
            val pos = Vec3(128f + cos(angle) * radius, 128f + sin(angle) * radius, 25f + (i % 15))
            val obj = when (i % 10) {
                0 -> SimObject(localId = i.toLong(), updateFlags = BeaconClassifier.FLAG_SCRIPTED, position = pos)

                1 -> SimObject(localId = i.toLong(), updateFlags = BeaconClassifier.FLAG_PHYSICAL, position = pos)

                2 -> SimObject(localId = i.toLong(), sound = soundSample, position = pos)

                3 -> SimObject(localId = i.toLong(), particles = particlesSample, position = pos)

                4 -> SimObject(
                    localId = i.toLong(),
                    parentId = 1L,
                    attachmentPoint = 31, // HUD attachment (must be excluded)
                    updateFlags = BeaconClassifier.FLAG_SCRIPTED,
                    position = Vec3.ZERO,
                )

                5 -> SimObject(
                    localId = i.toLong(),
                    parentId = 1L,
                    attachmentPoint = 2, // Non-HUD body attachment
                    updateFlags = BeaconClassifier.FLAG_SCRIPTED,
                    position = Vec3(0f, 0f, 0.2f),
                )

                else -> SimObject(localId = i.toLong(), position = pos)
            }
            scene.putForTest(obj)
        }

        val cam = Vec3(128f, 128f, 25f)
        val allCategories = BeaconCategory.entries.toSet()
        val allMask = BeaconCategory.maskOf(allCategories)
        val range = 128f
        val expected = referenceFullScan(scene, cam, allCategories, range, BeaconClassifier.DEFAULT_MAX_BEACONS)

        val indexed = BeaconClassifier.collectCategoryBeacons(scene, cam, allCategories, range)
        assertEquals(expected, indexed)

        // Wall-clock timing for this scenario lives in benchmarkTest
        // (BeaconClassifierBenchmarkTest); the unit test pins correctness only:
        // cached results match the full scan and 60 frames reuse one collection.
        val collector = CategoryBeaconCollector()
        for (frame in 0 until 60) {
            val cached = collector.collect(
                scene = scene,
                cameraPosX = cam.x,
                cameraPosY = cam.y,
                cameraPosZ = cam.z,
                cameraLookAtX = cam.x + 10f,
                cameraLookAtY = cam.y,
                cameraLookAtZ = cam.z,
                enabledCategoryMask = allMask,
                maxRangeMeters = range,
                maxBeacons = BeaconClassifier.DEFAULT_MAX_BEACONS,
                refreshIntervalNs = 2_000_000_000L,
                nowNanos = 1_000_000_000L + frame * 16_666_667L,
            )
            if (frame == 0) assertEquals(expected, cached)
        }
        assertEquals(1L, collector.collectionCount)
    }
}
