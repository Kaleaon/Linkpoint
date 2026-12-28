#ifndef LINKPOINT_VORBIS_H_
#define LINKPOINT_VORBIS_H_

#include <cstddef>
#include <cstdint>
#include <vector>

namespace linkpoint::vorbis {

enum class Status : int32_t {
    kOk = 0,
    kInvalidInput = 1,
    kDurationTooLong = 2,
    kInitError = 3,
    kEncodeError = 4,
};

constexpr int32_t kSecondLifeSampleRateHz = 44100;
// Matches WavPcmParser's 30.05s tolerance at 44.1 kHz mono.
constexpr size_t kMaxSecondLifeSamples = 44100u * 30u + 2205u;
constexpr float kDefaultVorbisQuality = 0.4f;

/**
 * Encode normalized 44.1 kHz mono signed 16-bit PCM samples into a complete
 * RFC 3533 Ogg Vorbis (`OggS`) byte stream using vendored libogg and libvorbisenc.
 */
Status encode_pcm16_mono_to_ogg_vorbis(
    const int16_t* pcm_samples,
    size_t sample_count,
    int32_t sample_rate_hz,
    float quality,
    std::vector<uint8_t>* out_ogg);

}  // namespace linkpoint::vorbis

#endif  // LINKPOINT_VORBIS_H_
