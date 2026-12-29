package app.linkpoint.core

import app.linkpoint.core.image.J2kImage
import app.linkpoint.core.image.TextureOps
import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.mock.Wire
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.PacketCodec
import app.linkpoint.core.net.PacketFlags
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Unit tests for full avatar loading: AvatarAppearance / AvatarAnimation wire decoding,
 * Bakes on Mesh (BoM) texture resolution & classic-slot hiding, articulated system body mesh,
 * skeleton rig & attachment anchors, CPU linear-blend skinning, and alpha-mask detection.
 */
class AvatarSystemTest {

    private fun face(texId: UUID) = FaceAppearance(texId, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)

    private fun simpleTextureEntryBytes(defaultId: UUID, slot: Int, slotId: UUID): ByteArray {
        val w = WireWriter()
        w.uuid(defaultId)
        // SL TextureEntry face mask: big-endian 7-bit varint where bit `slot` is set.
        val mask = 1L shl slot
        val groups = ArrayList<Int>()
        var rem = mask
        do {
            groups += (rem and 0x7FL).toInt()
            rem = rem ushr 7
        } while (rem != 0L)
        for (i in groups.indices.reversed()) {
            val cont = if (i > 0) 0x80 else 0
            w.u8(groups[i] or cont)
        }
        w.uuid(slotId)
        w.u8(0) // end of texture id overrides
        // default RGBA color (4 bytes, inverted alpha) + end
        w.u8(0)
        w.u8(0)
        w.u8(0)
        w.u8(0)
        w.u8(0)
        // repeatS (float), repeatT (float), offsetS (i16), offsetT (i16), rotation (i16), material (u8), media (u8), glow (u8)
        w.f32(1f)
        w.u8(0)
        w.f32(1f)
        w.u8(0)
        w.u16(0)
        w.u8(0)
        w.u16(0)
        w.u8(0)
        w.u16(0)
        w.u8(0)
        w.u8(0)
        w.u8(0)
        w.u8(0)
        w.u8(0)
        w.u8(0)
        w.u8(0)
        return w.toByteArray()
    }

