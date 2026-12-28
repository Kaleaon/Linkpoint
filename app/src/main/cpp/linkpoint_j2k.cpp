#include "linkpoint_j2k.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <limits>
#include <memory>

#include "openjpeg.h"

namespace linkpoint::j2k {
namespace {

constexpr int32_t kMaxComponents = 4;
constexpr int32_t kMaxPrecision = 16;
constexpr uint64_t kMaxTiles = 4096;

uint16_t read_be16(const uint8_t* p) {
    return static_cast<uint16_t>((static_cast<uint16_t>(p[0]) << 8) | p[1]);
}

uint32_t read_be32(const uint8_t* p) {
    return (static_cast<uint32_t>(p[0]) << 24) |
           (static_cast<uint32_t>(p[1]) << 16) |
           (static_cast<uint32_t>(p[2]) << 8) |
           static_cast<uint32_t>(p[3]);
}

uint64_t read_be64(const uint8_t* p) {
    return (static_cast<uint64_t>(read_be32(p)) << 32) |
           static_cast<uint64_t>(read_be32(p + 4));
}

/**
 * Locate the raw J2K codestream slice inside either a raw codestream (starting with SOC 0xFF4F)
 * or a JP2 container (extracting the `jp2c` box). Matches J2kDecoder.kt's locateCodestream().
 */
bool locate_codestream(
    const uint8_t* data,
    size_t size,
    const uint8_t** out_start,
    size_t* out_size) {
    if (data == nullptr || size < 4) {
        return false;
    }
    if (read_be16(data) == 0xFF4F) {
        *out_start = data;
        *out_size = size;
        return true;
    }
    size_t pos = 0;
    while (pos + 8 <= size) {
        const uint64_t remaining = static_cast<uint64_t>(size - pos);
        uint64_t box_len = read_be32(data + pos);
        const uint32_t box_type = read_be32(data + pos + 4);
        size_t header_len = 8;
        if (box_len == 1) {
            if (pos + 16 > size) {
                return false;
            }
            box_len = read_be64(data + pos + 8);
            header_len = 16;
        } else if (box_len == 0) {
            box_len = remaining;
        }
        if (box_len < header_len || box_len > remaining) {
            return false;
        }
        // 'jp2c' = 0x6A703263
        if (box_type == 0x6A703263u) {
            const size_t cs_len = static_cast<size_t>(box_len - header_len);
            if (cs_len < 4 || read_be16(data + pos + header_len) != 0xFF4F) {
                return false;
            }
            *out_start = data + pos + header_len;
            *out_size = cs_len;
            return true;
        }
        pos += static_cast<size_t>(box_len);
    }
    return false;
}

/**
 * Peek the main-header COD marker (0xFF52) to find the number of DWT decomposition levels,
 * so `cp_reduce` can be clamped safely without failing on streams with fewer levels.
 * Returns -1 if not found.
 */
int32_t peek_cod_decomp_levels(const uint8_t* data, size_t size) {
    if (size < 4 || read_be16(data) != 0xFF4F) {
        return -1;
    }
    size_t pos = 2;
    while (pos + 2 <= size) {
        const uint16_t marker = read_be16(data + pos);
        pos += 2;
        if (marker == 0xFF90 || marker == 0xFFD9) {
            // SOT or EOC reached.
            break;
        }
        if (pos + 2 > size) {
            break;
        }
        const uint16_t seg_len = read_be16(data + pos);
        if (seg_len < 2 || pos + seg_len > size) {
            break;
        }
        if (marker == 0xFF52 && seg_len >= 12) {
            // COD segment layout after marker:
            // [0..1] Lcod, [2] Scod, [3] SGcod prog, [4..5] layers, [6] MCT, [7] numDecompLevels
            return static_cast<int32_t>(data[pos + 7]);
        }
        pos += seg_len;
    }
    return -1;
}

/**
 * Validate the main-header SIZ marker (0xFF51) BEFORE calling opj_read_header(),
 * so hostile headers cannot trigger large tile/component allocations inside OpenJPEG.
 * Mirrors J2kDecoder.kt's parseSiz() limits using overflow-safe 64-bit arithmetic.
 */
Status validate_siz_header(const uint8_t* data, size_t size, uint64_t pixel_limit) {
    if (data == nullptr || size < 4 || read_be16(data) != 0xFF4F) {
        return Status::kInvalidInput;
    }
    size_t pos = 2;
    while (pos + 2 <= size) {
        const uint16_t marker = read_be16(data + pos);
        pos += 2;
        if (marker == 0xFF90 || marker == 0xFFD9) {
            // SOT or EOC reached before SIZ.
            break;
        }
        if (marker == 0xFF01 || (marker >= 0xFF30 && marker <= 0xFF3F)) {
            continue;
        }
        if (pos + 2 > size) {
            return Status::kInvalidInput;
        }
        const uint16_t seg_len = read_be16(data + pos);
        if (seg_len < 2 || seg_len > size - pos) {
            return Status::kInvalidInput;
        }
        if (marker == 0xFF51) {
            // SIZ segment layout after marker:
            // [0..1] Lsiz, [2..3] Rsiz, [4..7] Xsiz, [8..11] Ysiz,
            // [12..15] XOsiz, [16..19] YOsiz, [20..23] XTsiz, [24..27] YTsiz,
            // [28..31] XTOsiz, [32..35] YTOsiz, [36..37] Csiz, [38..] components (3 bytes each)
            if (seg_len < 38) {
                return Status::kInvalidInput;
            }
            const uint16_t csiz = read_be16(data + pos + 36);
            if (csiz == 0 || csiz > static_cast<uint16_t>(kMaxComponents)) {
                return Status::kUnsupported;
            }
            if (seg_len < 38u + static_cast<uint32_t>(csiz) * 3u) {
                return Status::kInvalidInput;
            }
            for (uint16_t i = 0; i < csiz; ++i) {
                const size_t q = pos + 38u + static_cast<size_t>(i) * 3u;
                const uint32_t prec = static_cast<uint32_t>(data[q] & 0x7Fu) + 1u;
                const uint8_t dx = data[q + 1];
                const uint8_t dy = data[q + 2];
                if (dx != 1 || dy != 1 || prec == 0 || prec > static_cast<uint32_t>(kMaxPrecision)) {
                    return Status::kUnsupported;
                }
            }

            const uint64_t xsiz = read_be32(data + pos + 4);
            const uint64_t ysiz = read_be32(data + pos + 8);
            const uint64_t xosiz = read_be32(data + pos + 12);
            const uint64_t yosiz = read_be32(data + pos + 16);
            const uint64_t xtsiz = read_be32(data + pos + 20);
            const uint64_t ytsiz = read_be32(data + pos + 24);
            const uint64_t xtosiz = read_be32(data + pos + 28);
            const uint64_t ytosiz = read_be32(data + pos + 32);

            if (xtsiz == 0 || ytsiz == 0) {
                return Status::kInvalidInput;
            }
            if (xtosiz > xosiz || xosiz >= xsiz || ytosiz > yosiz || yosiz >= ysiz) {
                return Status::kInvalidInput;
            }
            if (xosiz >= xtosiz + xtsiz || yosiz >= ytosiz + ytsiz) {
                return Status::kInvalidInput;
            }

            const uint64_t src_w = xsiz - xosiz;
            const uint64_t src_h = ysiz - yosiz;
            if (src_w == 0 || src_h == 0) {
                return Status::kInvalidInput;
            }
            if (src_w > pixel_limit || src_h > pixel_limit || src_w > pixel_limit / src_h) {
                return Status::kImageTooLarge;
            }

            const uint64_t tile_span_x = xsiz - xtosiz;
            const uint64_t tile_span_y = ysiz - ytosiz;
            const uint64_t nx = (tile_span_x - 1ULL) / xtsiz + 1ULL;
            const uint64_t ny = (tile_span_y - 1ULL) / ytsiz + 1ULL;
            if (nx == 0 || ny == 0 || nx > kMaxTiles || ny > kMaxTiles || nx > kMaxTiles / ny) {
                return Status::kUnsupported;
            }
            return Status::kOk;
        }
        pos += seg_len;
    }
    return Status::kInvalidInput;
}

struct MemoryStream {
    const uint8_t* data = nullptr;
    size_t size = 0;
    size_t pos = 0;
};

OPJ_SIZE_T mem_stream_read(void* out_buf, OPJ_SIZE_T nb_bytes, void* user_data) {
    auto* st = static_cast<MemoryStream*>(user_data);
    if (st->pos >= st->size) {
        return static_cast<OPJ_SIZE_T>(-1);
    }
    const size_t avail = st->size - st->pos;
    const size_t to_read = std::min(static_cast<size_t>(nb_bytes), avail);
    if (to_read == 0) {
        return static_cast<OPJ_SIZE_T>(-1);
    }
    std::memcpy(out_buf, st->data + st->pos, to_read);
    st->pos += to_read;
    return static_cast<OPJ_SIZE_T>(to_read);
}

OPJ_OFF_T mem_stream_skip(OPJ_OFF_T nb_bytes, void* user_data) {
    auto* st = static_cast<MemoryStream*>(user_data);
    if (nb_bytes < 0) {
        const size_t back = static_cast<size_t>(-nb_bytes);
        if (back > st->pos) {
            st->pos = 0;
            return -1;
        }
        st->pos -= back;
        return nb_bytes;
    }
    const size_t fwd = static_cast<size_t>(nb_bytes);
    const size_t avail = st->size - st->pos;
    if (fwd > avail) {
        st->pos = st->size;
        return static_cast<OPJ_OFF_T>(avail);
    }
    st->pos += fwd;
    return nb_bytes;
}

OPJ_BOOL mem_stream_seek(OPJ_OFF_T nb_bytes, void* user_data) {
    auto* st = static_cast<MemoryStream*>(user_data);
    if (nb_bytes < 0) {
        return OPJ_FALSE;
    }
    const size_t target = static_cast<size_t>(nb_bytes);
    if (target > st->size) {
        return OPJ_FALSE;
    }
    st->pos = target;
    return OPJ_TRUE;
}

void quiet_callback(const char* /* msg */, void* /* user_data */) {}

struct CodecDeleter {
    void operator()(opj_codec_t* c) const {
        if (c != nullptr) opj_destroy_codec(c);
    }
};

struct StreamDeleter {
    void operator()(opj_stream_t* s) const {
        if (s != nullptr) opj_stream_destroy(s);
    }
};

struct ImageDeleter {
    void operator()(opj_image_t* img) const {
        if (img != nullptr) opj_image_destroy(img);
    }
};

inline uint8_t clamp_u8(int32_t v) {
    if (v <= 0) return 0;
    if (v >= 255) return 255;
    return static_cast<uint8_t>(v);
}

}  // namespace

Status decode_j2k_impl(
    const uint8_t* bytes,
    size_t size,
    int32_t discard_levels,
    int64_t max_source_pixels,
    DecodedImage* out) {
    if (bytes == nullptr || size == 0 || out == nullptr) {
        return Status::kInvalidInput;
    }

    const uint8_t* cs_data = nullptr;
    size_t cs_size = 0;
    if (!locate_codestream(bytes, size, &cs_data, &cs_size)) {
        return Status::kInvalidInput;
    }

    const uint64_t pixel_limit = max_source_pixels > 0
        ? static_cast<uint64_t>(max_source_pixels)
        : 1ULL;

    const Status siz_status = validate_siz_header(cs_data, cs_size, pixel_limit);
    if (siz_status != Status::kOk) {
        return siz_status;
    }

    int32_t effective_reduce = std::max<int32_t>(0, discard_levels);
    const int32_t cod_levels = peek_cod_decomp_levels(cs_data, cs_size);
    if (cod_levels >= 0 && effective_reduce > cod_levels) {
        effective_reduce = cod_levels;
    }

    std::unique_ptr<opj_codec_t, CodecDeleter> codec(opj_create_decompress(OPJ_CODEC_J2K));
    if (!codec) {
        return Status::kDecodeError;
    }
    opj_set_info_handler(codec.get(), quiet_callback, nullptr);
    opj_set_warning_handler(codec.get(), quiet_callback, nullptr);
    opj_set_error_handler(codec.get(), quiet_callback, nullptr);

    opj_dparameters_t params;
    opj_set_default_decoder_parameters(&params);
    params.cp_reduce = static_cast<OPJ_UINT32>(effective_reduce);
    if (!opj_setup_decoder(codec.get(), &params)) {
        return Status::kDecodeError;
    }

    MemoryStream mem{cs_data, cs_size, 0};
    std::unique_ptr<opj_stream_t, StreamDeleter> stream(
        opj_stream_create(OPJ_J2K_STREAM_CHUNK_SIZE, OPJ_TRUE));
    if (!stream) {
        return Status::kDecodeError;
    }
    opj_stream_set_user_data(stream.get(), &mem, nullptr);
    opj_stream_set_user_data_length(stream.get(), static_cast<OPJ_UINT64>(cs_size));
    opj_stream_set_read_function(stream.get(), mem_stream_read);
    opj_stream_set_skip_function(stream.get(), mem_stream_skip);
    opj_stream_set_seek_function(stream.get(), mem_stream_seek);

    opj_image_t* raw_image = nullptr;
    if (!opj_read_header(stream.get(), codec.get(), &raw_image) || raw_image == nullptr) {
        if (raw_image != nullptr) {
            opj_image_destroy(raw_image);
        }
        return Status::kDecodeError;
    }
    std::unique_ptr<opj_image_t, ImageDeleter> image(raw_image);

    // Validate dimensions & enforce maxSourcePixels BEFORE opj_decode allocates tile/pixel buffers.
    if (image->numcomps == 0 || image->numcomps > static_cast<OPJ_UINT32>(kMaxComponents)) {
        return Status::kUnsupported;
    }
    if (image->x1 <= image->x0 || image->y1 <= image->y0) {
        return Status::kInvalidInput;
    }
    const uint64_t src_w = static_cast<uint64_t>(image->x1 - image->x0);
    const uint64_t src_h = static_cast<uint64_t>(image->y1 - image->y0);
    if (src_w > pixel_limit || src_h > pixel_limit || (src_w * src_h) > pixel_limit) {
        return Status::kImageTooLarge;
    }

    for (OPJ_UINT32 c = 0; c < image->numcomps; ++c) {
        const opj_image_comp_t& comp = image->comps[c];
        if (comp.dx != 1 || comp.dy != 1 || comp.prec == 0 ||
            comp.prec > static_cast<OPJ_UINT32>(kMaxPrecision)) {
            return Status::kUnsupported;
        }
    }

    if (!opj_decode(codec.get(), stream.get(), image.get()) ||
        !opj_end_decompress(codec.get(), stream.get())) {
        return Status::kDecodeError;
    }

    const uint32_t out_w = image->comps[0].w;
    const uint32_t out_h = image->comps[0].h;
    const uint32_t num_comps = image->numcomps;
    if (out_w == 0 || out_h == 0 ||
        out_w > static_cast<uint32_t>(std::numeric_limits<int32_t>::max()) ||
        out_h > static_cast<uint32_t>(std::numeric_limits<int32_t>::max())) {
        return Status::kDecodeError;
    }
    const uint64_t out_pixels = static_cast<uint64_t>(out_w) * static_cast<uint64_t>(out_h);
    if (out_pixels > pixel_limit) {
        return Status::kImageTooLarge;
    }
    const uint64_t total_bytes = out_pixels * static_cast<uint64_t>(num_comps);
    if (total_bytes > static_cast<uint64_t>(std::numeric_limits<int32_t>::max())) {
        return Status::kImageTooLarge;
    }

    for (uint32_t c = 0; c < num_comps; ++c) {
        const opj_image_comp_t& comp = image->comps[c];
        if (comp.data == nullptr || comp.w != out_w || comp.h != out_h) {
            return Status::kDecodeError;
        }
    }

    out->width = static_cast<int32_t>(out_w);
    out->height = static_cast<int32_t>(out_h);
    out->components = static_cast<int32_t>(num_comps);
    out->data.resize(static_cast<size_t>(total_bytes));

    const size_t n = static_cast<size_t>(out_pixels);
    uint8_t* dst = out->data.data();

    // Fast path: all components are 8-bit unsigned (standard Second Life textures).
    bool all_u8 = true;
    for (uint32_t c = 0; c < num_comps; ++c) {
        if (image->comps[c].prec != 8 || image->comps[c].sgnd != 0) {
            all_u8 = false;
            break;
        }
    }

    if (all_u8) {
        if (num_comps == 4) {
            const OPJ_INT32* c0 = image->comps[0].data;
            const OPJ_INT32* c1 = image->comps[1].data;
            const OPJ_INT32* c2 = image->comps[2].data;
            const OPJ_INT32* c3 = image->comps[3].data;
            for (size_t i = 0; i < n; ++i) {
                const size_t o = i * 4;
                dst[o + 0] = clamp_u8(c0[i]);
                dst[o + 1] = clamp_u8(c1[i]);
                dst[o + 2] = clamp_u8(c2[i]);
                dst[o + 3] = clamp_u8(c3[i]);
            }
        } else if (num_comps == 3) {
            const OPJ_INT32* c0 = image->comps[0].data;
            const OPJ_INT32* c1 = image->comps[1].data;
            const OPJ_INT32* c2 = image->comps[2].data;
            for (size_t i = 0; i < n; ++i) {
                const size_t o = i * 3;
                dst[o + 0] = clamp_u8(c0[i]);
                dst[o + 1] = clamp_u8(c1[i]);
                dst[o + 2] = clamp_u8(c2[i]);
            }
        } else if (num_comps == 1) {
            const OPJ_INT32* c0 = image->comps[0].data;
            for (size_t i = 0; i < n; ++i) {
                dst[i] = clamp_u8(c0[i]);
            }
        } else {
            for (uint32_t c = 0; c < num_comps; ++c) {
                const OPJ_INT32* src = image->comps[c].data;
                for (size_t i = 0; i < n; ++i) {
                    dst[i * num_comps + c] = clamp_u8(src[i]);
                }
            }
        }
        return Status::kOk;
    }

    // General path: arbitrary precision (1..16 bits) and signed/unsigned components.
    for (uint32_t c = 0; c < num_comps; ++c) {
        const opj_image_comp_t& comp = image->comps[c];
        const OPJ_INT32* src = comp.data;
        const uint32_t prec = comp.prec;
        const bool sgnd = comp.sgnd != 0;
        if (prec == 8) {
            const int32_t bias = sgnd ? 128 : 0;
            for (size_t i = 0; i < n; ++i) {
                dst[i * num_comps + c] = clamp_u8(src[i] + bias);
            }
        } else if (prec > 8) {
            const double scale = 1.0 / static_cast<double>(1u << (prec - 8));
            const double bias = sgnd ? 128.0 : 0.0;
            for (size_t i = 0; i < n; ++i) {
                const int32_t iv = static_cast<int32_t>(
                    std::lround(static_cast<double>(src[i]) * scale + bias));
                dst[i * num_comps + c] = clamp_u8(iv);
            }
        } else {
            const double up = 255.0 / static_cast<double>((1u << prec) - 1u);
            const double bias = sgnd ? 128.0 : 0.0;
            for (size_t i = 0; i < n; ++i) {
                const int32_t iv = static_cast<int32_t>(
                    std::lround(static_cast<double>(src[i]) * up + bias));
                dst[i * num_comps + c] = clamp_u8(iv);
            }
        }
    }

    return Status::kOk;
}

Status decode_j2k(
    const uint8_t* bytes,
    size_t size,
    int32_t discard_levels,
    int64_t max_source_pixels,
    DecodedImage* out) {
    try {
        return decode_j2k_impl(bytes, size, discard_levels, max_source_pixels, out);
    } catch (...) {
        if (out != nullptr) {
            out->width = 0;
            out->height = 0;
            out->components = 0;
            out->data.clear();
        }
        return Status::kDecodeError;
    }
}

}  // namespace linkpoint::j2k
