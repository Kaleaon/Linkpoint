package app.linkpoint.core

import app.linkpoint.core.env.PrecipitationKind
import app.linkpoint.core.env.WeatherEngine
import app.linkpoint.core.env.WeatherPreset
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.scene.AltitudeRelation
import app.linkpoint.core.scene.AvatarPoseState
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.core.scene.AvatarRig
import app.linkpoint.core.scene.BoneRotationDeg
import app.linkpoint.core.scene.CinematicLook
import app.linkpoint.core.scene.CinematicLookSettings
import app.linkpoint.core.scene.MiniMapNavigation
import app.linkpoint.core.scene.MiniMapRelationshipKind
import app.linkpoint.core.scene.MiniMapZoom
import app.linkpoint.core.scene.PhotoLookFilter
import app.linkpoint.core.scene.PosePreset
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.core.scene.ToneMapperCurve
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WaypointTarget
import app.linkpoint.core.tools.RlvaEffect
import app.linkpoint.core.tools.RlvaEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs

class WeatherAndNavigationTest {

    @Test
    fun `weather engine evaluates presets, underwater suppression, and solid roof shelter culling`() {
        val clear = WeatherEngine.evaluate(
            settings = WeatherPreset.CLEAR.toSettings(),
            cameraEye = Vec3(128f, 128f, 30f),
            waterHeight = 20f,
            timeSeconds = 1.0f,
            overheadRoofDetected = false,
        )
        assertFalse(clear.isPrecipitationVisible)
        assertEquals(PrecipitationKind.NONE, clear.precipitationKind)

        val storm = WeatherEngine.evaluate(
            settings = WeatherPreset.THUNDERSTORM.toSettings(),
            cameraEye = Vec3(128f, 128f, 30f),
            waterHeight = 20f,
            timeSeconds = 3.5f,
            overheadRoofDetected = false,
        )
        assertTrue(storm.isPrecipitationVisible)
        assertEquals(PrecipitationKind.RAIN, storm.precipitationKind)
        assertTrue(storm.activeDensity > 0.5f)
        assertFalse(storm.sheltered)
        assertFalse(storm.underwater)

        val underwater = WeatherEngine.evaluate(
            settings = WeatherPreset.THUNDERSTORM.toSettings(),
            cameraEye = Vec3(128f, 128f, 12f),
            waterHeight = 20f,
            timeSeconds = 3.5f,
            overheadRoofDetected = false,
        )
        assertTrue(underwater.underwater)
        assertFalse(underwater.isPrecipitationVisible)

        // Solid roof directly above camera shelters from rain
        val solidRoof = SimObject(
            localId = 101L,
            fullId = UUID.randomUUID(),
            position = Vec3(128f, 128f, 34f),
            scale = Vec3(12f, 12f, 0.5f),
            updateFlags = 0L,
        )
        val isShelteredByRoof = WeatherEngine.isCameraSheltered(
            cameraEye = Vec3(128f, 128f, 30f),
            nearbyObjects = listOf(solidRoof),
            waterHeight = 20f,
        )
        val sheltered = WeatherEngine.evaluate(
            settings = WeatherPreset.THUNDERSTORM.toSettings(shelterCullingEnabled = true),
            cameraEye = Vec3(128f, 128f, 30f),
            waterHeight = 20f,
            timeSeconds = 3.5f,
            overheadRoofDetected = isShelteredByRoof,
        )
        assertTrue(sheltered.sheltered)
        assertFalse(sheltered.isPrecipitationVisible)

        // Phantom roof (FLAG_PHANTOM = 0x0400) must NOT block rain
        val phantomRoof = solidRoof.copy(localId = 102L, updateFlags = 0x0400L)
        val isShelteredByPhantom = WeatherEngine.isCameraSheltered(
            cameraEye = Vec3(128f, 128f, 30f),
            nearbyObjects = listOf(phantomRoof),
            waterHeight = 20f,
        )
        val unsheltered = WeatherEngine.evaluate(
            settings = WeatherPreset.THUNDERSTORM.toSettings(shelterCullingEnabled = true),
            cameraEye = Vec3(128f, 128f, 30f),
            waterHeight = 20f,
            timeSeconds = 3.5f,
            overheadRoofDetected = isShelteredByPhantom,
        )
        assertFalse(unsheltered.sheltered)
        assertTrue(unsheltered.isPrecipitationVisible)

        val snow = WeatherEngine.evaluate(
            settings = WeatherPreset.BLIZZARD.toSettings(),
            cameraEye = Vec3(128f, 128f, 30f),
            waterHeight = 20f,
            timeSeconds = 5.0f,
            overheadRoofDetected = false,
        )
        assertEquals(PrecipitationKind.SNOW, snow.precipitationKind)
        assertTrue(snow.isPrecipitationVisible)
        assertTrue(snow.swayAmplitudeMeters > 0f)
    }