    @Test
    fun avatarAppearanceWireDecodesIntoSceneStore() {
        val avatarId = UUID.randomUUID()
        val bakedUpper = UUID.randomUUID()
        val teBytes = simpleTextureEntryBytes(FaceAppearance.BLANK_ID, AvatarTextureSlots.UPPER_BAKED, bakedUpper)

        val w = WireWriter()
        // Sender block
        w.uuid(avatarId)
        w.u8(0) // IsTrial
        // ObjectData block (Variable 2)
        w.u16(teBytes.size)
        w.bytes(teBytes)
        // VisualParam block (Variable: 1-byte count + count * u8)
        w.u8(3)
        w.u8(128)
        w.u8(64)
        w.u8(200)
        // AppearanceData block (Variable: 1-byte count + AppearanceVersion, CofVersion, Flags)
        w.u8(1)
        w.u8(5)
        w.s32(42)
        w.u32(0L)
        // AppearanceHover block (Variable: 1-byte count + Vec3)
        w.u8(1)
        w.f32(0f)
        w.f32(0f)
        w.f32(0.15f)

        val parsed = Messages.parse(Msg.AvatarAppearance, w.toByteArray())
        assertTrue("Expected AvatarAppearance, got $parsed", parsed is Incoming.AvatarAppearance)
        val msg = parsed as Incoming.AvatarAppearance
        assertEquals(avatarId, msg.avatarId)
        assertEquals(5, msg.appearanceVersion)
        assertEquals(42, msg.cofVersion)
        assertEquals(0.15f, msg.hoverHeight.z, 1e-5f)
        assertEquals(3, msg.visualParams.size)

        val store = SceneStore()
        store.applyAvatarAppearance(msg.avatarId, msg.textureEntry, msg.visualParams, msg.appearanceVersion, msg.cofVersion, msg.hoverHeight)
        val state = store.avatarAppearance(avatarId)
        assertNotNull(state)
        assertEquals(bakedUpper, AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.UPPER_BAKED, state, null))
        assertEquals(0.15f, state!!.hoverHeight.z, 1e-5f)
    }

    @Test
    fun avatarAnimationWireDecodesAndClassifiesPosture() {
        val avatarId = UUID.randomUUID()
        val walkAnim = UUID.fromString("6ed24bd8-91aa-4b12-ccc7-c97c857ab4e0")
        val sitAnim = UUID.fromString("1a5fe8ac-a804-8a5d-7cbd-56bd83184568")

        val w = WireWriter()
        w.uuid(avatarId)
        w.u8(2) // AnimationList count
        w.uuid(walkAnim)
        w.s32(1)
        w.uuid(sitAnim)
        w.s32(2)
        w.u8(0) // AnimationSourceList
        w.u8(0) // PhysicalAvatarEventList

        val parsed = Messages.parse(Msg.AvatarAnimation, w.toByteArray())
        assertTrue("Expected AvatarAnimation, got $parsed", parsed is Incoming.AvatarAnimation)
        val msg = parsed as Incoming.AvatarAnimation
        assertEquals(avatarId, msg.avatarId)
        assertEquals(listOf(walkAnim, sitAnim), msg.animations)
        // Sit has higher posture priority than walk.
        assertEquals(AvatarMotionPose.SIT, AvatarAnimations.classify(msg.animations, 0f))
        assertEquals(AvatarMotionPose.WALK, AvatarAnimations.classify(listOf(walkAnim), 0f))
        assertEquals(AvatarMotionPose.RUN, AvatarAnimations.classify(emptyList(), 5.0f))
        assertEquals(AvatarMotionPose.STAND, AvatarAnimations.classify(emptyList(), 0.0f))
    }

    @Test
    fun bakesOnMeshResolutionAndClassicAutoHide() {
        val avatarId = UUID.randomUUID()
        val headTex = UUID.randomUUID()
        val upperTex = UUID.randomUUID()
        val lowerFallback = UUID.randomUUID()

        val avatarTe = TextureEntry(
            face(FaceAppearance.BLANK_ID),
            mapOf(
                AvatarTextureSlots.HEAD_BAKED to face(headTex),
                AvatarTextureSlots.UPPER_BAKED to face(upperTex),
                AvatarTextureSlots.LOWER_PANTS to face(lowerFallback),
                AvatarTextureSlots.EYES_BAKED to face(AvatarTextureSlots.IMG_INVISIBLE),
            ),
        )
        val state = AvatarAppearanceState(avatarId, textures = avatarTe)

        val resolvedHead = AvatarAppearanceResolver.resolveTexture(AvatarTextureSlots.BOM_HEAD, state, null)
        assertTrue(resolvedHead.isBom)
        assertFalse(resolvedHead.isInvisible)
        assertEquals(headTex, resolvedHead.textureId)
        assertEquals(AvatarTextureSlots.HEAD_BAKED, resolvedHead.bomSlot)

        // Fallback to classic layer slot when baked slot isn't present.
        val resolvedLower = AvatarAppearanceResolver.resolveTexture(AvatarTextureSlots.BOM_LOWER, state, null)
        assertTrue(resolvedLower.isBom)
        assertEquals(lowerFallback, resolvedLower.textureId)

        // Baked slot carrying IMG_INVISIBLE marks invisible.
        val resolvedEyes = AvatarAppearanceResolver.resolveTexture(AvatarTextureSlots.BOM_EYES, state, null)
        assertTrue(resolvedEyes.isBom)
        assertTrue(resolvedEyes.isInvisible)
        assertNull(resolvedEyes.textureId)

        // Direct IMG_INVISIBLE and Second Life TEXTURE_TRANSPARENT (8dcd4a48-...) on attachment/prim faces.
        val resolvedCut = AvatarAppearanceResolver.resolveTexture(AvatarTextureSlots.IMG_INVISIBLE, state, null)
        assertFalse(resolvedCut.isBom)
        assertTrue(resolvedCut.isInvisible)
        assertTrue(AvatarTextureSlots.isInvisibleTexture(AvatarTextureSlots.IMG_INVISIBLE))
        assertTrue(AvatarTextureSlots.isInvisibleTexture(AvatarTextureSlots.IMG_TRANSPARENT))
        assertFalse(AvatarTextureSlots.isInvisibleTexture(headTex))

        val resolvedTransparent = AvatarAppearanceResolver.resolveTexture(AvatarTextureSlots.IMG_TRANSPARENT, state, null)
        assertFalse(resolvedTransparent.isBom)
        assertTrue(resolvedTransparent.isInvisible)
        assertNull(resolvedTransparent.textureId)

        val transparentBakedState = AvatarAppearanceState(
            avatarId,
            textures = TextureEntry(
                face(FaceAppearance.BLANK_ID),
                mapOf(AvatarTextureSlots.HEAD_BAKED to face(AvatarTextureSlots.IMG_TRANSPARENT)),
            ),
        )
        val resolvedBomTransparent = AvatarAppearanceResolver.resolveTexture(AvatarTextureSlots.BOM_HEAD, transparentBakedState, null)
        assertTrue(resolvedBomTransparent.isBom)
        assertTrue(resolvedBomTransparent.isInvisible)
        assertNull(resolvedBomTransparent.textureId)

        // BoM mesh body referencing BOM_UPPER + BOM_LOWER auto-hides those classic body slots.
        val meshBody = SimObject(
            localId = 200L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            pcode = PCode.PRIM,
            position = Vec3.ZERO,
            rotation = Quat.IDENTITY,
            scale = Vec3(1f, 1f, 1f),
            params = PrimParams(),
            textures = TextureEntry(
                face(FaceAppearance.BLANK_ID),
                mapOf(0 to face(AvatarTextureSlots.BOM_UPPER), 1 to face(AvatarTextureSlots.BOM_LOWER)),
            ),
            attachmentPoint = 2,
        )
        val hidden = AvatarAppearanceResolver.hiddenClassicSlots(listOf(meshBody))
        assertTrue(AvatarTextureSlots.UPPER_BAKED in hidden)
        assertTrue(AvatarTextureSlots.LOWER_BAKED in hidden)
        assertFalse(AvatarTextureSlots.HEAD_BAKED in hidden)
    }

    @Test
    fun avatarTextureSlotsMatchSecondLifeETextureIndexWireNumbers() {
        // Classic layer slots per LLAvatarAppearanceDefines::ETextureIndex.
        assertEquals(0, AvatarTextureSlots.HEAD_BODYPAINT)
        assertEquals(1, AvatarTextureSlots.UPPER_SHIRT)
        assertEquals(2, AvatarTextureSlots.LOWER_PANTS)
        assertEquals(3, AvatarTextureSlots.EYES_IRIS)
        assertEquals(4, AvatarTextureSlots.HAIR)
        assertEquals(5, AvatarTextureSlots.UPPER_BODYPAINT)
        assertEquals(6, AvatarTextureSlots.LOWER_BODYPAINT)
        assertEquals(18, AvatarTextureSlots.SKIRT)

        // All 11 server-side baked / Bakes on Mesh slots per ETextureIndex.
        val expectedBomChannels = listOf(
            AvatarTextureSlots.BOM_HEAD to 8,
            AvatarTextureSlots.BOM_UPPER to 9,
            AvatarTextureSlots.BOM_LOWER to 10,
            AvatarTextureSlots.BOM_EYES to 11,
            AvatarTextureSlots.BOM_SKIRT to 19,
            AvatarTextureSlots.BOM_HAIR to 20,
            AvatarTextureSlots.BOM_LEFTARM to 40,
            AvatarTextureSlots.BOM_LEFTLEG to 41,
            AvatarTextureSlots.BOM_AUX1 to 42,
            AvatarTextureSlots.BOM_AUX2 to 43,
            AvatarTextureSlots.BOM_AUX3 to 44,
        )
        assertEquals(expectedBomChannels.size, AvatarTextureSlots.BOM_UUID_TO_SLOT.size)

        val bakedTexturesByRawIndex = expectedBomChannels.associate { (_, rawIdx) ->
            rawIdx to UUID.randomUUID()
        }
        val avatarTe = TextureEntry(
            face(FaceAppearance.BLANK_ID),
            bakedTexturesByRawIndex.mapValues { (_, texId) -> face(texId) },
        )
        val state = AvatarAppearanceState(UUID.randomUUID(), textures = avatarTe)

        for ((bomUuid, rawIdx) in expectedBomChannels) {
            assertEquals("BOM_UUID_TO_SLOT mismatch for face $rawIdx", rawIdx, AvatarTextureSlots.BOM_UUID_TO_SLOT[bomUuid])
            assertTrue("Expected isBomSentinel=true for face $rawIdx", AvatarTextureSlots.isBomSentinel(bomUuid))
            val resolved = AvatarAppearanceResolver.resolveTexture(bomUuid, state, null)
            assertTrue("Expected isBom=true for face $rawIdx", resolved.isBom)
            assertFalse("Expected isInvisible=false for face $rawIdx", resolved.isInvisible)
            assertEquals("Expected bomSlot=$rawIdx", rawIdx, resolved.bomSlot)
            assertEquals("Expected resolved texture for raw ETextureIndex $rawIdx", bakedTexturesByRawIndex[rawIdx], resolved.textureId)
        }
        assertFalse(AvatarTextureSlots.isBomSentinel(null))
        assertFalse(AvatarTextureSlots.isBomSentinel(FaceAppearance.NULL_ID))
        assertFalse(AvatarTextureSlots.isBomSentinel(FaceAppearance.BLANK_ID))
        assertFalse(AvatarTextureSlots.isBomSentinel(AvatarTextureSlots.IMG_INVISIBLE))
        assertFalse(AvatarTextureSlots.isBomSentinel(AvatarTextureSlots.IMG_TRANSPARENT))
        assertFalse(AvatarTextureSlots.isBomSentinel(AvatarTextureSlots.IMG_DEFAULT_AVATAR))
        assertFalse(AvatarTextureSlots.isBomSentinel(UUID.randomUUID()))

        // Classic fallback resolution against raw ETextureIndex face numbers (legacy OpenSim grids).
        val classicFallbacks = listOf(
            Triple(AvatarTextureSlots.BOM_HEAD, 0, UUID.randomUUID()),
            Triple(AvatarTextureSlots.BOM_UPPER, 1, UUID.randomUUID()), // UPPER_SHIRT
            Triple(AvatarTextureSlots.BOM_UPPER, 5, UUID.randomUUID()), // UPPER_BODYPAINT
            Triple(AvatarTextureSlots.BOM_LOWER, 2, UUID.randomUUID()), // LOWER_PANTS
            Triple(AvatarTextureSlots.BOM_LOWER, 6, UUID.randomUUID()), // LOWER_BODYPAINT
            Triple(AvatarTextureSlots.BOM_EYES, 3, UUID.randomUUID()), // EYES_IRIS
            Triple(AvatarTextureSlots.BOM_HAIR, 4, UUID.randomUUID()), // HAIR
            Triple(AvatarTextureSlots.BOM_SKIRT, 18, UUID.randomUUID()), // SKIRT
        )
        for ((bomUuid, rawClassicIdx, texId) in classicFallbacks) {
            val fallbackState = AvatarAppearanceState(
                UUID.randomUUID(),
                textures = TextureEntry(face(FaceAppearance.BLANK_ID), mapOf(rawClassicIdx to face(texId))),
            )
            val resolved = AvatarAppearanceResolver.resolveTexture(bomUuid, fallbackState, null)
            assertTrue("Expected isBom=true for classic fallback $rawClassicIdx", resolved.isBom)
            assertEquals("Expected classic fallback texture at raw index $rawClassicIdx", texId, resolved.textureId)
        }
    }

    @Test
    fun avatarTextureSlotsMatchOfficialETextureIndexAndResolveExtendedBomSlots() {
        // Verify all 11 baked BoM slot indices match Second Life's LLAvatarAppearanceDefines::ETextureIndex.
        assertEquals(8, AvatarTextureSlots.HEAD_BAKED)
        assertEquals(9, AvatarTextureSlots.UPPER_BAKED)
        assertEquals(10, AvatarTextureSlots.LOWER_BAKED)
        assertEquals(11, AvatarTextureSlots.EYES_BAKED)
        assertEquals(19, AvatarTextureSlots.SKIRT_BAKED)
        assertEquals(20, AvatarTextureSlots.HAIR_BAKED)
        assertEquals(40, AvatarTextureSlots.LEFTARM_BAKED)
        assertEquals(41, AvatarTextureSlots.LEFTLEG_BAKED)
        assertEquals(42, AvatarTextureSlots.AUX1_BAKED)
        assertEquals(43, AvatarTextureSlots.AUX2_BAKED)
        assertEquals(44, AvatarTextureSlots.AUX3_BAKED)

        // Verify classic fallback slot indices (including the 4 clothing/bodypaint slots).
        assertEquals(0, AvatarTextureSlots.HEAD_BODYPAINT)
        assertEquals(1, AvatarTextureSlots.UPPER_SHIRT)
        assertEquals(2, AvatarTextureSlots.LOWER_PANTS)
        assertEquals(3, AvatarTextureSlots.EYES_IRIS)
        assertEquals(4, AvatarTextureSlots.HAIR)
        assertEquals(5, AvatarTextureSlots.UPPER_BODYPAINT)
        assertEquals(6, AvatarTextureSlots.LOWER_BODYPAINT)
        assertEquals(18, AvatarTextureSlots.SKIRT)

        // Verify AvatarAppearanceResolver resolves extended baked slots 19, 20, and 40..44.
        val avatarId = UUID.randomUUID()
        val extendedBomCases = listOf(
            Triple(AvatarTextureSlots.BOM_SKIRT, AvatarTextureSlots.SKIRT_BAKED, UUID.randomUUID()),
            Triple(AvatarTextureSlots.BOM_HAIR, AvatarTextureSlots.HAIR_BAKED, UUID.randomUUID()),
            Triple(AvatarTextureSlots.BOM_LEFTARM, AvatarTextureSlots.LEFTARM_BAKED, UUID.randomUUID()),
            Triple(AvatarTextureSlots.BOM_LEFTLEG, AvatarTextureSlots.LEFTLEG_BAKED, UUID.randomUUID()),
            Triple(AvatarTextureSlots.BOM_AUX1, AvatarTextureSlots.AUX1_BAKED, UUID.randomUUID()),
            Triple(AvatarTextureSlots.BOM_AUX2, AvatarTextureSlots.AUX2_BAKED, UUID.randomUUID()),
            Triple(AvatarTextureSlots.BOM_AUX3, AvatarTextureSlots.AUX3_BAKED, UUID.randomUUID()),
        )
        val extendedTe = TextureEntry(
            face(FaceAppearance.BLANK_ID),
            extendedBomCases.associate { (_, slot, texId) -> slot to face(texId) },
        )
        val state = AvatarAppearanceState(avatarId, textures = extendedTe)
        for ((bomUuid, expectedSlot, expectedTex) in extendedBomCases) {
            assertEquals(expectedTex, AvatarAppearanceResolver.bakedTextureFor(expectedSlot, state, null))
            val resolved = AvatarAppearanceResolver.resolveTexture(bomUuid, state, null)
            assertTrue("Expected isBom for slot $expectedSlot", resolved.isBom)
            assertFalse("Expected visible for slot $expectedSlot", resolved.isInvisible)
            assertEquals(expectedSlot, resolved.bomSlot)
            assertEquals(expectedTex, resolved.textureId)
        }

        // Verify classic fallback checks clothing (UPPER_SHIRT=1, LOWER_PANTS=2) before bodypaint (5, 6).
        val shirtTex = UUID.randomUUID()
        val upperPaintTex = UUID.randomUUID()
        val pantsTex = UUID.randomUUID()
        val lowerPaintTex = UUID.randomUUID()
        val bothLayersState = AvatarAppearanceState(
            avatarId,
            textures = TextureEntry(
                face(FaceAppearance.BLANK_ID),
                mapOf(
                    1 to face(shirtTex),
                    5 to face(upperPaintTex),
                    2 to face(pantsTex),
                    6 to face(lowerPaintTex),
                ),
            ),
        )
        assertEquals(shirtTex, AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.UPPER_BAKED, bothLayersState, null))
        assertEquals(pantsTex, AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.LOWER_BAKED, bothLayersState, null))

        val bodypaintOnlyState = AvatarAppearanceState(
            avatarId,
            textures = TextureEntry(
                face(FaceAppearance.BLANK_ID),
                mapOf(
                    5 to face(upperPaintTex),
                    6 to face(lowerPaintTex),
                ),
            ),
        )
        assertEquals(upperPaintTex, AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.UPPER_BAKED, bodypaintOnlyState, null))
        assertEquals(lowerPaintTex, AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.LOWER_BAKED, bodypaintOnlyState, null))
    }

    @Test
    fun textureEntryRoundTripsExtendedBakedSlotsAndClamps64BitFaceMask() {
        val defaultTex = FaceAppearance.BLANK_ID
        val validFaces = mapOf(
            AvatarTextureSlots.SKIRT_BAKED to UUID.randomUUID(),
            AvatarTextureSlots.HAIR_BAKED to UUID.randomUUID(),
            AvatarTextureSlots.LEFTARM_BAKED to UUID.randomUUID(),
            AvatarTextureSlots.LEFTLEG_BAKED to UUID.randomUUID(),
            AvatarTextureSlots.AUX1_BAKED to UUID.randomUUID(),
            AvatarTextureSlots.AUX2_BAKED to UUID.randomUUID(),
            AvatarTextureSlots.AUX3_BAKED to UUID.randomUUID(),
            63 to UUID.randomUUID(),
        )
        val withOutOfRange = validFaces.mapValues { (_, id) -> face(id) } + mapOf(
            -1 to face(UUID.randomUUID()),
            64 to face(UUID.randomUUID()),
        )
        val original = TextureEntry(face(defaultTex), withOutOfRange)
        val encoded = original.serialize()
        val parsed = TextureEntry.parse(encoded)
        assertNotNull(parsed)

        for ((slot, expectedId) in validFaces) {
            assertTrue("Expected slot $slot in explicitFaces after round-trip", slot in parsed!!.explicitFaces)
            assertEquals("Slot $slot texture mismatch after round-trip", expectedId, parsed.face(slot).textureId)
        }
        // Bit 63 must not wrap `1L shl 64` onto face 0, and out-of-range faces must be dropped.
        assertFalse("Bit 63 must not wrap into face 0", 0 in parsed!!.explicitFaces)
        assertEquals(defaultTex, parsed.face(0).textureId)
        assertFalse(-1 in parsed.explicitFaces)
        assertFalse(64 in parsed.explicitFaces)
    }

    @Test
    fun rigCoversAllBodyAttachmentPointsAndDistinctMotionPoses() {
        val stand = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = 0f, motion = AvatarMotionPose.STAND, phaseSeconds = 0f)
        val walk = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = 0f, motion = AvatarMotionPose.WALK, phaseSeconds = 0.35f)
        val sit = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = 0f, motion = AvatarMotionPose.SIT, phaseSeconds = 0f)
        val hover = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = 0.25f, motion = AvatarMotionPose.STAND, phaseSeconds = 0f)

        // Every joint matrix has finite values.
        for (j in AvatarRig.JOINTS) {
            val m = stand.jointMatrix(j.name)
            assertNotNull("missing matrix for joint ${j.name}", m)
            for (v in m!!) assertTrue("non-finite matrix entry on joint ${j.name}", v.isFinite())
        }

        // Hover shifts skeleton up by hoverZ.
        val pelvisStand = stand.jointPosition("mPelvis")
        val pelvisHover = hover.jointPosition("mPelvis")
        assertEquals(0.25f, pelvisHover.z - pelvisStand.z, 1e-4f)

        // Walk moves knee/ankle relative to stand; sit lowers pelvis.
        val ankleDelta = (walk.jointPosition("mAnkleLeft") - stand.jointPosition("mAnkleLeft")).length()
        assertTrue("walking should move the ankle (delta=$ankleDelta)", ankleDelta > 0.05f)
        val sitPelvis = sit.jointPosition("mPelvis")
        assertTrue("sitting lowers pelvis", sitPelvis.z < pelvisStand.z - 0.1f)

        // Every non-HUD attachment point resolves to a valid anchor.
        for (pt in AttachmentPoint.ALL) {
            if (AttachmentPoint.isHud(pt.id)) continue
            assertTrue("missing anchor for body attachment point ${pt.id} (${pt.name})", pt.id in AvatarRig.ATTACHMENT_ANCHORS)
            val (pos, rot) = stand.attachmentTransform(pt.id)
            assertTrue(pos.x.isFinite() && pos.y.isFinite() && pos.z.isFinite())
            assertTrue(rot.w.isFinite())
        }
    }

    @Test
    fun avatarBodyMeshHasFourSkinnedFacesWithValidGeometry() {
        assertEquals(4, AvatarBodyMesh.FACES.size)
        assertEquals(4, AvatarBodyMesh.FACE_TO_BAKED_SLOT.size)
        for ((i, f) in AvatarBodyMesh.FACES.withIndex()) {
            assertEquals(i, f.faceIndex)
            assertTrue("face $i must be rigged", f.isRigged)
            assertTrue("face $i must have vertices", f.vertexCount > 20)
            assertEquals(0, f.indices.size % 3)
            for (idx in f.indices) assertTrue(idx in 0 until f.vertexCount)
            for (u in f.uvs) assertTrue("UV out of range: $u", u in 0f..1f)
            // Normals must be finite and unit-length.
            for (v in 0 until f.vertexCount) {
                val nx = f.normals[v * 3]
                val ny = f.normals[v * 3 + 1]
                val nz = f.normals[v * 3 + 2]
                val len = sqrt(nx * nx + ny * ny + nz * nz)
                assertEquals("face $i vertex $v normal unit length", 1f, len, 1e-3f)
            }
        }

        // Skin across every motion pose and verify finite, non-collapsed bounds.
        for (motion in AvatarMotionPose.entries) {
            val pose = AvatarRig.computePose(1.8f, 0f, motion, 0.4f)
            val skinned = AvatarBodyMesh.skinFor(pose)
            assertEquals(4, skinned.size)
            var minZ = Float.MAX_VALUE
            var maxZ = -Float.MAX_VALUE
            for (face in skinned) {
                for (p in face.positions) assertTrue("skinned position finite in $motion", p.isFinite())
                var k = 2
                while (k < face.positions.size) {
                    minZ = minOf(minZ, face.positions[k])
                    maxZ = maxOf(maxZ, face.positions[k])
                    k += 3
                }
            }
            assertTrue("avatar height sensible in $motion (${maxZ - minZ}m)", maxZ - minZ in 0.9f..2.2f)
        }
    }

    @Test
    fun meshSkinnerDeformsRiggedLimbAndHandlesUnknownJoints() {
        val decoded = LlMesh.decode(Wire.riggedLimbMesh(listOf("mShoulderLeft", "mElbowLeft", "mWristLeft", "custom_unknown_bone")))
        val skin = decoded.skin!!
        val face = decoded.faces.single()

        val stand = AvatarRig.computePose(1.8f, 0f, AvatarMotionPose.STAND, 0f)
        val walk = AvatarRig.computePose(1.8f, 0f, AvatarMotionPose.WALK, 0.35f)

        val skinnedStand = MeshSkinner.skinFace(face, skin, stand)
        val skinnedWalk = MeshSkinner.skinFace(face, skin, walk)

        assertEquals(face.positions.size, skinnedStand.positions.size)
        for (p in skinnedStand.positions) assertTrue(p.isFinite())
        for (n in skinnedStand.normals) assertTrue(n.isFinite())

        var maxDiff = 0f
        for (i in skinnedStand.positions.indices) {
            maxDiff = maxOf(maxDiff, abs(skinnedWalk.positions[i] - skinnedStand.positions[i]))
        }
        assertTrue("walking arm swing must deform rigged arm vertices (maxDiff=$maxDiff)", maxDiff > 0.02f)
    }

    @Test
    fun textureOpsFlagsFullyTransparentAlphaMasks() {
        val allZeroAlpha = J2kImage(
            2,
            2,
            4,
            byteArrayOf(
                200.toByte(), 150.toByte(), 120.toByte(), 0,
                200.toByte(), 150.toByte(), 120.toByte(), 0,
                200.toByte(), 150.toByte(), 120.toByte(), 0,
                200.toByte(), 150.toByte(), 120.toByte(), 0,
            ),
        )
        val tdTransparent = TextureOps.fromImage(allZeroAlpha)
        assertTrue(tdTransparent.hasAlpha)
        assertTrue(tdTransparent.isFullyTransparent)

        val partialAlpha = J2kImage(
            2,
            2,
            4,
            byteArrayOf(
                200.toByte(), 150.toByte(), 120.toByte(), 0,
                200.toByte(), 150.toByte(), 120.toByte(), 255.toByte(),
                200.toByte(), 150.toByte(), 120.toByte(), 0,
                200.toByte(), 150.toByte(), 120.toByte(), 128.toByte(),
            ),
        )
        val tdPartial = TextureOps.fromImage(partialAlpha)
        assertTrue(tdPartial.hasAlpha)
        assertFalse(tdPartial.isFullyTransparent)

        val rgbOpaque = J2kImage(1, 1, 3, byteArrayOf(100, 100, 100))
        val tdOpaque = TextureOps.fromImage(rgbOpaque)
        assertFalse(tdOpaque.hasAlpha)
        assertFalse(tdOpaque.isFullyTransparent)
    }

    @Test
    fun fittedMeshCollisionVolumeScaleCancelsInverseBindScale() {
        val pose = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT, hoverZ = 0f, motion = AvatarMotionPose.STAND, phaseSeconds = 0f)
        val pelvisDef = AvatarRig.JOINTS.first { it.name == "PELVIS" }
        val pecDef = AvatarRig.JOINTS.first { it.name == "LEFT_PEC" }
        val pelvisWorld = pose.jointMatrix("PELVIS")!!
        val pecWorld = pose.jointMatrix("LEFT_PEC")!!

        // Build SL-standard fitted-mesh inverseBindMatrix = inverse(T * S) where S = diag(j.scale).
        fun slFittedIbm(world: FloatArray, scale: Vec3): FloatArray {
            val ix = 1f / scale.x
            val iy = 1f / scale.y
            val iz = 1f / scale.z
            val tx = world[12]
            val ty = world[13]
            val tz = world[14]
            return floatArrayOf(
                ix, 0f, 0f, 0f,
                0f, iy, 0f, 0f,
                0f, 0f, iz, 0f,
                -tx * ix, -ty * iy, -tz * iz, 1f,
            )
        }

        // Unit-scale inverseBindMatrix = inverse(T) without collision volume scale baked in.
        fun unitIbm(world: FloatArray): FloatArray = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            -world[12], -world[13], -world[14], 1f,
        )

        val identity4 = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )

        val fittedSkin = LlMesh.MeshSkin(
            bindShape = identity4,
            jointNames = listOf("PELVIS", "LEFT_PEC"),
            inverseBind = listOf(slFittedIbm(pelvisWorld, pelvisDef.scale), slFittedIbm(pecWorld, pecDef.scale)),
            altInverseBind = emptyList(),
            pelvisOffset = 0f,
        )
        val fittedPalette = MeshSkinner.palette(fittedSkin, pose)
        for (j in 0..1) {
            val m = fittedPalette[j]
            // Diagonal must be ~1.0 (not 8x–20x exploded!).
            assertEquals("fitted joint $j X scale", 1f, m[0], 1e-3f)
            assertEquals("fitted joint $j Y scale", 1f, m[5], 1e-3f)
            assertEquals("fitted joint $j Z scale", 1f, m[10], 1e-3f)
            assertEquals("fitted joint $j tx", 0f, m[12], 1e-3f)
            assertEquals("fitted joint $j ty", 0f, m[13], 1e-3f)
            assertEquals("fitted joint $j tz", 0f, m[14], 1e-3f)
        }

        val unitSkin = LlMesh.MeshSkin(
            bindShape = identity4,
            jointNames = listOf("PELVIS", "LEFT_PEC"),
            inverseBind = listOf(unitIbm(pelvisWorld), unitIbm(pecWorld)),
            altInverseBind = emptyList(),
            pelvisOffset = 0f,
        )
        val unitPalette = MeshSkinner.palette(unitSkin, pose)
        for (j in 0..1) {
            val m = unitPalette[j]
            assertEquals("unit-IBM joint $j X scale", 1f, m[0], 1e-3f)
            assertEquals("unit-IBM joint $j Y scale", 1f, m[5], 1e-3f)
            assertEquals("unit-IBM joint $j Z scale", 1f, m[10], 1e-3f)
        }
    }

    @Test
    fun fittedMeshCollisionVolumesCancelScaleForCentimeterAndVolumeOnlyMeshes() {
        val pose = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT, hoverZ = 0f, motion = AvatarMotionPose.STAND, phaseSeconds = 0f)
        val mChestWorld = pose.jointMatrix("mChest")!!
        val chestDef = AvatarRig.JOINTS.first { it.name == "CHEST" }
        val chestWorld = pose.jointMatrix("CHEST")!!
        val upperBackDef = AvatarRig.JOINTS.first { it.name == "UPPER_BACK" }
        val upperBackWorld = pose.jointMatrix("UPPER_BACK")!!
        val pecDef = AvatarRig.JOINTS.first { it.name == "LEFT_PEC" }
        val pecWorld = pose.jointMatrix("LEFT_PEC")!!
        val neckDef = AvatarRig.JOINTS.first { it.name == "NECK" }
        val neckWorld = pose.jointMatrix("NECK")!!

        fun diagScale4(s: Float) = floatArrayOf(
            s, 0f, 0f, 0f,
            0f, s, 0f, 0f,
            0f, 0f, s, 0f,
            0f, 0f, 0f, 1f,
        )

        fun scaledFittedIbm(world: FloatArray, scale: Vec3, unit: Float): FloatArray {
            val ix = unit / scale.x
            val iy = unit / scale.y
            val iz = unit / scale.z
            val tx = world[12] / unit
            val ty = world[13] / unit
            val tz = world[14] / unit
            return floatArrayOf(
                ix, 0f, 0f, 0f,
                0f, iy, 0f, 0f,
                0f, 0f, iz, 0f,
                -tx * ix, -ty * iy, -tz * iz, 1f,
            )
        }

        fun scaledUnitIbm(world: FloatArray, unit: Float): FloatArray {
            val tx = world[12] / unit
            val ty = world[13] / unit
            val tz = world[14] / unit
            return floatArrayOf(
                unit, 0f, 0f, 0f,
                0f, unit, 0f, 0f,
                0f, 0f, unit, 0f,
                -tx * unit, -ty * unit, -tz * unit, 1f,
            )
        }

        // 1. Centimeter-authored fitted mesh (u = 0.01, bindShape = 100) mixing m* bone + collision volumes + "BACK" alias.
        val cmMixedSkin = LlMesh.MeshSkin(
            bindShape = diagScale4(100f),
            jointNames = listOf("mChest", "CHEST", "LEFT_PEC", "BACK"),
            inverseBind = listOf(
                scaledUnitIbm(mChestWorld, 0.01f),
                scaledFittedIbm(chestWorld, chestDef.scale, 0.01f),
                scaledFittedIbm(pecWorld, pecDef.scale, 0.01f),
                scaledFittedIbm(upperBackWorld, upperBackDef.scale, 0.01f),
            ),
            altInverseBind = emptyList(),
            pelvisOffset = 0f,
        )
        val cmMixedPal = MeshSkinner.palette(cmMixedSkin, pose)
        for (j in cmMixedPal.indices) {
            val m = cmMixedPal[j]
            assertEquals("cm-mixed joint $j X scale", 1f, m[0], 1e-3f)
            assertEquals("cm-mixed joint $j Y scale", 1f, m[5], 1e-3f)
            assertEquals("cm-mixed joint $j Z scale", 1f, m[10], 1e-3f)
            assertEquals("cm-mixed joint $j tx", 0f, m[12], 1e-3f)
            assertEquals("cm-mixed joint $j ty", 0f, m[13], 1e-3f)
            assertEquals("cm-mixed joint $j tz", 0f, m[14], 1e-3f)
        }

        // 2. Collision-volume-only cm-authored fitted mesh (zero m* bones): CHEST anisotropy infers u = 0.01 for LEFT_PEC too.
        val cmVolOnlySkin = LlMesh.MeshSkin(
            bindShape = diagScale4(100f),
            jointNames = listOf("CHEST", "LEFT_PEC"),
            inverseBind = listOf(
                scaledFittedIbm(chestWorld, chestDef.scale, 0.01f),
                scaledFittedIbm(pecWorld, pecDef.scale, 0.01f),
            ),
            altInverseBind = emptyList(),
            pelvisOffset = 0f,
        )
        val cmVolOnlyPal = MeshSkinner.palette(cmVolOnlySkin, pose)
        for (j in cmVolOnlyPal.indices) {
            val m = cmVolOnlyPal[j]
            assertEquals("cm-vol-only joint $j X scale", 1f, m[0], 1e-3f)
            assertEquals("cm-vol-only joint $j Y scale", 1f, m[5], 1e-3f)
            assertEquals("cm-vol-only joint $j Z scale", 1f, m[10], 1e-3f)
        }

        // 3. Single isotropic collision volume (NECK) in cm space cancels via combined ibm * bindShape check.
        val cmNeckOnlySkin = LlMesh.MeshSkin(
            bindShape = diagScale4(100f),
            jointNames = listOf("NECK"),
            inverseBind = listOf(scaledFittedIbm(neckWorld, neckDef.scale, 0.01f)),
            altInverseBind = emptyList(),
            pelvisOffset = 0f,
        )
        val cmNeckPal = MeshSkinner.palette(cmNeckOnlySkin, pose)[0]
        assertEquals("cm-neck X scale", 1f, cmNeckPal[0], 1e-3f)
        assertEquals("cm-neck Y scale", 1f, cmNeckPal[5], 1e-3f)
        assertEquals("cm-neck Z scale", 1f, cmNeckPal[10], 1e-3f)

        // 4. Unit-IBM collision volume scaled up (u = 100, bindShape = 0.01) must NOT be falsely shrunk.
        val unitScaledSkin = LlMesh.MeshSkin(
            bindShape = diagScale4(0.01f),
            jointNames = listOf("mChest", "CHEST"),
            inverseBind = listOf(
                scaledUnitIbm(mChestWorld, 100f),
                scaledUnitIbm(chestWorld, 100f),
            ),
            altInverseBind = emptyList(),
            pelvisOffset = 0f,
        )
        val unitScaledPal = MeshSkinner.palette(unitScaledSkin, pose)
        for (j in unitScaledPal.indices) {
            val m = unitScaledPal[j]
            assertEquals("unit-scaled joint $j X scale", 1f, m[0], 1e-3f)
            assertEquals("unit-scaled joint $j Y scale", 1f, m[5], 1e-3f)
            assertEquals("unit-scaled joint $j Z scale", 1f, m[10], 1e-3f)
        }

        // 5. Malformed row-3 entries in bindShape/inverseBind are always sanitized to affine (0, 0, 0, 1).
        val badRow3Bind = diagScale4(1f).also {
            it[3] = 0.25f
            it[7] = -0.5f
            it[11] = 0.1f
            it[15] = 0.1f
        }
        val badRow3Skin = LlMesh.MeshSkin(
            bindShape = badRow3Bind,
            jointNames = listOf("mChest"),
            inverseBind = listOf(scaledUnitIbm(mChestWorld, 1f)),
            altInverseBind = emptyList(),
            pelvisOffset = 0f,
        )
        val sanitized = MeshSkinner.palette(badRow3Skin, pose)[0]
        assertEquals(0f, sanitized[3], 1e-6f)
        assertEquals(0f, sanitized[7], 1e-6f)
        assertEquals(0f, sanitized[11], 1e-6f)
        assertEquals(1f, sanitized[15], 1e-6f)
    }

    @Test
    fun proceduralPelvisOffsetSuppressedWhenAnimDrivesPelvis() {
        val stand = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT, motion = AvatarMotionPose.STAND)
        val proceduralSit = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT, motion = AvatarMotionPose.SIT)
        val animDrivenSit = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.SIT,
            blendedPose = BlendedPose(
                rotations = emptyMap(),
                positions = mapOf("mPelvis" to Vec3(0f, 0f, -0.10f)),
            ),
        )
        // Procedural sit drops pelvis ~0.30m; anim-driven sit uses only the .anim pelvis delta (-0.10m).
        assertTrue(proceduralSit.jointPosition("mPelvis").z < stand.jointPosition("mPelvis").z - 0.25f)
        assertEquals(
            stand.jointPosition("mPelvis").z - 0.10f,
            animDrivenSit.jointPosition("mPelvis").z,
            1e-3f,
        )
    }

    @Test
    fun proceduralPelvisOffsetCrossFadesDuringEaseInAndEaseOut() {
        val stand = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT, motion = AvatarMotionPose.STAND)
        val proceduralSit = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT, motion = AvatarMotionPose.SIT)
        val standZ = stand.jointPosition("mPelvis").z
        val proceduralDeltaZ = proceduralSit.jointPosition("mPelvis").z - standZ
        val animDeltaZ = -0.10f

        val animId = UUID(0L, 42L)
        val anim = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 3,
            duration = 2.0f,
            emoteName = "",
            loopInPoint = 0f,
            loopOutPoint = 2.0f,
            loop = true,
            easeInDuration = 1.0f,
            easeOutDuration = 1.0f,
            handPose = 0,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mPelvis",
                    priority = 3,
                    rotations = emptyList(),
                    positions = listOf(KeyframeAnim.PosKey(0f, Vec3(0f, 0f, animDeltaZ))),
                ),
            ),
        )
        val resolve: (UUID) -> KeyframeAnim? = { if (it == animId) anim else null }
        val player = AnimationPlayer()
        player.syncActive(listOf(animId), nowSec = 0f)

        // Ease-in samples: procedural offset fades out as animation pelvis weight ramps 0 -> 1.
        for (w in listOf(0.25f, 0.50f, 0.75f, 1.00f)) {
            val blended = player.evaluate(nowSec = w, resolve = resolve)
            assertEquals("ease-in positionWeight at w=$w", w, blended.positionWeights["mPelvis"] ?: 0f, 1e-4f)
            val pose = AvatarRig.computePose(
                avatarScaleZ = AvatarRig.REST_HEIGHT,
                motion = AvatarMotionPose.SIT,
                blendedPose = blended,
            )
            val expectedZ = standZ + proceduralDeltaZ * (1f - w) + animDeltaZ * w
            assertEquals("ease-in pelvis Z at w=$w", expectedZ, pose.jointPosition("mPelvis").z, 1e-3f)
        }

        // Stop at t=1.0f and verify smooth ease-out back to full procedural sit offset.
        player.syncActive(emptyList(), nowSec = 1.0f)
        for ((dt, expectedW) in listOf(0.25f to 0.75f, 0.50f to 0.50f, 0.75f to 0.25f)) {
            val blended = player.evaluate(nowSec = 1.0f + dt, resolve = resolve)
            assertEquals("ease-out positionWeight at dt=$dt", expectedW, blended.positionWeights["mPelvis"] ?: 0f, 1e-4f)
            val pose = AvatarRig.computePose(
                avatarScaleZ = AvatarRig.REST_HEIGHT,
                motion = AvatarMotionPose.SIT,
                blendedPose = blended,
            )
            val expectedZ = standZ + proceduralDeltaZ * (1f - expectedW) + animDeltaZ * expectedW
            assertEquals("ease-out pelvis Z at dt=$dt", expectedZ, pose.jointPosition("mPelvis").z, 1e-3f)
        }

        // Once expired past ease-out, procedural sit offset is fully restored.
        val expired = player.evaluate(nowSec = 2.05f, resolve = resolve)
        assertNull(expired.positionWeights["mPelvis"])
        val restoredPose = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.SIT,
            blendedPose = expired,
        )
        assertEquals(proceduralSit.jointPosition("mPelvis").z, restoredPose.jointPosition("mPelvis").z, 1e-4f)
    }

    @Test
    fun proceduralPelvisOffsetHandlesRotationOnlyAndLayeredCrossFade() {
        val stand = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT, motion = AvatarMotionPose.STAND)
        val proceduralSit = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT, motion = AvatarMotionPose.SIT)
        val standZ = stand.jointPosition("mPelvis").z

        val rotOnlyId = UUID(0L, 43L)
        val lowPosId = UUID(0L, 44L)
        val highPosId = UUID(0L, 45L)
        val anims = mapOf(
            rotOnlyId to KeyframeAnim(
                version = 1,
                subVersion = 0,
                basePriority = 3,
                duration = 2.0f,
                emoteName = "",
                loopInPoint = 0f,
                loopOutPoint = 2.0f,
                loop = true,
                easeInDuration = 0f,
                easeOutDuration = 0f,
                handPose = 0,
                joints = listOf(
                    KeyframeAnim.JointTrack(
                        name = "mPelvis",
                        priority = 3,
                        rotations = listOf(KeyframeAnim.RotKey(0f, Quat(0f, 0f, 0.25f, 0.9682f).normalized())),
                        positions = emptyList(),
                    ),
                ),
            ),
            lowPosId to KeyframeAnim(
                version = 1,
                subVersion = 0,
                basePriority = 2,
                duration = 2.0f,
                emoteName = "",
                loopInPoint = 0f,
                loopOutPoint = 2.0f,
                loop = true,
                easeInDuration = 0f,
                easeOutDuration = 0.5f,
                handPose = 0,
                joints = listOf(
                    KeyframeAnim.JointTrack(
                        name = "mPelvis",
                        priority = 2,
                        rotations = emptyList(),
                        positions = listOf(KeyframeAnim.PosKey(0f, Vec3(0f, 0f, -0.10f))),
                    ),
                ),
            ),
            highPosId to KeyframeAnim(
                version = 1,
                subVersion = 0,
                basePriority = 4,
                duration = 2.0f,
                emoteName = "",
                loopInPoint = 0f,
                loopOutPoint = 2.0f,
                loop = true,
                easeInDuration = 1.0f,
                easeOutDuration = 0.5f,
                handPose = 0,
                joints = listOf(
                    KeyframeAnim.JointTrack(
                        name = "mPelvis",
                        priority = 4,
                        rotations = emptyList(),
                        positions = listOf(KeyframeAnim.PosKey(0f, Vec3(0f, 0f, -0.20f))),
                    ),
                ),
            ),
        )
        val resolve: (UUID) -> KeyframeAnim? = { anims[it] }

        // Rotation-only mPelvis track leaves animPelvisPosWeight at 0f -> full procedural sit offset preserved.
        val rotPlayer = AnimationPlayer()
        rotPlayer.syncActive(listOf(rotOnlyId), nowSec = 0f)
        val rotBlended = rotPlayer.evaluate(nowSec = 0.5f, resolve = resolve)
        assertNull(rotBlended.positionWeights["mPelvis"])
        val rotPose = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.SIT,
            blendedPose = rotBlended,
        )
        assertEquals(proceduralSit.jointPosition("mPelvis").z, rotPose.jointPosition("mPelvis").z, 1e-4f)

        // Layered pelvis position tracks: low-priority at w=1.0 + high-priority mid-ease-in at w=0.5.
        // totalApplied sums to 1.0 (0.5 from high + 0.5 remaining from low), so procedural offset does not bleed in.
        val layeredPlayer = AnimationPlayer()
        layeredPlayer.syncActive(listOf(lowPosId), nowSec = 0f)
        val _ = layeredPlayer.evaluate(nowSec = 0f, resolve = resolve)
        layeredPlayer.syncActive(listOf(lowPosId, highPosId), nowSec = 0.5f)
        val layeredBlended = layeredPlayer.evaluate(nowSec = 1.0f, resolve = resolve)
        assertEquals(1f, layeredBlended.positionWeights["mPelvis"] ?: 0f, 1e-4f)
        val layeredPose = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.SIT,
            blendedPose = layeredBlended,
        )
        // Expected anim delta = 0.5 * (-0.20) + 0.5 * (-0.10) = -0.15m, with 0 procedural offset.
        assertEquals(standZ - 0.15f, layeredPose.jointPosition("mPelvis").z, 1e-3f)
    }

    @Test
    fun progressiveBomClassicSlotHidingWaitsForReadyAttachments() {
        val meshHead = SimObject(
            localId = 301L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            pcode = PCode.PRIM,
            textures = TextureEntry(face(FaceAppearance.BLANK_ID), mapOf(0 to face(AvatarTextureSlots.BOM_HEAD))),
            attachmentPoint = 2,
        )
        val meshBody = SimObject(
            localId = 302L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            pcode = PCode.PRIM,
            textures = TextureEntry(
                face(FaceAppearance.BLANK_ID),
                mapOf(0 to face(AvatarTextureSlots.BOM_UPPER), 1 to face(AvatarTextureSlots.BOM_LOWER)),
            ),
            attachmentPoint = 2,
        )

        // Nothing loaded yet -> keep entire classic body visible (no headless/invisible gap).
        assertTrue(AvatarAppearanceResolver.hiddenClassicSlots(listOf(meshHead, meshBody), readyAttachmentIds = emptySet()).isEmpty())

        // Head finishes downloading -> only classic head hides while body waits.
        val headReady = AvatarAppearanceResolver.hiddenClassicSlots(listOf(meshHead, meshBody), readyAttachmentIds = setOf(301L))
        assertEquals(setOf(AvatarTextureSlots.HEAD_BAKED), headReady)

        // Both ready -> head, upper, and lower classic slots hide.
        val bothReady = AvatarAppearanceResolver.hiddenClassicSlots(listOf(meshHead, meshBody), readyAttachmentIds = setOf(301L, 302L))
        assertEquals(
            setOf(AvatarTextureSlots.HEAD_BAKED, AvatarTextureSlots.UPPER_BAKED, AvatarTextureSlots.LOWER_BAKED),
            bothReady,
        )
    }

    @Test
    fun sceneStorePreservesBakedAppearanceAcrossTerseUpdatesAndClearsOnKill() {
        val store = SceneStore()
        val avatarId = UUID.randomUUID()
        val headTex = UUID.randomUUID()
        val upperTex = UUID.randomUUID()
        val newUpperTex = UUID.randomUUID()

        val initialTe = TextureEntry(
            face(FaceAppearance.BLANK_ID),
            mapOf(
                AvatarTextureSlots.HEAD_BAKED to face(headTex),
                AvatarTextureSlots.UPPER_BAKED to face(upperTex),
            ),
        )
        // Non-authoritative terse update with placeholder slots must NOT wipe known baked textures.
        val tersePartial = TextureEntry(
            face(AvatarTextureSlots.IMG_DEFAULT_AVATAR),
            mapOf(AvatarTextureSlots.UPPER_BAKED to face(FaceAppearance.NULL_ID)),
        )
        val mergedNonAuth = AvatarAppearanceResolver.mergeTextureEntries(
            previous = initialTe,
            incoming = tersePartial,
            authoritative = false,
        )!!
        assertEquals(headTex, mergedNonAuth.face(AvatarTextureSlots.HEAD_BAKED).textureId)
        assertEquals(upperTex, mergedNonAuth.face(AvatarTextureSlots.UPPER_BAKED).textureId)

        // Authoritative AvatarAppearance replaces the full snapshot: concrete slots update,
        // and omitted slots or slots reset to NULL_ID / IMG_DEFAULT_AVATAR clear stale textures.
        val rebakeTe = TextureEntry(
            face(FaceAppearance.BLANK_ID),
            mapOf(
                AvatarTextureSlots.HEAD_BAKED to face(AvatarTextureSlots.IMG_INVISIBLE),
                AvatarTextureSlots.UPPER_BAKED to face(newUpperTex),
                AvatarTextureSlots.LOWER_BAKED to face(AvatarTextureSlots.IMG_DEFAULT_AVATAR),
            ),
        )
        val mergedAuth = AvatarAppearanceResolver.mergeTextureEntries(
            previous = initialTe,
            incoming = rebakeTe,
            authoritative = true,
        )!!
        assertEquals(AvatarTextureSlots.IMG_INVISIBLE, mergedAuth.face(AvatarTextureSlots.HEAD_BAKED).textureId)
        assertEquals(newUpperTex, mergedAuth.face(AvatarTextureSlots.UPPER_BAKED).textureId)
        assertEquals(AvatarTextureSlots.IMG_DEFAULT_AVATAR, mergedAuth.face(AvatarTextureSlots.LOWER_BAKED).textureId)

        // End-to-end SceneStore: authoritative applyAvatarAppearance replaces previous snapshot
        // (clearing slots omitted from the new snapshot) and KillObject cleans up stale state.
        store.putForTest(
            SimObject(
                localId = 50L,
                fullId = avatarId,
                pcode = PCode.AVATAR,
                textures = initialTe,
            ),
        )
        store.applyAvatarAppearance(
            avatarId,
            simpleTextureEntryBytes(FaceAppearance.BLANK_ID, AvatarTextureSlots.HEAD_BAKED, headTex),
            ByteArray(0),
            1,
            1,
            Vec3.ZERO,
        )
        val afterFirstPacket = store.avatarAppearance(avatarId)!!
        assertEquals(headTex, AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.HEAD_BAKED, afterFirstPacket, null))

        store.applyAvatarAppearance(
            avatarId,
            simpleTextureEntryBytes(FaceAppearance.BLANK_ID, AvatarTextureSlots.UPPER_BAKED, newUpperTex),
            ByteArray(0),
            2,
            2,
            Vec3.ZERO,
        )
        val afterSecondPacket = store.avatarAppearance(avatarId)!!
        assertNull(AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.HEAD_BAKED, afterSecondPacket, null))
        assertEquals(newUpperTex, AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.UPPER_BAKED, afterSecondPacket, null))

        // KillObject removes both the avatar object and its cached avatarAppearance entry.
        val killWriter = WireWriter().apply {
            u8(1)
            u32(50L)
        }
        store.process(app.linkpoint.core.net.Received(Msg.KillObject, killWriter.toByteArray()))
        assertNull(store.get(50L))
        assertNull(store.avatarAppearance(avatarId))
    }

    private fun avatarTerseWithTextures(localId: Long, pos: Vec3, textureEntryBytes: ByteArray): ByteArray {
        val d = WireWriter()
            .u32(localId)
            .u8(0)
            .u8(1) // avatar
            .f32(0f).f32(0f).f32(1f).f32(0f) // collision plane
            .vec3(pos.x, pos.y, pos.z)
            .u16(32768).u16(32768).u16(32768) // velocity
            .u16(32768).u16(32768).u16(32768) // acceleration
            .u16(32768).u16(32768).u16(32768).u16(65535) // rotation
            .u16(32768).u16(32768).u16(32768) // angular velocity
            .toByteArray()
        val teWithPrefix = WireWriter().u32(textureEntryBytes.size.toLong()).bytes(textureEntryBytes).toByteArray()
        return WireWriter().u64(0).u16(0).u8(1).bin1(d).bin2(teWithPrefix).toByteArray()
    }

    @Test
    fun authoritativeAvatarAppearanceSyncsSimObjectTexturesAndClearsAlphaMasks() {
        val store = SceneStore()
        val localId = 51L
        val avatarId = UUID.randomUUID()
        val staleHeadTex = UUID.randomUUID()
        val newUpperTex = UUID.randomUUID()

        // 1. Pre-appearance ObjectUpdate populates SimObject.textures with head texture + IMG_INVISIBLE lower alpha mask.
        val initialObjTe = TextureEntry(
            face(FaceAppearance.BLANK_ID),
            mapOf(
                AvatarTextureSlots.HEAD_BAKED to face(staleHeadTex),
                AvatarTextureSlots.LOWER_BAKED to face(AvatarTextureSlots.IMG_INVISIBLE),
            ),
        )
        store.putForTest(
            SimObject(
                localId = localId,
                fullId = avatarId,
                pcode = PCode.AVATAR,
                textures = initialObjTe,
            ),
        )
        // Before authoritative AvatarAppearance arrives, SimObject.textures fallback must work.
        assertEquals(
            staleHeadTex,
            AvatarAppearanceResolver.bakedTextureFor(
                AvatarTextureSlots.HEAD_BAKED,
                store.avatarAppearance(avatarId),
                store.get(localId)?.textures,
            ),
        )
        val preAuthLower = AvatarAppearanceResolver.resolveTexture(
            AvatarTextureSlots.BOM_LOWER,
            store.avatarAppearance(avatarId),
            store.get(localId)?.textures,
        )
        assertTrue(preAuthLower.isBom)
        assertTrue(preAuthLower.isInvisible)

        // 2. First authoritative AvatarAppearance sets LOWER_BAKED to IMG_INVISIBLE (alpha mask worn).
        assertTrue(
            store.applyAvatarAppearance(
                avatarId,
                simpleTextureEntryBytes(FaceAppearance.BLANK_ID, AvatarTextureSlots.LOWER_BAKED, AvatarTextureSlots.IMG_INVISIBLE),
                ByteArray(0),
                1,
                1,
                Vec3.ZERO,
            ),
        )
        val afterAlphaWorn = store.avatarAppearance(avatarId)!!
        assertTrue(afterAlphaWorn.authoritativeTexturesReceived)
        // Cleared HEAD_BAKED must stay null even when passing store.get(localId)?.textures OR stale initialObjTe.
        assertNull(AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.HEAD_BAKED, afterAlphaWorn, store.get(localId)?.textures))
        assertNull(AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.HEAD_BAKED, afterAlphaWorn, initialObjTe))
        assertEquals(
            AvatarTextureSlots.IMG_INVISIBLE,
            AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.LOWER_BAKED, afterAlphaWorn, store.get(localId)?.textures),
        )
        assertTrue(AvatarAppearanceResolver.resolveTexture(AvatarTextureSlots.BOM_LOWER, afterAlphaWorn, store.get(localId)?.textures).isInvisible)

        // 3. Second authoritative AvatarAppearance removes the alpha mask and only sets UPPER_BAKED.
        assertTrue(
            store.applyAvatarAppearance(
                avatarId,
                simpleTextureEntryBytes(FaceAppearance.BLANK_ID, AvatarTextureSlots.UPPER_BAKED, newUpperTex),
                ByteArray(0),
                2,
                2,
                Vec3.ZERO,
            ),
        )
        val afterAlphaRemoved = store.avatarAppearance(avatarId)!!
        val syncedObjTextures = store.get(localId)?.textures
        assertNotNull(syncedObjTextures)
        assertEquals(newUpperTex, syncedObjTextures!!.face(AvatarTextureSlots.UPPER_BAKED).textureId)
        assertEquals(FaceAppearance.BLANK_ID, syncedObjTextures.face(AvatarTextureSlots.LOWER_BAKED).textureId)

        // Both bakedTextureFor and resolveTexture must report LOWER_BAKED cleared (not invisible).
        assertNull(AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.LOWER_BAKED, afterAlphaRemoved, syncedObjTextures))
        assertNull(AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.LOWER_BAKED, afterAlphaRemoved, initialObjTe))
        val resolvedLower = AvatarAppearanceResolver.resolveTexture(AvatarTextureSlots.BOM_LOWER, afterAlphaRemoved, syncedObjTextures)
        assertTrue(resolvedLower.isBom)
        assertFalse(resolvedLower.isInvisible)
        assertNull(resolvedLower.textureId)
        val resolvedUpper = AvatarAppearanceResolver.resolveTexture(AvatarTextureSlots.BOM_UPPER, afterAlphaRemoved, syncedObjTextures)
        assertTrue(resolvedUpper.isBom)
        assertFalse(resolvedUpper.isInvisible)
        assertEquals(newUpperTex, resolvedUpper.textureId)
    }

    @Test
    fun outOfOrderObjectUpdatesDoNotOverwriteAuthoritativeAvatarTextures() {
        val store = SceneStore()
        val localId = 52L
        val avatarId = UUID.randomUUID()
        val authUpperTex = UUID.randomUUID()
        val staleHeadTex = UUID.randomUUID()
        val staleLowerTex = UUID.randomUUID()

        // Authoritative AvatarAppearance arrives BEFORE ObjectUpdate.
        assertTrue(
            store.applyAvatarAppearance(
                avatarId,
                simpleTextureEntryBytes(FaceAppearance.BLANK_ID, AvatarTextureSlots.UPPER_BAKED, authUpperTex),
                ByteArray(0),
                1,
                1,
                Vec3.ZERO,
            ),
        )
        val revBeforeObjectUpdates = store.avatarAppearance(avatarId)!!.revision

        // Late ObjectUpdate (Full) carrying stale HEAD_BAKED texture must not resurrect it.
        val fullStaleBody = ObjectPackets.full(
            ObjectSpec(
                localId = localId,
                fullId = avatarId,
                pcode = PCode.AVATAR,
                position = Vec3(10f, 20f, 30f),
                textureEntry = simpleTextureEntryBytes(FaceAppearance.BLANK_ID, AvatarTextureSlots.HEAD_BAKED, staleHeadTex),
            ),
        )
        store.process(app.linkpoint.core.net.Received(Msg.ObjectUpdate, fullStaleBody))
        assertEquals(revBeforeObjectUpdates, store.avatarAppearance(avatarId)!!.revision)
        assertNull(
            AvatarAppearanceResolver.bakedTextureFor(
                AvatarTextureSlots.HEAD_BAKED,
                store.avatarAppearance(avatarId),
                store.get(localId)?.textures,
            ),
        )
        assertEquals(
            authUpperTex,
            AvatarAppearanceResolver.bakedTextureFor(
                AvatarTextureSlots.UPPER_BAKED,
                store.avatarAppearance(avatarId),
                store.get(localId)?.textures,
            ),
        )
        assertEquals(authUpperTex, store.get(localId)!!.textures!!.face(AvatarTextureSlots.UPPER_BAKED).textureId)
        assertEquals(FaceAppearance.BLANK_ID, store.get(localId)!!.textures!!.face(AvatarTextureSlots.HEAD_BAKED).textureId)

        // Late ImprovedTerseObjectUpdate (Motion) carrying stale LOWER_BAKED texture must also be ignored.
        val terseStaleBody = avatarTerseWithTextures(
            localId = localId,
            pos = Vec3(12f, 22f, 30f),
            textureEntryBytes = simpleTextureEntryBytes(FaceAppearance.BLANK_ID, AvatarTextureSlots.LOWER_BAKED, staleLowerTex),
        )
        store.process(app.linkpoint.core.net.Received(Msg.ImprovedTerseObjectUpdate, terseStaleBody))
        assertEquals(revBeforeObjectUpdates, store.avatarAppearance(avatarId)!!.revision)
        assertNull(
            AvatarAppearanceResolver.bakedTextureFor(
                AvatarTextureSlots.LOWER_BAKED,
                store.avatarAppearance(avatarId),
                store.get(localId)?.textures,
            ),
        )
        assertEquals(authUpperTex, store.get(localId)!!.textures!!.face(AvatarTextureSlots.UPPER_BAKED).textureId)
        assertEquals(FaceAppearance.BLANK_ID, store.get(localId)!!.textures!!.face(AvatarTextureSlots.LOWER_BAKED).textureId)
    }

    @Test
    fun emptyTextureEntryShapeEditsAndOpenSimClassicFallbacksWorkCorrectly() {
        val store = SceneStore()
        val localId = 53L
        val avatarId = UUID.randomUUID()
        val preAuthHeadTex = UUID.randomUUID()
        val openSimBodypaintTex = UUID.randomUUID()

        store.putForTest(
            SimObject(
                localId = localId,
                fullId = avatarId,
                pcode = PCode.AVATAR,
                textures = TextureEntry(
                    face(FaceAppearance.BLANK_ID),
                    mapOf(AvatarTextureSlots.HEAD_BAKED to face(preAuthHeadTex)),
                ),
            ),
        )

        // Shape edit with empty textureEntryBytes BEFORE any authoritative textures arrive:
        // must keep authoritativeTexturesReceived = false and preserve pre-appearance object fallback.
        store.applyAvatarAppearance(
            avatarId = avatarId,
            textureEntryBytes = ByteArray(0),
            visualParams = byteArrayOf(128.toByte(), 64),
            appearanceVersion = 1,
            cofVersion = 1,
            hoverHeight = Vec3.ZERO,
            authoritative = false,
        )
        val afterPreAuthShapeEdit = store.avatarAppearance(avatarId)!!
        assertFalse(afterPreAuthShapeEdit.authoritativeTexturesReceived)
        assertEquals(
            preAuthHeadTex,
            AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.HEAD_BAKED, afterPreAuthShapeEdit, store.get(localId)?.textures),
        )

        // Even an authoritative call with empty textureEntryBytes (e.g. BodyShapeStudio / OutfitsAppearanceScreen)
        // must NOT mark authoritativeTexturesReceived = true.
        store.applyAvatarAppearance(
            avatarId = avatarId,
            textureEntryBytes = ByteArray(0),
            visualParams = byteArrayOf(140.toByte(), 64),
            appearanceVersion = 1,
            cofVersion = 1,
            hoverHeight = Vec3.ZERO,
            authoritative = true,
        )
        assertFalse(store.avatarAppearance(avatarId)!!.authoritativeTexturesReceived)
        assertEquals(
            preAuthHeadTex,
            AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.HEAD_BAKED, store.avatarAppearance(avatarId), store.get(localId)?.textures),
        )

        // Authoritative OpenSim AvatarAppearance carrying unbaked classic UPPER_BODYPAINT (slot 5) instead of UPPER_BAKED (slot 9).
        store.applyAvatarAppearance(
            avatarId = avatarId,
            textureEntryBytes = simpleTextureEntryBytes(FaceAppearance.BLANK_ID, AvatarTextureSlots.UPPER_BODYPAINT, openSimBodypaintTex),
            visualParams = ByteArray(0),
            appearanceVersion = 2,
            cofVersion = 2,
            hoverHeight = Vec3.ZERO,
            authoritative = true,
        )
        val afterOpenSimAuth = store.avatarAppearance(avatarId)!!
        assertTrue(afterOpenSimAuth.authoritativeTexturesReceived)
        // FALLBACK_SLOTS inside state.textures still resolves UPPER_BAKED -> UPPER_BODYPAINT.
        assertEquals(
            openSimBodypaintTex,
            AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.UPPER_BAKED, afterOpenSimAuth, store.get(localId)?.textures),
        )
        // Stale pre-appearance HEAD_BAKED is cleared.
        assertNull(AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.HEAD_BAKED, afterOpenSimAuth, store.get(localId)?.textures))

        // Subsequent empty textureEntryBytes shape edit preserves authoritativeTexturesReceived = true and existing textures.
        store.applyAvatarAppearance(
            avatarId = avatarId,
            textureEntryBytes = ByteArray(0),
            visualParams = byteArrayOf(150.toByte(), 70),
            appearanceVersion = 2,
            cofVersion = 2,
            hoverHeight = Vec3.ZERO,
            authoritative = false,
        )
        val afterPostAuthShapeEdit = store.avatarAppearance(avatarId)!!
        assertTrue(afterPostAuthShapeEdit.authoritativeTexturesReceived)
        assertEquals(
            openSimBodypaintTex,
            AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.UPPER_BAKED, afterPostAuthShapeEdit, store.get(localId)?.textures),
        )

        // AvatarAppearanceState equals/hashCode includes authoritativeTexturesReceived.
        val stateFalse = AvatarAppearanceState(avatarId, authoritativeTexturesReceived = false)
        val stateTrue = AvatarAppearanceState(avatarId, authoritativeTexturesReceived = true)
        assertNotEquals(stateFalse, stateTrue)
        assertEquals(stateTrue, AvatarAppearanceState(avatarId, authoritativeTexturesReceived = true))
        assertEquals(stateTrue.hashCode(), AvatarAppearanceState(avatarId, authoritativeTexturesReceived = true).hashCode())
    }

    @Test
    fun altInverseBindJointOverridesShiftRigBonesSafely() {
        fun matWithTrans(x: Float, y: Float, z: Float) = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            x, y, z, 1f,
        )
        val idMat = matWithTrans(0f, 0f, 0f)
        val skin = LlMesh.MeshSkin(
            jointNames = listOf(
                "mPelvis", // root: must be ignored
                "PELVIS", // collision volume: must be ignored
                "mFaceJaw", // valid Bento facial bone override
                "mHead", // unset (0,0,0) on non-zero default bone: must be ignored
                "mChest", // out-of-range (>3m): must be ignored
                "mTorso", // NaN: must be ignored
            ),
            bindShape = idMat,
            inverseBind = List(6) { idMat },
            altInverseBind = listOf(
                matWithTrans(0f, 0f, 0.5f),
                matWithTrans(0.1f, 0.2f, 0.3f),
                matWithTrans(0.055f, 0.0f, -0.025f),
                matWithTrans(0f, 0f, 0f),
                matWithTrans(0f, 0f, 12.0f),
                matWithTrans(Float.NaN, 0f, 0f),
            ),
            pelvisOffset = 0f,
        )

        val overrides = AvatarRig.extractJointPositionOverrides(skin)
        assertEquals(setOf("mFaceJaw"), overrides.keys)
        val jawOverride = overrides.getValue("mFaceJaw")
        assertEquals(0.055f, jawOverride.x, 1e-5f)
        assertEquals(0.0f, jawOverride.y, 1e-5f)
        assertEquals(-0.025f, jawOverride.z, 1e-5f)

        val basePose = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT, motion = AvatarMotionPose.STAND)
        val overriddenPose = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            jointPosOverrides = overrides,
        )
        val delta = (overriddenPose.jointPosition("mFaceJaw") - basePose.jointPosition("mFaceJaw")).length()
        assertTrue("Expected mFaceJaw world position to shift with override (delta=$delta)", delta > 0.01f)
        // Unaffected bones remain identical.
        val chestDelta = (overriddenPose.jointPosition("mChest") - basePose.jointPosition("mChest")).length()
        assertEquals(0f, chestDelta, 1e-5f)
    }

    @Test
    fun bentoFaceJointCompactionReducesToMaxBonesAndMatchesCpuSkinning() {
        val totalJoints = 90
        val jointNames = List(totalJoints) { idx ->
            AvatarRig.JOINTS[idx % AvatarRig.JOINTS.size].name
        }
        val idMat = FloatArray(16).apply {
            this[0] = 1f
            this[5] = 1f
            this[10] = 1f
            this[15] = 1f
        }
        val skin = LlMesh.MeshSkin(
            jointNames = jointNames,
            bindShape = idMat,
            inverseBind = List(totalJoints) { idMat },
            altInverseBind = emptyList(),
            pelvisOffset = 0f,
        )

        // Face 0 references 28 distinct joints spread across the 90-joint Bento rig.
        val vCount = 28
        val pos = FloatArray(vCount * 3) { i -> (i % 3) * 0.1f + (i / 3) * 0.02f }
        val nrm = FloatArray(vCount * 3) { i -> if (i % 3 == 2) 1f else 0f }
        val uvs = FloatArray(vCount * 2) { 0.5f }
        val indices = IntArray(vCount) { it }
        val joints = IntArray(vCount * 4)
        val weights = FloatArray(vCount * 4)
        for (v in 0 until vCount) {
            val j0 = (v * 3) % totalJoints
            val j1 = ((v * 3) + 1) % totalJoints
            joints[v * 4] = j0
            joints[v * 4 + 1] = j1
            weights[v * 4] = 0.65f
            weights[v * 4 + 1] = 0.35f
        }
        val face = MeshFace(0, pos, nrm, uvs, indices, joints, weights)

        val compacted = MeshSkinner.compactFaceJoints(face, totalJoints, maxBones = 56)
        assertNotNull("28-bone face in 90-joint Bento rig must compact <= 56", compacted)
        val comp = compacted!!
        assertTrue("Active joint count must be <= 56", comp.activeJointIndices.size <= 56)
        assertTrue("Active joint count must be >= 28", comp.activeJointIndices.size >= 28)

        val pose = AvatarRig.computePose(1.8f, 0f, AvatarMotionPose.WALK, 0.35f)
        val fullPalette = MeshSkinner.palette(skin, pose)
        val cpuSkinned = MeshSkinner.skinFace(face, skin, pose, fullPalette)
        val flatCompacted = MeshSkinner.flattenCompactedPalette(fullPalette, comp.activeJointIndices)

        val remappedJoints = comp.face.skinJoints!!
        val remappedWeights = comp.face.skinWeights!!
        for (v in 0 until vCount) {
            val px = pos[v * 3]
            val py = pos[v * 3 + 1]
            val pz = pos[v * 3 + 2]
            var sx = 0f
            var sy = 0f
            var sz = 0f
            for (k in 0 until 4) {
                val w = remappedWeights[v * 4 + k]
                if (w <= 0f) continue
                val b = remappedJoints[v * 4 + k]
                assertTrue("Remapped joint $b out of compacted palette", b in comp.activeJointIndices.indices)
                val o = b * 16
                sx += w * (flatCompacted[o] * px + flatCompacted[o + 4] * py + flatCompacted[o + 8] * pz + flatCompacted[o + 12])
                sy += w * (flatCompacted[o + 1] * px + flatCompacted[o + 5] * py + flatCompacted[o + 9] * pz + flatCompacted[o + 13])
                sz += w * (flatCompacted[o + 2] * px + flatCompacted[o + 6] * py + flatCompacted[o + 10] * pz + flatCompacted[o + 14])
            }
            assertEquals("vertex $v X parity", cpuSkinned.positions[v * 3], sx, 1e-4f)
            assertEquals("vertex $v Y parity", cpuSkinned.positions[v * 3 + 1], sy, 1e-4f)
            assertEquals("vertex $v Z parity", cpuSkinned.positions[v * 3 + 2], sz, 1e-4f)
        }

        // Face referencing 60 distinct joints exceeds ES 3.0 cap (56) -> returns null for per-face CPU fallback.
        val wideJoints = IntArray(60 * 4) { idx -> if (idx % 4 == 0) idx / 4 else 0 }
        val wideWeights = FloatArray(60 * 4) { idx -> if (idx % 4 == 0) 1f else 0f }
        val wideFace = MeshFace(
            faceIndex = 1,
            positions = FloatArray(60 * 3),
            normals = FloatArray(60 * 3) { i -> if (i % 3 == 2) 1f else 0f },
            uvs = FloatArray(60 * 2),
            indices = IntArray(60) { it },
            skinJoints = wideJoints,
            skinWeights = wideWeights,
        )
        assertNull("60-bone face must return null when maxBones = 56", MeshSkinner.compactFaceJoints(wideFace, totalJoints, maxBones = 56))
        assertNotNull("60-bone face must compact when maxBones = 64", MeshSkinner.compactFaceJoints(wideFace, totalJoints, maxBones = 64))
    }

    @Test
    fun avatarBodyMeshFacesCompactForGlesEs3AndEs2AndMatchCpuSkinning() {
        val skin = AvatarBodyMesh.SKIN
        val pose = AvatarRig.computePose(1.8f, 0f, AvatarMotionPose.WALK, 0.45f)
        val fullPalette = MeshSkinner.palette(skin, pose)
        val cpuFaces = AvatarBodyMesh.skinFor(pose)

        for (limit in listOf(56, 24)) {
            for (fIdx in AvatarBodyMesh.FACES.indices) {
                val raw = AvatarBodyMesh.FACES[fIdx]
                val compacted = MeshSkinner.compactFaceJoints(raw, skin.jointNames.size, maxBones = limit)
                assertNotNull("AvatarBodyMesh face $fIdx must compact for maxBones=$limit", compacted)
                val comp = compacted!!
                assertTrue(comp.activeJointIndices.size <= limit)
                val flat = MeshSkinner.flattenCompactedPalette(fullPalette, comp.activeJointIndices)
                val remappedJoints = comp.face.skinJoints!!
                val remappedWeights = comp.face.skinWeights!!
                val cpu = cpuFaces[fIdx]
                for (v in 0 until raw.vertexCount) {
                    val px = raw.positions[v * 3]
                    val py = raw.positions[v * 3 + 1]
                    val pz = raw.positions[v * 3 + 2]
                    var sx = 0f
                    var sy = 0f
                    var sz = 0f
                    for (k in 0 until 4) {
                        val w = remappedWeights[v * 4 + k]
                        if (w <= 0f) continue
                        val o = remappedJoints[v * 4 + k] * 16
                        sx += w * (flat[o] * px + flat[o + 4] * py + flat[o + 8] * pz + flat[o + 12])
                        sy += w * (flat[o + 1] * px + flat[o + 5] * py + flat[o + 9] * pz + flat[o + 13])
                        sz += w * (flat[o + 2] * px + flat[o + 6] * py + flat[o + 10] * pz + flat[o + 14])
                    }
                    assertEquals("face $fIdx v$v X", cpu.positions[v * 3], sx, 1e-4f)
                    assertEquals("face $fIdx v$v Y", cpu.positions[v * 3 + 1], sy, 1e-4f)
                    assertEquals("face $fIdx v$v Z", cpu.positions[v * 3 + 2], sz, 1e-4f)
                }
            }
        }
    }

    @Test
    fun fiveAvatarSixtyBoneCompactedPaletteUpdateReusesScratchBuffers() {
        val jointNames = List(60) { idx -> AvatarRig.JOINTS[idx % AvatarRig.JOINTS.size].name }
        val idMat = FloatArray(16).apply {
            this[0] = 1f
            this[5] = 1f
            this[10] = 1f
            this[15] = 1f
        }
        val skin = LlMesh.MeshSkin(jointNames, idMat, List(60) { idMat }, emptyList(), 0f)
        val activeJoints = IntArray(32) { it * 2 % 60 }
        val scratchPerAvatar = Array(5) { FloatArray(activeJoints.size * 16) }
        val poses = Array(5) { idx -> AvatarRig.computePose(1.75f + idx * 0.02f, 0f, AvatarMotionPose.WALK, idx * 0.1f) }

        // Warmup + verify scratch array identity is preserved (zero steady-state array allocations).
        repeat(20) {
            for (a in 0 until 5) {
                val pal = MeshSkinner.palette(skin, poses[a])
                val out = MeshSkinner.flattenCompactedPalette(pal, activeJoints, scratchPerAvatar[a])
                assertSame("flattenCompactedPalette must reuse provided scratch array", scratchPerAvatar[a], out)
            }
        }
    }

    @Test
    fun hiddenClassicSlotsExcludesHudAttachmentsAndIncludesLinkedChildPrims() {
        val store = SceneStore()
        val avatarId = UUID.fromString("aaaaaaaa-1111-2222-3333-444444444444")
        val avatar = SimObject(localId = 100L, fullId = avatarId, pcode = PCode.AVATAR)
        fun faceOf(texId: UUID) = FaceAppearance(
            textureId = texId,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        )
        val hudPreview = SimObject(
            localId = 101L,
            parentId = 100L,
            attachmentPoint = AttachmentPoint.HUD_CENTER,
            textures = TextureEntry(
                default = faceOf(AvatarTextureSlots.BOM_HEAD),
                faces = emptyMap(),
            ),
        )
        val bodyRoot = SimObject(
            localId = 102L,
            parentId = 100L,
            attachmentPoint = 1, // Chest
            textures = TextureEntry(
                default = faceOf(FaceAppearance.BLANK_ID),
                faces = emptyMap(),
            ),
        )
        val bodyChildPrim = SimObject(
            localId = 103L,
            parentId = 102L,
            attachmentPoint = 0,
            textures = TextureEntry(
                default = faceOf(AvatarTextureSlots.BOM_UPPER),
                faces = emptyMap(),
            ),
        )
        store.putForTest(avatar)
        store.putForTest(hudPreview)
        store.putForTest(bodyRoot)
        store.putForTest(bodyChildPrim)

        // Direct call to hiddenClassicSlots must ignore HUD attachments even if passed directly.
        val directHidden = AvatarAppearanceResolver.hiddenClassicSlots(listOf(hudPreview, bodyRoot, bodyChildPrim))
        assertEquals(setOf(AvatarTextureSlots.UPPER_BAKED), directHidden)

        // SceneStore.bodyAttachmentsOf excludes HUDs and traverses linked child prims.
        val bodyAttachments = store.bodyAttachmentsOf(100L)
        assertEquals(setOf(102L, 103L), bodyAttachments.map { it.localId }.toSet())
        assertEquals(setOf(AvatarTextureSlots.UPPER_BAKED), AvatarAppearanceResolver.hiddenClassicSlots(bodyAttachments))
    }

    @Test
    fun sceneStoreAppearanceRevisionAndObserveFlowEmitOnMutations() = kotlinx.coroutines.test.runTest {
        val store = SceneStore()
        val avatarId = UUID.fromString("bbbbbbbb-1111-2222-3333-444444444444")
        val initialRev = store.appearanceRevision.value
        assertNull(store.avatarAppearance(avatarId))

        val params = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 200.toByte() }
        store.applyAvatarAppearance(
            avatarId = avatarId,
            textureEntryBytes = ByteArray(0),
            visualParams = params,
            appearanceVersion = 3,
            cofVersion = 7,
            hoverHeight = Vec3(0f, 0f, 0.1f),
        )
        val revAfterAppearance = store.appearanceRevision.value
        assertTrue("appearanceRevision must advance on applyAvatarAppearance", revAfterAppearance > initialRev)

        val observed = store.observeAvatarAppearance(avatarId).first()
        assertNotNull(observed)
        assertEquals(200.toByte(), observed!!.visualParams[VisualParams.IDX_HEIGHT])
        assertEquals(0.1f, observed.hoverHeight.z, 1e-4f)

        store.setAvatarHoverHeight(avatarId, 0.25f)
        val revAfterHover = store.appearanceRevision.value
        assertTrue("appearanceRevision must advance on hover height change", revAfterHover > revAfterAppearance)

        store.applyAvatarAnimation(avatarId, listOf(UUID.fromString("6ed24bd8-91aa-4b12-ccc7-c97c857ab4e0")))
        val revAfterAnim = store.appearanceRevision.value
        assertTrue("appearanceRevision must advance on animation change", revAfterAnim > revAfterHover)

        store.clear()
        assertTrue("appearanceRevision must advance on clear", store.appearanceRevision.value > revAfterAnim)
        assertNull(store.avatarAppearance(avatarId))
    }

    private fun matrixColumnNorms(m: FloatArray): Vec3 {
        val sx = sqrt(m[0] * m[0] + m[1] * m[1] + m[2] * m[2])
        val sy = sqrt(m[4] * m[4] + m[5] * m[5] + m[6] * m[6])
        val sz = sqrt(m[8] * m[8] + m[9] * m[9] + m[10] * m[10])
        return Vec3(sx, sy, sz)
    }

    private fun standardDescendantsOf(rootName: String): List<AvatarRig.JointDef> {
        val ancestors = HashSet<String>().apply { add(rootName) }
        val result = ArrayList<AvatarRig.JointDef>()
        for (j in AvatarRig.JOINTS) {
            val isCollisionVolume = j.scale.x != 1f || j.scale.y != 1f || j.scale.z != 1f
            if (!isCollisionVolume && j.parent != null && j.parent in ancestors) {
                ancestors += j.name
                result += j
            }
        }
        return result
    }

    @Test
    fun morphScalePropagatesToSkeletonAndBentoDescendantsWithoutDoubleScalingCollisionVolumes() {
        val neckScale = Vec3(1.15f, 1.15f, 1.10f)
        val headScale = Vec3(1.25f, 1.25f, 1.25f)
        val leftHandScale = Vec3(1.30f, 1.30f, 1.30f)
        val rightHandScale = Vec3(0.85f, 0.85f, 0.85f)
        val leftFootScale = Vec3(1.20f, 1.20f, 1.20f)
        val rightFootScale = Vec3(0.90f, 0.90f, 0.90f)

        val morph = AvatarShapeMorph(
            jointScales = mapOf(
                "mNeck" to neckScale,
                "NECK" to neckScale,
                "mHead" to headScale,
                "HEAD" to headScale,
                "mWristLeft" to leftHandScale,
                "L_HAND" to leftHandScale,
                "mWristRight" to rightHandScale,
                "R_HAND" to rightHandScale,
                "mFootLeft" to leftFootScale,
                "L_FOOT" to leftFootScale,
                "mFootRight" to rightFootScale,
                "R_FOOT" to rightFootScale,
            ),
            hasVisualParams = true,
        )

        val basePose = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT, motion = AvatarMotionPose.STAND)
        val scaledPose = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            shapeMorph = morph,
        )

        val expectedHeadWorldScale = Vec3(
            neckScale.x * headScale.x,
            neckScale.y * headScale.y,
            neckScale.z * headScale.z,
        )

        // All 49 standard/Bento descendants of mHead inherit neck * head world scale.
        val headDescendants = standardDescendantsOf("mHead")
        assertEquals("Expected 49 standard/Bento descendants of mHead", 49, headDescendants.size)
        for (j in headDescendants) {
            val ws = scaledPose.jointScale(j.name)
            assertEquals("${j.name} worldScale.x", expectedHeadWorldScale.x, ws.x, 1e-4f)
            assertEquals("${j.name} worldScale.y", expectedHeadWorldScale.y, ws.y, 1e-4f)
            assertEquals("${j.name} worldScale.z", expectedHeadWorldScale.z, ws.z, 1e-4f)
            val norms = matrixColumnNorms(scaledPose.jointMatrix(j.name)!!)
            assertEquals("${j.name} matrix scale X", expectedHeadWorldScale.x, norms.x, 1e-4f)
            assertEquals("${j.name} matrix scale Y", expectedHeadWorldScale.y, norms.y, 1e-4f)
            assertEquals("${j.name} matrix scale Z", expectedHeadWorldScale.z, norms.z, 1e-4f)
        }
        // Spot-check key Bento face & eye joints' parent-relative offsets scale with parent worldScale.
        val baseEyeLocal = basePose.jointRotation("mHead").inverse()
            .rotate(basePose.jointPosition("mEyeLeft") - basePose.jointPosition("mHead"))
        val scaledEyeLocal = scaledPose.jointRotation("mHead").inverse()
            .rotate(scaledPose.jointPosition("mEyeLeft") - scaledPose.jointPosition("mHead"))
        assertEquals(baseEyeLocal.x * expectedHeadWorldScale.x, scaledEyeLocal.x, 1e-4f)
        assertEquals(baseEyeLocal.y * expectedHeadWorldScale.y, scaledEyeLocal.y, 1e-4f)
        assertEquals(baseEyeLocal.z * expectedHeadWorldScale.z, scaledEyeLocal.z, 1e-4f)

        val baseJawLocal = basePose.jointRotation("mFaceRoot").inverse()
            .rotate(basePose.jointPosition("mFaceJaw") - basePose.jointPosition("mFaceRoot"))
        val scaledJawLocal = scaledPose.jointRotation("mFaceRoot").inverse()
            .rotate(scaledPose.jointPosition("mFaceJaw") - scaledPose.jointPosition("mFaceRoot"))
        assertEquals(baseJawLocal.x * expectedHeadWorldScale.x, scaledJawLocal.x, 1e-4f)
        assertEquals(baseJawLocal.y * expectedHeadWorldScale.y, scaledJawLocal.y, 1e-4f)
        assertEquals(baseJawLocal.z * expectedHeadWorldScale.z, scaledJawLocal.z, 1e-4f)

        // All 15 left + 15 right Bento finger joints inherit mWristLeft / mWristRight scale.
        val leftFingers = standardDescendantsOf("mWristLeft")
        val rightFingers = standardDescendantsOf("mWristRight")
        assertEquals("Expected 15 left Bento finger joints", 15, leftFingers.size)
        assertEquals("Expected 15 right Bento finger joints", 15, rightFingers.size)
        for (j in leftFingers) {
            val norms = matrixColumnNorms(scaledPose.jointMatrix(j.name)!!)
            assertEquals("${j.name} matrix scale X", leftHandScale.x, norms.x, 1e-4f)
            assertEquals("${j.name} matrix scale Y", leftHandScale.y, norms.y, 1e-4f)
            assertEquals("${j.name} matrix scale Z", leftHandScale.z, norms.z, 1e-4f)
        }
        for (j in rightFingers) {
            val norms = matrixColumnNorms(scaledPose.jointMatrix(j.name)!!)
            assertEquals("${j.name} matrix scale X", rightHandScale.x, norms.x, 1e-4f)
            assertEquals("${j.name} matrix scale Y", rightHandScale.y, norms.y, 1e-4f)
            assertEquals("${j.name} matrix scale Z", rightHandScale.z, norms.z, 1e-4f)
        }
        val baseIndexLocal = basePose.jointRotation("mWristLeft").inverse()
            .rotate(basePose.jointPosition("mHandIndex1Left") - basePose.jointPosition("mWristLeft"))
        val scaledIndexLocal = scaledPose.jointRotation("mWristLeft").inverse()
            .rotate(scaledPose.jointPosition("mHandIndex1Left") - scaledPose.jointPosition("mWristLeft"))
        assertEquals(baseIndexLocal.x * leftHandScale.x, scaledIndexLocal.x, 1e-4f)
        assertEquals(baseIndexLocal.y * leftHandScale.y, scaledIndexLocal.y, 1e-4f)
        assertEquals(baseIndexLocal.z * leftHandScale.z, scaledIndexLocal.z, 1e-4f)

        // Both toe joints inherit mFootLeft / mFootRight scale.
        val leftToes = standardDescendantsOf("mFootLeft")
        val rightToes = standardDescendantsOf("mFootRight")
        assertEquals(listOf("mToeLeft"), leftToes.map { it.name })
        assertEquals(listOf("mToeRight"), rightToes.map { it.name })
        assertEquals(leftFootScale.x, matrixColumnNorms(scaledPose.jointMatrix("mToeLeft")!!).x, 1e-4f)
        assertEquals(rightFootScale.x, matrixColumnNorms(scaledPose.jointMatrix("mToeRight")!!).x, 1e-4f)

        // Fitted-mesh collision volumes keep ONLY their own local shapeMorph scale (no double scaling),
        // while their parent-relative offsets scale with parent worldScale.
        val expectedVolScales = mapOf(
            "NECK" to neckScale,
            "HEAD" to headScale,
            "L_HAND" to leftHandScale,
            "R_HAND" to rightHandScale,
            "L_FOOT" to leftFootScale,
            "R_FOOT" to rightFootScale,
        )
        for ((volName, expectedScale) in expectedVolScales) {
            val norms = matrixColumnNorms(scaledPose.jointMatrix(volName)!!)
            assertEquals("$volName must not double-scale X", expectedScale.x, norms.x, 1e-4f)
            assertEquals("$volName must not double-scale Y", expectedScale.y, norms.y, 1e-4f)
            assertEquals("$volName must not double-scale Z", expectedScale.z, norms.z, 1e-4f)
        }
        val baseHeadVolLocal = basePose.jointRotation("mHead").inverse()
            .rotate(basePose.jointPosition("HEAD") - basePose.jointPosition("mHead"))
        val scaledHeadVolLocal = scaledPose.jointRotation("mHead").inverse()
            .rotate(scaledPose.jointPosition("HEAD") - scaledPose.jointPosition("mHead"))
        assertEquals(baseHeadVolLocal.x * expectedHeadWorldScale.x, scaledHeadVolLocal.x, 1e-4f)
        assertEquals(baseHeadVolLocal.y * expectedHeadWorldScale.y, scaledHeadVolLocal.y, 1e-4f)
        assertEquals(baseHeadVolLocal.z * expectedHeadWorldScale.z, scaledHeadVolLocal.z, 1e-4f)
    }

    @Test
    fun attachmentTransformScalesOffsetsProportionallyWithAccumulatedBoneScale() {
        val headScale = Vec3(1.30f, 1.20f, 1.40f)
        val handScale = Vec3(1.35f, 1.35f, 1.35f)
        val morph = AvatarShapeMorph(
            jointScales = mapOf(
                "mHead" to headScale,
                "mWristLeft" to handScale,
            ),
            hasVisualParams = true,
        )

        val basePose = AvatarRig.computePose(avatarScaleZ = AvatarRig.REST_HEIGHT, motion = AvatarMotionPose.STAND)
        val scaledPose = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            shapeMorph = morph,
        )

        // Check Skull (2 -> mSkull, inherits mHead), Mouth (11 -> mHead), Chin (12 -> mHead),
        // Left Ear (13 -> mHead), Right Ear (14 -> mHead), and Left Hand (5 -> mWristLeft).
        val points = listOf(2, 11, 12, 13, 14, 5)
        for (ptId in points) {
            val anchor = AvatarRig.ATTACHMENT_ANCHORS.getValue(ptId)
            val bone = requireNotNull(anchor.bone) { "point $ptId expected a non-null bone" }
            val expectedScale = scaledPose.jointScale(bone)
            val (baseAttachPos, _) = basePose.attachmentTransform(ptId)
            val (scaledAttachPos, _) = scaledPose.attachmentTransform(ptId)

            val baseLocalOff = basePose.jointRotation(bone).inverse()
                .rotate(baseAttachPos - basePose.jointPosition(bone))
            val scaledLocalOff = scaledPose.jointRotation(bone).inverse()
                .rotate(scaledAttachPos - scaledPose.jointPosition(bone))

            assertEquals("point $ptId X offset", baseLocalOff.x * expectedScale.x, scaledLocalOff.x, 1e-4f)
            assertEquals("point $ptId Y offset", baseLocalOff.y * expectedScale.y, scaledLocalOff.y, 1e-4f)
            assertEquals("point $ptId Z offset", baseLocalOff.z * expectedScale.z, scaledLocalOff.z, 1e-4f)
        }
    }

    @Test
    fun heightChangesPreserveShoulderHipWidthsAndJointPosOverrides() {
        val overrides = mapOf(
            "mFaceJaw" to Vec3(0.045f, 0.012f, -0.038f),
            "mCollarLeft" to Vec3(-0.025f, 0.095f, 0.170f),
        )

        // 1. Fallback mode (empty visualParams / Animesh): avatarScaleZ scales Z rest offsets only.
        val shortFallback = AvatarRig.computePose(
            avatarScaleZ = 1.40f,
            motion = AvatarMotionPose.STAND,
            jointPosOverrides = overrides,
        )
        val tallFallback = AvatarRig.computePose(
            avatarScaleZ = 2.40f,
            motion = AvatarMotionPose.STAND,
            jointPosOverrides = overrides,
        )
        assertTrue(
            "Taller fallback avatar must have greater vertical span",
            (tallFallback.jointPosition("mHead").z - tallFallback.jointPosition("mFootLeft").z) >
                (shortFallback.jointPosition("mHead").z - shortFallback.jointPosition("mFootLeft").z) + 0.4f,
        )
        // Collar and hip world X/Y coordinates remain unchanged; shoulder local X/Y offsets remain unchanged
        // (and world X/Y are invariant when collar roll is neutral).
        for (joint in listOf("mCollarLeft", "mCollarRight", "mHipLeft", "mHipRight")) {
            assertEquals("$joint X invariant under avatarScaleZ", shortFallback.jointPosition(joint).x, tallFallback.jointPosition(joint).x, 1e-4f)
            assertEquals("$joint Y invariant under avatarScaleZ", shortFallback.jointPosition(joint).y, tallFallback.jointPosition(joint).y, 1e-4f)
        }
        for ((shoulder, collar) in listOf("mShoulderLeft" to "mCollarLeft", "mShoulderRight" to "mCollarRight")) {
            val shortLocal = shortFallback.jointRotation(collar).inverse()
                .rotate(shortFallback.jointPosition(shoulder) - shortFallback.jointPosition(collar))
            val tallLocal = tallFallback.jointRotation(collar).inverse()
                .rotate(tallFallback.jointPosition(shoulder) - tallFallback.jointPosition(collar))
            assertEquals("$shoulder local X invariant under avatarScaleZ", shortLocal.x, tallLocal.x, 1e-4f)
            assertEquals("$shoulder local Y invariant under avatarScaleZ", shortLocal.y, tallLocal.y, 1e-4f)
        }
        // jointPosOverrides local offsets remain invariant on all 3 axes (X, Y, Z).
        val shortJawLocal = shortFallback.jointRotation("mFaceRoot").inverse()
            .rotate(shortFallback.jointPosition("mFaceJaw") - shortFallback.jointPosition("mFaceRoot"))
        val tallJawLocal = tallFallback.jointRotation("mFaceRoot").inverse()
            .rotate(tallFallback.jointPosition("mFaceJaw") - tallFallback.jointPosition("mFaceRoot"))
        assertEquals(overrides.getValue("mFaceJaw").x, shortJawLocal.x, 1e-4f)
        assertEquals(overrides.getValue("mFaceJaw").y, shortJawLocal.y, 1e-4f)
        assertEquals(overrides.getValue("mFaceJaw").z, shortJawLocal.z, 1e-4f)
        assertEquals(shortJawLocal.x, tallJawLocal.x, 1e-4f)
        assertEquals(shortJawLocal.y, tallJawLocal.y, 1e-4f)
        assertEquals(shortJawLocal.z, tallJawLocal.z, 1e-4f)
        // Matrix scale must NOT carry isotropic hScale.
        val tallChestNorms = matrixColumnNorms(tallFallback.jointMatrix("mChest")!!)
        assertEquals(1f, tallChestNorms.x, 1e-4f)
        assertEquals(1f, tallChestNorms.y, 1e-4f)
        assertEquals(1f, tallChestNorms.z, 1e-4f)

        // 2. VisualParams mode (IDX_HEIGHT drives vertical spine/leg Z offsets; hasVisualParams = true).
        assertFalse(VisualParams.decode(ByteArray(0)).hasVisualParams)
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val baseVp = VisualParams.defaultParams()
        val shortMorph = VisualParams.decode(VisualParams.writeSlider(baseVp, heightSpec, 0.0f))
        val tallMorph = VisualParams.decode(VisualParams.writeSlider(baseVp, heightSpec, 1.0f))
        assertTrue(shortMorph.hasVisualParams)
        assertTrue(tallMorph.hasVisualParams)

        val shortVpPose = AvatarRig.computePose(
            avatarScaleZ = 1.55f,
            motion = AvatarMotionPose.STAND,
            shapeMorph = shortMorph,
            jointPosOverrides = overrides,
        )
        val tallVpPose = AvatarRig.computePose(
            avatarScaleZ = 2.25f,
            motion = AvatarMotionPose.STAND,
            shapeMorph = tallMorph,
            jointPosOverrides = overrides,
        )
        val shortSpan = shortVpPose.jointPosition("mHead").z - shortVpPose.jointPosition("mFootLeft").z
        val tallSpan = tallVpPose.jointPosition("mHead").z - tallVpPose.jointPosition("mFootLeft").z
        assertTrue("VisualParams IDX_HEIGHT=1.0 must produce a taller skeleton than 0.0 ($shortSpan -> $tallSpan)", tallSpan > shortSpan + 0.30f)

        for (joint in listOf("mShoulderLeft", "mShoulderRight", "mHipLeft", "mHipRight")) {
            assertEquals("$joint X invariant under IDX_HEIGHT", shortVpPose.jointPosition(joint).x, tallVpPose.jointPosition(joint).x, 1e-4f)
            assertEquals("$joint Y invariant under IDX_HEIGHT", shortVpPose.jointPosition(joint).y, tallVpPose.jointPosition(joint).y, 1e-4f)
        }
        val shortVpJaw = shortVpPose.jointRotation("mFaceRoot").inverse()
            .rotate(shortVpPose.jointPosition("mFaceJaw") - shortVpPose.jointPosition("mFaceRoot"))
        val tallVpJaw = tallVpPose.jointRotation("mFaceRoot").inverse()
            .rotate(tallVpPose.jointPosition("mFaceJaw") - tallVpPose.jointPosition("mFaceRoot"))
        assertEquals(shortVpJaw.x, tallVpJaw.x, 1e-4f)
        assertEquals(shortVpJaw.y, tallVpJaw.y, 1e-4f)
        assertEquals(shortVpJaw.z, tallVpJaw.z, 1e-4f)

        // When VisualParams are present, changing avatarScaleZ alone does not stretch bone lengths.
        val sameVpDifferentScaleZ = AvatarRig.computePose(
            avatarScaleZ = 2.60f,
            motion = AvatarMotionPose.STAND,
            shapeMorph = tallMorph,
        )
        val tallVpUnoverridden = AvatarRig.computePose(
            avatarScaleZ = 1.90f,
            motion = AvatarMotionPose.STAND,
            shapeMorph = tallMorph,
        )
        assertEquals(
            tallVpUnoverridden.jointPosition("mHead").z - tallVpUnoverridden.jointPosition("mFootLeft").z,
            sameVpDifferentScaleZ.jointPosition("mHead").z - sameVpDifferentScaleZ.jointPosition("mFootLeft").z,
            1e-4f,
        )
    }

    @Test
    fun pelvisBaseZKeepsSolesGroundedForShortAndTallAvatarsAcrossMotions() {
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val baseVp = VisualParams.defaultParams()
        val configs = listOf(
            // (label, avatarScaleZ, shapeMorph)
            Triple("short-fallback", 1.40f, null),
            Triple("default-fallback", AvatarRig.REST_HEIGHT, null),
            Triple("tall-fallback", 2.40f, null),
            Triple("short-vp", 1.55f, VisualParams.decode(VisualParams.writeSlider(baseVp, heightSpec, 0.0f))),
            Triple("tall-vp", 2.25f, VisualParams.decode(VisualParams.writeSlider(baseVp, heightSpec, 1.0f))),
        )
        val soleThicknessRest = AvatarRig.SOLE_TO_PELVIS - (0.041f + 0.491f + 0.468f + 0.061f)

        for ((label, scaleZ, morph) in configs) {
            val groundZ = -0.5f * scaleZ
            val stand = AvatarRig.computePose(avatarScaleZ = scaleZ, motion = AvatarMotionPose.STAND, shapeMorph = morph)
            val walk = AvatarRig.computePose(avatarScaleZ = scaleZ, motion = AvatarMotionPose.WALK, phaseSeconds = 0.25f, shapeMorph = morph)
            val sit = AvatarRig.computePose(avatarScaleZ = scaleZ, motion = AvatarMotionPose.SIT, shapeMorph = morph)
            val crouch = AvatarRig.computePose(avatarScaleZ = scaleZ, motion = AvatarMotionPose.CROUCH, shapeMorph = morph)

            // STAND: sole sits right on the ground plane (-0.5 * avatarScaleZ).
            val soleScale = if (morph?.hasVisualParams == true) stand.jointScale("mFootLeft").z else scaleZ / AvatarRig.REST_HEIGHT
            val standSoleZ = stand.jointPosition("mFootLeft").z - soleThicknessRest * soleScale
            assertEquals("$label STAND sole must stay grounded at $groundZ", groundZ, standSoleZ, 1e-3f)

            // WALK: lowest foot stays near ground plane (within +/- 0.15m).
            val walkLowestFootZ = minOf(walk.jointPosition("mFootLeft").z, walk.jointPosition("mFootRight").z) - soleThicknessRest * soleScale
            assertTrue("$label WALK lowest sole ($walkLowestFootZ) should stay near ground ($groundZ)", abs(walkLowestFootZ - groundZ) < 0.15f)

            // SIT and CROUCH: pelvis lowers below STAND and feet stay finite and within reasonable bounds of ground.
            assertTrue("$label SIT pelvis must drop below STAND", sit.pelvisZ < stand.pelvisZ - 0.15f)
            assertTrue("$label CROUCH pelvis must drop below STAND", crouch.pelvisZ < stand.pelvisZ - 0.15f)
            val crouchSoleZ = crouch.jointPosition("mFootLeft").z - soleThicknessRest * soleScale
            assertTrue("$label CROUCH sole ($crouchSoleZ) should stay near ground ($groundZ)", abs(crouchSoleZ - groundZ) < 0.15f)
        }
    }

    @Test
    fun animConstraintsSolveConsistentlyWithParentScaledOffsets() {
        val c = KeyframeAnim.AnimConstraint(
            chainLength = 2,
            constraintType = AnimConstraints.CONSTRAINT_TYPE_POINT,
            sourceVolume = "L_HAND",
            sourceOffset = Vec3.ZERO,
            targetVolume = "CHEST",
            targetOffset = Vec3.ZERO,
            targetDir = Vec3.ZERO,
            easeInStart = 0f,
            easeInStop = 0f,
            easeOutStart = 10f,
            easeOutStop = 10f,
        )
        val morph = AvatarShapeMorph(
            jointScales = mapOf(
                "mShoulderLeft" to Vec3(1.15f, 1.15f, 1.15f),
                "mWristLeft" to Vec3(1.25f, 1.25f, 1.25f),
            ),
            hasVisualParams = true,
        )
        val without = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            shapeMorph = morph,
        )
        val withConstraint = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            shapeMorph = morph,
            blendedPose = BlendedPose(
                constraints = listOf(AnimConstraints.ConstraintApplication(c, 5f)),
            ),
        )
        val chest = without.jointPosition("CHEST")
        val before = (without.jointPosition("L_HAND") - chest).length()
        val after = (withConstraint.jointPosition("L_HAND") - chest).length()
        assertTrue("Scaled arm IK constraint must move L_HAND toward CHEST ($before -> $after)", after < before)
    }

    @Test
    fun authoritativeMergeClearsRemovedAlphaMasksAndResetSlotsWhileNonAuthoritativePreservesThem() {
        val avatarId = UUID.randomUUID()
        val headTex = UUID.randomUUID()
        val lowerTex = UUID.randomUUID()

        val withAlphaMask = TextureEntry(
            face(FaceAppearance.NULL_ID),
            mapOf(
                AvatarTextureSlots.HEAD_BAKED to face(headTex),
                AvatarTextureSlots.UPPER_BAKED to face(AvatarTextureSlots.IMG_INVISIBLE),
                AvatarTextureSlots.LOWER_BAKED to face(lowerTex),
            ),
        )

        // Authoritative snapshot omits UPPER_BAKED (alpha mask removed) and resets LOWER_BAKED to NULL_ID.
        val afterRemoval = TextureEntry(
            face(FaceAppearance.NULL_ID),
            mapOf(
                AvatarTextureSlots.HEAD_BAKED to face(headTex),
                AvatarTextureSlots.LOWER_BAKED to face(FaceAppearance.NULL_ID),
            ),
        )
        val replaced = AvatarAppearanceResolver.mergeTextureEntries(
            previous = withAlphaMask,
            incoming = afterRemoval,
            authoritative = true,
        )!!
        val replacedState = AvatarAppearanceState(avatarId, textures = replaced)
        assertEquals(headTex, AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.HEAD_BAKED, replacedState, null))
        assertNull(
            "Omitted alpha-masked slot must be cleared on authoritative update",
            AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.UPPER_BAKED, replacedState, null),
        )
        assertNull(
            "Slot reset to NULL_ID must be cleared on authoritative update",
            AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.LOWER_BAKED, replacedState, null),
        )

        // Non-authoritative update with unset placeholders must preserve all concrete slots.
        val nonAuth = AvatarAppearanceResolver.mergeTextureEntries(
            previous = withAlphaMask,
            incoming = afterRemoval,
            authoritative = false,
        )!!
        val nonAuthState = AvatarAppearanceState(avatarId, textures = nonAuth)
        assertEquals(headTex, AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.HEAD_BAKED, nonAuthState, null))
        assertEquals(AvatarTextureSlots.IMG_INVISIBLE, AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.UPPER_BAKED, nonAuthState, null))
        assertEquals(lowerTex, AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.LOWER_BAKED, nonAuthState, null))
    }

    @Test
    fun bakedTextureForFallsBackToConcreteDefaultTexture() {
        val avatarId = UUID.randomUUID()
        val headTex = UUID.randomUUID()

        // Compact TextureEntry where default is IMG_INVISIBLE and only HEAD_BAKED differs.
        val compactInvisible = TextureEntry(
            face(AvatarTextureSlots.IMG_INVISIBLE),
            mapOf(AvatarTextureSlots.HEAD_BAKED to face(headTex)),
        )
        val invisibleState = AvatarAppearanceState(avatarId, textures = compactInvisible)
        assertEquals(headTex, AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.HEAD_BAKED, invisibleState, null))
        assertEquals(
            AvatarTextureSlots.IMG_INVISIBLE,
            AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.UPPER_BAKED, invisibleState, null),
        )
        val resolvedUpper = AvatarAppearanceResolver.resolveTexture(AvatarTextureSlots.BOM_UPPER, invisibleState, null)
        assertTrue(resolvedUpper.isBom)
        assertTrue(resolvedUpper.isInvisible)
        assertNull(resolvedUpper.textureId)

        // Unset defaults (NULL_ID, IMG_DEFAULT_AVATAR, BLANK_ID) return null when slot is absent.
        for (unsetDefault in listOf(FaceAppearance.NULL_ID, AvatarTextureSlots.IMG_DEFAULT_AVATAR, FaceAppearance.BLANK_ID)) {
            val te = TextureEntry(face(unsetDefault), emptyMap())
            val state = AvatarAppearanceState(avatarId, textures = te)
            assertNull(
                "Unset default $unsetDefault must not resolve as concrete baked texture",
                AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.UPPER_BAKED, state, null),
            )
        }
    }

    @Test
    fun hiddenClassicSlotsInspectsGltfPbrBaseColorAndOverridesWhenReady() {
        val baseMatId = UUID.randomUUID()
        val meshHead = SimObject(
            localId = 401L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            pcode = PCode.PRIM,
            textures = TextureEntry(face(FaceAppearance.BLANK_ID), emptyMap()),
            materialIds = listOf(baseMatId),
            attachmentPoint = 2,
        )
        val meshBodyOverrideOnly = SimObject(
            localId = 402L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            pcode = PCode.PRIM,
            textures = null,
            materialIds = emptyList(),
            attachmentPoint = 1,
        )

        val headPbr = ResolvedPbr.resolve(
            base = GltfMaterial(textures = mapOf(TextureSlot.BASE_COLOR to AvatarTextureSlots.BOM_HEAD)),
            override = null,
        )
        val bodyOverridePbr = ResolvedPbr.resolve(
            base = null,
            override = MaterialOverride(textures = listOf(AvatarTextureSlots.BOM_UPPER)),
        )
        val resolver: (SimObject, Int) -> ResolvedPbr? = { obj, faceIdx ->
            when {
                obj.localId == 401L && faceIdx == 0 -> headPbr
                obj.localId == 402L && faceIdx == 2 -> bodyOverridePbr
                else -> null
            }
        }

        // Before attachments finish loading, classic slots remain visible.
        assertTrue(
            AvatarAppearanceResolver.hiddenClassicSlots(
                listOf(meshHead, meshBodyOverrideOnly),
                readyAttachmentIds = emptySet(),
                pbrResolver = resolver,
            ).isEmpty(),
        )

        // Once head is ready, only HEAD_BAKED hides.
        assertEquals(
            setOf(AvatarTextureSlots.HEAD_BAKED),
            AvatarAppearanceResolver.hiddenClassicSlots(
                listOf(meshHead, meshBodyOverrideOnly),
                readyAttachmentIds = setOf(401L),
                pbrResolver = resolver,
            ),
        )

        // Once both are ready, both PBR base material and material override hide matching classic slots.
        assertEquals(
            setOf(AvatarTextureSlots.HEAD_BAKED, AvatarTextureSlots.UPPER_BAKED),
            AvatarAppearanceResolver.hiddenClassicSlots(
                listOf(meshHead, meshBodyOverrideOnly),
                readyAttachmentIds = setOf(401L, 402L),
                pbrResolver = resolver,
            ),
        )

        // Without a pbrResolver, legacy 2-arg signature remains source-compatible and returns empty.
        assertTrue(
            AvatarAppearanceResolver.hiddenClassicSlots(
                listOf(meshHead, meshBodyOverrideOnly),
                readyAttachmentIds = setOf(401L, 402L),
            ).isEmpty(),
        )
    }

    @Test
    fun paletteIntoMatchesPaletteAcrossStandardFittedAliasedUnknownAndMalformedSkins() {
        val restPose = AvatarRig.computePose(AvatarRig.REST_HEIGHT)
        val walkPose = AvatarRig.computePose(1.85f, 0f, AvatarMotionPose.WALK, 0.35f)
        val sitPose = AvatarRig.computePose(1.62f, 0f, AvatarMotionPose.SIT, 0.1f)
        val poses = listOf(restPose, walkPose, sitPose)

        fun diagScale4(s: Float) = floatArrayOf(
            s, 0f, 0f, 0f,
            0f, s, 0f, 0f,
            0f, 0f, s, 0f,
            0f, 0f, 0f, 1f,
        )

        fun scaledFittedIbm(world: FloatArray, scale: Vec3, unit: Float): FloatArray {
            val tx = world[12]
            val ty = world[13]
            val tz = world[14]
            val ix = unit / scale.x
            val iy = unit / scale.y
            val iz = unit / scale.z
            return floatArrayOf(
                ix, 0f, 0f, 0f,
                0f, iy, 0f, 0f,
                0f, 0f, iz, 0f,
                -tx * ix, -ty * iy, -tz * iz, 1f,
            )
        }

        fun scaledUnitIbm(world: FloatArray, unit: Float): FloatArray {
            val tx = world[12]
            val ty = world[13]
            val tz = world[14]
            return floatArrayOf(
                unit, 0f, 0f, 0f,
                0f, unit, 0f, 0f,
                0f, 0f, unit, 0f,
                -tx * unit, -ty * unit, -tz * unit, 1f,
            )
        }

        val chestDef = AvatarRig.JOINTS[AvatarRig.JOINT_INDEX.getValue("CHEST")]
        val pecDef = AvatarRig.JOINTS[AvatarRig.JOINT_INDEX.getValue("LEFT_PEC")]
        val upperBackDef = AvatarRig.JOINTS[AvatarRig.JOINT_INDEX.getValue("UPPER_BACK")]

        val mPelvisWorld = restPose.jointMatrix("mPelvis")!!
        val mChestWorld = restPose.jointMatrix("mChest")!!
        val chestWorld = restPose.jointMatrix("CHEST")!!
        val pecWorld = restPose.jointMatrix("LEFT_PEC")!!
        val upperBackWorld = restPose.jointMatrix("UPPER_BACK")!!

        val standardSkin = LlMesh.MeshSkin(
            jointNames = listOf("mPelvis", "mChest", "mHead"),
            bindShape = diagScale4(1f),
            inverseBind = listOf(
                scaledUnitIbm(mPelvisWorld, 1f),
                scaledUnitIbm(mChestWorld, 1f),
                scaledUnitIbm(restPose.jointMatrix("mHead")!!, 1f),
            ),
            altInverseBind = null,
            pelvisOffset = 0.08f,
        )

        val fittedAndAliasedSkin = LlMesh.MeshSkin(
            jointNames = listOf("mChest", "CHEST", "LEFT_PEC", "BACK"),
            bindShape = diagScale4(100f),
            inverseBind = listOf(
                scaledUnitIbm(mChestWorld, 0.01f),
                scaledFittedIbm(chestWorld, chestDef.scale, 0.01f),
                scaledFittedIbm(pecWorld, pecDef.scale, 0.01f),
                scaledFittedIbm(upperBackWorld, upperBackDef.scale, 0.01f),
            ),
            altInverseBind = emptyList(),
            pelvisOffset = -0.05f,
        )

        val unknownAndNonFiniteOffsetSkin = LlMesh.MeshSkin(
            jointNames = listOf("mPelvis", "CustomTailRoot", "UnknownWingTip", "BACK"),
            bindShape = diagScale4(1f),
            inverseBind = listOf(
                scaledUnitIbm(mPelvisWorld, 1f),
                scaledUnitIbm(mChestWorld, 1f),
                scaledUnitIbm(pecWorld, 1f),
                scaledFittedIbm(upperBackWorld, upperBackDef.scale, 1f),
            ),
            altInverseBind = null,
            pelvisOffset = Float.NaN,
        )

        val malformedRow3Bind = diagScale4(1f).also {
            it[3] = 0.25f
            it[7] = -0.5f
            it[11] = 0.1f
            it[15] = 0.2f
        }
        val malformedSkin = LlMesh.MeshSkin(
            jointNames = listOf("mChest", "CHEST", "CustomBone"),
            bindShape = malformedRow3Bind,
            inverseBind = listOf(
                scaledUnitIbm(mChestWorld, 1f).also {
                    it[3] = 0.3f
                    it[15] = 2f
                },
                scaledFittedIbm(chestWorld, chestDef.scale, 1f).also { it[7] = -0.4f },
                scaledUnitIbm(mPelvisWorld, 1f).also {
                    it[11] = 0.7f
                    it[15] = 0f
                },
            ),
            altInverseBind = null,
            pelvisOffset = Float.POSITIVE_INFINITY,
        )

        val skins = listOf(
            "standard" to standardSkin,
            "fitted+aliased" to fittedAndAliasedSkin,
            "unknown+NaN" to unknownAndNonFiniteOffsetSkin,
            "malformed+Inf" to malformedSkin,
        )

        for ((label, skin) in skins) {
            val reusable = FloatArray(skin.jointNames.size * 16)
            val active = IntArray(skin.jointNames.size) { skin.jointNames.size - 1 - it }
            for ((pIdx, pose) in poses.withIndex()) {
                val expected = MeshSkinner.palette(skin, pose)
                val flat = MeshSkinner.paletteInto(skin, pose, reusable)
                assertSame("$label pose $pIdx must reuse outFlat", reusable, flat)
                for (j in expected.indices) {
                    val m = expected[j]
                    val base = j * 16
                    for (k in 0 until 16) {
                        assertEquals("$label pose $pIdx joint $j elem $k", m[k], flat[base + k], 1e-5f)
                    }
                    assertEquals("$label pose $pIdx joint $j row3[0]", 0f, flat[base + 3], 1e-6f)
                    assertEquals("$label pose $pIdx joint $j row3[1]", 0f, flat[base + 7], 1e-6f)
                    assertEquals("$label pose $pIdx joint $j row3[2]", 0f, flat[base + 11], 1e-6f)
                    assertEquals("$label pose $pIdx joint $j row3[3]", 1f, flat[base + 15], 1e-6f)
                }

                // Verify flat-buffer flattenCompactedPalette matches Array<FloatArray> overload.
                val compactedRef = MeshSkinner.flattenCompactedPalette(expected, active)
                val compactedFlat = MeshSkinner.flattenCompactedPalette(flat, active)
                assertEquals(compactedRef.size, compactedFlat.size)
                for (k in compactedRef.indices) {
                    assertEquals("$label pose $pIdx compacted[$k]", compactedRef[k], compactedFlat[k], 1e-5f)
                }
            }
        }
    }

    @Test
    fun paletteIntoReusesScratchBufferAndCachesPreparedSkinOnce() {
        val jointNames = listOf("mPelvis", "mTorso", "CHEST", "BACK", "UnknownCustomJoint")
        val idMat = FloatArray(16).apply {
            this[0] = 1f
            this[5] = 1f
            this[10] = 1f
            this[15] = 1f
        }
        val skin = LlMesh.MeshSkin(jointNames, idMat, List(jointNames.size) { idMat }, null, 0.02f)
        val poseA = AvatarRig.computePose(1.75f, 0f, AvatarMotionPose.STAND, 0f)
        val poseB = AvatarRig.computePose(1.90f, 0f, AvatarMotionPose.WALK, 0.5f)

        // Null or undersized outFlat allocates a fresh buffer of size jointCount * 16.
        val fromNull = MeshSkinner.paletteInto(skin, poseA, null)
        assertEquals(jointNames.size * 16, fromNull.size)

        val tooSmall = FloatArray(jointNames.size * 16 - 1)
        val fromSmall = MeshSkinner.paletteInto(skin, poseA, tooSmall)
        assertNotSame("Undersized outFlat must allocate a new buffer", tooSmall, fromSmall)
        assertEquals(jointNames.size * 16, fromSmall.size)

        // PreparedSkin is computed once and cached on LlMesh.MeshSkin.
        val preparedFirst = skin.prepared
        assertEquals(-1, preparedFirst.jointIndices[4])

        // Reusing an adequately sized buffer preserves identity across frames and poses.
        val reusable = FloatArray(jointNames.size * 16)
        repeat(10) { frame ->
            val pose = if (frame % 2 == 0) poseA else poseB
            val out = MeshSkinner.paletteInto(skin, pose, reusable)
            assertSame("paletteInto must reuse provided outFlat across frames", reusable, out)
            assertSame("PreparedSkin must be cached once per MeshSkin", preparedFirst, skin.prepared)
        }

        // Flat flattenCompactedPalette reuses provided scratch buffer when large enough.
        val active = intArrayOf(0, 2, 4)
        val compactScratch = FloatArray(active.size * 16)
        val compactedOut = MeshSkinner.flattenCompactedPalette(reusable, active, compactScratch)
        assertSame("Flat flattenCompactedPalette must reuse provided scratch buffer", compactScratch, compactedOut)
    }

    @Test
    fun agentSetAppearanceEncodesWearableDataSizeTextureEntryAndZeroCodedFlag() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val cacheId0 = UUID.randomUUID()
        val cacheId1 = UUID.randomUUID()
        val bakedHead = UUID.randomUUID()
        val teBytes = TextureEntry(
            face(AvatarTextureSlots.IMG_DEFAULT_AVATAR),
            mapOf(AvatarTextureSlots.HEAD_BAKED to face(bakedHead)),
        ).serialize()
        val params = VisualParams.defaultParams()
        val size = VisualParams.estimateAvatarSize(params)

        val outgoing = Messages.agentSetAppearance(
            agentId = agentId,
            sessionId = sessionId,
            serialNum = 12L,
            size = size,
            visualParams = params,
            textureEntry = teBytes,
            wearableData = listOf(0 to cacheId0, 1 to cacheId1),
        )
        assertTrue("AgentSetAppearance must request zero-coding", outgoing.zeroCoded)

        val wireBytes = PacketCodec.encodeZeroCoded(1, PacketFlags.RELIABLE, outgoing.id, outgoing.body)
        val decodedPacket = PacketCodec.decode(wireBytes)
        assertTrue(decodedPacket.flags and PacketFlags.ZEROCODE != 0)
        assertEquals(Msg.AgentSetAppearance, decodedPacket.messageId)

        val r = WireReader(decodedPacket.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(12L, r.u32())
        val sz = r.vec3()
        assertEquals(size.x, sz[0], 1e-4f)
        assertEquals(size.y, sz[1], 1e-4f)
        assertEquals(size.z, sz[2], 1e-4f)
        assertEquals(2, r.u8())
        assertEquals(cacheId0, r.uuid())
        assertEquals(0, r.u8())
        assertEquals(cacheId1, r.uuid())
        assertEquals(1, r.u8())
        val parsedTe = TextureEntry.parse(r.bin2())
        assertNotNull(parsedTe)
        assertEquals(bakedHead, parsedTe!!.face(AvatarTextureSlots.HEAD_BAKED).textureId)
        assertEquals(params.size, r.u8())
    }

    @Test
    fun agentCachedTextureResponseRoundTripsWireCodec() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val tex0 = UUID.randomUUID()
        val tex1 = UUID.randomUUID()

        val outgoing = Messages.agentCachedTextureResponse(
            agentId = agentId,
            sessionId = sessionId,
            serialNum = 5,
            wearables = listOf(
                Incoming.CachedTextureEntry(textureIndex = 0, textureId = tex0, hostName = "sim1.example.test"),
                Incoming.CachedTextureEntry(textureIndex = 1, textureId = tex1, hostName = ""),
            ),
        )
        assertEquals(Msg.AgentCachedTextureResponse, outgoing.id)

        val decoded = Messages.parse(Msg.AgentCachedTextureResponse, outgoing.body)
        assertTrue(decoded is Incoming.AgentCachedTextureResponse)
        val msg = decoded as Incoming.AgentCachedTextureResponse
        assertEquals(agentId, msg.agentId)
        assertEquals(sessionId, msg.sessionId)
        assertEquals(5, msg.serialNum)
        assertEquals(2, msg.wearables.size)
        assertEquals(tex0, msg.wearables[0].textureId)
        assertEquals(0, msg.wearables[0].textureIndex)
        assertEquals("sim1.example.test", msg.wearables[0].hostName)
        assertEquals(tex1, msg.wearables[1].textureId)
        assertEquals(1, msg.wearables[1].textureIndex)
        assertEquals("", msg.wearables[1].hostName)
    }

    @Test
    fun avatarAppearanceDecodesAttachmentBlockAndSurvivesTruncatedTrailingBlocks() {
        val avatarId = UUID.randomUUID()
        val attach1 = UUID.randomUUID()
        val attach2 = UUID.randomUUID()
        val teBytes = simpleTextureEntryBytes(FaceAppearance.BLANK_ID, AvatarTextureSlots.UPPER_BAKED, UUID.randomUUID())

        val full = WireWriter()
            .uuid(avatarId)
            .u8(0)
            .u16(teBytes.size).bytes(teBytes)
            .u8(2).u8(100).u8(200)
            .u8(1).u8(3).s32(7).u32(0L)
            .u8(1).f32(0f).f32(0f).f32(0.10f)
            .u8(2)
            .uuid(attach1).u8(2)
            .uuid(attach2).u8(31)
            .toByteArray()

        val parsedFull = Messages.parse(Msg.AvatarAppearance, full) as Incoming.AvatarAppearance
        assertEquals(listOf(attach1 to 2, attach2 to 31), parsedFull.attachments)
        assertEquals(3, parsedFull.appearanceVersion)
        assertEquals(7, parsedFull.cofVersion)
        assertEquals(0.10f, parsedFull.hoverHeight.z, 1e-5f)

        // Truncated AppearanceData (<9 bytes) must not throw.
        val truncAppData = WireWriter()
            .uuid(avatarId).u8(0)
            .u16(teBytes.size).bytes(teBytes)
            .u8(1).u8(128)
            .u8(1).u8(3).s32(7) // missing 4-byte Flags
            .toByteArray()
        val parsedTruncApp = Messages.parse(Msg.AvatarAppearance, truncAppData) as Incoming.AvatarAppearance
        assertEquals(avatarId, parsedTruncApp.avatarId)
        assertEquals(0, parsedTruncApp.appearanceVersion)

        // Truncated AppearanceHover (<12 bytes) and truncated AttachmentBlock (<17 bytes) must not throw.
        val truncHover = WireWriter()
            .uuid(avatarId).u8(0)
            .u16(teBytes.size).bytes(teBytes)
            .u8(1).u8(128)
            .u8(1).u8(4).s32(9).u32(0L)
            .u8(1).f32(0f).f32(0f) // missing Z float
            .toByteArray()
        val parsedTruncHover = Messages.parse(Msg.AvatarAppearance, truncHover) as Incoming.AvatarAppearance
        assertEquals(4, parsedTruncHover.appearanceVersion)
        assertEquals(Vec3.ZERO, parsedTruncHover.hoverHeight)

        val truncAttach = WireWriter()
            .uuid(avatarId).u8(0)
            .u16(teBytes.size).bytes(teBytes)
            .u8(1).u8(128)
            .u8(1).u8(4).s32(9).u32(0L)
            .u8(1).f32(0f).f32(0f).f32(0.05f)
            .u8(2)
            .uuid(attach1).u8(2)
            .uuid(attach2) // missing 1-byte attachment point
            .toByteArray()
        val parsedTruncAttach = Messages.parse(Msg.AvatarAppearance, truncAttach) as Incoming.AvatarAppearance
        assertEquals(listOf(attach1 to 2), parsedTruncAttach.attachments)
    }

    @Test
    fun visualParamsEstimateAvatarSizeComputesHeightAndFallsBack() {
        assertEquals(VisualParams.DEFAULT_AVATAR_SIZE, VisualParams.estimateAvatarSize(ByteArray(0)))
        assertEquals(VisualParams.DEFAULT_AVATAR_SIZE, VisualParams.estimateAvatarSize(ByteArray(VisualParams.IDX_HEIGHT)))

        val minParams = VisualParams.defaultParams().apply { this[VisualParams.IDX_HEIGHT] = 0 }
        val midParams = VisualParams.defaultParams().apply { this[VisualParams.IDX_HEIGHT] = 128.toByte() }
        val maxParams = VisualParams.defaultParams().apply { this[VisualParams.IDX_HEIGHT] = 255.toByte() }
        assertEquals(1.10f, VisualParams.estimateAvatarSize(minParams).z, 1e-4f)
        assertEquals(1.75f, VisualParams.estimateAvatarSize(midParams).z, 0.01f)
        assertEquals(2.40f, VisualParams.estimateAvatarSize(maxParams).z, 1e-4f)
        val defaultParams = VisualParams.defaultParams()
        val expectedDefaultHeight = 1.10f + ((defaultParams[VisualParams.IDX_HEIGHT].toInt() and 0xFF) / 255f) * 1.30f
        assertEquals(expectedDefaultHeight, VisualParams.estimateAvatarSize(defaultParams).z, 1e-4f)
    }

    @Test
    fun avatarRigAppliesHeightMorphAndClampsHover() {
        val neutralBytes = ByteArray(VisualParams.STANDARD_PARAM_COUNT) { 128.toByte() }
        val tallBytes = neutralBytes.copyOf().apply { this[VisualParams.IDX_HEIGHT] = 255.toByte() }
        val shortBytes = neutralBytes.copyOf().apply { this[VisualParams.IDX_HEIGHT] = 0.toByte() }

        val basePose = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = 0f)
        val neutralPose = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = 0f, shapeMorph = VisualParams.decode(neutralBytes))
        val tallPose = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = 0f, shapeMorph = VisualParams.decode(tallBytes))
        val shortPose = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = 0f, shapeMorph = VisualParams.decode(shortBytes))

        fun headToAnkle(pose: AvatarPose): Float = pose.jointPosition("mHead").z - pose.jointPosition("mAnkleLeft").z

        assertTrue("Tall IDX_HEIGHT must elongate rig", headToAnkle(tallPose) > headToAnkle(neutralPose))
        assertTrue("Short IDX_HEIGHT must shorten rig", headToAnkle(shortPose) < headToAnkle(neutralPose))

        // Hover is driven solely by hoverZ and clamped to [-2.0, +2.0] meters (non-finite -> 0).
        val basePelvisZ = basePose.jointPosition("mPelvis").z
        val clampedHighHover = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = 5.0f)
        val clampedLowHover = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = -5.0f)
        val nanHover = AvatarRig.computePose(avatarScaleZ = 1.80f, hoverZ = Float.NaN)
        assertEquals(2.0f, clampedHighHover.jointPosition("mPelvis").z - basePelvisZ, 1e-4f)
        assertEquals(-2.0f, clampedLowHover.jointPosition("mPelvis").z - basePelvisZ, 1e-4f)
        assertEquals(0f, nanHover.jointPosition("mPelvis").z - basePelvisZ, 1e-4f)
    }

    @Test
    fun resolveBaseColorTextureMatchesResolvedPbrAcrossBaseOverridesAndMissingSlots() {
        val baseTex = UUID.randomUUID()
        val normalTex = UUID.randomUUID()
        val overrideBaseTex = UUID.randomUUID()
        val overrideNormalTex = UUID.randomUUID()
        val faceTex = UUID.randomUUID()

        val bases: List<GltfMaterial?> = listOf(
            null,
            GltfMaterial(),
            GltfMaterial(textures = mapOf(TextureSlot.BASE_COLOR to baseTex)),
            GltfMaterial(textures = mapOf(TextureSlot.NORMAL to normalTex)),
            GltfMaterial(textures = mapOf(TextureSlot.BASE_COLOR to baseTex, TextureSlot.NORMAL to normalTex)),
        )
        val overrides: List<MaterialOverride?> = listOf(
            null,
            MaterialOverride(),
            MaterialOverride(textures = listOf(overrideBaseTex)),
            MaterialOverride(textures = listOf(null, overrideNormalTex)),
            MaterialOverride(textures = listOf(overrideBaseTex, overrideNormalTex)),
        )
        val faceTexIds: List<UUID?> = listOf(null, faceTex)

        for (base in bases) {
            for (override in overrides) {
                val resolved = ResolvedPbr.resolve(base, override)
                val fastBase = resolveBaseColorTexture(base, override)
                for (faceTexId in faceTexIds) {
                    val expected = effectiveBaseColorTexture(resolved, faceTexId)
                    val actual = fastBase ?: faceTexId
                    assertEquals(
                        "Mismatch for base=$base override=$override faceTexId=$faceTexId",
                        expected,
                        actual,
                    )
                }
            }
        }
    }

    @Test
    fun hiddenClassicSlotsWithBaseColorResolverSkipsFaceLoopForNonPbrAttachments() {
        val legacyBomUpper = SimObject(
            localId = 501L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            pcode = PCode.PRIM,
            textures = TextureEntry(
                face(FaceAppearance.BLANK_ID),
                mapOf(1 to face(AvatarTextureSlots.BOM_UPPER)),
            ),
            materialIds = emptyList(),
            attachmentPoint = 1,
        )
        val pbrBomHead = SimObject(
            localId = 502L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            pcode = PCode.PRIM,
            textures = TextureEntry(face(FaceAppearance.BLANK_ID), emptyMap()),
            materialIds = listOf(UUID.randomUUID()),
            attachmentPoint = 2,
        )
        val overrideOnlyLower = SimObject(
            localId = 503L,
            fullId = UUID.randomUUID(),
            parentId = 100L,
            pcode = PCode.PRIM,
            textures = null,
            materialIds = emptyList(),
            attachmentPoint = 3,
        )

        var resolverCallsForLegacy = 0
        var resolverCallsForPbr = 0
        var resolverCallsForOverride = 0
        val hidden = AvatarAppearanceResolver.hiddenClassicSlots(
            attachments = listOf(legacyBomUpper, pbrBomHead, overrideOnlyLower),
            readyAttachmentIds = setOf(501L, 502L, 503L),
            baseColorResolver = { obj, faceIdx ->
                when (obj.localId) {
                    501L -> {
                        resolverCallsForLegacy++
                        null
                    }

                    502L -> {
                        resolverCallsForPbr++
                        if (faceIdx == 0) AvatarTextureSlots.BOM_HEAD else null
                    }

                    503L -> {
                        resolverCallsForOverride++
                        if (faceIdx == 2) AvatarTextureSlots.BOM_LOWER else null
                    }

                    else -> null
                }
            },
            hasPbrOverrides = { obj -> obj.localId == 503L },
        )

        assertEquals(0, resolverCallsForLegacy)
        assertTrue(resolverCallsForPbr >= 8)
        assertTrue(resolverCallsForOverride >= 8)
        assertEquals(
            setOf(
                AvatarTextureSlots.UPPER_BAKED,
                AvatarTextureSlots.HEAD_BAKED,
                AvatarTextureSlots.LOWER_BAKED,
            ),
            hidden,
        )
    }

    @Test
    fun materialFetcherCompletionVersionIncrementsAfterSuccessfulFetch() = runBlocking {
        val baseUuid = AvatarTextureSlots.BOM_HEAD
        val gltfJson = """{"asset":{"version":"2.0"},"materials":[{"pbrMetallicRoughness":{"baseColorTexture":{"index":0}}}],"textures":[{"source":0}],"images":[{"uri":"$baseUuid"}]}"""
        val envelope = "{'version':'1.1','type':'GLTF 2.0','data':'$gltfJson'}".toByteArray(Charsets.UTF_8)
        val fakeHttp = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(200, envelope)
            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val fetcher = MaterialFetcher(
                http = fakeHttp,
                scope = scope,
                capability = { "https://example.invalid/cap" },
            )
            assertEquals(0L, fetcher.completionVersion)

            val matId1 = UUID.randomUUID()
            val matId2 = UUID.randomUUID()
            val d1 = fetcher.request(matId1)!!
            val _ = d1.await().getOrThrow()
            scope.awaitIdle(what = "MaterialFetcher first completion")
            val v1 = fetcher.completionVersion
            assertTrue("completionVersion should be >= 1 after first fetch, got $v1", v1 >= 1L)
            assertNotNull(fetcher.peek(matId1))
            assertEquals(baseUuid, fetcher.peek(matId1)?.textures?.get(TextureSlot.BASE_COLOR))

            val d2 = fetcher.request(matId2)!!
            val _ = d2.await().getOrThrow()
            scope.awaitIdle(what = "MaterialFetcher second completion")
            val v2 = fetcher.completionVersion
            assertTrue("completionVersion must increase monotonically", v2 > v1)
            assertNotNull(fetcher.peek(matId2))

            fetcher.clear()
            assertTrue("clear() must advance completionVersion", fetcher.completionVersion > v2)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun attachmentTransformAppliesBaseRotationsAndKeepsAvatarCenterLevelUnderPelvisTilt() {
        val stand = AvatarRig.computePose(AvatarRig.REST_HEIGHT, 0f, AvatarMotionPose.STAND, 0f)

        // Verify base rotations on Left Hand (+90° Z), Right Hand (-90° Z), and Spine (180° Z)
        // compose with the parent bone's world rotation.
        val checkRotatedPoint = { pointId: Int, boneName: String, expectedEulerZ: Float ->
            val expectedAnchorRot = Quat.fromEulerDegrees(0f, 0f, expectedEulerZ)
            val expectedRot = stand.jointRotation(boneName) * expectedAnchorRot
            val (_, actualRot) = stand.attachmentTransform(pointId)
            val dot = abs(
                actualRot.x * expectedRot.x +
                    actualRot.y * expectedRot.y +
                    actualRot.z * expectedRot.z +
                    actualRot.w * expectedRot.w,
            )
            assertEquals("point $pointId rotation should compose boneRot * anchor.rotation", 1f, dot, 1e-4f)
        }
        checkRotatedPoint(5, "mWristLeft", 90f)
        checkRotatedPoint(6, "mWristRight", -90f)
        checkRotatedPoint(9, "mChest", 180f)

        // Avatar Center (point 40) anchors to the avatar root (bone = null), so even under a
        // strong pelvis tilt/translation it must stay at Vec3.ZERO with Quat.IDENTITY.
        val centerAnchor = AvatarRig.ATTACHMENT_ANCHORS.getValue(40)
        assertNull("Avatar Center (point 40) must have null bone", centerAnchor.bone)

        val pelvisTilt = Quat.fromEulerDegrees(25f, -18f, 40f)
        val tiltedPelvisPose = AvatarRig.computePose(
            avatarScaleZ = AvatarRig.REST_HEIGHT,
            hoverZ = 0.25f,
            motion = AvatarMotionPose.SIT,
            phaseSeconds = 0.5f,
            poserOverrides = mapOf("mPelvis" to pelvisTilt),
        )
        val (pelvisPos, pelvisRot) = tiltedPelvisPose.attachmentTransform(10) // Pelvis
        assertTrue("Pelvis attachment must reflect pelvis tilt", abs(pelvisRot.w) < 0.99f)
        assertTrue("Pelvis attachment must move with pelvis", pelvisPos.length() > 0.05f)

        val (centerPos, centerRot) = tiltedPelvisPose.attachmentTransform(40) // Avatar Center
        assertEquals(0f, centerPos.x, 1e-5f)
        assertEquals(0f, centerPos.y, 1e-5f)
        assertEquals(0f, centerPos.z, 1e-5f)
        assertEquals(Quat.IDENTITY.x, centerRot.x, 1e-5f)
        assertEquals(Quat.IDENTITY.y, centerRot.y, 1e-5f)
        assertEquals(Quat.IDENTITY.z, centerRot.z, 1e-5f)
        assertEquals(Quat.IDENTITY.w, centerRot.w, 1e-5f)

        // Unknown attachment point IDs fall back to Avatar Center without throwing.
        val (unknownPos, unknownRot) = tiltedPelvisPose.attachmentTransform(999)
        assertEquals(Vec3.ZERO, unknownPos)
        assertEquals(Quat.IDENTITY, unknownRot)
    }

    @Test
    fun nonAuthoritativePreviewDoesNotBlockAuthoritativeCofVersionZeroAndPreservesMonotonicGuard() {
        val store = SceneStore()
        val avatarId = UUID.randomUUID()
        val bakedUpper = UUID.randomUUID()
        val attachmentId = UUID.randomUUID()
        val teBytes = simpleTextureEntryBytes(FaceAppearance.BLANK_ID, AvatarTextureSlots.UPPER_BAKED, bakedUpper)

        // Pre-login non-authoritative preview with cofVersion = 1 must NOT mark authoritativeAppearanceReceived.
        assertTrue(
            store.applyAvatarAppearance(
                avatarId = avatarId,
                textureEntryBytes = ByteArray(0),
                visualParams = byteArrayOf(128.toByte(), 64),
                appearanceVersion = 1,
                cofVersion = 1,
                hoverHeight = Vec3.ZERO,
                authoritative = false,
            ),
        )
        val afterPreview = store.avatarAppearance(avatarId)!!
        assertFalse(afterPreview.authoritativeAppearanceReceived)
        assertEquals(1, afterPreview.cofVersion)

        // Authoritative server AvatarAppearance with cofVersion = 0 (OpenSim / non-SSA) must apply.
        assertTrue(
            store.applyAvatarAppearance(
                avatarId = avatarId,
                textureEntryBytes = teBytes,
                visualParams = byteArrayOf(140.toByte(), 72),
                appearanceVersion = 0,
                cofVersion = 0,
                hoverHeight = Vec3(0f, 0f, 0.12f),
                authoritative = true,
                enforceMonotonicCofVersion = true,
                attachments = listOf(attachmentId to 5),
            ),
        )
        val afterAuthZero = store.avatarAppearance(avatarId)!!
        assertTrue(afterAuthZero.authoritativeAppearanceReceived)
        assertEquals(0, afterAuthZero.cofVersion)
        assertEquals(bakedUpper, AvatarAppearanceResolver.bakedTextureFor(AvatarTextureSlots.UPPER_BAKED, afterAuthZero, null))
        assertEquals(0.12f, afterAuthZero.hoverHeight.z, 1e-5f)
        assertEquals(listOf(attachmentId to 5), afterAuthZero.attachments)

        // Advance to authoritative cofVersion = 5.
        assertTrue(
            store.applyAvatarAppearance(
                avatarId = avatarId,
                textureEntryBytes = ByteArray(0),
                visualParams = ByteArray(0),
                appearanceVersion = 2,
                cofVersion = 5,
                hoverHeight = Vec3(0f, 0f, 0.15f),
                authoritative = true,
                enforceMonotonicCofVersion = true,
            ),
        )
        assertEquals(5, store.avatarAppearance(avatarId)!!.cofVersion)
        assertTrue(store.avatarAppearance(avatarId)!!.authoritativeAppearanceReceived)

        // Non-authoritative update after authoritative state must preserve prev.cofVersion (5).
        assertTrue(
            store.applyAvatarAppearance(
                avatarId = avatarId,
                textureEntryBytes = ByteArray(0),
                visualParams = byteArrayOf(155.toByte(), 80),
                appearanceVersion = 2,
                cofVersion = 0,
                hoverHeight = Vec3(0f, 0f, 0.15f),
                authoritative = false,
            ),
        )
        assertEquals(5, store.avatarAppearance(avatarId)!!.cofVersion)
        assertTrue(store.avatarAppearance(avatarId)!!.authoritativeAppearanceReceived)

        // Stale authoritative packet with lower cofVersion (3 < 5) must still be rejected.
        val revBeforeStale = store.avatarAppearance(avatarId)!!.revision
        assertFalse(
            store.applyAvatarAppearance(
                avatarId = avatarId,
                textureEntryBytes = ByteArray(0),
                visualParams = byteArrayOf(10.toByte(), 10),
                appearanceVersion = 1,
                cofVersion = 3,
                hoverHeight = Vec3.ZERO,
                authoritative = true,
                enforceMonotonicCofVersion = true,
            ),
        )
        assertEquals(5, store.avatarAppearance(avatarId)!!.cofVersion)
        assertEquals(revBeforeStale, store.avatarAppearance(avatarId)!!.revision)

        // Authoritative packet with empty textures and empty visualParams still sets authoritativeAppearanceReceived.
        val emptyAuthAvatar = UUID.randomUUID()
        assertTrue(
            store.applyAvatarAppearance(
                avatarId = emptyAuthAvatar,
                textureEntryBytes = ByteArray(0),
                visualParams = ByteArray(0),
                appearanceVersion = 0,
                cofVersion = 4,
                hoverHeight = Vec3(0f, 0f, 0.05f),
                authoritative = true,
                enforceMonotonicCofVersion = true,
            ),
        )
        assertTrue(store.avatarAppearance(emptyAuthAvatar)!!.authoritativeAppearanceReceived)
        assertFalse(
            store.applyAvatarAppearance(
                avatarId = emptyAuthAvatar,
                textureEntryBytes = ByteArray(0),
                visualParams = ByteArray(0),
                appearanceVersion = 0,
                cofVersion = 2,
                hoverHeight = Vec3.ZERO,
                authoritative = true,
                enforceMonotonicCofVersion = true,
            ),
        )

        // Clearing SceneStore resets authoritativeAppearanceReceived for a new session.
        store.clear()
        assertNull(store.avatarAppearance(avatarId))
        assertTrue(
            store.applyAvatarAppearance(
                avatarId = avatarId,
                textureEntryBytes = ByteArray(0),
                visualParams = ByteArray(0),
                appearanceVersion = 0,
                cofVersion = 0,
                hoverHeight = Vec3.ZERO,
                authoritative = true,
                enforceMonotonicCofVersion = true,
            ),
        )
        assertTrue(store.avatarAppearance(avatarId)!!.authoritativeAppearanceReceived)

        // AvatarAppearanceState equals/hashCode includes authoritativeAppearanceReceived.
        val stateFalse = AvatarAppearanceState(avatarId, authoritativeAppearanceReceived = false)
        val stateTrue = AvatarAppearanceState(avatarId, authoritativeAppearanceReceived = true)
        assertNotEquals(stateFalse, stateTrue)
        assertEquals(stateTrue, AvatarAppearanceState(avatarId, authoritativeAppearanceReceived = true))
        assertEquals(stateTrue.hashCode(), AvatarAppearanceState(avatarId, authoritativeAppearanceReceived = true).hashCode())
    }

    @Test
    fun extractPelvisOffsetIsDeterministicClampsAndIgnoresInvalidValues() {
        val identity = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )
        fun skinWith(pelvisOffset: Float?, alt: List<FloatArray>? = null) = LlMesh.MeshSkin(
            jointNames = listOf("mPelvis"),
            bindShape = identity,
            inverseBind = listOf(identity),
            altInverseBind = alt,
            pelvisOffset = pelvisOffset,
        )

        val sNull = skinWith(null)
        val sZero = skinWith(0f)
        val sNegZero = skinWith(-0f)
        val sNaN = skinWith(Float.NaN)
        val sPosInf = skinWith(Float.POSITIVE_INFINITY)
        val sNegInf = skinWith(Float.NEGATIVE_INFINITY)
        val sA = skinWith(0.12f)
        val sB = skinWith(0.24f)
        val sHigh = skinWith(5.5f)
        val sLow = skinWith(-4.2f)
        val sAltOnly = skinWith(null, alt = listOf(identity))

        // hasSkeletonOverrides predicate
        assertFalse(sNull.hasSkeletonOverrides)
        assertFalse(sZero.hasSkeletonOverrides)
        assertFalse(sNegZero.hasSkeletonOverrides)
        assertFalse(sNaN.hasSkeletonOverrides)
        assertFalse(sPosInf.hasSkeletonOverrides)
        assertFalse(sNegInf.hasSkeletonOverrides)
        assertTrue(sA.hasSkeletonOverrides)
        assertTrue(sAltOnly.hasSkeletonOverrides)

        // Ignoring invalid/zero/null values
        assertEquals(0f, AvatarRig.extractPelvisOffset(listOf(sNull, sZero, sNegZero, sNaN, sPosInf, sNegInf)), 1e-6f)
        assertEquals(0.12f, AvatarRig.extractPelvisOffset(listOf(sNull, sA, sZero, sNaN, sPosInf)), 1e-6f)

        // Clamping to [-3.0f, 3.0f]
        assertEquals(3.0f, AvatarRig.extractPelvisOffset(listOf(sHigh)), 1e-6f)
        assertEquals(-3.0f, AvatarRig.extractPelvisOffset(listOf(sLow)), 1e-6f)
        assertEquals(3.0f, AvatarRig.extractPelvisOffset(sHigh), 1e-6f)
        assertEquals(-3.0f, AvatarRig.extractPelvisOffset(sLow), 1e-6f)

        // Order-independent averaging
        val ab = AvatarRig.extractPelvisOffset(listOf(sA, sB))
        val ba = AvatarRig.extractPelvisOffset(listOf(sB, sA))
        assertEquals(0.18f, ab, 1e-6f)
        assertEquals(ab, ba, 0f)
    }

    @Test
    fun pelvisOffsetAlignsMultiPartMeshesAndRigidAttachmentsInUnscaledMeters() {
        val restPose = AvatarRig.computePose(AvatarRig.REST_HEIGHT, motion = AvatarMotionPose.STAND)
        val mPelvisWorld = restPose.jointMatrix("mPelvis")!!
        val mHeadWorld = restPose.jointMatrix("mHead")!!
        val identity = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )
        fun translationInverseBind(worldMat: FloatArray): FloatArray = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            -worldMat[12], -worldMat[13], -worldMat[14], 1f,
        )

        val heelsSkin = LlMesh.MeshSkin(
            jointNames = listOf("mPelvis", "mHead"),
            bindShape = identity,
            inverseBind = listOf(translationInverseBind(mPelvisWorld), translationInverseBind(mHeadWorld)),
            altInverseBind = null,
            pelvisOffset = 0.12f,
        )
        val headSkin = LlMesh.MeshSkin(
            jointNames = listOf("mPelvis", "mHead"),
            bindShape = identity,
            inverseBind = listOf(translationInverseBind(mPelvisWorld), translationInverseBind(mHeadWorld)),
            altInverseBind = null,
            pelvisOffset = null,
        )

        val aggregatedOffset = AvatarRig.extractPelvisOffset(listOf(heelsSkin, headSkin))
        assertEquals(0.12f, aggregatedOffset, 1e-6f)

        val basePose = AvatarRig.computePose(AvatarRig.REST_HEIGHT, motion = AvatarMotionPose.STAND)
        val liftedPose = AvatarRig.computePose(
            AvatarRig.REST_HEIGHT,
            motion = AvatarMotionPose.STAND,
            pelvisOffsetZ = aggregatedOffset,
        )

        // Both meshes share the exact same Z shift in palette, paletteInto, and skinFace.
        val heelsBasePalette = MeshSkinner.palette(heelsSkin, basePose)
        val heelsLiftedPalette = MeshSkinner.palette(heelsSkin, liftedPose)
        val headLiftedPalette = MeshSkinner.palette(headSkin, liftedPose)
        val heelsFlat = MeshSkinner.paletteInto(heelsSkin, liftedPose)
        val headFlat = MeshSkinner.paletteInto(headSkin, liftedPose)

        for (j in heelsSkin.jointNames.indices) {
            assertEquals(heelsBasePalette[j][14] + 0.12f, heelsLiftedPalette[j][14], 1e-5f)
            assertEquals(heelsLiftedPalette[j][14], headLiftedPalette[j][14], 1e-6f)
            assertEquals(heelsFlat[j * 16 + 14], headFlat[j * 16 + 14], 1e-6f)
        }

        // Unrigged/fallback vertices in skinFace also receive the shared shift without double-applying.
        val probeFace = MeshFace(
            faceIndex = 0,
            positions = floatArrayOf(0f, 0f, 0f),
            normals = floatArrayOf(0f, 0f, 1f),
            uvs = floatArrayOf(0f, 0f),
            indices = intArrayOf(0, 0, 0),
            skinJoints = null,
            skinWeights = null,
        )
        val baseSkinned = MeshSkinner.skinFace(probeFace, heelsSkin, basePose)
        val heelsSkinned = MeshSkinner.skinFace(probeFace, heelsSkin, liftedPose)
        val headSkinned = MeshSkinner.skinFace(probeFace, headSkin, liftedPose)
        assertEquals(baseSkinned.positions[2] + 0.12f, heelsSkinned.positions[2], 1e-5f)
        assertEquals(heelsSkinned.positions[2], headSkinned.positions[2], 1e-6f)

        // Rigid attachments (pointId 2 = Skull) shift by the same unscaled 0.12f meters.
        val baseAttach = basePose.attachmentTransform(2)
        val liftedAttach = liftedPose.attachmentTransform(2)
        assertEquals(baseAttach.first.z + 0.12f, liftedAttach.first.z, 1e-5f)

        // Tall (2.4f) and short (1.2f) avatars shift pelvisZ and eyeOffsetZ by exact unscaled 0.10f meters.
        for (scaleZ in listOf(2.4f, 1.2f)) {
            val baseScaledPose = AvatarRig.computePose(scaleZ, motion = AvatarMotionPose.STAND)
            val shiftedScaledPose = AvatarRig.computePose(scaleZ, motion = AvatarMotionPose.STAND, pelvisOffsetZ = 0.10f)
            assertEquals(
                "scaleZ=$scaleZ pose.pelvisZ must shift by unscaled 0.10m",
                baseScaledPose.pelvisZ + 0.10f,
                shiftedScaledPose.pelvisZ,
                1e-5f,
            )

            val baseEyeZ = AvatarRig.eyeOffsetZ(scaleZ, motion = AvatarMotionPose.STAND)
            val shiftedEyeZ = AvatarRig.eyeOffsetZ(scaleZ, motion = AvatarMotionPose.STAND, pelvisOffsetZ = 0.10f)
            assertEquals(
                "scaleZ=$scaleZ eyeOffsetZ must shift by unscaled 0.10m",
                baseEyeZ + 0.10f,
                shiftedEyeZ,
                1e-5f,
            )
        }
    }

    @Test
    fun resolveFaceAndSecondaryTextureFiltersAllBomSentinelsForUnownedObjectsAndPreservesOwnedAttachments() {
        assertEquals(11, AvatarTextureSlots.BOM_CHANNELS.size)

        val avatarId = UUID.randomUUID()
        val bakedBySlot = AvatarTextureSlots.BOM_CHANNELS.associate { it.bakedSlot to UUID.randomUUID() }
        val ownerTextures = TextureEntry(
            default = face(FaceAppearance.BLANK_ID),
            faces = bakedBySlot.mapValues { (_, texId) -> face(texId) },
        )
        val ownerAppearance = AvatarAppearanceState(
            avatarId = avatarId,
            textures = ownerTextures,
            authoritativeTexturesReceived = true,
        )

        // 1. All 11 official BoM sentinels on unowned objects resolve to null with isBom=false, isInvisible=false.
        for (channel in AvatarTextureSlots.BOM_CHANNELS) {
            val unownedBase = AvatarAppearanceResolver.resolveFaceTexture(
                id = channel.sentinelUuid,
                hasOwnerAvatar = false,
                state = ownerAppearance,
                avatarObjectTextures = ownerTextures,
            )
            assertNull("Unowned ${channel.label} BoM base sentinel must resolve to null", unownedBase.textureId)
            assertFalse("Unowned ${channel.label} BoM base sentinel must keep isBom=false", unownedBase.isBom)
            assertFalse("Unowned ${channel.label} BoM base sentinel must keep isInvisible=false", unownedBase.isInvisible)
            assertNull("Unowned ${channel.label} BoM base sentinel must have bomSlot=null", unownedBase.bomSlot)

            val unownedSecondary = AvatarAppearanceResolver.resolveSecondaryTexture(
                id = channel.sentinelUuid,
                hasOwnerAvatar = false,
                state = ownerAppearance,
                avatarObjectTextures = ownerTextures,
            )
            assertNull("Unowned ${channel.label} BoM secondary sentinel must resolve to null", unownedSecondary)

            // Preserving isBom=false ensures AlphaResolver still hides fully transparent unowned faces normally.
            assertTrue(
                "Unowned face with filtered ${channel.label} sentinel must keep standard transparent-face hiding",
                AlphaResolver.shouldHideTransparentFace(
                    hud = false,
                    isInvisibleTexture = unownedBase.isInvisible,
                    faceAlpha = 1f,
                    isBom = unownedBase.isBom,
                    textureFullyTransparent = true,
                ),
            )

            // 2. Owned avatar attachments still resolve all 11 BoM sentinels to the owner's baked texture with isBom=true.
            val ownedBase = AvatarAppearanceResolver.resolveFaceTexture(
                id = channel.sentinelUuid,
                hasOwnerAvatar = true,
                state = ownerAppearance,
                avatarObjectTextures = ownerTextures,
            )
            assertEquals("Owned ${channel.label} BoM base sentinel must map to baked texture", bakedBySlot[channel.bakedSlot], ownedBase.textureId)
            assertTrue("Owned ${channel.label} BoM base sentinel must set isBom=true", ownedBase.isBom)
            assertFalse("Owned ${channel.label} BoM base sentinel must not be invisible", ownedBase.isInvisible)
            assertEquals(channel.bakedSlot, ownedBase.bomSlot)

            val ownedSecondary = AvatarAppearanceResolver.resolveSecondaryTexture(
                id = channel.sentinelUuid,
                hasOwnerAvatar = true,
                state = ownerAppearance,
                avatarObjectTextures = ownerTextures,
            )
            assertEquals("Owned ${channel.label} BoM secondary sentinel must map to baked texture", bakedBySlot[channel.bakedSlot], ownedSecondary)
        }

        // 3. Invisible and transparent built-in textures resolve to null with isInvisible=true, isBom=false.
        for (invisibleId in listOf(AvatarTextureSlots.IMG_INVISIBLE, AvatarTextureSlots.IMG_TRANSPARENT)) {
            val resolved = AvatarAppearanceResolver.resolveFaceTexture(invisibleId, hasOwnerAvatar = false)
            assertNull(resolved.textureId)
            assertFalse(resolved.isBom)
            assertTrue(resolved.isInvisible)
            assertNull(AvatarAppearanceResolver.resolveSecondaryTexture(invisibleId, hasOwnerAvatar = false))
        }

        // 4. Null, NULL_ID, and BLANK_ID resolve to null with isBom=false, isInvisible=false.
        for (unsetId in listOf(null, FaceAppearance.NULL_ID, FaceAppearance.BLANK_ID)) {
            val resolved = AvatarAppearanceResolver.resolveFaceTexture(unsetId, hasOwnerAvatar = false)
            assertNull(resolved.textureId)
            assertFalse(resolved.isBom)
            assertFalse(resolved.isInvisible)
            assertNull(AvatarAppearanceResolver.resolveSecondaryTexture(unsetId, hasOwnerAvatar = false))
        }

        // 5. Regular texture UUIDs and synthetic media UUIDs pass through unchanged when unowned.
        val regularTexId = UUID.randomUUID()
        val syntheticMediaId = UUID.randomUUID()
        for (passThroughId in listOf(regularTexId, syntheticMediaId)) {
            val resolved = AvatarAppearanceResolver.resolveFaceTexture(passThroughId, hasOwnerAvatar = false)
            assertEquals(passThroughId, resolved.textureId)
            assertFalse(resolved.isBom)
            assertFalse(resolved.isInvisible)
            assertEquals(passThroughId, AvatarAppearanceResolver.resolveSecondaryTexture(passThroughId, hasOwnerAvatar = false))
        }
    }

    @Test
    fun eyeOffsetZMatchesLegacyValuesWhenUnmorphedAndUnoverridden() {
        val cases = listOf(
            Triple(AvatarRig.REST_HEIGHT, 0f, 0f),
            Triple(2.4f, 0.15f, 0.10f),
            Triple(1.2f, -0.25f, -0.08f),
            Triple(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY),
        )
        for ((scaleZ, hoverZ, pelvisOffsetZ) in cases) {
            val clampedH = if (scaleZ.isFinite() && scaleZ > 0.2f) scaleZ.coerceIn(0.6f, 4.0f) else AvatarRig.REST_HEIGHT
            val hScale = clampedH / AvatarRig.REST_HEIGHT
            val clampedHover = if (hoverZ.isFinite()) hoverZ.coerceIn(-2f, 2f) else 0f
            val clampedPelvis = if (pelvisOffsetZ.isFinite()) pelvisOffsetZ.coerceIn(-3f, 3f) else 0f
            val baseStand = -0.5f * clampedH + AvatarRig.SOLE_TO_PELVIS * hScale + clampedHover + clampedPelvis +
                AvatarRig.PELVIS_TO_EYE * hScale

            assertEquals(
                baseStand,
                AvatarRig.eyeOffsetZ(scaleZ, hoverZ, AvatarMotionPose.STAND, pelvisOffsetZ),
                1e-6f,
            )
            assertEquals(
                baseStand - 0.30f * hScale,
                AvatarRig.eyeOffsetZ(scaleZ, hoverZ, AvatarMotionPose.SIT, pelvisOffsetZ),
                1e-6f,
            )
            assertEquals(
                baseStand - 0.32f * hScale,
                AvatarRig.eyeOffsetZ(scaleZ, hoverZ, AvatarMotionPose.CROUCH, pelvisOffsetZ),
                1e-6f,
            )
            assertEquals(
                baseStand - 0.58f * hScale,
                AvatarRig.eyeOffsetZ(scaleZ, hoverZ, AvatarMotionPose.SIT_GROUND, pelvisOffsetZ),
                1e-6f,
            )
        }
    }

    @Test
    fun eyeOffsetZMatchesComputePoseEyeMidpointUnderVisualParamsMorphsAcrossPostures() {
        val baseVp = VisualParams.defaultParams()
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val legSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_LEG_LENGTH }
        val torsoSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_TORSO_LENGTH }
        val neckSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_NECK_LENGTH }
        val headSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEAD_SIZE }

        val petiteMorph = VisualParams.decode(
            VisualParams.writeSlider(
                VisualParams.writeSlider(baseVp, heightSpec, 0.0f),
                legSpec,
                0.0f,
            ),
        )
        val longLegsMorph = VisualParams.decode(
            VisualParams.writeSlider(
                VisualParams.writeSlider(baseVp, heightSpec, 0.85f),
                legSpec,
                1.0f,
            ),
        )
        val longUpperBodyMorph = VisualParams.decode(
            VisualParams.writeSlider(
                VisualParams.writeSlider(
                    VisualParams.writeSlider(baseVp, torsoSpec, 1.0f),
                    neckSpec,
                    1.0f,
                ),
                headSpec,
                1.0f,
            ),
        )

        val morphCases = listOf(
            Triple("petite", 1.35f, petiteMorph),
            Triple("long-legs", 2.15f, longLegsMorph),
            Triple("long-torso-neck-head", 1.95f, longUpperBodyMorph),
        )
        val postures = listOf(
            AvatarMotionPose.STAND,
            AvatarMotionPose.SIT,
            AvatarMotionPose.CROUCH,
            AvatarMotionPose.SIT_GROUND,
        )
        val workspace = AvatarPoseWorkspace()

        for ((label, scaleZ, morph) in morphCases) {
            assertTrue("$label morph must be VisualParams-driven", morph.hasVisualParams)
            val hoverZ = 0.07f
            val pelvisOffsetZ = 0.05f

            // STAND matches AvatarRig.computePose directly at phaseSeconds = 0f.
            val standPose = AvatarRig.computePose(
                avatarScaleZ = scaleZ,
                hoverZ = hoverZ,
                motion = AvatarMotionPose.STAND,
                phaseSeconds = 0f,
                shapeMorph = morph,
                pelvisOffsetZ = pelvisOffsetZ,
            )
            val standPoseEyeMidZ = 0.5f * (standPose.jointPosition("mEyeLeft").z + standPose.jointPosition("mEyeRight").z)
            val standEyeOffsetZ = AvatarRig.eyeOffsetZ(
                avatarScaleZ = scaleZ,
                hoverZ = hoverZ,
                motion = AvatarMotionPose.STAND,
                pelvisOffsetZ = pelvisOffsetZ,
                shapeMorph = morph,
            )
            assertEquals("$label STAND eyeOffsetZ must match computePose eye midpoint", standPoseEyeMidZ, standEyeOffsetZ, 1e-4f)

            // All static postures match computePoseInto with identity rotations (isolating morphed chain + posture drop).
            for (motion in postures) {
                val staticPose = AvatarRig.computePoseInto(
                    workspace = workspace,
                    avatarScaleZ = scaleZ,
                    hoverZ = hoverZ,
                    motion = motion,
                    phaseSeconds = 0f,
                    shapeMorph = morph,
                    proceduralRotations = emptyMap(),
                    pelvisOffsetZ = pelvisOffsetZ,
                )
                val expectedMidZ = 0.5f * (staticPose.jointPosition("mEyeLeft").z + staticPose.jointPosition("mEyeRight").z)
                val actualEyeZ = AvatarRig.eyeOffsetZ(
                    avatarScaleZ = scaleZ,
                    hoverZ = hoverZ,
                    motion = motion,
                    pelvisOffsetZ = pelvisOffsetZ,
                    shapeMorph = morph,
                )
                assertEquals("$label $motion eyeOffsetZ must match morphed skeleton eye midpoint", expectedMidZ, actualEyeZ, 1e-4f)
            }

            // Transient locomotion motions must not add bobbing to camera eye height.
            for (locomotion in listOf(
                AvatarMotionPose.WALK,
                AvatarMotionPose.RUN,
                AvatarMotionPose.FLY,
                AvatarMotionPose.HOVER,
                AvatarMotionPose.FALL,
                AvatarMotionPose.JUMP,
            )) {
                assertEquals(
                    "$label $locomotion must remain steady at STAND eye height",
                    standEyeOffsetZ,
                    AvatarRig.eyeOffsetZ(
                        avatarScaleZ = scaleZ,
                        hoverZ = hoverZ,
                        motion = locomotion,
                        pelvisOffsetZ = pelvisOffsetZ,
                        shapeMorph = morph,
                    ),
                    1e-6f,
                )
            }
        }

        // Verify petite and long-upper-body actually diverge from unmorphed scalar scaling.
        assertTrue(
            "Petite VisualParams morph must lower eye height relative to unmorphed scalar height",
            AvatarRig.eyeOffsetZ(1.90f, shapeMorph = petiteMorph) < AvatarRig.eyeOffsetZ(1.90f) - 0.05f,
        )
        assertTrue(
            "Elongated torso/neck/head morph must raise eye height relative to unmorphed scalar height",
            AvatarRig.eyeOffsetZ(1.90f, shapeMorph = longUpperBodyMorph) > AvatarRig.eyeOffsetZ(1.90f) + 0.03f,
        )
    }

    @Test
    fun eyeOffsetZMatchesComputePoseWithIndexedJointPosOverridesAndCombinedMorphs() {
        val baseVp = VisualParams.defaultParams()
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val morph = VisualParams.decode(VisualParams.writeSlider(baseVp, heightSpec, 0.25f))

        val overridesMap = mapOf(
            "mHipLeft" to Vec3(0.034f, 0.127f, -0.06f),
            "mHipRight" to Vec3(0.034f, -0.127f, -0.06f),
            "mKneeLeft" to Vec3(-0.001f, -0.046f, -0.35f),
            "mKneeRight" to Vec3(-0.001f, 0.046f, -0.35f),
            "mTorso" to Vec3(0f, 0f, 0.14f),
            "mNeck" to Vec3(-0.010f, 0f, 0.31f),
            "mHead" to Vec3(0f, 0f, 0.12f),
            "mEyeLeft" to Vec3(0.098f, 0.036f, 0.11f),
            "mEyeRight" to Vec3(0.098f, -0.036f, 0.07f),
        )
        val indexedOverrides = IndexedJointPosOverrides.fromMap(overridesMap)
        val workspace = AvatarPoseWorkspace()

        for (activeMorph in listOf(null, morph)) {
            for (motion in listOf(
                AvatarMotionPose.STAND,
                AvatarMotionPose.SIT,
                AvatarMotionPose.CROUCH,
                AvatarMotionPose.SIT_GROUND,
            )) {
                val pose = AvatarRig.computePoseInto(
                    workspace = workspace,
                    avatarScaleZ = 1.75f,
                    hoverZ = 0.04f,
                    motion = motion,
                    phaseSeconds = 0f,
                    shapeMorph = activeMorph,
                    proceduralRotations = emptyMap(),
                    indexedJointPosOverrides = indexedOverrides,
                    pelvisOffsetZ = 0.06f,
                )
                val expectedMidZ = 0.5f * (pose.jointPosition("mEyeLeft").z + pose.jointPosition("mEyeRight").z)
                val actualEyeZ = AvatarRig.eyeOffsetZ(
                    avatarScaleZ = 1.75f,
                    hoverZ = 0.04f,
                    motion = motion,
                    pelvisOffsetZ = 0.06f,
                    shapeMorph = activeMorph,
                    indexedJointPosOverrides = indexedOverrides,
                )
                assertEquals(
                    "morph=${activeMorph != null} $motion eyeOffsetZ must match overridden computePose eye midpoint",
                    expectedMidZ,
                    actualEyeZ,
                    1e-4f,
                )
            }
        }
    }
}
