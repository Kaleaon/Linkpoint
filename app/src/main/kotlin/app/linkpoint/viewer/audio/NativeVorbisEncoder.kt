package app.linkpoint.viewer.audio

import app.linkpoint.core.audio.AudioUploadTranscoder
import app.linkpoint.core.audio.TranscodedAudioResult
import app.linkpoint.core.audio.WavPcmParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * JNI bridge to `liblinkpoint_vorbis.so` providing bundled native `libogg` + `libvorbisenc`
 * Ogg Vorbis encoding for normalized 44.1 kHz mono 16-bit PCM audio.
 *
 * Gracefully reports unavailable on host JVM unit test runs where native Android `.so`
 * libraries are not loaded, returning explicit [EncodeResult.Error] statuses without throwing
 * [UnsatisfiedLinkError].
 */
object NativeVorbisEncoder {

    const val SECOND_LIFE_SAMPLE_RATE_HZ: Int = WavPcmParser.SL_SAMPLE_RATE_HZ

    // Matches WavPcmParser's 30.05-second tolerance at 44.1 kHz mono.
    const val MAX_SECOND_LIFE_SAMPLES: Int = SECOND_LIFE_SAMPLE_RATE_HZ * 30 + 2205
    const val DEFAULT_QUALITY: Float = 0.4f

    private const val STATUS_OK = 0
    private const val STATUS_INVALID_INPUT = 1
    private const val STATUS_DURATION_TOO_LONG = 2
    private const val STATUS_INIT_ERROR = 3
    private const val STATUS_ENCODE_ERROR = 4

    enum class Status {
        OK,
        UNAVAILABLE,
        INVALID_INPUT,
        DURATION_TOO_LONG,
        INIT_ERROR,
        ENCODE_ERROR,
    }

    sealed class EncodeResult {
        data class Success(val oggVorbisBytes: ByteArray) : EncodeResult() {
            override fun equals(other: Any?): Boolean = this === other || (other is Success && oggVorbisBytes.contentEquals(other.oggVorbisBytes))

            override fun hashCode(): Int = oggVorbisBytes.contentHashCode()
        }

        data class Error(val status: Status, val message: String) : EncodeResult()
    }

    private val libraryLoaded: Boolean = runCatching {
        System.loadLibrary("linkpoint_vorbis")
        true
    }.getOrDefault(false)

    val isAvailable: Boolean
        get() = libraryLoaded && runCatching { nativeIsAvailable() }.getOrDefault(false)

