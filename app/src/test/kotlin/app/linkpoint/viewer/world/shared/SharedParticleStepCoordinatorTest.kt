package app.linkpoint.viewer.world.shared

import app.linkpoint.core.diagnostics.RenderDebugFilter
import app.linkpoint.core.scene.AssetBlacklistEntry
import app.linkpoint.core.scene.AssetBlacklistSnapshot
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FrustumCuller
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.ParticleEmitter
import app.linkpoint.core.scene.ParticleParams
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SharedParticleStepCoordinatorTest {
    private val defaultTex = UUID(0x1111L, 0x2222L)
    private val secondTex = UUID(0x3333L, 0x4444L)

    private fun testParams(
        textureId: UUID = defaultTex,
        emissive: Boolean = false,
        burstRate: Float = 0.25f,
        burstPartCount: Int = 2,
        partMaxAge: Float = 5f,
        startColor: FloatArray = floatArrayOf(1f, 0f, 0f, 1f),
        endColor: FloatArray = floatArrayOf(0f, 0f, 1f, 0f),
    ): ParticleParams = ParticleParams(
        partFlags = 0L,
        pattern = ParticleParams.PATTERN_DROP,
        maxAge = 0f,
        startAge = 0f,
        innerAngle = 0f,
        outerAngle = 0f,
        burstRate = burstRate,
        burstRadius = 0f,
        burstSpeedMin = 0f,
        burstSpeedMax = 0f,
        burstPartCount = burstPartCount,
        angularVelocity = Vec3.ZERO,
        partAcceleration = Vec3.ZERO,
        textureId = textureId,
        targetId = UUID(0L, 0L),
        dataFlags = (if (emissive) 0x100L else 0L) or 0x001L,
        partMaxAge = partMaxAge,
        startColor = startColor,
        endColor = endColor,
        startScaleX = 0.5f,
        startScaleY = 0.5f,
        endScaleX = 0.5f,
        endScaleY = 0.5f,
    )

    private fun testPrim(
        localId: Long,
        position: Vec3,
        particles: ParticleParams? = testParams(),
        fullId: UUID = UUID(0L, localId),
        parentId: Long = 0L,
        attachmentPoint: Int = 0,
    ): SimObject = SimObject(
        localId = localId,
        fullId = fullId,
        pcode = PCode.PRIM,
        parentId = parentId,
        attachmentPoint = attachmentPoint,
        position = position,
        rotation = Quat.IDENTITY,
        scale = Vec3(1f, 1f, 1f),
        particles = particles,
    )

    private fun testAvatar(
        localId: Long,
        position: Vec3,
        fullId: UUID = UUID(0xA000L, localId),
    ): SimObject = SimObject(
        localId = localId,
        fullId = fullId,
        pcode = PCode.AVATAR,
        position = position,
        rotation = Quat.IDENTITY,
        scale = Vec3(0.5f, 0.5f, 1.8f),
    )

    private fun forwardLookingCuller(): FrustumCuller = FrustumCuller.fromCamera(
        pose = CameraPose(
            eye = Vec3(0f, 0f, 0f),
            center = Vec3(0f, 10f, 0f),
            up = Vec3(0f, 0f, 1f),
            fovYDegrees = 60f,
        ),
        aspect = 1.5f,
        near = 0.1f,
        far = 256f,
    )

    private fun newCoordinator(): SharedParticleStepCoordinator = SharedParticleStepCoordinator { ParticleEmitter(it, seed = 1L) }

    @Test
    fun `excludes HUD attachments while emitting body attachments at resolved attachment transform`() {
        val scene = SceneStore()
        val avatar = testAvatar(localId = 100L, position = Vec3(0f, 5f, 0f))
        val hudAttachment = testPrim(
            localId = 101L,
            position = Vec3.ZERO,
            parentId = 100L,
            attachmentPoint = AttachmentPoint.HUD_TOP,
            particles = testParams(textureId = secondTex),
        )
        val bodyAttachment = testPrim(
            localId = 102L,
            position = Vec3.ZERO,
            parentId = 100L,
            attachmentPoint = 2, // Skull
            particles = testParams(textureId = defaultTex),
        )
        scene.putForTest(avatar)
        scene.putForTest(hudAttachment)
        scene.putForTest(bodyAttachment)

        val resolvedPos = Vec3(3f, 6f, 1.75f)
        val coordinator = newCoordinator()
        val result = coordinator.step(
            dt = 0.5f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = 100,
            particleStepDivisor = 1,
            frustumCuller = null,
            attachmentWorldTransform = { _, _, _, _, obj ->
                if (obj.localId == bodyAttachment.localId) resolvedPos to Quat.IDENTITY else null
            },
        )

        assertEquals(1, coordinator.activeEmitterCount)
        assertEquals(4, result.totalSprites)
        assertTrue(result.groups.containsKey(defaultTex to false))
        assertTrue(!result.groups.containsKey(secondTex to false))
        val sprites = result.groups.getValue(defaultTex to false)
        assertEquals(4, sprites.size)
        for (s in sprites) {
            assertEquals(resolvedPos.x, s.x, 1e-4f)
            assertEquals(resolvedPos.y, s.y, 1e-4f)
            assertEquals(resolvedPos.z, s.z, 1e-4f)
        }
    }

    @Test
    fun `suppresses particles for JellyDolled attachment owners`() {
        val scene = SceneStore()
        val avatar = testAvatar(localId = 200L, position = Vec3(0f, 5f, 0f))
        val bodyAttachment = testPrim(
            localId = 201L,
            position = Vec3.ZERO,
            parentId = 200L,
            attachmentPoint = 2,
        )
        scene.putForTest(avatar)
        scene.putForTest(bodyAttachment)

        val coordinator = newCoordinator()
        val result = coordinator.step(
            dt = 0.5f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = 100,
            particleStepDivisor = 1,
            frustumCuller = null,
            isJellyDolled = { it == avatar.localId },
        )

        assertEquals(0, result.totalSprites)
        assertEquals(0, coordinator.activeEmitterCount)
    }

    @Test
    fun `frustum culls emitters beyond 8m except self attachments and isolated objects`() {
        val scene = SceneStore()
        val culler = forwardLookingCuller()
        // Behind camera beyond 8m -> culled
        val behindFar = testPrim(localId = 1L, position = Vec3(0f, -15f, 0f))
        // Behind camera within 8m -> exempt by 8m near guard
        val behindNear = testPrim(localId = 2L, position = Vec3(0f, -5f, 0f))
        // Self avatar behind camera beyond 8m -> self attachment exempt from frustum culling
        val selfAvatar = testAvatar(localId = 3L, position = Vec3(0f, -15f, 0f))
        val selfAttach = testPrim(
            localId = 4L,
            position = Vec3.ZERO,
            parentId = 3L,
            attachmentPoint = 2,
        )
        scene.putForTest(behindFar)
        scene.putForTest(behindNear)
        scene.putForTest(selfAvatar)
        scene.putForTest(selfAttach)

        val coordinator = newCoordinator()
        val normalResult = coordinator.step(
            dt = 0.5f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = 100,
            particleStepDivisor = 1,
            frustumCuller = culler,
            ownLocalId = selfAvatar.localId,
        )
        // behindNear + selfAttach emit (4 sprites each); behindFar is frustum-culled.
        assertEquals(2, coordinator.activeEmitterCount)
        assertEquals(8, normalResult.totalSprites)

        // Isolating behindFar bypasses both frustum culling and showParticles=false.
        val isolatedResult = coordinator.step(
            dt = 0.5f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(showParticles = false, isolatedLocalId = behindFar.localId),
            isMouselook = false,
            maxParticles = 100,
            particleStepDivisor = 1,
            frustumCuller = culler,
            ownLocalId = selfAvatar.localId,
        )
        assertEquals(1, coordinator.activeEmitterCount)
        assertEquals(4, isolatedResult.totalSprites)
    }

    @Test
    fun `caps collected sprites at maxParticles across emitters`() {
        val scene = SceneStore()
        scene.putForTest(testPrim(localId = 10L, position = Vec3(0f, 4f, 0f), particles = testParams(burstPartCount = 3)))
        scene.putForTest(testPrim(localId = 11L, position = Vec3(1f, 4f, 0f), particles = testParams(textureId = secondTex, burstPartCount = 3)))

        val coordinator = newCoordinator()
        // Each emitter generates 6 sprites at dt=0.5f (burstRate=0.25f, burstPartCount=3); total would be 12.
        val result = coordinator.step(
            dt = 0.5f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = 7,
            particleStepDivisor = 1,
            frustumCuller = null,
        )

        assertEquals(7, result.totalSprites)
        assertEquals(7, result.groups.values.sumOf { it.size })
        assertEquals(2, coordinator.activeEmitterCount)
    }

    @Test
    fun `steps emitters beyond 16m according to particleStepDivisor`() {
        val scene = SceneStore()
        // localId = 1L at y = 20m (d2 = 400 > 256). With divisor = 3:
        // frame 1: (1 + 1) % 3 = 2 -> skipped
        // frame 2: (2 + 1) % 3 = 0 -> stepped with dt * 3 = 0.75s -> 3 bursts * 2 = 6 sprites
        val farPrim = testPrim(localId = 1L, position = Vec3(0f, 20f, 0f), particles = testParams(burstRate = 0.25f, burstPartCount = 2))
        scene.putForTest(farPrim)

        val coordinator = newCoordinator()
        val frame1 = coordinator.step(
            dt = 0.25f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = 100,
            particleStepDivisor = 3,
            frustumCuller = null,
        )
        assertEquals(0, frame1.totalSprites)
        assertEquals(1, coordinator.activeEmitterCount)

        val frame2 = coordinator.step(
            dt = 0.25f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = 100,
            particleStepDivisor = 3,
            frustumCuller = null,
        )
        assertEquals(6, frame2.totalSprites)
    }

    @Test
    fun `prunes cached emitters when particles are disabled or budget is zero`() {
        val scene = SceneStore()
        scene.putForTest(testPrim(localId = 20L, position = Vec3(0f, 5f, 0f)))

        val coordinator = newCoordinator()
        val active = coordinator.step(
            dt = 0.5f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(showParticles = true),
            isMouselook = false,
            maxParticles = 100,
            particleStepDivisor = 1,
            frustumCuller = null,
        )
        assertEquals(4, active.totalSprites)
        assertEquals(1, coordinator.activeEmitterCount)

        val disabled = coordinator.step(
            dt = 0.5f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(showParticles = false),
            isMouselook = false,
            maxParticles = 100,
            particleStepDivisor = 1,
            frustumCuller = null,
        )
        assertEquals(0, disabled.totalSprites)
        assertEquals(0, coordinator.activeEmitterCount)

        // Re-activate, then zero budget must also prune emitters.
        val reactivated = coordinator.step(
            dt = 0.5f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(showParticles = true),
            isMouselook = false,
            maxParticles = 100,
            particleStepDivisor = 1,
            frustumCuller = null,
        )
        assertEquals(4, reactivated.totalSprites)
        assertEquals(1, coordinator.activeEmitterCount)

        val zeroBudget = coordinator.step(
            dt = 0.5f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(showParticles = true),
            isMouselook = false,
            maxParticles = 0,
            particleStepDivisor = 1,
            frustumCuller = null,
        )
        assertEquals(0, zeroBudget.totalSprites)
        assertEquals(0, coordinator.activeEmitterCount)
    }

    @Test
    fun `replaces cached emitter when startColor or endColor changes`() {
        val scene = SceneStore()
        val redParams = testParams(startColor = floatArrayOf(1f, 0f, 0f, 1f))
        scene.putForTest(testPrim(localId = 30L, position = Vec3(0f, 5f, 0f), particles = redParams))

        val coordinator = newCoordinator()
        val first = coordinator.step(
            dt = 0.25f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = 100,
            particleStepDivisor = 1,
            frustumCuller = null,
        )
        assertEquals(2, first.totalSprites)
        // At dt = 0.25f with partMaxAge = 5f (t = 0.05f), red interpolates from 1f -> 0f to 0.95f.
        assertEquals(0.95f, first.groups.getValue(defaultTex to false).first().r, 1e-4f)

        // Update only startColor contents on the same localId.
        val greenParams = redParams.copy(startColor = floatArrayOf(0f, 1f, 0f, 1f))
        scene.putForTest(testPrim(localId = 30L, position = Vec3(0f, 5f, 0f), particles = greenParams))

        val second = coordinator.step(
            dt = 0.25f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = 100,
            particleStepDivisor = 1,
            frustumCuller = null,
        )
        // Fresh emitter has only 2 sprites (not 4 accumulated from old emitter) and uses green color.
        assertEquals(2, second.totalSprites)
        val sprite = second.groups.getValue(defaultTex to false).first()
        assertEquals(0f, sprite.r, 1e-4f)
        assertEquals(0.95f, sprite.g, 1e-4f)

        // Update only endColor contents on the same localId -> must also replace cached emitter.
        val endColorParams = greenParams.copy(endColor = floatArrayOf(1f, 0f, 0f, 0f))
        scene.putForTest(testPrim(localId = 30L, position = Vec3(0f, 5f, 0f), particles = endColorParams))

        val third = coordinator.step(
            dt = 0.25f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = 100,
            particleStepDivisor = 1,
            frustumCuller = null,
        )
        assertEquals(2, third.totalSprites)
        val thirdSprite = third.groups.getValue(defaultTex to false).first()
        assertEquals(0.05f, thirdSprite.r, 1e-4f)
        assertEquals(0.95f, thirdSprite.g, 1e-4f)
    }

    @Test
    fun `filters invisible textures, blacklisted textures, and derendered objects`() {
        val scene = SceneStore()
        val invisiblePrim = testPrim(
            localId = 40L,
            position = Vec3(0f, 5f, 0f),
            particles = testParams(textureId = AvatarTextureSlots.IMG_INVISIBLE),
        )
        val blacklistedTexPrim = testPrim(
            localId = 41L,
            position = Vec3(0f, 5f, 0f),
            particles = testParams(textureId = secondTex),
        )
        val derenderedUuid = UUID(0L, 42L)
        val derenderedPrim = testPrim(
            localId = 42L,
            position = Vec3(0f, 5f, 0f),
            fullId = derenderedUuid,
            particles = testParams(textureId = defaultTex),
        )
        val visiblePrim = testPrim(
            localId = 43L,
            position = Vec3(0f, 5f, 0f),
            particles = testParams(textureId = defaultTex),
        )
        scene.putForTest(invisiblePrim)
        scene.putForTest(blacklistedTexPrim)
        scene.putForTest(derenderedPrim)
        scene.putForTest(visiblePrim)

        val blacklist = AssetBlacklistSnapshot(
            temporaryEntries = listOf(
                AssetBlacklistEntry(secondTex, "BlockedTex", AssetBlacklistType.TEXTURE, "Test", 0L),
                AssetBlacklistEntry(derenderedUuid, "BlockedObj", AssetBlacklistType.OBJECT, "Test", 0L),
            ),
        )

        val coordinator = newCoordinator()
        val result = coordinator.step(
            dt = 0.5f,
            scene = scene,
            camX = 0f,
            camY = 0f,
            camZ = 0f,
            drawDistanceMeters = 128f,
            filter = RenderDebugFilter(),
            isMouselook = false,
            maxParticles = 100,
            particleStepDivisor = 1,
            frustumCuller = null,
            assetBlacklist = blacklist,
        )

        assertEquals(1, coordinator.activeEmitterCount)
        assertEquals(4, result.totalSprites)

        coordinator.clear()
        assertEquals(0, coordinator.activeEmitterCount)
    }
}
