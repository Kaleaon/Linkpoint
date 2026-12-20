package app.linkpoint.viewer.ui

import app.linkpoint.core.audio.TranscodedAudioResult
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.model.AssetUploadQuote
import app.linkpoint.core.model.PaymentValidationResult
import app.linkpoint.core.model.UploadQuoteExpiredException
import app.linkpoint.core.scene.AnimDecoder
import app.linkpoint.core.scene.BvhEncodeOptions
import app.linkpoint.core.scene.ColladaToGltfOptions
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.viewer.R
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID

class AssetUploadLogicTest {
    private val minimalCollada =
        """
        <COLLADA version="1.4.1">
          <asset><up_axis>Z_UP</up_axis></asset>
          <library_geometries>
            <geometry id="g1" name="Quad">
              <mesh>
                <source id="p">
                  <float_array count="9">0 0 0 1 0 0 0 1 0</float_array>
                  <technique_common><accessor count="3" stride="3"/></technique_common>
                </source>
                <vertices id="v"><input semantic="POSITION" source="#p"/></vertices>
                <triangles count="1">
                  <input semantic="VERTEX" source="#v" offset="0"/>
                  <p>0 1 2</p>
                </triangles>
              </mesh>
            </geometry>
          </library_geometries>
        </COLLADA>
        """.trimIndent().toByteArray(Charsets.UTF_8)

    private fun sampleQuote(uploadPrice: Int = 18): AssetUploadQuote = AssetUploadQuote(
        assetType = "mesh",
        inventoryType = "object",
        assetTypeCode = 49,
        invTypeCode = 6,
        folderId = UUID.randomUUID(),
        name = "Chair",
        description = "Uploaded from Linkpoint",
        nextOwnerMask = AssetUploadLogic.PERM_MOVE or AssetUploadLogic.PERM_COPY or AssetUploadLogic.PERM_TRANSFER,
        uploaderUrl = "https://sim.example.test/upload/1234",
        uploadPrice = uploadPrice,
        downloadCost = 1.4,
        physicsCost = 0.6,
        serverCost = 0.5,
    )

    @Test
    fun detectsAssetKindsFromExtensionAndMagicBytes() {
        assertEquals(
            UploadAssetKind.MESH,
            AssetUploadLogic.detectKind("chair.dae", minimalCollada, UploadAssetKind.IMAGE),
        )
        assertEquals(
            UploadAssetKind.MESH,
            AssetUploadLogic.detectKind("model.glb", byteArrayOf(0x67, 0x6C, 0x54, 0x46), UploadAssetKind.SOUND),
        )
        assertEquals(
            UploadAssetKind.IMAGE,
            AssetUploadLogic.detectKind(
                "albedo.png",
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
                UploadAssetKind.MESH,
            ),
        )
        assertEquals(
            UploadAssetKind.ANIMATION,
            AssetUploadLogic.detectKind("dance.bvh", "HIERARCHY\nROOT Hips".toByteArray(), UploadAssetKind.MESH),
        )
        assertEquals(
            UploadAssetKind.SOUND,
            AssetUploadLogic.detectKind(
                "chime.wav",
                "RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray(),
                UploadAssetKind.MESH,
            ),
        )
        assertEquals(
            UploadAssetKind.MATERIAL,
            AssetUploadLogic.detectKind(
                "wood.gltf",
                """{"materials":[{"pbrMetallicRoughness":{}}]}""".toByteArray(),
                UploadAssetKind.MESH,
            ),
        )
        assertEquals(
            UploadAssetKind.TEXT,
            AssetUploadLogic.detectKind("door.lsl", "default { state_entry() {} }".toByteArray(), UploadAssetKind.MESH),
        )
        assertEquals(
            UploadAssetKind.TEXT,
            AssetUploadLogic.detectKind("greeter.slua", "local x = 1\nll.Say(0, 'hi')".toByteArray(), UploadAssetKind.MESH),
        )
        assertEquals(
            UploadAssetKind.TEXT,
            AssetUploadLogic.detectKind("controller.luau", "local function run()\nend".toByteArray(), UploadAssetKind.MESH),
        )
        assertEquals(6, UploadAssetKind.MESH.defaultFolderType)
    }

