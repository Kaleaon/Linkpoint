#include "linkpoint_vorbis.h"

#include <ogg/ogg.h>
#include <vorbis/codec.h>

#include <cmath>
#include <cstdint>
#include <cstring>
#include <iostream>
#include <limits>
#include <vector>

namespace {

constexpr double kPi = 3.14159265358979323846;

std::vector<int16_t> generate_sine_pcm(size_t samples, double freq_hz, double amplitude = 0.5) {
    std::vector<int16_t> pcm(samples);
    for (size_t i = 0; i < samples; ++i) {
        const double t = static_cast<double>(i) / static_cast<double>(linkpoint::vorbis::kSecondLifeSampleRateHz);
        const double v = std::sin(2.0 * kPi * freq_hz * t) * amplitude;
        const int32_t s = static_cast<int32_t>(std::lround(v * 32767.0));
        pcm[i] = static_cast<int16_t>(std::max(-32768, std::min(32767, s)));
    }
    return pcm;
}

struct DecodedOggCheck {
    int page_count = 0;
    int audio_page_count = 0;
    bool saw_bos = false;
    bool saw_eos = false;
    bool saw_id_header = false;
    bool saw_comment_header = false;
    bool saw_setup_header = false;
    int channels = 0;
    long sample_rate = 0;
    int64_t last_granule = -1;
    size_t decoded_samples = 0;
    double decoded_rms = 0.0;
};

bool verify_and_decode_ogg_vorbis(const std::vector<uint8_t>& ogg_bytes, DecodedOggCheck* out) {
    if (ogg_bytes.size() < 27 || std::memcmp(ogg_bytes.data(), "OggS", 4) != 0) {
        std::cerr << "FAIL: missing OggS magic header\n";
        return false;
    }

    ogg_sync_state oy{};
    ogg_stream_state os{};
    vorbis_info vi{};
    vorbis_comment vc{};
    vorbis_dsp_state vd{};
    vorbis_block vb{};

    ogg_sync_init(&oy);
    vorbis_info_init(&vi);
    vorbis_comment_init(&vc);

    bool os_init = false;
    bool vd_init = false;
    bool vb_init = false;
    int headers_parsed = 0;
    double sum_sq = 0.0;

    auto cleanup = [&]() {
        if (vb_init) vorbis_block_clear(&vb);
        if (vd_init) vorbis_dsp_clear(&vd);
        if (os_init) ogg_stream_clear(&os);
        vorbis_comment_clear(&vc);
        vorbis_info_clear(&vi);
        ogg_sync_clear(&oy);
    };

    char* buf = ogg_sync_buffer(&oy, static_cast<long>(ogg_bytes.size()));
    std::memcpy(buf, ogg_bytes.data(), ogg_bytes.size());
    ogg_sync_wrote(&oy, static_cast<long>(ogg_bytes.size()));

    ogg_page og{};
    while (true) {
        const int sync_res = ogg_sync_pageout(&oy, &og);
        if (sync_res == 0) {
            break;
        }
        if (sync_res < 0) {
            std::cerr << "FAIL: corrupt Ogg page or CRC mismatch\n";
            cleanup();
            return false;
        }

        out->page_count++;
        if (ogg_page_bos(&og) != 0) {
            out->saw_bos = true;
            if (!os_init) {
                ogg_stream_init(&os, ogg_page_serialno(&og));
                os_init = true;
            }
        }
        if (ogg_page_eos(&og) != 0) {
            out->saw_eos = true;
        }
        const int64_t granule = static_cast<int64_t>(ogg_page_granulepos(&og));
        if (granule > 0) {
            out->audio_page_count++;
            out->last_granule = granule;
        }

        if (!os_init) {
            std::cerr << "FAIL: Ogg page encountered before BOS\n";
            cleanup();
            return false;
        }
        if (ogg_stream_pagein(&os, &og) != 0) {
            std::cerr << "FAIL: ogg_stream_pagein failed\n";
            cleanup();
            return false;
        }

        ogg_packet op{};
        while (ogg_stream_packetout(&os, &op) == 1) {
            if (headers_parsed < 3) {
                if (op.bytes >= 7 && std::memcmp(op.packet + 1, "vorbis", 6) == 0) {
                    if (op.packet[0] == 1) out->saw_id_header = true;
                    if (op.packet[0] == 3) out->saw_comment_header = true;
                    if (op.packet[0] == 5) out->saw_setup_header = true;
                }
                if (vorbis_synthesis_headerin(&vi, &vc, &op) != 0) {
                    std::cerr << "FAIL: vorbis_synthesis_headerin failed on header #" << headers_parsed << "\n";
                    cleanup();
                    return false;
                }
                headers_parsed++;
                if (headers_parsed == 3) {
                    out->channels = vi.channels;
                    out->sample_rate = vi.rate;
                    if (vorbis_synthesis_init(&vd, &vi) != 0) {
                        std::cerr << "FAIL: vorbis_synthesis_init failed\n";
                        cleanup();
                        return false;
                    }
                    vd_init = true;
                    if (vorbis_block_init(&vd, &vb) != 0) {
                        std::cerr << "FAIL: vorbis_block_init failed\n";
                        cleanup();
                        return false;
                    }
                    vb_init = true;
                }
            } else {
                if (vorbis_synthesis(&vb, &op) == 0) {
                    vorbis_synthesis_blockin(&vd, &vb);
                }
                float** pcm_out = nullptr;
                int samples = 0;
                while ((samples = vorbis_synthesis_pcmout(&vd, &pcm_out)) > 0) {
                    for (int i = 0; i < samples; ++i) {
                        const double s = pcm_out[0][i];
                        sum_sq += s * s;
                    }
                    out->decoded_samples += static_cast<size_t>(samples);
                    vorbis_synthesis_read(&vd, samples);
                }
            }
        }
    }

    if (out->decoded_samples > 0) {
        out->decoded_rms = std::sqrt(sum_sq / static_cast<double>(out->decoded_samples));
    }

    cleanup();
    return headers_parsed == 3;
}

bool test_sine_wave_roundtrip() {
    const size_t sample_count = 44100;  // 1.0 second
    const auto pcm = generate_sine_pcm(sample_count, 440.0, 0.5);
    std::vector<uint8_t> ogg;
    const auto st = linkpoint::vorbis::encode_pcm16_mono_to_ogg_vorbis(
        pcm.data(), pcm.size(), linkpoint::vorbis::kSecondLifeSampleRateHz,
        linkpoint::vorbis::kDefaultVorbisQuality, &ogg);
    if (st != linkpoint::vorbis::Status::kOk) {
        std::cerr << "FAIL: test_sine_wave_roundtrip encode status=" << static_cast<int>(st) << "\n";
        return false;
    }

    DecodedOggCheck check;
    if (!verify_and_decode_ogg_vorbis(ogg, &check)) {
        return false;
    }
    if (!check.saw_bos || !check.saw_eos ||
        !check.saw_id_header || !check.saw_comment_header || !check.saw_setup_header) {
        std::cerr << "FAIL: missing Ogg/Vorbis headers or BOS/EOS flags\n";
        return false;
    }
    if (check.channels != 1 || check.sample_rate != 44100) {
        std::cerr << "FAIL: unexpected format channels=" << check.channels
                  << " rate=" << check.sample_rate << "\n";
        return false;
    }
    if (check.audio_page_count <= 0) {
        std::cerr << "FAIL: zero audio pages emitted\n";
        return false;
    }
    if (check.last_granule != static_cast<int64_t>(sample_count)) {
        std::cerr << "FAIL: granule mismatch got=" << check.last_granule
                  << " expected=" << sample_count << "\n";
        return false;
    }
    if (check.decoded_samples != sample_count) {
        std::cerr << "FAIL: decoded sample count mismatch got=" << check.decoded_samples
                  << " expected=" << sample_count << "\n";
        return false;
    }
    if (check.decoded_rms < 0.25) {
        std::cerr << "FAIL: decoded sine wave RMS too low: " << check.decoded_rms << "\n";
        return false;
    }
    return true;
}

bool test_short_and_max_duration_clips() {
    // 0.1s short clip
    {
        const size_t n = 4410;
        const auto pcm = generate_sine_pcm(n, 880.0, 0.4);
        std::vector<uint8_t> ogg;
        const auto st = linkpoint::vorbis::encode_pcm16_mono_to_ogg_vorbis(
            pcm.data(), pcm.size(), 44100, 0.4f, &ogg);
        if (st != linkpoint::vorbis::Status::kOk) {
            std::cerr << "FAIL: short clip encode failed\n";
            return false;
        }
        DecodedOggCheck check;
        if (!verify_and_decode_ogg_vorbis(ogg, &check) || check.decoded_samples != n) {
            std::cerr << "FAIL: short clip decode verification failed\n";
            return false;
        }
    }

    // 30.0s exact Second Life maximum duration clip
    {
        const size_t n = 44100u * 30u;
        const auto pcm = generate_sine_pcm(n, 330.0, 0.3);
        std::vector<uint8_t> ogg;
        const auto st = linkpoint::vorbis::encode_pcm16_mono_to_ogg_vorbis(
            pcm.data(), pcm.size(), 44100, 0.4f, &ogg);
        if (st != linkpoint::vorbis::Status::kOk) {
            std::cerr << "FAIL: 30s max duration encode failed\n";
            return false;
        }
        DecodedOggCheck check;
        if (!verify_and_decode_ogg_vorbis(ogg, &check) || check.last_granule != static_cast<int64_t>(n)) {
            std::cerr << "FAIL: 30s max duration decode verification failed\n";
            return false;
        }
    }
    return true;
}

bool test_error_handling() {
    std::vector<uint8_t> ogg;
    const std::vector<int16_t> small_pcm(1024, 0);

    if (linkpoint::vorbis::encode_pcm16_mono_to_ogg_vorbis(nullptr, 1024, 44100, 0.4f, &ogg) !=
        linkpoint::vorbis::Status::kInvalidInput) {
        std::cerr << "FAIL: expected kInvalidInput for null PCM\n";
        return false;
    }
    if (linkpoint::vorbis::encode_pcm16_mono_to_ogg_vorbis(small_pcm.data(), 0, 44100, 0.4f, &ogg) !=
        linkpoint::vorbis::Status::kInvalidInput) {
        std::cerr << "FAIL: expected kInvalidInput for empty PCM\n";
        return false;
    }
    if (linkpoint::vorbis::encode_pcm16_mono_to_ogg_vorbis(small_pcm.data(), small_pcm.size(), 48000, 0.4f, &ogg) !=
        linkpoint::vorbis::Status::kInvalidInput) {
        std::cerr << "FAIL: expected kInvalidInput for non-44100Hz sample rate\n";
        return false;
    }
    if (linkpoint::vorbis::encode_pcm16_mono_to_ogg_vorbis(
            small_pcm.data(), small_pcm.size(), 44100, std::numeric_limits<float>::quiet_NaN(), &ogg) !=
        linkpoint::vorbis::Status::kInvalidInput) {
        std::cerr << "FAIL: expected kInvalidInput for NaN quality\n";
        return false;
    }
    if (linkpoint::vorbis::encode_pcm16_mono_to_ogg_vorbis(
            small_pcm.data(), linkpoint::vorbis::kMaxSecondLifeSamples + 1, 44100, 0.4f, &ogg) !=
        linkpoint::vorbis::Status::kDurationTooLong) {
        std::cerr << "FAIL: expected kDurationTooLong for >30.05s PCM\n";
        return false;
    }
    if (linkpoint::vorbis::encode_pcm16_mono_to_ogg_vorbis(
            small_pcm.data(), small_pcm.size(), 44100, 0.4f, nullptr) !=
        linkpoint::vorbis::Status::kInvalidInput) {
        std::cerr << "FAIL: expected kInvalidInput for null output pointer\n";
        return false;
    }
    return true;
}

}  // namespace

int main() {
    if (!test_sine_wave_roundtrip()) return 1;
    if (!test_short_and_max_duration_clips()) return 1;
    if (!test_error_handling()) return 1;
    std::cout << "linkpoint_vorbis_test: ALL PASSED\n";
    return 0;
}
