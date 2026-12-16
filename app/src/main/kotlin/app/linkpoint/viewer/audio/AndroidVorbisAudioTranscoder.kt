package app.linkpoint.viewer.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import app.linkpoint.core.audio.AudioUploadTranscoder
import app.linkpoint.core.audio.TranscodedAudioResult
import app.linkpoint.core.audio.WavPcmParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Android `:app` implementation of [AudioUploadTranscoder].
 *
 * Parses and normalizes RIFF WAVE (`.wav`) PCM inputs to 44.1 kHz mono 16-bit PCM via
 * [WavPcmParser] (enforcing Second Life's 30-second sound limit), encodes audio packets with
 * Android [MediaCodec] (`audio/vorbis`), and frames the Vorbis headers and packets into an
 * RFC 3533 Ogg container (`OggS`). Existing Ogg Vorbis (`.ogg`) files are passed through directly.
 */
class AndroidVorbisAudioTranscoder : AudioUploadTranscoder {

    override suspend fun transcodeToVorbis(
        rawBytes: ByteArray,
        fileName: String,
    ): TranscodedAudioResult = withContext(Dispatchers.Default) {
        if (WavPcmParser.isOggContainer(rawBytes)) {
            return@withContext TranscodedAudioResult(
                oggVorbisBytes = rawBytes,
                durationSec = 0f,
                sampleRateHz = WavPcmParser.SL_SAMPLE_RATE_HZ,
                channels = 1,
                wasAlreadyOgg = true,
            )
        }

        val wav = WavPcmParser.parseAndNormalizeForSecondLife(rawBytes)
        val oggBytes = encodePcmToOggVorbis(wav.pcm16Mono44100, WavPcmParser.SL_SAMPLE_RATE_HZ)
        TranscodedAudioResult(
            oggVorbisBytes = oggBytes,
            durationSec = wav.durationSec,
            sampleRateHz = WavPcmParser.SL_SAMPLE_RATE_HZ,
            channels = 1,
            wasAlreadyOgg = false,
        )
    }

    private fun encodePcmToOggVorbis(pcm16Mono: ShortArray, sampleRateHz: Int): ByteArray {
        val encoderName = findVorbisEncoderName()
            ?: error("This Android device does not provide a MediaCodec Vorbis encoder (audio/vorbis). Upload a pre-encoded .ogg file instead.")

        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_VORBIS,
            sampleRateHz,
            1,
        ).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, VORBIS_BITRATE_BPS)
            setInteger(MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, PCM_CHUNK_SAMPLES * 2)
        }

        val codec = MediaCodec.createByCodecName(encoderName)
        val audioPackets = ArrayList<Pair<ByteArray, Long>>()
        var idHeader: ByteArray? = null
        var setupHeader: ByteArray? = null
        val csdPackets = ArrayList<ByteArray>()

        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputSampleIndex = 0
            var inputDone = false
            var outputDone = false
            val totalSamples = pcm16Mono.size
            val pcmByteScratch = ByteArray(PCM_CHUNK_SAMPLES * 2)

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val remaining = totalSamples - inputSampleIndex
                            if (remaining <= 0) {
                                val ptsUs = (inputSampleIndex.toLong() * 1_000_000L) / sampleRateHz
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    ptsUs,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                val maxSamplesInBuf = (inBuf.capacity() / 2).coerceAtMost(PCM_CHUNK_SAMPLES)
                                val count = remaining.coerceAtMost(maxSamplesInBuf)
                                val byteCount = count * 2
                                for (i in 0 until count) {
                                    val s = pcm16Mono[inputSampleIndex + i].toInt()
                                    pcmByteScratch[i * 2] = (s and 0xFF).toByte()
                                    pcmByteScratch[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
                                }
                                inBuf.put(pcmByteScratch, 0, byteCount)
                                val ptsUs = (inputSampleIndex.toLong() * 1_000_000L) / sampleRateHz
                                inputSampleIndex += count
                                val isLast = inputSampleIndex >= totalSamples
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    byteCount,
                                    ptsUs,
                                    if (isLast) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
                                )
                                if (isLast) inputDone = true
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        outFmt.getByteBuffer("csd-0")?.let { idHeader = copyRemaining(it) }
                        outFmt.getByteBuffer("csd-1")?.let { setupHeader = copyRemaining(it) }
                    }

                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val packet = ByteArray(info.size)
                            outBuf.get(packet)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                                csdPackets += packet
                            } else {
                                val granule = ((info.presentationTimeUs * sampleRateHz) / 1_000_000L)
                                    .coerceIn(0L, totalSamples.toLong())
                                audioPackets += packet to granule
                            }
                        }
                        val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outIdx, false)
                        if (eos) outputDone = true
                    }
                }
            }
        } finally {
            val _ = runCatching { codec.stop() }
            val _ = runCatching { codec.release() }
        }

        // Resolve Vorbis header packets: [1] identification, [3] comment, [5] setup.
        val resolvedId = idHeader
            ?: csdPackets.firstOrNull { it.size >= 7 && it[0] == 1.toByte() }
            ?: buildMinimalVorbisIdentificationHeader(sampleRateHz)
        val resolvedComment = csdPackets.firstOrNull { it.size >= 7 && it[0] == 3.toByte() }
            ?: buildMinimalVorbisCommentHeader()
        val resolvedSetup = setupHeader
            ?: csdPackets.firstOrNull { it.size >= 7 && it[0] == 5.toByte() }
            ?: error("MediaCodec Vorbis encoder did not emit a Vorbis setup header")

        require(audioPackets.isNotEmpty()) { "MediaCodec Vorbis encoder produced zero audio packets" }

        return muxOggVorbis(
            idHeader = resolvedId,
            commentHeader = resolvedComment,
            setupHeader = resolvedSetup,
            audioPackets = audioPackets,
            totalSamples = pcm16Mono.size.toLong(),
        )
    }

    private fun findVorbisEncoderName(): String? {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        for (info: MediaCodecInfo in list.codecInfos) {
            if (!info.isEncoder) continue
            if (info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_AUDIO_VORBIS, ignoreCase = true) }) {
                return info.name
            }
        }
        return null
    }

    private fun copyRemaining(buf: ByteBuffer): ByteArray {
        val dup = buf.duplicate()
        val bytes = ByteArray(dup.remaining())
        dup.get(bytes)
        return bytes
    }

    private fun buildMinimalVorbisIdentificationHeader(sampleRateHz: Int): ByteArray {
        val bb = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(1) // packet type: identification
        bb.put("vorbis".toByteArray(Charsets.US_ASCII))
        bb.putInt(0) // vorbis_version
        bb.put(1) // audio_channels (mono)
        bb.putInt(sampleRateHz)
        bb.putInt(0) // bitrate_maximum
        bb.putInt(VORBIS_BITRATE_BPS) // bitrate_nominal
        bb.putInt(0) // bitrate_minimum
        bb.put(((11 shl 4) or 8).toByte()) // blocksize_0 = 256 (2^8), blocksize_1 = 2048 (2^11)
        bb.put(1) // framing_flag
        return bb.array()
    }

    private fun buildMinimalVorbisCommentHeader(): ByteArray {
        val vendor = "Linkpoint".toByteArray(Charsets.UTF_8)
        val bb = ByteBuffer.allocate(7 + 4 + vendor.size + 4 + 1).order(ByteOrder.LITTLE_ENDIAN)
        bb.put(3) // packet type: comment
        bb.put("vorbis".toByteArray(Charsets.US_ASCII))
        bb.putInt(vendor.size)
        bb.put(vendor)
        bb.putInt(0) // user_comment_list_length
        bb.put(1) // framing_bit
        return bb.array()
    }

    private fun muxOggVorbis(
        idHeader: ByteArray,
        commentHeader: ByteArray,
        setupHeader: ByteArray,
        audioPackets: List<Pair<ByteArray, Long>>,
        totalSamples: Long,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val serial = 0x4C505642 // "LPVB"
        var seq = 0

        // Page 0: BOS with identification header
        writeOggPage(out, headerType = 0x02, granulePos = 0L, serial = serial, sequence = seq++, packets = listOf(idHeader))
        // Page 1: Comment + setup headers
        writeOggPage(out, headerType = 0x00, granulePos = 0L, serial = serial, sequence = seq++, packets = listOf(commentHeader, setupHeader))

        // Audio pages (one packet per page keeps lacing simple and within 255-segment Ogg page limits)
        for (i in audioPackets.indices) {
            val (pkt, granule) = audioPackets[i]
            val isLast = i == audioPackets.lastIndex
            val effectiveGranule = if (isLast) maxOf(granule, totalSamples) else granule
            writeOggPage(
                out = out,
                headerType = if (isLast) 0x04 else 0x00,
                granulePos = effectiveGranule,
                serial = serial,
                sequence = seq++,
                packets = listOf(pkt),
            )
        }
        return out.toByteArray()
    }

    private fun writeOggPage(
        out: ByteArrayOutputStream,
        headerType: Int,
        granulePos: Long,
        serial: Int,
        sequence: Int,
        packets: List<ByteArray>,
    ) {
        val segments = ArrayList<Byte>()
        var payloadSize = 0
        for (pkt in packets) {
            var remaining = pkt.size
            while (remaining >= 255) {
                segments += 255.toByte()
                remaining -= 255
            }
            segments += remaining.toByte()
            payloadSize += pkt.size
        }

        val page = ByteArray(27 + segments.size + payloadSize)
        val bb = ByteBuffer.wrap(page).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("OggS".toByteArray(Charsets.US_ASCII))
        bb.put(0) // stream_structure_version
        bb.put(headerType.toByte())
        bb.putLong(granulePos)
        bb.putInt(serial)
        bb.putInt(sequence)
        bb.putInt(0) // CRC placeholder
        bb.put(segments.size.toByte())
        for (s in segments) bb.put(s)
        for (pkt in packets) bb.put(pkt)

        val crc = oggCrc32(page)
        bb.putInt(22, crc)
        out.write(page)
    }

    private fun oggCrc32(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = (crc shl 8) xor OGG_CRC_TABLE[((crc ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
        }
        return crc
    }

    private companion object {
        const val VORBIS_BITRATE_BPS = 96_000
        const val PCM_CHUNK_SAMPLES = 4096
        const val TIMEOUT_US = 10_000L

        val OGG_CRC_TABLE = IntArray(256) { i ->
            var r = i shl 24
            repeat(8) {
                r = if ((r and 0x80000000.toInt()) != 0) (r shl 1) xor 0x04C11DB7 else r shl 1
            }
            r
        }
    }
}