    @Test
    fun inspectTextDistinguishesSluaLslAndPlainNotecards() {
        val sluaBytes = "-- SLua\nlocal function main()\n    ll.Say(0, \"hello\")\nend\n".toByteArray(Charsets.UTF_8)
        val sluaInspection = AssetUploadLogic.inspectText(sluaBytes, "greeter.slua")
        assertTrue(sluaInspection.isSluaScript)
        assertFalse(sluaInspection.isLslScript)
        assertTrue(sluaInspection.isScript)

        val luauInspection = AssetUploadLogic.inspectText("local n = 1".toByteArray(Charsets.UTF_8), "helper.luau")
        assertTrue(luauInspection.isSluaScript)
        assertFalse(luauInspection.isLslScript)
        assertTrue(luauInspection.isScript)

        val lslBytes = "default\n{\n    state_entry() { llSay(0, \"hi\"); }\n}\n".toByteArray(Charsets.UTF_8)
        val lslInspection = AssetUploadLogic.inspectText(lslBytes, "door.lsl")
        assertTrue(lslInspection.isLslScript)
        assertFalse(lslInspection.isSluaScript)
        assertTrue(lslInspection.isScript)

        val notecardBytes = "Welcome to our sim!\nPlease enjoy your stay.\n".toByteArray(Charsets.UTF_8)
        val notecardInspection = AssetUploadLogic.inspectText(notecardBytes, "welcome.txt")
        assertFalse(notecardInspection.isLslScript)
        assertFalse(notecardInspection.isSluaScript)
        assertFalse(notecardInspection.isScript)
    }

