#include "linkpoint_texcomp.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <limits>

#if defined(__ARM_NEON) || defined(__aarch64__)
#include <arm_neon.h>
#define LINKPOINT_HAVE_NEON 1
#else
#define LINKPOINT_HAVE_NEON 0
#endif

namespace linkpoint::texcomp {

namespace {

inline int32_t clamp_i32(int32_t v, int32_t lo, int32_t hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline uint8_t clamp_u8(int32_t v) {
    return static_cast<uint8_t>(clamp_i32(v, 0, 255));
}

inline void extract_block_4x4(
    const uint8_t* rgba,
    int32_t width,
    int32_t height,
    int32_t bx,
    int32_t by,
    uint8_t block[64]) {
    const int32_t x0 = bx * 4;
    const int32_t y0 = by * 4;
    if (x0 + 4 <= width && y0 + 4 <= height) {
        const size_t stride = static_cast<size_t>(width) * 4;
        const uint8_t* row = rgba + static_cast<size_t>(y0) * stride + static_cast<size_t>(x0) * 4;
        std::memcpy(block + 0, row, 16);
        std::memcpy(block + 16, row + stride, 16);
        std::memcpy(block + 32, row + stride * 2, 16);
        std::memcpy(block + 48, row + stride * 3, 16);
        return;
    }
    for (int32_t dy = 0; dy < 4; ++dy) {
        const int32_t sy = std::min(y0 + dy, height - 1);
        const uint8_t* src_row = rgba + static_cast<size_t>(sy) * static_cast<size_t>(width) * 4;
        for (int32_t dx = 0; dx < 4; ++dx) {
            const int32_t sx = std::min(x0 + dx, width - 1);
            std::memcpy(block + (dy * 4 + dx) * 4, src_row + static_cast<size_t>(sx) * 4, 4);
        }
    }
}

// ============================================================================
// ASTC 4x4 LDR RGBA Encoder
// ============================================================================
// Uses three 100% Khronos-spec-compliant ASTC 4x4 block modes with zero
// trit/quint BISE overhead:
//   1. Void-Extent LDR (0x1FC) for uniform blocks (exact 8-bit lossless).
//   2. Block mode 0x053 (4x4, 3-bit weights 0..7) + CEM 8 (LDR RGB direct,
//      6 exact 8-bit endpoints) for opaque blocks (all A == 255).
//   3. Block mode 0x042 (4x4, 2-bit weights 0..3) + CEM 12 (LDR RGBA direct,
//      8 exact 8-bit endpoints) for blocks with alpha variation.

inline uint64_t reverse_bits_u64(uint64_t v) {
    v = ((v >> 1) & 0x5555555555555555ULL) | ((v & 0x5555555555555555ULL) << 1);
    v = ((v >> 2) & 0x3333333333333333ULL) | ((v & 0x3333333333333333ULL) << 2);
    v = ((v >> 4) & 0x0F0F0F0F0F0F0F0FULL) | ((v & 0x0F0F0F0F0F0F0F0FULL) << 4);
    v = ((v >> 8) & 0x00FF00FF00FF00FFULL) | ((v & 0x00FF00FF00FF00FFULL) << 8);
    v = ((v >> 16) & 0x0000FFFF0000FFFFULL) | ((v & 0x0000FFFF0000FFFFULL) << 16);
    return (v >> 32) | (v << 32);
}

inline void store_le64(uint8_t* dst, uint64_t v) {
    dst[0] = static_cast<uint8_t>(v & 0xFF);
    dst[1] = static_cast<uint8_t>((v >> 8) & 0xFF);
    dst[2] = static_cast<uint8_t>((v >> 16) & 0xFF);
    dst[3] = static_cast<uint8_t>((v >> 24) & 0xFF);
    dst[4] = static_cast<uint8_t>((v >> 32) & 0xFF);
    dst[5] = static_cast<uint8_t>((v >> 40) & 0xFF);
    dst[6] = static_cast<uint8_t>((v >> 48) & 0xFF);
    dst[7] = static_cast<uint8_t>((v >> 56) & 0xFF);
}

inline void encode_astc4x4_block(const uint8_t block[64], uint8_t out[16]) {
    uint8_t min_rgba[4];
    uint8_t max_rgba[4];

#if LINKPOINT_HAVE_NEON
    uint8x16_t r0 = vld1q_u8(block + 0);
    uint8x16_t r1 = vld1q_u8(block + 16);
    uint8x16_t r2 = vld1q_u8(block + 32);
    uint8x16_t r3 = vld1q_u8(block + 48);
    uint8x16_t vmin = vminq_u8(vminq_u8(r0, r1), vminq_u8(r2, r3));
    uint8x16_t vmax = vmaxq_u8(vmaxq_u8(r0, r1), vmaxq_u8(r2, r3));
    uint8x8_t vmin8 = vmin_u8(vget_low_u8(vmin), vget_high_u8(vmin));
    uint8x8_t vmax8 = vmax_u8(vget_low_u8(vmax), vget_high_u8(vmax));
    uint8_t tmp_min[8];
    uint8_t tmp_max[8];
    vst1_u8(tmp_min, vmin8);
    vst1_u8(tmp_max, vmax8);
    for (int c = 0; c < 4; ++c) {
        min_rgba[c] = std::min(tmp_min[c], tmp_min[c + 4]);
        max_rgba[c] = std::max(tmp_max[c], tmp_max[c + 4]);
    }
#else
    min_rgba[0] = max_rgba[0] = block[0];
    min_rgba[1] = max_rgba[1] = block[1];
    min_rgba[2] = max_rgba[2] = block[2];
    min_rgba[3] = max_rgba[3] = block[3];
    for (int i = 1; i < 16; ++i) {
        const uint8_t* p = block + i * 4;
        for (int c = 0; c < 4; ++c) {
            if (p[c] < min_rgba[c]) min_rgba[c] = p[c];
            if (p[c] > max_rgba[c]) max_rgba[c] = p[c];
        }
    }
#endif

    // Fast path: uniform block -> lossless Void-Extent LDR block.
    if (min_rgba[0] == max_rgba[0] && min_rgba[1] == max_rgba[1] &&
        min_rgba[2] == max_rgba[2] && min_rgba[3] == max_rgba[3]) {
        out[0] = 0xFC;
        out[1] = 0xFD;
        out[2] = 0xFF;
        out[3] = 0xFF;
        out[4] = 0xFF;
        out[5] = 0xFF;
        out[6] = 0xFF;
        out[7] = 0xFF;
        out[8] = min_rgba[0];
        out[9] = min_rgba[0];
        out[10] = min_rgba[1];
        out[11] = min_rgba[1];
        out[12] = min_rgba[2];
        out[13] = min_rgba[2];
        out[14] = min_rgba[3];
        out[15] = min_rgba[3];
        return;
    }

    const bool is_opaque = (min_rgba[3] == 255);

    // Compute centroid-centered channel covariance and farthest-from-centroid seed vector.
    float mean[4] = {0.0f, 0.0f, 0.0f, 0.0f};
    for (int i = 0; i < 16; ++i) {
        const uint8_t* p = block + i * 4;
        mean[0] += static_cast<float>(p[0]);
        mean[1] += static_cast<float>(p[1]);
        mean[2] += static_cast<float>(p[2]);
        if (!is_opaque) {
            mean[3] += static_cast<float>(p[3]);
        }
    }
    constexpr float kInv16 = 1.0f / 16.0f;
    mean[0] *= kInv16;
    mean[1] *= kInv16;
    mean[2] *= kInv16;
    mean[3] = is_opaque ? 0.0f : (mean[3] * kInv16);

    float centered[16][4];
    float cov[4][4] = {};
    float far_vec[4] = {0.0f, 0.0f, 0.0f, 0.0f};
    float max_dist_sq = -1.0f;
    for (int i = 0; i < 16; ++i) {
        const uint8_t* p = block + i * 4;
        const float dx = static_cast<float>(p[0]) - mean[0];
        const float dy = static_cast<float>(p[1]) - mean[1];
        const float dz = static_cast<float>(p[2]) - mean[2];
        const float dw = is_opaque ? 0.0f : (static_cast<float>(p[3]) - mean[3]);
        centered[i][0] = dx;
        centered[i][1] = dy;
        centered[i][2] = dz;
        centered[i][3] = dw;

        const float dist_sq = dx * dx + dy * dy + dz * dz + dw * dw;
        if (dist_sq > max_dist_sq) {
            max_dist_sq = dist_sq;
            far_vec[0] = dx;
            far_vec[1] = dy;
            far_vec[2] = dz;
            far_vec[3] = dw;
        }

        cov[0][0] += dx * dx;
        cov[0][1] += dx * dy;
        cov[0][2] += dx * dz;
        cov[1][1] += dy * dy;
        cov[1][2] += dy * dz;
        cov[2][2] += dz * dz;
        if (!is_opaque) {
            cov[0][3] += dx * dw;
            cov[1][3] += dy * dw;
            cov[2][3] += dz * dw;
            cov[3][3] += dw * dw;
        }
    }
    cov[1][0] = cov[0][1];
    cov[2][0] = cov[0][2];
    cov[2][1] = cov[1][2];
    cov[3][0] = cov[0][3];
    cov[3][1] = cov[1][3];
    cov[3][2] = cov[2][3];

    // Signed principal axis via power iteration seeded from farthest-from-centroid vector
    // (guaranteed non-orthogonal to covariance column space for any non-uniform block).
    float axis[4] = {far_vec[0], far_vec[1], far_vec[2], far_vec[3]};
    const int dims = is_opaque ? 3 : 4;
    for (int iter = 0; iter < 6; ++iter) {
        float next[4] = {0.0f, 0.0f, 0.0f, 0.0f};
        for (int r = 0; r < dims; ++r) {
            float acc = 0.0f;
            for (int c = 0; c < dims; ++c) {
                acc += cov[r][c] * axis[c];
            }
            next[r] = acc;
        }
        const float norm_sq =
            next[0] * next[0] + next[1] * next[1] + next[2] * next[2] + next[3] * next[3];
        if (norm_sq > 1e-12f) {
            const float inv_norm = 1.0f / std::sqrt(norm_sq);
            axis[0] = next[0] * inv_norm;
            axis[1] = next[1] * inv_norm;
            axis[2] = next[2] * inv_norm;
            axis[3] = next[3] * inv_norm;
        } else {
            axis[0] = far_vec[0];
            axis[1] = far_vec[1];
            axis[2] = far_vec[2];
            axis[3] = far_vec[3];
            break;
        }
    }

    // Project centered pixels onto the signed principal axis to find extreme endpoints.
    float min_proj = 1e30f;
    float max_proj = -1e30f;
    int min_idx = 0;
    int max_idx = 0;
    for (int i = 0; i < 16; ++i) {
        const float proj =
            centered[i][0] * axis[0] +
            centered[i][1] * axis[1] +
            centered[i][2] * axis[2] +
            centered[i][3] * axis[3];
        if (proj < min_proj) {
            min_proj = proj;
            min_idx = i;
        }
        if (proj > max_proj) {
            max_proj = proj;
            max_idx = i;
        }
    }

    uint8_t e0[4];
    uint8_t e1[4];
    std::memcpy(e0, block + min_idx * 4, 4);
    std::memcpy(e1, block + max_idx * 4, 4);

    // ASTC CEM 8 and CEM 12 apply blue-contraction when (R1 + G1 + B1) < (R0 + G0 + B0).
    // Swap endpoints when s1 < s0 so hardware decodes direct linear endpoints.
    const int32_t s0 = static_cast<int32_t>(e0[0]) + e0[1] + e0[2];
    const int32_t s1 = static_cast<int32_t>(e1[0]) + e1[1] + e1[2];
    if (s1 < s0) {
        std::swap(e0[0], e1[0]);
        std::swap(e0[1], e1[1]);
        std::swap(e0[2], e1[2]);
        std::swap(e0[3], e1[3]);
    }

    if (is_opaque) {
        const int32_t vr = static_cast<int32_t>(e1[0]) - e0[0];
        const int32_t vg = static_cast<int32_t>(e1[1]) - e0[1];
        const int32_t vb = static_cast<int32_t>(e1[2]) - e0[2];
        const int32_t len_sq = vr * vr + vg * vg + vb * vb;

        uint64_t weights_lsb = 0;
        if (len_sq > 0) {
            // Precompute fixed-point reciprocal once per block (avoids 16 integer divisions).
            const int64_t scale = ((7LL << 20) + (len_sq >> 1)) / len_sq;
            const int32_t base_dot = e0[0] * vr + e0[1] * vg + e0[2] * vb;
            for (int i = 0; i < 16; ++i) {
                const uint8_t* p = block + i * 4;
                const int32_t dot = p[0] * vr + p[1] * vg + p[2] * vb - base_dot;
                const int32_t q = clamp_i32(static_cast<int32_t>((dot * scale + (1LL << 19)) >> 20), 0, 7);
                weights_lsb |= (static_cast<uint64_t>(q) << (i * 3));
            }
        }

        // Block mode 0x053 (4x4, 3-bit weights, D=0, H=0, R=7), Part=0, CEM=8 (LDR RGB direct).
        uint64_t lo = 0x053ULL | (8ULL << 13);
        lo |= static_cast<uint64_t>(e0[0]) << 17;
        lo |= static_cast<uint64_t>(e1[0]) << 25;
        lo |= static_cast<uint64_t>(e0[1]) << 33;
        lo |= static_cast<uint64_t>(e1[1]) << 41;
        lo |= static_cast<uint64_t>(e0[2]) << 49;
        lo |= (static_cast<uint64_t>(e1[2]) & 0x7FULL) << 57;

        // Bit 64 (hi bit 0) is MSB of e1.b; bits 127..80 (hi bits 63..16) are bit-reversed 48-bit weights.
        uint64_t hi = (static_cast<uint64_t>(e1[2]) >> 7) & 1ULL;
        hi |= reverse_bits_u64(weights_lsb) & 0xFFFFFFFFFFFF0000ULL;

        store_le64(out, lo);
        store_le64(out + 8, hi);
    } else {
        const int32_t vr = static_cast<int32_t>(e1[0]) - e0[0];
        const int32_t vg = static_cast<int32_t>(e1[1]) - e0[1];
        const int32_t vb = static_cast<int32_t>(e1[2]) - e0[2];
        const int32_t va = static_cast<int32_t>(e1[3]) - e0[3];
        const int32_t len_sq = vr * vr + vg * vg + vb * vb + va * va;

        uint64_t weights_lsb = 0;
        if (len_sq > 0) {
            const int64_t scale = ((3LL << 20) + (len_sq >> 1)) / len_sq;
            const int32_t base_dot = e0[0] * vr + e0[1] * vg + e0[2] * vb + e0[3] * va;
            for (int i = 0; i < 16; ++i) {
                const uint8_t* p = block + i * 4;
                const int32_t dot = p[0] * vr + p[1] * vg + p[2] * vb + p[3] * va - base_dot;
                const int32_t q = clamp_i32(static_cast<int32_t>((dot * scale + (1LL << 19)) >> 20), 0, 3);
                weights_lsb |= (static_cast<uint64_t>(q) << (i * 2));
            }
        }

        // Block mode 0x042 (4x4, 2-bit weights, D=0, H=0, R=4), Part=0, CEM=12 (LDR RGBA direct).
        uint64_t lo = 0x042ULL | (12ULL << 13);
        lo |= static_cast<uint64_t>(e0[0]) << 17;
        lo |= static_cast<uint64_t>(e1[0]) << 25;
        lo |= static_cast<uint64_t>(e0[1]) << 33;
        lo |= static_cast<uint64_t>(e1[1]) << 41;
        lo |= static_cast<uint64_t>(e0[2]) << 49;
        lo |= (static_cast<uint64_t>(e1[2]) & 0x7FULL) << 57;

        // hi bits [0]: MSB of e1.b; [8:1]: e0.a; [16:9]: e1.a; [63:32]: bit-reversed 32-bit weights.
        uint64_t hi = (static_cast<uint64_t>(e1[2]) >> 7) & 1ULL;
        hi |= static_cast<uint64_t>(e0[3]) << 1;
        hi |= static_cast<uint64_t>(e1[3]) << 9;
        hi |= reverse_bits_u64(weights_lsb) & 0xFFFFFFFF00000000ULL;

        store_le64(out, lo);
        store_le64(out + 8, hi);
    }
}

// ============================================================================
// ETC2 RGB8 & ETC2 EAC RGBA8 Encoder (OpenGL ES 3.0 Appendix C.1)
// ============================================================================

// Column-major pixel coordinates for subblock 0 and subblock 1:
//   flip=0: left 2x4 (x=0..1, y=0..3) and right 2x4 (x=2..3, y=0..3)
//   flip=1: top 4x2 (x=0..3, y=0..1) and bottom 4x2 (x=0..3, y=2..3)
constexpr uint8_t kSubblockIdx[2][2][8] = {
    {
        {0, 1, 2, 3, 4, 5, 6, 7},         // flip=0, sub0 (col 0, col 1)
        {8, 9, 10, 11, 12, 13, 14, 15},   // flip=0, sub1 (col 2, col 3)
    },
    {
        {0, 1, 4, 5, 8, 9, 12, 13},       // flip=1, sub0 (row 0, row 1)
        {2, 3, 6, 7, 10, 11, 14, 15},     // flip=1, sub1 (row 2, row 3)
    },
};

struct EtcSubblockResult {
    int32_t table = 0;
    int32_t error = 0x7FFFFFFF;
    uint8_t codes[8] = {};
};

// Thresholds (scaled by 3 so we compare against sum_delta = dR + dG + dB without dividing by 3):
//   small_hi = 3 * (small + large) / 2
constexpr int32_t kEtcLarge3[8] = {24, 51, 87, 126, 180, 240, 318, 549};
constexpr int32_t kEtcMid3[8] = {15, 33, 57, 83, 117, 156, 209, 345};
constexpr int32_t kEtcSmall3[8] = {6, 15, 27, 39, 54, 72, 99, 141};

inline EtcSubblockResult fit_etc_subblock(
    const uint8_t col_major_rgb[16][3],
    const uint8_t indices[8],
    int32_t base_r,
    int32_t base_g,
    int32_t base_b) {
    int32_t d3[8];
    int32_t max_abs_d3 = 0;
    const int32_t base_sum = base_r + base_g + base_b;
    for (int k = 0; k < 8; ++k) {
        const uint8_t* p = col_major_rgb[indices[k]];
        const int32_t v = (static_cast<int32_t>(p[0]) + p[1] + p[2]) - base_sum;
        d3[k] = v;
        const int32_t av = v < 0 ? -v : v;
        if (av > max_abs_d3) max_abs_d3 = av;
    }

    // Pick the two closest candidate modifier tables based on subblock luma span.
    int t_hi = 0;
    while (t_hi < 7 && kEtcLarge3[t_hi] < max_abs_d3) {
        ++t_hi;
    }
    const int t_lo = t_hi > 0 ? t_hi - 1 : 0;

    EtcSubblockResult best;
    for (int t = t_lo; t <= t_hi; ++t) {
        const int32_t mid = kEtcMid3[t];
        const int32_t small = kEtcSmall3[t];
        const int32_t large = kEtcLarge3[t];
        int32_t total_err = 0;
        uint8_t codes[8];
        for (int k = 0; k < 8; ++k) {
            const int32_t v = d3[k];
            uint8_t code;
            int32_t target;
            if (v >= 0) {
                if (v >= mid) {
                    code = 1;  // +large
                    target = large;
                } else {
                    code = 0;  // +small
                    target = small;
                }
            } else {
                if (v <= -mid) {
                    code = 3;  // -large
                    target = -large;
                } else {
                    code = 2;  // -small
                    target = -small;
                }
            }
            const int32_t diff = v - target;
            total_err += diff * diff;
            codes[k] = code;
        }
        if (total_err < best.error) {
            best.error = total_err;
            best.table = t;
            std::memcpy(best.codes, codes, 8);
        }
    }
    return best;
}

inline void store_be64(uint8_t* dst, uint64_t v) {
    dst[0] = static_cast<uint8_t>((v >> 56) & 0xFF);
    dst[1] = static_cast<uint8_t>((v >> 48) & 0xFF);
    dst[2] = static_cast<uint8_t>((v >> 40) & 0xFF);
    dst[3] = static_cast<uint8_t>((v >> 32) & 0xFF);
    dst[4] = static_cast<uint8_t>((v >> 24) & 0xFF);
    dst[5] = static_cast<uint8_t>((v >> 16) & 0xFF);
    dst[6] = static_cast<uint8_t>((v >> 8) & 0xFF);
    dst[7] = static_cast<uint8_t>(v & 0xFF);
}

inline void encode_etc2_rgb8_block(const uint8_t block[64], uint8_t out[8]) {
    // Convert row-major RGBA block to column-major RGB (pixel index i = x * 4 + y).
    uint8_t cm[16][3];
    for (int y = 0; y < 4; ++y) {
        for (int x = 0; x < 4; ++x) {
            const uint8_t* p = block + (y * 4 + x) * 4;
            const int i = x * 4 + y;
            cm[i][0] = p[0];
            cm[i][1] = p[1];
            cm[i][2] = p[2];
        }
    }

    // Choose split orientation (flip=0 vertical vs flip=1 horizontal) by inter-half contrast.
    int32_t avg_all[2][2][3] = {};
    for (int flip = 0; flip < 2; ++flip) {
        for (int s = 0; s < 2; ++s) {
            for (int k = 0; k < 8; ++k) {
                const uint8_t* p = cm[kSubblockIdx[flip][s][k]];
                avg_all[flip][s][0] += p[0];
                avg_all[flip][s][1] += p[1];
                avg_all[flip][s][2] += p[2];
            }
            avg_all[flip][s][0] = (avg_all[flip][s][0] + 4) >> 3;
            avg_all[flip][s][1] = (avg_all[flip][s][1] + 4) >> 3;
            avg_all[flip][s][2] = (avg_all[flip][s][2] + 4) >> 3;
        }
    }
    const int32_t contrast0 =
        std::abs(avg_all[0][0][0] - avg_all[0][1][0]) +
        std::abs(avg_all[0][0][1] - avg_all[0][1][1]) +
        std::abs(avg_all[0][0][2] - avg_all[0][1][2]);
    const int32_t contrast1 =
        std::abs(avg_all[1][0][0] - avg_all[1][1][0]) +
        std::abs(avg_all[1][0][1] - avg_all[1][1][1]) +
        std::abs(avg_all[1][0][2] - avg_all[1][1][2]);
    const int flip = (contrast1 > contrast0) ? 1 : 0;
    const int32_t (&avg)[2][3] = avg_all[flip];

    // Try differential mode (5-bit RGB555 + 3-bit signed delta) if delta fits in [-4, 3].
    const int32_t r0_5 = (avg[0][0] * 31 + 127) / 255;
    const int32_t g0_5 = (avg[0][1] * 31 + 127) / 255;
    const int32_t b0_5 = (avg[0][2] * 31 + 127) / 255;
    const int32_t r1_5 = (avg[1][0] * 31 + 127) / 255;
    const int32_t g1_5 = (avg[1][1] * 31 + 127) / 255;
    const int32_t b1_5 = (avg[1][2] * 31 + 127) / 255;
    const int32_t dr = r1_5 - r0_5;
    const int32_t dg = g1_5 - g0_5;
    const int32_t db = b1_5 - b0_5;
    const bool use_diff =
        (dr >= -4 && dr <= 3) && (dg >= -4 && dg <= 3) && (db >= -4 && db <= 3);

    int32_t base0_r, base0_g, base0_b;
    int32_t base1_r, base1_g, base1_b;
    uint32_t color_bits = 0;
    if (use_diff) {
        base0_r = (r0_5 << 3) | (r0_5 >> 2);
        base0_g = (g0_5 << 3) | (g0_5 >> 2);
        base0_b = (b0_5 << 3) | (b0_5 >> 2);
        base1_r = (r1_5 << 3) | (r1_5 >> 2);
        base1_g = (g1_5 << 3) | (g1_5 >> 2);
        base1_b = (b1_5 << 3) | (b1_5 >> 2);
        color_bits =
            (static_cast<uint32_t>(r0_5) << 27) |
            (static_cast<uint32_t>(dr & 7) << 24) |
            (static_cast<uint32_t>(g0_5) << 19) |
            (static_cast<uint32_t>(dg & 7) << 16) |
            (static_cast<uint32_t>(b0_5) << 11) |
            (static_cast<uint32_t>(db & 7) << 8);
    } else {
        const int32_t r0_4 = (avg[0][0] * 15 + 127) / 255;
        const int32_t g0_4 = (avg[0][1] * 15 + 127) / 255;
        const int32_t b0_4 = (avg[0][2] * 15 + 127) / 255;
        const int32_t r1_4 = (avg[1][0] * 15 + 127) / 255;
        const int32_t g1_4 = (avg[1][1] * 15 + 127) / 255;
        const int32_t b1_4 = (avg[1][2] * 15 + 127) / 255;
        base0_r = (r0_4 << 4) | r0_4;
        base0_g = (g0_4 << 4) | g0_4;
        base0_b = (b0_4 << 4) | b0_4;
        base1_r = (r1_4 << 4) | r1_4;
        base1_g = (g1_4 << 4) | g1_4;
        base1_b = (b1_4 << 4) | b1_4;
        color_bits =
            (static_cast<uint32_t>(r0_4) << 28) |
            (static_cast<uint32_t>(r1_4) << 24) |
            (static_cast<uint32_t>(g0_4) << 20) |
            (static_cast<uint32_t>(g1_4) << 16) |
            (static_cast<uint32_t>(b0_4) << 12) |
            (static_cast<uint32_t>(b1_4) << 8);
    }

    const EtcSubblockResult sub0 = fit_etc_subblock(cm, kSubblockIdx[flip][0], base0_r, base0_g, base0_b);
    const EtcSubblockResult sub1 = fit_etc_subblock(cm, kSubblockIdx[flip][1], base1_r, base1_g, base1_b);
    const uint32_t hi = color_bits |
        (static_cast<uint32_t>(sub0.table) << 5) |
        (static_cast<uint32_t>(sub1.table) << 2) |
        (use_diff ? 2U : 0U) |
        static_cast<uint32_t>(flip);
    uint32_t lo = 0;
    for (int k = 0; k < 8; ++k) {
        const uint32_t idx0 = kSubblockIdx[flip][0][k];
        const uint32_t c0 = sub0.codes[k];
        lo |= ((c0 & 1U) << idx0) | (((c0 >> 1) & 1U) << (idx0 + 16));
        const uint32_t idx1 = kSubblockIdx[flip][1][k];
        const uint32_t c1 = sub1.codes[k];
        lo |= ((c1 & 1U) << idx1) | (((c1 >> 1) & 1U) << (idx1 + 16));
    }

    store_be64(out, (static_cast<uint64_t>(hi) << 32) | static_cast<uint64_t>(lo));
}

// Subset of OpenGL ES 3.0 EAC alpha modifier tables (indices 0, 4, 8, 13) giving wide coverage
// from fine smooth gradients to steep edges at minimal CPU cost.
constexpr uint8_t kEacCandidateTables[4] = {0, 4, 8, 13};
constexpr int32_t kEacModTables[4][8] = {
    {-3, -6, -9, -15, 2, 5, 8, 14},     // table 0 (max 15)
    {-2, -5, -7, -10, 1, 4, 6, 9},      // table 4 (max 10)
    {-1, -3, -4, -8, 0, 2, 3, 7},       // table 8 (max 8)
    {-1, -2, -3, -10, 0, 1, 2, 9},      // table 13 (max 10)
};
constexpr int32_t kEacMaxMag[4] = {15, 10, 8, 10};

inline void encode_eac_alpha_block(const uint8_t block[64], uint8_t out[8]) {
    // Column-major alpha extraction (pixel index i = x * 4 + y).
    uint8_t alpha[16];
    uint8_t min_a = 255;
    uint8_t max_a = 0;
    for (int y = 0; y < 4; ++y) {
        for (int x = 0; x < 4; ++x) {
            const uint8_t a = block[(y * 4 + x) * 4 + 3];
            alpha[x * 4 + y] = a;
            if (a < min_a) min_a = a;
            if (a > max_a) max_a = a;
        }
    }

    // Fast path: uniform alpha -> exact lossless EAC block (mult = 0).
    if (min_a == max_a) {
        out[0] = min_a;
        std::memset(out + 1, 0, 7);
        return;
    }

    const int32_t base = (static_cast<int32_t>(min_a) + static_cast<int32_t>(max_a) + 1) / 2;
    const int32_t half_range = (static_cast<int32_t>(max_a) - static_cast<int32_t>(min_a) + 1) / 2;

    int32_t best_err = 0x7FFFFFFF;
    uint8_t best_table = 0;
    uint8_t best_mult = 1;
    uint8_t best_idx[16] = {};

    for (int ci = 0; ci < 4; ++ci) {
        const int32_t mult = clamp_i32((half_range + kEacMaxMag[ci] / 2) / kEacMaxMag[ci], 1, 15);
        int32_t cand[8];
        for (int m = 0; m < 8; ++m) {
            cand[m] = clamp_i32(base + kEacModTables[ci][m] * mult, 0, 255);
        }

        int32_t err = 0;
        uint8_t idx[16];
        for (int i = 0; i < 16; ++i) {
            const int32_t a = alpha[i];
            int32_t best_m = 0;
            int32_t best_e = 0x7FFFFFFF;
            for (int m = 0; m < 8; ++m) {
                const int32_t d = a - cand[m];
                const int32_t e = d * d;
                if (e < best_e) {
                    best_e = e;
                    best_m = m;
                }
            }
            err += best_e;
            idx[i] = static_cast<uint8_t>(best_m);
            if (err >= best_err) break;
        }
        if (err < best_err) {
            best_err = err;
            best_table = kEacCandidateTables[ci];
            best_mult = static_cast<uint8_t>(mult);
            std::memcpy(best_idx, idx, 16);
            if (best_err == 0) break;
        }
    }

    uint64_t word =
        (static_cast<uint64_t>(base) << 56) |
        (static_cast<uint64_t>(best_mult) << 52) |
        (static_cast<uint64_t>(best_table) << 48);
    for (int i = 0; i < 16; ++i) {
        word |= static_cast<uint64_t>(best_idx[i] & 7U) << (45 - i * 3);
    }
    store_be64(out, word);
}

inline void encode_etc2_eac_rgba8_block(const uint8_t block[64], uint8_t out[16]) {
    encode_eac_alpha_block(block, out);
    encode_etc2_rgb8_block(block, out + 8);
}

constexpr int32_t kLinearLutMax = 8191;

struct SrgbLuts {
    uint16_t to_linear[256];
    uint8_t to_srgb[kLinearLutMax + 1];

    SrgbLuts() {
        for (int i = 0; i < 256; ++i) {
            const double c = static_cast<double>(i) / 255.0;
            const double lin = (c <= 0.04045) ? (c / 12.92) : std::pow((c + 0.055) / 1.055, 2.4);
            const int32_t q = static_cast<int32_t>(std::lround(lin * static_cast<double>(kLinearLutMax)));
            to_linear[i] = static_cast<uint16_t>(clamp_i32(q, 0, kLinearLutMax));
        }
        for (int i = 0; i <= kLinearLutMax; ++i) {
            const double lin = static_cast<double>(i) / static_cast<double>(kLinearLutMax);
            const double s = (lin <= 0.0031308) ? (lin * 12.92) : (1.055 * std::pow(lin, 1.0 / 2.4) - 0.055);
            const int32_t q = static_cast<int32_t>(std::lround(s * 255.0));
            to_srgb[i] = clamp_u8(q);
        }
    }
};

const SrgbLuts& srgb_luts() {
    static const SrgbLuts kLuts;
    return kLuts;
}

}  // namespace

size_t compressed_level_bytes(int32_t width, int32_t height, Format format) {
    if (width <= 0 || height <= 0) {
        return 0;
    }
    const uint64_t w = static_cast<uint64_t>(width);
    const uint64_t h = static_cast<uint64_t>(height);
    uint64_t total_bytes = 0;
    switch (format) {
        case Format::kRgba8:
            total_bytes = w * h * 4ULL;
            break;
        case Format::kRg8:
            total_bytes = w * h * 2ULL;
            break;
        case Format::kAstc4x4:
        case Format::kEtc2EacRgba8:
        case Format::kEtc2Rgb8: {
            const uint64_t bx = (w - 1ULL) / 4ULL + 1ULL;
            const uint64_t by = (h - 1ULL) / 4ULL + 1ULL;
            const uint64_t block_bytes = (format == Format::kEtc2Rgb8) ? 8ULL : 16ULL;
            total_bytes = bx * by * block_bytes;
            break;
        }
        default:
            return 0;
    }
    constexpr uint64_t kMaxSizeT = static_cast<uint64_t>(std::numeric_limits<size_t>::max());
    if (total_bytes > kMaxSizeT) {
        return 0;
    }
    return static_cast<size_t>(total_bytes);
}

int32_t mip_level_count(int32_t width, int32_t height) {
    int32_t m = std::max(width, height);
    if (m <= 1) return 1;
    int32_t levels = 1;
    while (m > 1) {
        m >>= 1;
        ++levels;
    }
    return levels;
}

void downsample_rgba_2x2(
    const uint8_t* src_rgba,
    int32_t src_w,
    int32_t src_h,
    uint8_t* dst_rgba,
    Usage usage) {
    const int32_t dst_w = std::max(1, src_w / 2);
    const int32_t dst_h = std::max(1, src_h / 2);
    const size_t src_stride = static_cast<size_t>(src_w) * 4;
    const size_t dst_stride = static_cast<size_t>(dst_w) * 4;

    if (usage == Usage::kSrgbColor) {
        const SrgbLuts& luts = srgb_luts();
        for (int32_t y = 0; y < dst_h; ++y) {
            const int32_t y0 = std::min(y * 2, src_h - 1);
            const int32_t y1 = std::min(y * 2 + 1, src_h - 1);
            const uint8_t* row0 = src_rgba + static_cast<size_t>(y0) * src_stride;
            const uint8_t* row1 = src_rgba + static_cast<size_t>(y1) * src_stride;
            uint8_t* out = dst_rgba + static_cast<size_t>(y) * dst_stride;
            for (int32_t x = 0; x < dst_w; ++x) {
                const int32_t x0 = std::min(x * 2, src_w - 1);
                const int32_t x1 = std::min(x * 2 + 1, src_w - 1);
                const uint8_t* p00 = row0 + static_cast<size_t>(x0) * 4;
                const uint8_t* p10 = row0 + static_cast<size_t>(x1) * 4;
                const uint8_t* p01 = row1 + static_cast<size_t>(x0) * 4;
                const uint8_t* p11 = row1 + static_cast<size_t>(x1) * 4;
                uint8_t* d = out + static_cast<size_t>(x) * 4;
                for (int c = 0; c < 3; ++c) {
                    const int32_t avg_lin = (static_cast<int32_t>(luts.to_linear[p00[c]]) +
                                             luts.to_linear[p10[c]] +
                                             luts.to_linear[p01[c]] +
                                             luts.to_linear[p11[c]] + 2) >> 2;
                    d[c] = luts.to_srgb[clamp_i32(avg_lin, 0, kLinearLutMax)];
                }
                d[3] = clamp_u8((static_cast<int32_t>(p00[3]) + p10[3] + p01[3] + p11[3] + 2) >> 2);
            }
        }
        return;
    }

    if (usage == Usage::kTangentNormal) {
        constexpr float kScaleToSigned = 2.0f / 255.0f;
        for (int32_t y = 0; y < dst_h; ++y) {
            const int32_t y0 = std::min(y * 2, src_h - 1);
            const int32_t y1 = std::min(y * 2 + 1, src_h - 1);
            const uint8_t* row0 = src_rgba + static_cast<size_t>(y0) * src_stride;
            const uint8_t* row1 = src_rgba + static_cast<size_t>(y1) * src_stride;
            uint8_t* out = dst_rgba + static_cast<size_t>(y) * dst_stride;
            for (int32_t x = 0; x < dst_w; ++x) {
                const int32_t x0 = std::min(x * 2, src_w - 1);
                const int32_t x1 = std::min(x * 2 + 1, src_w - 1);
                const uint8_t* p00 = row0 + static_cast<size_t>(x0) * 4;
                const uint8_t* p10 = row0 + static_cast<size_t>(x1) * 4;
                const uint8_t* p01 = row1 + static_cast<size_t>(x0) * 4;
                const uint8_t* p11 = row1 + static_cast<size_t>(x1) * 4;
                float nx = (static_cast<float>(static_cast<int32_t>(p00[0]) + p10[0] + p01[0] + p11[0]) * kScaleToSigned - 4.0f) * 0.25f;
                float ny = (static_cast<float>(static_cast<int32_t>(p00[1]) + p10[1] + p01[1] + p11[1]) * kScaleToSigned - 4.0f) * 0.25f;
                float nz = (static_cast<float>(static_cast<int32_t>(p00[2]) + p10[2] + p01[2] + p11[2]) * kScaleToSigned - 4.0f) * 0.25f;
                const float len_sq = nx * nx + ny * ny + nz * nz;
                if (len_sq < 1e-4f) {
                    nx = 0.0f;
                    ny = 0.0f;
                    nz = 1.0f;
                } else {
                    const float inv_len = 1.0f / std::sqrt(len_sq);
                    nx *= inv_len;
                    ny *= inv_len;
                    nz *= inv_len;
                }
                uint8_t* d = out + static_cast<size_t>(x) * 4;
                d[0] = clamp_u8(static_cast<int32_t>(std::lround((nx * 0.5f + 0.5f) * 255.0f)));
                d[1] = clamp_u8(static_cast<int32_t>(std::lround((ny * 0.5f + 0.5f) * 255.0f)));
                d[2] = clamp_u8(static_cast<int32_t>(std::lround((nz * 0.5f + 0.5f) * 255.0f)));
                d[3] = clamp_u8((static_cast<int32_t>(p00[3]) + p10[3] + p01[3] + p11[3] + 2) >> 2);
            }
        }
        return;
    }

    for (int32_t y = 0; y < dst_h; ++y) {
        const int32_t y0 = std::min(y * 2, src_h - 1);
        const int32_t y1 = std::min(y * 2 + 1, src_h - 1);
        const uint8_t* row0 = src_rgba + static_cast<size_t>(y0) * src_stride;
        const uint8_t* row1 = src_rgba + static_cast<size_t>(y1) * src_stride;
        uint8_t* out = dst_rgba + static_cast<size_t>(y) * dst_stride;

        int32_t x = 0;
#if LINKPOINT_HAVE_NEON
        if (src_w >= 8 && (src_w & 1) == 0) {
            for (; x + 4 <= dst_w; x += 4) {
                const uint32_t* p0 = reinterpret_cast<const uint32_t*>(row0 + static_cast<size_t>(x) * 8);
                const uint32_t* p1 = reinterpret_cast<const uint32_t*>(row1 + static_cast<size_t>(x) * 8);
                uint32x4x2_t r0_pair = vld2q_u32(p0);
                uint32x4x2_t r1_pair = vld2q_u32(p1);
                uint8x16_t h0 = vrhaddq_u8(
                    vreinterpretq_u8_u32(r0_pair.val[0]),
                    vreinterpretq_u8_u32(r0_pair.val[1]));
                uint8x16_t h1 = vrhaddq_u8(
                    vreinterpretq_u8_u32(r1_pair.val[0]),
                    vreinterpretq_u8_u32(r1_pair.val[1]));
                uint8x16_t avg = vrhaddq_u8(h0, h1);
                vst1q_u8(out + static_cast<size_t>(x) * 4, avg);
            }
        }
#endif
        for (; x < dst_w; ++x) {
            const int32_t x0 = std::min(x * 2, src_w - 1);
            const int32_t x1 = std::min(x * 2 + 1, src_w - 1);
            const uint8_t* p00 = row0 + static_cast<size_t>(x0) * 4;
            const uint8_t* p10 = row0 + static_cast<size_t>(x1) * 4;
            const uint8_t* p01 = row1 + static_cast<size_t>(x0) * 4;
            const uint8_t* p11 = row1 + static_cast<size_t>(x1) * 4;
            uint8_t* d = out + static_cast<size_t>(x) * 4;
            for (int c = 0; c < 4; ++c) {
                d[c] = clamp_u8((static_cast<int32_t>(p00[c]) + p10[c] + p01[c] + p11[c] + 2) >> 2);
            }
        }
    }
}

bool compress_level_rgba(
    const uint8_t* rgba_top_down,
    int32_t width,
    int32_t height,
    Format format,
    uint8_t* out_blocks,
    size_t out_capacity) {
    if (rgba_top_down == nullptr || out_blocks == nullptr || width <= 0 || height <= 0) {
        return false;
    }
    const size_t required = compressed_level_bytes(width, height, format);
    if (required == 0 || out_capacity < required) {
        return false;
    }

    if (format == Format::kRgba8) {
        std::memcpy(out_blocks, rgba_top_down, required);
        return true;
    }
    if (format == Format::kRg8) {
        const size_t pixels = static_cast<size_t>(width) * static_cast<size_t>(height);
        for (size_t i = 0; i < pixels; ++i) {
            out_blocks[i * 2 + 0] = rgba_top_down[i * 4 + 0];
            out_blocks[i * 2 + 1] = rgba_top_down[i * 4 + 1];
        }
        return true;
    }

    const int32_t bx_count = (width - 1) / 4 + 1;
    const int32_t by_count = (height - 1) / 4 + 1;
    const size_t block_bytes = (format == Format::kEtc2Rgb8) ? 8 : 16;

    uint8_t block[64];
    uint8_t* dst = out_blocks;
    for (int32_t by = 0; by < by_count; ++by) {
        for (int32_t bx = 0; bx < bx_count; ++bx) {
            extract_block_4x4(rgba_top_down, width, height, bx, by, block);
            switch (format) {
                case Format::kAstc4x4:
                    encode_astc4x4_block(block, dst);
                    break;
                case Format::kEtc2EacRgba8:
                    encode_etc2_eac_rgba8_block(block, dst);
                    break;
                case Format::kEtc2Rgb8:
                    encode_etc2_rgb8_block(block, dst);
                    break;
                case Format::kRgba8:
                case Format::kRg8:
                    return false;
            }
            dst += block_bytes;
        }
    }
    return true;
}

}  // namespace linkpoint::texcomp
