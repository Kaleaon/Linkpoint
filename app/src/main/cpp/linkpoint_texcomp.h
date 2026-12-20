#ifndef LINKPOINT_TEXCOMP_H_
#define LINKPOINT_TEXCOMP_H_

#include <cstddef>
#include <cstdint>

namespace linkpoint::texcomp {

enum class Format : int32_t {
    kRgba8 = 0,
    kAstc4x4 = 1,
    kEtc2EacRgba8 = 2,
    kEtc2Rgb8 = 3,
    kRg8 = 4,
};

enum class Usage : int32_t {
    kSrgbColor = 0,
    kLinearData = 1,
    kTangentNormal = 2,
};

/**
 * Exact byte size of a single mip level of dimensions [width] x [height] in [format],
 * or 0 if dimensions are non-positive or the byte count overflows size_t.
 */
size_t compressed_level_bytes(int32_t width, int32_t height, Format format);

/** Number of mip levels in a full pyramid down to 1x1. */
int32_t mip_level_count(int32_t width, int32_t height);

/**
 * Compress or pack a single top-down RGBA8 image ([width] * [height] * 4 bytes) into [out_blocks]
 * (must be at least compressed_level_bytes(width, height, format) bytes).
 */
bool compress_level_rgba(
    const uint8_t* rgba_top_down,
    int32_t width,
    int32_t height,
    Format format,
    uint8_t* out_blocks,
    size_t out_capacity);

/**
 * Downsample a top-down RGBA8 image by 2x2 filtering into [dst_rgba]
 * (dimensions max(1, src_w / 2) x max(1, src_h / 2)) according to [usage]:
 * - kSrgbColor: sRGB-to-linear LUT box average + linear-to-sRGB LUT for RGB, linear for A.
 * - kLinearData: fast NEON/scalar linear 8-bit box average for RGBA.
 * - kTangentNormal: unpack RGB to [-1, 1], average, renormalize (fallback (0, 0, 1)), linear A.
 */
void downsample_rgba_2x2(
    const uint8_t* src_rgba,
    int32_t src_w,
    int32_t src_h,
    uint8_t* dst_rgba,
    Usage usage = Usage::kLinearData);

}  // namespace linkpoint::texcomp

#endif  // LINKPOINT_TEXCOMP_H_