    @Test
    fun uploadReadinessBlocksUntilTranscodingAndServerFeeQuoteWithSufficientBalanceSucceed() {
        val mesh = AssetUploadLogic.convertColladaToGltfAndPrepareMesh(
            daeBytes = minimalCollada,
            fileName = "chair.dae",
            options = ColladaToGltfOptions(convertToYUp = true),
        )
        assertTrue(mesh.isColladaSource)
        assertNotNull(mesh.glbBytes)
        assertNotNull(mesh.conversionResult)
        assertTrue(mesh.llMeshBytes.isNotEmpty())

        // Multi-LOD LLMesh round-trips cleanly through LlMesh.decode
        val decodedMesh = LlMesh.decode(mesh.llMeshBytes)
        assertTrue(decodedMesh.faces.isNotEmpty())
        assertTrue(mesh.lodPackage.mediumTriangles >= 1)
        assertTrue(mesh.lodPackage.lowTriangles >= 1)
        assertTrue(mesh.lodPackage.lowestTriangles >= 1)
        assertTrue(mesh.lodPackage.physicsHullVertices >= 3)

        val quote = sampleQuote(uploadPrice = 18)

        // Pending conversion MUST block both quote and grid upload
        assertFalse(
            AssetUploadLogic.isPayloadReadyForQuote(
                kind = UploadAssetKind.MESH,
                meshStage = MeshConversionStage.COLLADA_LOADED_PENDING_CONVERSION,
                inspection = mesh,
                rawBytes = minimalCollada,
                parseError = null,
            ),
        )
        assertFalse(
            AssetUploadLogic.isReadyForGridUpload(
                kind = UploadAssetKind.MESH,
                meshStage = MeshConversionStage.CONVERTING_COLLADA_TO_GLTF,
                inspection = mesh,
                rawBytes = minimalCollada,
                parseError = null,
                quoteState = UploadQuoteState.Quoted(quote),
                balanceLinden = 420,
            ),
        )

        // Transcoding done unlocks Step 1 (quote), but unquoted state MUST block Step 2 (confirm)
        assertTrue(
            AssetUploadLogic.isPayloadReadyForQuote(
                kind = UploadAssetKind.MESH,
                meshStage = MeshConversionStage.GLTF_READY,
                inspection = mesh,
                rawBytes = minimalCollada,
                parseError = null,
            ),
        )
        assertFalse(
            AssetUploadLogic.isReadyForGridUpload(
                kind = UploadAssetKind.MESH,
                meshStage = MeshConversionStage.GLTF_READY,
                inspection = mesh,
                rawBytes = minimalCollada,
                parseError = null,
                quoteState = UploadQuoteState.Idle,
                balanceLinden = 420,
            ),
        )

        // Insufficient balance or unknown balance MUST disable paid confirmation
        assertFalse(
            AssetUploadLogic.isReadyForGridUpload(
                kind = UploadAssetKind.MESH,
                meshStage = MeshConversionStage.GLTF_READY,
                inspection = mesh,
                rawBytes = minimalCollada,
                parseError = null,
                quoteState = UploadQuoteState.Quoted(quote),
                balanceLinden = 10,
            ),
        )
        assertEquals(8, AssetUploadLogic.balanceShortfall(10, quote))
        assertFalse(
            AssetUploadLogic.isReadyForGridUpload(
                kind = UploadAssetKind.MESH,
                meshStage = MeshConversionStage.GLTF_READY,
                inspection = mesh,
                rawBytes = minimalCollada,
                parseError = null,
                quoteState = UploadQuoteState.Quoted(quote),
                balanceLinden = null,
            ),
        )

        // Completed transcoding + server quote + sufficient balance unlocks confirmation
        assertTrue(
            AssetUploadLogic.isReadyForGridUpload(
                kind = UploadAssetKind.MESH,
                meshStage = MeshConversionStage.GLTF_READY,
                inspection = mesh,
                rawBytes = minimalCollada,
                parseError = null,
                quoteState = UploadQuoteState.Quoted(quote),
                balanceLinden = 420,
            ),
        )
        assertEquals(402, AssetUploadLogic.remainingBalance(420, quote))
        assertEquals(0, AssetUploadLogic.balanceShortfall(420, quote))

        // Free upload (uploadPrice == 0) is allowed even if balance is null
        assertTrue(
            AssetUploadLogic.isReadyForGridUpload(
                kind = UploadAssetKind.MESH,
                meshStage = MeshConversionStage.GLTF_READY,
                inspection = mesh,
                rawBytes = minimalCollada,
                parseError = null,
                quoteState = UploadQuoteState.Quoted(sampleQuote(uploadPrice = 0)),
                balanceLinden = null,
            ),
        )
    }

    @Test
    fun unknownBalancesAndUnquotedFeesRenderPlaceholderDash() {
        assertEquals("—", AssetUploadLogic.formatLindenOrPlaceholder(null, java.util.Locale.US))
        assertEquals("L$ 18", AssetUploadLogic.formatLindenOrPlaceholder(18, java.util.Locale.US))
        assertEquals("L$ 1,250", AssetUploadLogic.formatLindenOrPlaceholder(1250, java.util.Locale.US))
        assertNull(AssetUploadLogic.remainingBalance(null, sampleQuote(18)))
        assertNull(AssetUploadLogic.remainingBalance(420, null))
    }