    /**
     * Encode normalized 44.1 kHz mono 16-bit PCM samples into a complete RFC 3533 Ogg Vorbis
     * (`OggS`) byte stream. Enforces Second Life's 44.1 kHz mono and 30-second bounds before
     * crossing JNI.
     */
    fun encodePcm16Mono(
        pcm16Mono: ShortArray,
        sampleRateHz: Int = SECOND_LIFE_SAMPLE_RATE_HZ,
        quality: Float = DEFAULT_QUALITY,
    ): EncodeResult {
        if (pcm16Mono.isEmpty()) {
            return EncodeResult.Error(
                status = Status.INVALID_INPUT,
                message = "PCM audio buffer is empty.",
            )
        }
        if (sampleRateHz != SECOND_LIFE_SAMPLE_RATE_HZ) {
            return EncodeResult.Error(
                status = Status.INVALID_INPUT,
                message = "Unsupported PCM sample rate $sampleRateHz Hz (expected $SECOND_LIFE_SAMPLE_RATE_HZ Hz).",
            )
        }
        if (pcm16Mono.size > MAX_SECOND_LIFE_SAMPLES) {
            return EncodeResult.Error(
                status = Status.DURATION_TOO_LONG,
                message = "Audio clip exceeds Second Life's 30-second sound upload limit.",
            )
        }
        if (!quality.isFinite()) {
            return EncodeResult.Error(
                status = Status.INVALID_INPUT,
                message = "Vorbis quality must be finite.",
            )
        }
        if (!libraryLoaded) {
            return EncodeResult.Error(
                status = Status.UNAVAILABLE,
                message = "Native Ogg Vorbis encoder library (liblinkpoint_vorbis.so) is not loaded.",
            )
        }

        val statusOut = IntArray(1) { STATUS_ENCODE_ERROR }
        val encoded = runCatching {
            nativeEncodePcm16Mono(
                pcm16Mono = pcm16Mono,
                sampleRateHz = sampleRateHz,
                quality = quality.coerceIn(-0.1f, 1.0f),
                outStatus = statusOut,
            )
        }.getOrElse { err ->
            return EncodeResult.Error(
                status = Status.UNAVAILABLE,
                message = "Native Ogg Vorbis encoder invocation failed: ${err.message ?: err.javaClass.simpleName}",
            )
        }

        return when (val code = statusOut[0]) {
            STATUS_OK -> {
                if (encoded == null || !WavPcmParser.isOggContainer(encoded)) {
                    EncodeResult.Error(
                        status = Status.ENCODE_ERROR,
                        message = "Native Ogg Vorbis encoder produced an invalid or empty Ogg stream.",
                    )
                } else {
                    EncodeResult.Success(encoded)
                }
            }

            STATUS_INVALID_INPUT -> EncodeResult.Error(
                status = Status.INVALID_INPUT,
                message = "Native Ogg Vorbis encoder rejected invalid PCM input.",
            )

            STATUS_DURATION_TOO_LONG -> EncodeResult.Error(
                status = Status.DURATION_TOO_LONG,
                message = "Audio clip exceeds Second Life's 30-second sound upload limit.",
            )

            STATUS_INIT_ERROR -> EncodeResult.Error(
                status = Status.INIT_ERROR,
                message = "Native Ogg Vorbis encoder failed to initialize libvorbisenc.",
            )

            else -> EncodeResult.Error(
                status = Status.ENCODE_ERROR,
                message = "Native Ogg Vorbis encoding failed (status=$code).",
            )
        }
    }

    @JvmStatic
    private external fun nativeIsAvailable(): Boolean

    @JvmStatic
    private external fun nativeEncodePcm16Mono(
        pcm16Mono: ShortArray,
        sampleRateHz: Int,
        quality: Float,
        outStatus: IntArray,
    ): ByteArray?
}

/**
 * Android `:app` implementation of [AudioUploadTranscoder].
 *
 * Parses and normalizes RIFF WAVE (`.wav`) PCM inputs to 44.1 kHz mono 16-bit PCM via
 * [WavPcmParser] (enforcing Second Life's 30-second sound limit) and encodes them into an
 * RFC 3533 Ogg Vorbis (`OggS`) stream via the bundled native `libogg` + `libvorbisenc` JNI
 * encoder ([NativeVorbisEncoder]). Existing Ogg Vorbis (`.ogg`) files are passed through directly.
 */
class AndroidVorbisAudioTranscoder internal constructor(
    private val encodePcm: (ShortArray, Int) -> NativeVorbisEncoder.EncodeResult,
) : AudioUploadTranscoder {

    constructor() : this(
        encodePcm = { pcm, sampleRateHz ->
            NativeVorbisEncoder.encodePcm16Mono(
                pcm16Mono = pcm,
                sampleRateHz = sampleRateHz,
                quality = NativeVorbisEncoder.DEFAULT_QUALITY,
            )
        },
    )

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
        val oggBytes = when (val result = encodePcm(wav.pcm16Mono44100, WavPcmParser.SL_SAMPLE_RATE_HZ)) {
            is NativeVorbisEncoder.EncodeResult.Success -> result.oggVorbisBytes
            is NativeVorbisEncoder.EncodeResult.Error -> error(result.message)
        }
        TranscodedAudioResult(
            oggVorbisBytes = oggBytes,
            durationSec = wav.durationSec,
            sampleRateHz = WavPcmParser.SL_SAMPLE_RATE_HZ,
            channels = 1,
            wasAlreadyOgg = false,
        )
    }
}
