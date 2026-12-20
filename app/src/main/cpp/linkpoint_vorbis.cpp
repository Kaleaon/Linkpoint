#include "linkpoint_vorbis.h"

#include <ogg/ogg.h>
#include <vorbis/codec.h>
#include <vorbis/vorbisenc.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>

namespace linkpoint::vorbis {

namespace {

constexpr int kChannels = 1;
constexpr size_t kChunkSamples = 4096;
constexpr int kOggSerial = 0x4C505642;  // "LPVB"

struct VorbisEncodeSession {
    ogg_stream_state os{};
    vorbis_info vi{};
    vorbis_comment vc{};
    vorbis_dsp_state vd{};
    vorbis_block vb{};

    bool os_initialized = false;
    bool vi_initialized = false;
    bool vc_initialized = false;
    bool vd_initialized = false;
    bool vb_initialized = false;

    ~VorbisEncodeSession() {
        if (os_initialized) ogg_stream_clear(&os);
        if (vb_initialized) vorbis_block_clear(&vb);
        if (vd_initialized) vorbis_dsp_clear(&vd);
        if (vc_initialized) vorbis_comment_clear(&vc);
        if (vi_initialized) vorbis_info_clear(&vi);
    }
};

void append_page(const ogg_page& og, std::vector<uint8_t>* out) {
    if (og.header != nullptr && og.header_len > 0) {
        const auto* h = reinterpret_cast<const uint8_t*>(og.header);
        out->insert(out->end(), h, h + og.header_len);
    }
    if (og.body != nullptr && og.body_len > 0) {
        const auto* b = reinterpret_cast<const uint8_t*>(og.body);
        out->insert(out->end(), b, b + og.body_len);
    }
}

}  // namespace

Status encode_pcm16_mono_to_ogg_vorbis(
    const int16_t* pcm_samples,
    size_t sample_count,
    int32_t sample_rate_hz,
    float quality,
    std::vector<uint8_t>* out_ogg) {
    if (out_ogg == nullptr) {
        return Status::kInvalidInput;
    }
    out_ogg->clear();

    if (pcm_samples == nullptr || sample_count == 0) {
        return Status::kInvalidInput;
    }
    if (sample_rate_hz != kSecondLifeSampleRateHz) {
        return Status::kInvalidInput;
    }
    if (sample_count > kMaxSecondLifeSamples) {
        return Status::kDurationTooLong;
    }
    if (!std::isfinite(quality)) {
        return Status::kInvalidInput;
    }

    const float clamped_quality = std::clamp(quality, -0.1f, 1.0f);

    VorbisEncodeSession session;
    vorbis_info_init(&session.vi);
    session.vi_initialized = true;

    if (vorbis_encode_init_vbr(&session.vi, kChannels, sample_rate_hz, clamped_quality) != 0) {
        return Status::kInitError;
    }

    vorbis_comment_init(&session.vc);
    session.vc_initialized = true;
    vorbis_comment_add_tag(&session.vc, "ENCODER", "Linkpoint");

    if (vorbis_analysis_init(&session.vd, &session.vi) != 0) {
        return Status::kInitError;
    }
    session.vd_initialized = true;

    if (vorbis_block_init(&session.vd, &session.vb) != 0) {
        return Status::kInitError;
    }
    session.vb_initialized = true;

    if (ogg_stream_init(&session.os, kOggSerial) != 0) {
        return Status::kInitError;
    }
    session.os_initialized = true;

    // Emit the three mandatory Vorbis headers: identification, comment, setup.
    ogg_packet header{};
    ogg_packet header_comm{};
    ogg_packet header_code{};
    if (vorbis_analysis_headerout(&session.vd, &session.vc, &header, &header_comm, &header_code) != 0) {
        return Status::kInitError;
    }

    ogg_stream_packetin(&session.os, &header);
    ogg_stream_packetin(&session.os, &header_comm);
    ogg_stream_packetin(&session.os, &header_code);

    // Reserve a reasonable initial capacity (~16 KB/sec for mono Vorbis + header overhead).
    out_ogg->reserve(4096u + (sample_count / 3u));

    ogg_page og{};
    while (ogg_stream_flush(&session.os, &og) != 0) {
        append_page(og, out_ogg);
    }

    // Feed PCM in bounded chunks, then signal EOS and drain all Vorbis blocks/pages.
    size_t offset = 0;
    bool eos_written = false;
    bool stream_eos = false;

    while (!stream_eos) {
        if (!eos_written) {
            if (offset < sample_count) {
                const size_t chunk = std::min(kChunkSamples, sample_count - offset);
                float** buffer = vorbis_analysis_buffer(&session.vd, static_cast<int>(chunk));
                if (buffer == nullptr || buffer[0] == nullptr) {
                    return Status::kEncodeError;
                }
                float* mono = buffer[0];
                for (size_t i = 0; i < chunk; ++i) {
                    mono[i] = static_cast<float>(pcm_samples[offset + i]) / 32768.0f;
                }
                if (vorbis_analysis_wrote(&session.vd, static_cast<int>(chunk)) != 0) {
                    return Status::kEncodeError;
                }
                offset += chunk;
            } else {
                if (vorbis_analysis_wrote(&session.vd, 0) != 0) {
                    return Status::kEncodeError;
                }
                eos_written = true;
            }
        }

        int block_res = 0;
        while ((block_res = vorbis_analysis_blockout(&session.vd, &session.vb)) == 1) {
            if (vorbis_analysis(&session.vb, nullptr) != 0) {
                return Status::kEncodeError;
            }
            if (vorbis_bitrate_addblock(&session.vb) != 0) {
                return Status::kEncodeError;
            }

            ogg_packet op{};
            int flush_res = 0;
            while ((flush_res = vorbis_bitrate_flushpacket(&session.vd, &op)) == 1) {
                ogg_stream_packetin(&session.os, &op);
                while (!stream_eos) {
                    const int page_res = ogg_stream_pageout(&session.os, &og);
                    if (page_res == 0) {
                        break;
                    }
                    append_page(og, out_ogg);
                    if (ogg_page_eos(&og) != 0) {
                        stream_eos = true;
                    }
                }
            }
            if (flush_res < 0) {
                return Status::kEncodeError;
            }
        }
        if (block_res < 0) {
            return Status::kEncodeError;
        }
    }

    // Flush any trailing bytes if not already flushed.
    while (ogg_stream_flush(&session.os, &og) != 0) {
        append_page(og, out_ogg);
    }

    if (out_ogg->size() < 4 || std::memcmp(out_ogg->data(), "OggS", 4) != 0) {
        out_ogg->clear();
        return Status::kEncodeError;
    }

    return Status::kOk;
}

}  // namespace linkpoint::vorbis