    @Test
    fun encodesJ2cImageAndBvhAnimationWithCleanRoundTrip() {
        // 16x16 RGBA image -> .j2c -> J2kDecoder round-trip
        val w = 16
        val h = 16
        val rgba = ByteArray(w * h * 4)
        for (i in 0 until w * h) {
            rgba[i * 4] = ((i * 3) and 0xFF).toByte()
            rgba[i * 4 + 1] = ((i * 5) and 0xFF).toByte()
            rgba[i * 4 + 2] = ((i * 7) and 0xFF).toByte()
            rgba[i * 4 + 3] = if (i % 2 == 0) 0 else 255.toByte()
        }
        val imgInspection = AssetUploadLogic.encodeImagePixelsToJ2c(
            sourceBytes = rgba,
            fileName = "icon.png",
            widthPx = w,
            heightPx = h,
            components = 4,
            pixels = rgba,
        )
        assertNotNull(imgInspection.encodedJ2cBytes)
        assertTrue(imgInspection.hasAlpha)
        assertEquals(16, imgInspection.encodedWidthPx)
        assertEquals(16, imgInspection.encodedHeightPx)
        val decodedImg = J2kDecoder.decode(imgInspection.encodedJ2cBytes!!)
        assertEquals(4, decodedImg.components)
        assertArrayEquals(rgba, decodedImg.data)

        // BVH -> .anim v1.0 -> AnimDecoder round-trip
        val bvh = """
            HIERARCHY
            ROOT hip
            {
              OFFSET 0.0 0.0 0.0
              CHANNELS 6 Xposition Yposition Zposition Zrotation Xrotation Yrotation
              JOINT torso
              {
                OFFSET 0.0 10.0 0.0
                CHANNELS 3 Zrotation Xrotation Yrotation
                End Site
                {
                  OFFSET 0.0 5.0 0.0
                }
              }
            }
            MOTION
            Frames: 4
            Frame Time: 0.1
            0 0 0 0 0 0 0 0 0
            0 1 0 10 0 0 0 15 0
            0 2 0 20 0 0 0 30 0
            0 1 0 10 0 0 0 15 0
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val animInspection = AssetUploadLogic.inspectAnimation(
            bytes = bvh,
            fileName = "wave.bvh",
            bvhOptions = BvhEncodeOptions(priority = 4, loop = true),
        )
        assertTrue(animInspection.isBvhSource)
        assertNotNull(animInspection.encodedAnimBytes)
        assertNull(animInspection.warning)
        val decodedAnim = AnimDecoder.decode(animInspection.encodedAnimBytes!!)
        assertEquals(4, decodedAnim.basePriority)
        assertTrue(decodedAnim.loop)
        assertTrue(decodedAnim.joints.isNotEmpty())
    }

    @Test
    fun inspectAnimationCompilesPoserBvhWithSlBasisZeroHipDeltaAndStrippedUnmovedLimbs() {
        val poserBvh = """
            HIERARCHY
            ROOT hips
            {
              OFFSET 0.0 40.0 0.0
              CHANNELS 6 Xposition Yposition Zposition Zrotation Xrotation Yrotation
              JOINT spine1
              {
                OFFSET 0.0 10.0 0.0
                CHANNELS 3 Zrotation Xrotation Yrotation
                End Site
                {
                  OFFSET 0.0 5.0 0.0
                }
              }
              JOINT lThigh
              {
                OFFSET 4.0 -2.0 0.0
                CHANNELS 3 Zrotation Xrotation Yrotation
                End Site
                {
                  OFFSET 0.0 -18.0 0.0
                }
              }
            }
            MOTION
            Frames: 3
            Frame Time: 0.25
            0.0 40.0 0.0  0.0 0.0 0.0   0.0 0.0 0.0   0.0 0.0 0.0
            0.0 42.0 0.0  0.0 0.0 90.0  0.0 90.0 0.0  0.0 0.0 0.0
            0.0 40.0 0.0  0.0 0.0 0.0   0.0 0.0 0.0   0.0 0.0 0.0
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val inspection = AssetUploadLogic.inspectAnimation(
            bytes = poserBvh,
            fileName = "poser_wave.bvh",
            bvhOptions = BvhEncodeOptions(priority = 4, loop = false),
        )
        assertTrue(inspection.isBvhSource)
        assertNull(inspection.warning)
        assertEquals(3, inspection.frameCount)
        assertEquals(2, inspection.jointCount)
        assertNotNull(inspection.encodedAnimBytes)

        val decoded = AnimDecoder.decode(inspection.encodedAnimBytes!!)
        assertEquals(listOf("mPelvis", "mChest"), decoded.joints.map { it.name })
        // Frame 0 pelvis position delta is zero despite 40-inch starting hip height.
        assertEquals(0f, decoded.joints[0].positions[0].position.z, 1e-3f)
        assertEquals(2f * 0.0254f, decoded.joints[0].positions[1].position.z, 1e-3f)
        // Yaw (Yrotation=90) -> SL Z; pitch (Xrotation=90) -> SL Y.
        assertEquals(0.7071f, decoded.joints[0].rotations[1].rotation.z, 1e-2f)
        assertEquals(0.7071f, decoded.joints[1].rotations[1].rotation.y, 1e-2f)
    }