    @Test
    fun `cinematic look resolves filter presets, tone mapping, and DoF bokeh scale`() {
        val defaultGrade = CinematicLook.resolve(CinematicLookSettings.DEFAULT)
        assertFalse(defaultGrade.active)
        assertFalse(defaultGrade.dofEnabled)
        assertEquals(2.8f, defaultGrade.dofApertureFStop, 1e-4f)
        assertEquals(1.0f, defaultGrade.dofCocScale, 1e-4f)

        val noirStudio = CinematicLook.resolve(
            CinematicLookSettings(
                lookFilter = PhotoLookFilter.NOIR,
                toneMapper = ToneMapperCurve.ACES,
                exposureEv = 0.25f,
                contrast = 1.1f,
                saturation = 1.0f,
                dofEnabled = true,
                dofFocusDistanceMeters = 3.2f,
                dofApertureFStop = 1.4f,
                isolateSelfOnly = true,
                studioBackdrop = StudioBackdropMode.STUDIO_BLACK,
            ),
        )
        assertTrue(noirStudio.active)
        assertTrue(noirStudio.dofEnabled)
        assertEquals(ToneMapperCurve.ACES, noirStudio.toneMapper)
        assertTrue("Noir filter must strongly desaturate", noirStudio.saturation < 0.1f)
        assertEquals(1.4f, noirStudio.dofApertureFStop, 1e-4f)
        assertTrue("Wide aperture f/1.4 must yield strong CoC bokeh scale", noirStudio.dofCocScale >= 1.9f)
        assertEquals(2.0f, noirStudio.dofCocScale, 1e-4f)

        val clampedWide = CinematicLook.resolve(CinematicLookSettings(dofEnabled = true, dofApertureFStop = 0.5f))
        assertEquals(1.4f, clampedWide.dofApertureFStop, 1e-4f)
        assertEquals(2.0f, clampedWide.dofCocScale, 1e-4f)

        val clampedNarrow = CinematicLook.resolve(CinematicLookSettings(dofEnabled = true, dofApertureFStop = 22f))
        assertEquals(16f, clampedNarrow.dofApertureFStop, 1e-4f)
        assertEquals(0.18f, clampedNarrow.dofCocScale, 1e-4f)
    }