    @Test
    fun inspectsWavPcmAndRequiresTranscodedVorbisBeforeQuote() {
        val dataSize = 88200
        val wav =
            ByteBuffer
                .allocate(44 + dataSize)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply {
                    put("RIFF".toByteArray(Charsets.US_ASCII))
                    putInt(36 + dataSize)
                    put("WAVE".toByteArray(Charsets.US_ASCII))
                    put("fmt ".toByteArray(Charsets.US_ASCII))
                    putInt(16)
                    putShort(1) // PCM
                    putShort(1) // mono
                    putInt(44100)
                    putInt(88200) // byte rate
                    putShort(2) // block align
                    putShort(16) // bits per sample
                    put("data".toByteArray(Charsets.US_ASCII))
                    putInt(dataSize)
                }.array()

        // Without Vorbis transcoding, WAV is NOT ready for quote
        val unencodedSound = AssetUploadLogic.inspectSound(wav, "beep.wav", transcoded = null)
        assertEquals(1, unencodedSound.channels)
        assertEquals(44100, unencodedSound.sampleRateHz)
        assertEquals(16, unencodedSound.bitsPerSample)
        assertEquals(1.0f, unencodedSound.durationSec)
        assertNull(unencodedSound.warning)
        assertFalse(unencodedSound.isGridUploadable)
        assertFalse(
            AssetUploadLogic.isPayloadReadyForQuote(
                kind = UploadAssetKind.SOUND,
                meshStage = MeshConversionStage.NO_FILE,
                inspection = unencodedSound,
                rawBytes = wav,
                parseError = null,
            ),
        )

        // With transcoded Ogg Vorbis bytes attached, WAV IS ready for quote
        val encodedSound = AssetUploadLogic.inspectSound(
            wav,
            "beep.wav",
            transcoded = TranscodedAudioResult(
                oggVorbisBytes = "OggS\u0000\u0002vorbis".toByteArray(Charsets.US_ASCII),
                durationSec = 1.0f,
                sampleRateHz = 44100,
                channels = 1,
                wasAlreadyOgg = false,
            ),
        )
        assertTrue(encodedSound.wasTranscoded)
        assertTrue(encodedSound.isGridUploadable)
        assertTrue(
            AssetUploadLogic.isPayloadReadyForQuote(
                kind = UploadAssetKind.SOUND,
                meshStage = MeshConversionStage.NO_FILE,
                inspection = encodedSound,
                rawBytes = wav,
                parseError = null,
            ),
        )
    }

    private fun buildSyntheticOgg(
        sampleRate: Int,
        totalSamples: Long,
        channels: Int = 1,
    ): ByteArray {
        val bb = ByteBuffer.allocate(27 + 1 + 30).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("OggS".toByteArray(Charsets.US_ASCII))
        bb.put(0) // version
        bb.put(2) // BOS
        bb.putLong(totalSamples)
        bb.putInt(1) // serial
        bb.putInt(0) // seq
        bb.putInt(0) // crc
        bb.put(1) // 1 segment
        bb.put(30) // 30 bytes
        bb.put(1) // Vorbis id packet
        bb.put("vorbis".toByteArray(Charsets.ISO_8859_1))
        bb.putInt(0) // version
        bb.put(channels.toByte())
        bb.putInt(sampleRate)
        bb.putInt(0)
        bb.putInt(128_000)
        bb.putInt(0)
        bb.put(0xB8.toByte())
        bb.put(1)
        return bb.array()
    }