    @Test
    fun `avatar poser mirrors limbs, overrides AvatarRig pose matrices, and serializes presets`() {
        var state = AvatarPoseState(enabled = true, mirrorSymmetry = true)
        state = AvatarPoser.withBoneRotation(
            state = state,
            boneName = "mShoulderLeft",
            rotation = BoneRotationDeg(pitchDeg = 20f, yawDeg = 35f, rollDeg = -15f),
        )
        val rightRot = state.rotations["mShoulderRight"]
        assertNotNull("Mirror symmetry must populate paired right shoulder", rightRot)
        assertEquals(20f, rightRot!!.pitchDeg, 1e-3f)
        assertEquals(-35f, rightRot.yawDeg, 1e-3f)
        assertEquals(15f, rightRot.rollDeg, 1e-3f)

        val quats = AvatarPoser.toQuaternionMap(state)
        val basePose = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT)
        val posed = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT, poserOverrides = quats)
        assertNotEquals(
            basePose.jointRotation("mShoulderLeft"),
            posed.jointRotation("mShoulderLeft"),
        )

        val custom = listOf(
            PosePreset(
                id = "custom1",
                name = "Runway",
                rotations = state.rotations,
                builtIn = false,
            ),
        )
        val encoded = AvatarPoser.serializePresets(custom)
        val decoded = AvatarPoser.parsePresets(encoded)
        assertEquals(1, decoded.size)
        assertEquals("Runway", decoded.first().name)
        assertEquals(20f, decoded.first().rotations["mShoulderLeft"]!!.pitchDeg, 1e-3f)
    }

    @Test
    fun `minimap projects round-trip coordinates, classifies avatar altitude pips, and solves autopilot`() {
        // Round-trip projection in North-up and Camera-rotated modes
        for (rotated in listOf(false, true)) {
            val yaw = if (rotated) (PI / 3.0).toFloat() else 0f
            val (u, v) = MiniMapNavigation.projectToNormalized(
                worldX = 148f,
                worldY = 110f,
                centerX = 128f,
                centerY = 128f,
                zoom = MiniMapZoom.STANDARD_128M,
                rotateWithCamera = rotated,
                cameraYawRad = yaw,
            )
            val (rx, ry) = MiniMapNavigation.normalizedTapToRegionCoord(
                u = u,
                v = v,
                centerX = 128f,
                centerY = 128f,
                zoom = MiniMapZoom.STANDARD_128M,
                rotateWithCamera = rotated,
                cameraYawRad = yaw,
            )
            assertEquals(148f, rx, 0.25f)
            assertEquals(110f, ry, 0.25f)
        }

        val selfId = UUID.randomUUID()
        val avatars = listOf(
            NearbyAvatar(selfId, "Self", 128, 128, 25, 0.0),
            NearbyAvatar(UUID.randomUUID(), "SkyWalker", 132, 130, 40, 15.0),
            NearbyAvatar(UUID.randomUUID(), "Neighbor", 130, 129, 25, 2.2),
            NearbyAvatar(UUID.randomUUID(), "Diver", 125, 125, 10, 15.5),
        )
        val pips = MiniMapNavigation.buildAvatarPips(avatars, selfId, selfZ = 25f)
        assertEquals(3, pips.size)
        assertEquals(AltitudeRelation.ABOVE, pips.first { it.name == "SkyWalker" }.altitude)
        assertEquals(AltitudeRelation.LEVEL, pips.first { it.name == "Neighbor" }.altitude)
        assertEquals(AltitudeRelation.BELOW, pips.first { it.name == "Diver" }.altitude)

        val step = MiniMapNavigation.solveAutopilotStep(
            selfPos = Vec3(128f, 128f, 25f),
            target = WaypointTarget(128f, 148f, 25f, "North Plaza"),
        )
        assertFalse(step.arrived)
        assertTrue(step.moveForward)
        assertEquals("N", step.cardinal)
        assertEquals(20f, step.distanceMeters, 0.2f)

        val arrived = MiniMapNavigation.solveAutopilotStep(
            selfPos = Vec3(128f, 147.5f, 25f),
            target = WaypointTarget(128f, 148f, 25f),
        )
        assertTrue(arrived.arrived)
        assertFalse(arrived.moveForward)
    }

    @Test
    fun `minimap classifies friend blocked and resident pips and hit-tests across zoom and rotation`() {
        val selfId = UUID.randomUUID()
        val friendId = UUID.randomUUID()
        val blockedId = UUID.randomUUID()
        val blockedFriendId = UUID.randomUUID()
        val residentId = UUID.randomUUID()

        val avatars = listOf(
            NearbyAvatar(selfId, "Self", 128, 128, 25, 0.0),
            NearbyAvatar(friendId, "Maya Chen", 140, 146, 30, 21.6),
            NearbyAvatar(blockedId, "Spammer", 128, 108, 25, 20.0),
            NearbyAvatar(blockedFriendId, "Muted Friend", 116, 128, 20, 12.0),
            NearbyAvatar(residentId, "Alex", 150, 128, 25, 22.0),
            NearbyAvatar(UUID.randomUUID(), "OffCanvas", 250, 250, 25, 172.0),
        )
        val pips = MiniMapNavigation.buildAvatarPips(
            nearby = avatars,
            selfId = selfId,
            selfZ = 25f,
            friendIds = setOf(friendId, blockedFriendId),
            mutedIds = setOf(blockedId, blockedFriendId),
        )
        assertEquals(5, pips.size)
        assertEquals(MiniMapRelationshipKind.FRIEND, pips.first { it.id == friendId }.relationship)
        assertEquals(AltitudeRelation.ABOVE, pips.first { it.id == friendId }.altitude)
        assertEquals(MiniMapRelationshipKind.BLOCKED, pips.first { it.id == blockedId }.relationship)
        assertEquals(MiniMapRelationshipKind.BLOCKED, pips.first { it.id == blockedFriendId }.relationship)
        assertEquals(MiniMapRelationshipKind.RESIDENT, pips.first { it.id == residentId }.relationship)

        val canvasSize = 160f
        for (zoom in MiniMapZoom.entries) {
            for (rotated in listOf(false, true)) {
                val yaw = if (rotated) 0.85f else 0f
                val targetPip = pips.first { it.id == friendId }
                val (u, v) = MiniMapNavigation.projectToNormalized(
                    worldX = targetPip.x,
                    worldY = targetPip.y,
                    centerX = 128f,
                    centerY = 128f,
                    zoom = zoom,
                    rotateWithCamera = rotated,
                    cameraYawRad = yaw,
                )
                val hit = MiniMapNavigation.hitTestPip(
                    pips = pips,
                    tapX = u * canvasSize + 4f,
                    tapY = v * canvasSize - 3f,
                    canvasWidth = canvasSize,
                    canvasHeight = canvasSize,
                    centerX = 128f,
                    centerY = 128f,
                    zoom = zoom,
                    rotateWithCamera = rotated,
                    cameraYawRad = yaw,
                    hitRadiusPx = 24f,
                )
                assertEquals("Expected hit for $zoom rotated=$rotated", friendId, hit?.id)
            }
        }

        // Empty-terrain tap far from all pips returns null
        val miss = MiniMapNavigation.hitTestPip(
            pips = pips,
            tapX = 8f,
            tapY = 8f,
            canvasWidth = canvasSize,
            canvasHeight = canvasSize,
            centerX = 128f,
            centerY = 128f,
            zoom = MiniMapZoom.STANDARD_128M,
            rotateWithCamera = false,
            cameraYawRad = 0f,
            hitRadiusPx = 12f,
        )
        assertNull("Tap on empty terrain should not hit a pip", miss)

        // Backdrop transform aligns any world point with projectToNormalized across zoom and rotation
        for (zoom in MiniMapZoom.entries) {
            for (rotated in listOf(false, true)) {
                val yaw = if (rotated) 1.15f else 0f
                val centerX = 112f
                val centerY = 148f
                val transform = MiniMapNavigation.computeBackdropTransform(
                    centerX = centerX,
                    centerY = centerY,
                    zoom = zoom,
                    rotateWithCamera = rotated,
                    cameraYawRad = yaw,
                )
                val wx = 140f
                val wy = 164f
                val localDx = (wx - 128f) / MiniMapNavigation.REGION_SIZE_METERS
                val localDy = (128f - wy) / MiniMapNavigation.REGION_SIZE_METERS
                val rad = transform.rotationDeg * (PI / 180.0)
                val cosR = kotlin.math.cos(rad).toFloat()
                val sinR = kotlin.math.sin(rad).toFloat()
                val sx = localDx * transform.scale
                val sy = localDy * transform.scale
                val mappedU = 0.5f + (sx * cosR - sy * sinR) + transform.translationFractionX
                val mappedV = 0.5f + (sx * sinR + sy * cosR) + transform.translationFractionY
                val (expectedU, expectedV) = MiniMapNavigation.projectToNormalized(
                    worldX = wx,
                    worldY = wy,
                    centerX = centerX,
                    centerY = centerY,
                    zoom = zoom,
                    rotateWithCamera = rotated,
                    cameraYawRad = yaw,
                )
                assertEquals("Backdrop U alignment for $zoom rotated=$rotated", expectedU, mappedU, 1e-4f)
                assertEquals("Backdrop V alignment for $zoom rotated=$rotated", expectedV, mappedV, 1e-4f)
            }
        }
    }

    @Test
    fun `rlva engine enforces 3_4+ rules and parses shared folder inventory queries`() {
        val rlva = RlvaEngine()
        rlva.enabled = true
        val collarId = UUID.randomUUID()

        rlva.processCommand(
            objectId = collarId,
            objectName = "TestCollar",
            rawMessage = "@fly=n,showminimap=n,shownames=n,showloc=n,camdistmax:4.5=n,sendim=n,recvim=n",
        )
        assertFalse(rlva.canFly())
        assertFalse(rlva.canShowMinimap())
        assertFalse(rlva.canShowNames())
        assertFalse(rlva.canShowLocation())
        assertFalse(rlva.canSendIm())
        assertFalse(rlva.canReceiveIm())
        assertEquals(4.5f, rlva.maxCameraDistanceMeters() ?: -1f, 1e-3f)

        val effects = rlva.processCommand(
            objectId = collarId,
            objectName = "TestCollar",
            rawMessage = "@getinv=42,getinvworn:Outfits/Formal=99",
        )
        val invQuery = effects.filterIsInstance<RlvaEffect.QuerySharedFolder>()
        assertEquals(2, invQuery.size)
        assertEquals(42, invQuery[0].channel)
        assertEquals("", invQuery[0].subPath)
        assertFalse(invQuery[0].includeWornState)
        assertEquals(99, invQuery[1].channel)
        assertEquals("Outfits/Formal", invQuery[1].subPath)
        assertTrue(invQuery[1].includeWornState)

        rlva.processCommand(collarId, "TestCollar", "@clear")
        assertTrue(rlva.canFly())
        assertTrue(rlva.canShowMinimap())
        assertNull(rlva.maxCameraDistanceMeters())
        assertTrue(abs(0f) < 1f)
    }
}