    @Test
    fun soundReadinessValidatesOggViaOggInfoAndRejectsInvalidOgg() {
        val soundQuote = UploadQuoteState.Quoted(sampleQuote(uploadPrice = 10))
        val validOgg = buildSyntheticOgg(sampleRate = 44_100, totalSamples = 44_100L * 5L)
        val validInfo = AssetUploadLogic.inspectSound(validOgg, "chime.ogg")
        assertTrue(validInfo.isGridUploadable)
        assertNull(validInfo.warningIssue)
        assertEquals(44_100, validInfo.sampleRateHz)
        assertEquals(5.0f, validInfo.durationSec)
        assertTrue(
            AssetUploadLogic.isReadyForGridUpload(
                kind = UploadAssetKind.SOUND,
                meshStage = MeshConversionStage.NO_FILE,
                inspection = validInfo,
                rawBytes = validOgg,
                parseError = null,
                quoteState = soundQuote,
                balanceLinden = 100,
            ),
        )

        val wrongRateOgg = buildSyntheticOgg(sampleRate = 48_000, totalSamples = 48_000L * 2L)
        val wrongRateInfo = AssetUploadLogic.inspectSound(wrongRateOgg, "wrong_rate.ogg")
        assertFalse(wrongRateInfo.isGridUploadable)
        assertNotNull(wrongRateInfo.warningIssue)
        assertFalse(
            AssetUploadLogic.isReadyForGridUpload(
                kind = UploadAssetKind.SOUND,
                meshStage = MeshConversionStage.NO_FILE,
                inspection = wrongRateInfo,
                rawBytes = wrongRateOgg,
                parseError = null,
                quoteState = soundQuote,
                balanceLinden = 100,
            ),
        )

        val tooLongOgg = buildSyntheticOgg(sampleRate = 44_100, totalSamples = 44_100L * 35L)
        val tooLongInfo = AssetUploadLogic.inspectSound(tooLongOgg, "too_long.ogg")
        assertFalse(tooLongInfo.isGridUploadable)
        assertNotNull(tooLongInfo.warningIssue)
        assertFalse(
            AssetUploadLogic.isReadyForGridUpload(
                kind = UploadAssetKind.SOUND,
                meshStage = MeshConversionStage.NO_FILE,
                inspection = tooLongInfo,
                rawBytes = tooLongOgg,
                parseError = null,
                quoteState = soundQuote,
                balanceLinden = 100,
            ),
        )

        val corruptOgg = "OggS-not-vorbis".toByteArray(Charsets.US_ASCII)
        val corruptInfo = AssetUploadLogic.inspectSound(corruptOgg, "corrupt.ogg")
        assertFalse(corruptInfo.isGridUploadable)
        assertNotNull(corruptInfo.warningIssue)
        assertFalse(
            AssetUploadLogic.isReadyForGridUpload(
                kind = UploadAssetKind.SOUND,
                meshStage = MeshConversionStage.NO_FILE,
                inspection = corruptInfo,
                rawBytes = corruptOgg,
                parseError = null,
                quoteState = soundQuote,
                balanceLinden = 100,
            ),
        )
    }

    @Test
    fun meshKindRoutesToObjectsSystemFolderType6() {
        assertEquals(6, UploadAssetKind.MESH.defaultFolderType)
        assertEquals("Objects", UploadAssetKind.MESH.defaultFolderLabel)
    }

    @Test
    fun nextOwnerPermissionsMaskEnforcesCopyOrTransfer() {
        val fullPerm = AssetUploadLogic.nextOwnerPermissionsMask(modify = true, copy = true, transfer = true)
        assertEquals(
            AssetUploadLogic.PERM_MOVE or AssetUploadLogic.PERM_MODIFY or AssetUploadLogic.PERM_COPY or
                AssetUploadLogic.PERM_TRANSFER,
            fullPerm,
        )

        val fallback = AssetUploadLogic.nextOwnerPermissionsMask(modify = false, copy = false, transfer = false)
        assertTrue((fallback and AssetUploadLogic.PERM_TRANSFER) != 0)
        assertEquals(0, fallback and AssetUploadLogic.PERM_MODIFY)
        assertEquals(0, fallback and AssetUploadLogic.PERM_COPY)
    }

    @Test
    fun dynamicMeshFeeQuoteTransitionsCancellationAndExpiredUploader() {
        // Unquoted 3D mesh displays dynamic quote prompt (null fee) instead of hardcoded L$10
        assertTrue(UploadAssetKind.MESH.usesDynamicFeeQuote)
        assertNull(AssetUploadLogic.quoteFeeForDisplay(UploadAssetKind.MESH, UploadQuoteState.Idle))
        assertNull(AssetUploadLogic.quoteFeeForDisplay(UploadAssetKind.MESH, UploadQuoteState.Quoting))

        // Simulator returns dynamic L$23 mesh quote -> transitions to Confirming and exposes L$23
        val dynamicQuote = sampleQuote(uploadPrice = 23)
        val confirming = AssetUploadLogic.transitionAfterQuoteResult(Result.success(dynamicQuote))
        assertTrue(confirming is UploadQuoteState.Confirming)
        assertEquals(23, AssetUploadLogic.quoteFeeForDisplay(UploadAssetKind.MESH, confirming))

        // Cancelling the payment modal keeps the quoted fee for review without uploading or debiting L$
        val afterCancel = AssetUploadLogic.transitionAfterCancel(confirming)
        assertTrue(afterCancel is UploadQuoteState.Quoted)
        assertEquals(23, AssetUploadLogic.quoteFeeForDisplay(UploadAssetKind.MESH, afterCancel))

        // Expired uploader URL (including wrapped cause from coroutine stacktrace recovery) routes to Expired
        val wrappedExpired = RuntimeException("outer", UploadQuoteExpiredException("Upload quote expired (HTTP 410)."))
        val expiredState = AssetUploadLogic.transitionAfterUploadFailure(wrappedExpired)
        assertTrue(expiredState is UploadQuoteState.Expired)
        assertNull(AssetUploadLogic.quoteFeeForDisplay(UploadAssetKind.MESH, expiredState))

        // Non-expiry upload failure routes to Failed
        val failedState = AssetUploadLogic.transitionAfterUploadFailure(IllegalStateException("Network timeout"))
        assertTrue(failedState is UploadQuoteState.Failed)
        assertEquals("Network timeout", (failedState as UploadQuoteState.Failed).message)
    }

    @Test
    fun uploadFeeBalanceGuardEnforcesSufficientBalanceAndAllowsFreeOpenSimZeroFee() {
        // Sufficient balance allows confirmation
        assertEquals(
            PaymentValidationResult.Valid(23),
            AssetUploadLogic.validateUploadFeeBalance(quotedFeeLinden = 23, currentBalance = 100),
        )
        assertTrue(
            LindenPaymentModalDefaults.canTransmitMoneyTransfer(
                PaymentModalStep.CONFIRM,
                AssetUploadLogic.validateUploadFeeBalance(quotedFeeLinden = 23, currentBalance = 100),
            ),
        )

        // Insufficient balance blocks confirmation
        val insufficient = AssetUploadLogic.validateUploadFeeBalance(quotedFeeLinden = 23, currentBalance = 10)
        assertEquals(PaymentValidationResult.InsufficientBalance(available = 10, requested = 23), insufficient)
        assertFalse(LindenPaymentModalDefaults.canTransmitMoneyTransfer(PaymentModalStep.CONFIRM, insufficient))
        assertEquals(R.string.commerce_linden_payment_error_insufficient_balance, LindenPaymentModalDefaults.validationMessageRes(insufficient))
        assertEquals(
            "L$ 23|L$ 10",
            LindenPaymentModalDefaults.validationMessage(
                validation = insufficient,
                resolveString = { _, args -> args.joinToString("|") },
                locale = Locale.US,
            ),
        )

        // Unavailable balance blocks paid upload confirmation
        val unavailable = AssetUploadLogic.validateUploadFeeBalance(quotedFeeLinden = 10, currentBalance = null)
        assertEquals(PaymentValidationResult.BalanceUnavailable, unavailable)
        assertFalse(LindenPaymentModalDefaults.canTransmitMoneyTransfer(PaymentModalStep.CONFIRM, unavailable))

        // Free OpenSimulator grid (upload_price = 0) allows explicit L$0 confirmation even with 0 or unknown balance
        assertEquals(
            PaymentValidationResult.Valid(0),
            AssetUploadLogic.validateUploadFeeBalance(quotedFeeLinden = 0, currentBalance = 0),
        )
        assertEquals(
            PaymentValidationResult.Valid(0),
            AssetUploadLogic.validateUploadFeeBalance(quotedFeeLinden = 0, currentBalance = null),
        )
        val freeQuote = sampleQuote(uploadPrice = 0)
        assertEquals(0, AssetUploadLogic.quoteFeeForDisplay(UploadAssetKind.MESH, UploadQuoteState.Confirming(freeQuote)))

        // Negative quoted fee is rejected
        assertEquals(
            PaymentValidationResult.InvalidAmount,
            AssetUploadLogic.validateUploadFeeBalance(quotedFeeLinden = -1, currentBalance = 100),
        )
    }

    @Test
    fun studioAndPhototoolsUploadsRouteThroughAssetUploadFeeModal() {
        fun resolveAppFile(relativePath: String): File {
            val direct = File(relativePath)
            if (direct.exists()) return direct
            return File("app/$relativePath")
        }

        val meshDialogSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/MeshUploadDialog.kt").readText()
        assertTrue("MeshUploadDialog must request dynamic mesh upload quote", meshDialogSrc.contains("requestMeshUploadQuote("))
        assertTrue("MeshUploadDialog must open AssetUploadFee confirmation modal", meshDialogSrc.contains("PaymentTarget.AssetUploadFee("))
        assertTrue("MeshUploadDialog must pass quoted upload to session", meshDialogSrc.contains("quote = quote"))

        val worldScreenSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText()
        assertTrue("WorldScreen must wire onUploadSnapshotToSl", worldScreenSrc.contains("onUploadSnapshotToSl = { triggerUploadSnapshotToSl() }"))
        assertTrue("WorldScreen snapshot upload must open SnapshotPreviewSheet", worldScreenSrc.contains("SnapshotPreviewSheet("))

        val snapshotSheetSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/SnapshotPreviewSheet.kt").readText()
        assertTrue("SnapshotPreviewSheet must request dynamic snapshot upload quote", snapshotSheetSrc.contains("requestSnapshotUploadQuote("))
        assertTrue("SnapshotPreviewSheet must confirm upload only after explicit confirmation", snapshotSheetSrc.contains("confirmAssetUpload("))
    }

    @Test
    fun uploadErrorLiveRegionDeduplicatesAgainstQuoteTrayFailures() {
        val errMsg = "Upload quote expired (HTTP 410)."
        assertFalse(
            "Suppress duplicate live region when quote_error_text already announces the same Expired message",
            AssetUploadLogic.shouldAnnounceUploadErrorLiveRegion(
                uploadError = errMsg,
                quoteState = UploadQuoteState.Expired(errMsg),
            ),
        )
        assertFalse(
            "Suppress duplicate live region when quote_error_text already announces the same Failed message",
            AssetUploadLogic.shouldAnnounceUploadErrorLiveRegion(
                uploadError = "Network timeout",
                quoteState = UploadQuoteState.Failed("Network timeout"),
            ),
        )
        assertTrue(
            "Announce standalone uploadError when quote tray is Idle",
            AssetUploadLogic.shouldAnnounceUploadErrorLiveRegion(
                uploadError = "Encoded payload is empty; re-select the asset file.",
                quoteState = UploadQuoteState.Idle,
            ),
        )
        assertTrue(
            "Announce uploadError when it differs from quote tray failure message",
            AssetUploadLogic.shouldAnnounceUploadErrorLiveRegion(
                uploadError = "Could not save .glb: disk full",
                quoteState = UploadQuoteState.Failed("Network timeout"),
            ),
        )
        assertFalse(
            "Do not announce null or blank uploadError",
            AssetUploadLogic.shouldAnnounceUploadErrorLiveRegion(
                uploadError = "   ",
                quoteState = UploadQuoteState.Idle,
            ),
        )
    }
}
