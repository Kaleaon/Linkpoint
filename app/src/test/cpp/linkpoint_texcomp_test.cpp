#include "linkpoint_texcomp.h"

#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>

namespace {

uint64_t load_le64(const uint8_t* src) {
    uint64_t v = 0;
    for (int i = 0; i < 8; ++i) {
        v |= static_cast<uint64_t>(src[i]) << (i * 8);
    }
    return v;
}

uint64_t reverse_bits_u64(uint64_t v) {
    v = ((v >> 1) & 0x5555555555555555ULL) | ((v & 0x5555555555555555ULL) << 1);
    v = ((v >> 2) & 0x3333333333333333ULL) | ((v & 0x3333333333333333ULL) << 2);
    v = ((v >> 4) & 0x0F0F0F0F0F0F0F0FULL) | ((v & 0x0F0F0F0F0F0F0F0FULL) << 4);
    v = ((v >> 8) & 0x00FF00FF00FF00FFULL) | ((v & 0x00FF00FF00FF00FFULL) << 8);
    v = ((v >> 16) & 0x0000FFFF0000FFFFULL) | ((v & 0x0000FFFF0000FFFFULL) << 16);
    return (v >> 32) | (v << 32);
}

#define CHECK(cond, msg)                                                      \
    do {                                                                      \
        if (!(cond)) {                                                        \
            std::fprintf(stderr, "FAIL (%s:%d): %s\n", __FILE__, __LINE__, msg); \
            std::exit(1);                                                     \
        }                                                                     \
    } while (0)

void test_opposing_channel_opaque_block() {
    uint8_t block[64];
    for (int i = 0; i < 16; ++i) {
        uint8_t* p = block + i * 4;
        if (i < 8) {
            p[0] = 200;
            p[1] = 55;
            p[2] = 128;
            p[3] = 255;
        } else {
            p[0] = 55;
            p[1] = 200;
            p[2] = 128;
            p[3] = 255;
        }
    }

    uint8_t out[16] = {};
    CHECK(
        linkpoint::texcomp::compress_level_rgba(
            block, 4, 4, linkpoint::texcomp::Format::kAstc4x4, out, sizeof(out)),
        "compress_level_rgba succeeded for opposing-channel opaque block");

    const uint64_t lo = load_le64(out);
    const uint64_t hi = load_le64(out + 8);

    // Block mode 0x053, CEM 8 (LDR RGB direct).
    CHECK((lo & 0x7FFULL) == 0x053ULL, "expected opaque ASTC block mode 0x053");
    CHECK(((lo >> 13) & 0xFULL) == 8ULL, "expected CEM 8");

    const uint8_t e0_r = static_cast<uint8_t>((lo >> 17) & 0xFFULL);
    const uint8_t e1_r = static_cast<uint8_t>((lo >> 25) & 0xFFULL);
    const uint8_t e0_g = static_cast<uint8_t>((lo >> 33) & 0xFFULL);
    const uint8_t e1_g = static_cast<uint8_t>((lo >> 41) & 0xFFULL);
    const uint8_t e0_b = static_cast<uint8_t>((lo >> 49) & 0xFFULL);
    const uint8_t e1_b = static_cast<uint8_t>(((lo >> 57) & 0x7FULL) | ((hi & 1ULL) << 7));

    CHECK(e0_r != e1_r && e0_g != e1_g, "opposing-channel block must produce distinct R/G endpoints");
    CHECK((e0_r == 200 && e0_g == 55 && e1_r == 55 && e1_g == 200) ||
              (e0_r == 55 && e0_g == 200 && e1_r == 200 && e1_g == 55),
          "endpoints must match the two opposing colors");
    CHECK(e0_b == 128 && e1_b == 128, "blue channel preserved");
    CHECK(static_cast<int>(e1_r) + e1_g + e1_b >= static_cast<int>(e0_r) + e0_g + e0_b,
          "blue-contraction invariant s1 >= s0 preserved");

    const uint64_t weights_lsb = reverse_bits_u64(hi & 0xFFFFFFFFFFFF0000ULL);
    CHECK(weights_lsb != 0ULL, "opposing-channel block must produce non-zero weights");

    int zero_count = 0;
    int max_count = 0;
    for (int i = 0; i < 16; ++i) {
        const uint32_t w = static_cast<uint32_t>((weights_lsb >> (i * 3)) & 7ULL);
        if (w == 0) ++zero_count;
        if (w == 7) ++max_count;
    }
    CHECK(zero_count == 8 && max_count == 8, "half of pixels should map to weight 0 and half to weight 7");
}

void test_opposing_channel_alpha_block() {
    uint8_t block[64];
    for (int i = 0; i < 16; ++i) {
        uint8_t* p = block + i * 4;
        if ((i & 1) == 0) {
            p[0] = 200;
            p[1] = 55;
            p[2] = 128;
            p[3] = 220;
        } else {
            p[0] = 55;
            p[1] = 200;
            p[2] = 128;
            p[3] = 40;
        }
    }

    uint8_t out[16] = {};
    CHECK(
        linkpoint::texcomp::compress_level_rgba(
            block, 4, 4, linkpoint::texcomp::Format::kAstc4x4, out, sizeof(out)),
        "compress_level_rgba succeeded for opposing-channel alpha block");

    const uint64_t lo = load_le64(out);
    const uint64_t hi = load_le64(out + 8);
    CHECK((lo & 0x7FFULL) == 0x042ULL, "expected alpha ASTC block mode 0x042");
    CHECK(((lo >> 13) & 0xFULL) == 12ULL, "expected CEM 12");

    const uint8_t e0_r = static_cast<uint8_t>((lo >> 17) & 0xFFULL);
    const uint8_t e1_r = static_cast<uint8_t>((lo >> 25) & 0xFFULL);
    const uint8_t e0_a = static_cast<uint8_t>((hi >> 1) & 0xFFULL);
    const uint8_t e1_a = static_cast<uint8_t>((hi >> 9) & 0xFFULL);
    CHECK(e0_r != e1_r && e0_a != e1_a, "alpha opposing-channel block must produce distinct RGBA endpoints");

    const uint64_t weights_lsb = reverse_bits_u64(hi & 0xFFFFFFFF00000000ULL);
    CHECK(weights_lsb != 0ULL, "alpha opposing-channel block must produce non-zero weights");
}

void test_uniform_void_extent_fast_path() {
    uint8_t block[64];
    for (int i = 0; i < 16; ++i) {
        block[i * 4 + 0] = 42;
        block[i * 4 + 1] = 128;
        block[i * 4 + 2] = 200;
        block[i * 4 + 3] = 255;
    }

    uint8_t out[16] = {};
    CHECK(
        linkpoint::texcomp::compress_level_rgba(
            block, 4, 4, linkpoint::texcomp::Format::kAstc4x4, out, sizeof(out)),
        "compress_level_rgba succeeded for uniform block");

    CHECK(out[0] == 0xFC && out[1] == 0xFD, "uniform block must use void-extent fast path");
    CHECK(out[8] == 42 && out[10] == 128 && out[12] == 200 && out[14] == 255,
          "void-extent block must preserve exact RGBA color");
}

void test_srgb_checkerboard_downsample() {
    // 4x4 0/255 sRGB checkerboard with varying alpha (0 and 255 -> linear avg 128).
    uint8_t src[4 * 4 * 4];
    for (int y = 0; y < 4; ++y) {
        for (int x = 0; x < 4; ++x) {
            const uint8_t v = ((x + y) & 1) == 0 ? 0 : 255;
            uint8_t* p = src + (y * 4 + x) * 4;
            p[0] = v;
            p[1] = v;
            p[2] = v;
            p[3] = v;
        }
    }
    uint8_t dst[2 * 2 * 4] = {};
    linkpoint::texcomp::downsample_rgba_2x2(src, 4, 4, dst, linkpoint::texcomp::Usage::kSrgbColor);

    for (int i = 0; i < 4; ++i) {
        const uint8_t* p = dst + i * 4;
        CHECK(std::abs(static_cast<int>(p[0]) - 188) <= 1, "sRGB mip 1 R must be 188 (+/- 1)");
        CHECK(std::abs(static_cast<int>(p[1]) - 188) <= 1, "sRGB mip 1 G must be 188 (+/- 1)");
        CHECK(std::abs(static_cast<int>(p[2]) - 188) <= 1, "sRGB mip 1 B must be 188 (+/- 1)");
        CHECK(std::abs(static_cast<int>(p[3]) - 128) <= 1, "sRGB mip 1 alpha must average linearly to 128");
    }

    // Verify linear usage keeps linear box average (128).
    uint8_t lin_dst[2 * 2 * 4] = {};
    linkpoint::texcomp::downsample_rgba_2x2(src, 4, 4, lin_dst, linkpoint::texcomp::Usage::kLinearData);
    for (int i = 0; i < 4; ++i) {
        const uint8_t* p = lin_dst + i * 4;
        CHECK(std::abs(static_cast<int>(p[0]) - 128) <= 1, "linear mip 1 R must be 128");
        CHECK(std::abs(static_cast<int>(p[1]) - 128) <= 1, "linear mip 1 G must be 128");
        CHECK(std::abs(static_cast<int>(p[2]) - 128) <= 1, "linear mip 1 B must be 128");
        CHECK(std::abs(static_cast<int>(p[3]) - 128) <= 1, "linear mip 1 A must be 128");
    }
}

void test_tangent_normal_downsample_renormalizes_and_preserves_alpha() {
    // 4x4 alternating +/-45 degree tangent normals around Y:
    // +45 deg: (sin 45, 0, cos 45) = (0.7071, 0, 0.7071) -> (218, 128, 218)
    // -45 deg: (-0.7071, 0, 0.7071) -> (37, 128, 218)
    // Alpha alternates 60 / 180 -> linear average 120.
    uint8_t src[4 * 4 * 4];
    for (int y = 0; y < 4; ++y) {
        for (int x = 0; x < 4; ++x) {
            const bool pos = ((x + y) & 1) == 0;
            uint8_t* p = src + (y * 4 + x) * 4;
            p[0] = pos ? 218 : 37;
            p[1] = 128;
            p[2] = 218;
            p[3] = pos ? 60 : 180;
        }
    }
    uint8_t dst[2 * 2 * 4] = {};
    linkpoint::texcomp::downsample_rgba_2x2(src, 4, 4, dst, linkpoint::texcomp::Usage::kTangentNormal);

    for (int i = 0; i < 4; ++i) {
        const uint8_t* p = dst + i * 4;
        const float nx = static_cast<float>(p[0]) * (2.0f / 255.0f) - 1.0f;
        const float ny = static_cast<float>(p[1]) * (2.0f / 255.0f) - 1.0f;
        const float nz = static_cast<float>(p[2]) * (2.0f / 255.0f) - 1.0f;
        const float len = std::sqrt(nx * nx + ny * ny + nz * nz);
        CHECK(std::fabs(len - 1.0f) <= 0.02f, "tangent normal mip 1 must retain unit length (+/- 0.02)");
        CHECK(nz > 0.98f, "averaged +/-45 deg normal must point along +Z");
        CHECK(std::abs(static_cast<int>(p[3]) - 120) <= 1, "tangent normal alpha glossiness must average linearly");
    }

    // Degenerate opposing normals summing to zero must fall back to (0, 0, 1) -> (128, 128, 255).
    uint8_t cancel_src[2 * 2 * 4] = {
        255, 128, 128, 200,  // (+1, 0, 0)
          0, 128, 128, 200,  // (-1, 0, 0)
        255, 128, 128, 200,  // (+1, 0, 0)
          0, 128, 128, 200,  // (-1, 0, 0)
    };
    uint8_t cancel_dst[4] = {};
    linkpoint::texcomp::downsample_rgba_2x2(cancel_src, 2, 2, cancel_dst, linkpoint::texcomp::Usage::kTangentNormal);
    CHECK(cancel_dst[0] == 128 && cancel_dst[1] == 128 && cancel_dst[2] == 255,
          "zero-length normal fallback must produce (0, 0, 1)");
    CHECK(cancel_dst[3] == 200, "zero-length normal fallback must preserve alpha");
}

void test_rg8_and_rgba8_level_packing() {
    uint8_t src[2 * 2 * 4] = {
        10, 20, 30, 40,
        50, 60, 70, 80,
        90, 100, 110, 120,
        130, 140, 150, 160,
    };
    CHECK(linkpoint::texcomp::compressed_level_bytes(2, 2, linkpoint::texcomp::Format::kRg8) == 8,
          "RG8 2x2 must be 8 bytes");
    CHECK(linkpoint::texcomp::compressed_level_bytes(2, 2, linkpoint::texcomp::Format::kRgba8) == 16,
          "RGBA8 2x2 must be 16 bytes");

    uint8_t rg_out[8] = {};
    CHECK(linkpoint::texcomp::compress_level_rgba(src, 2, 2, linkpoint::texcomp::Format::kRg8, rg_out, sizeof(rg_out)),
          "RG8 pack succeeded");
    CHECK(rg_out[0] == 10 && rg_out[1] == 20 && rg_out[2] == 50 && rg_out[3] == 60 &&
              rg_out[4] == 90 && rg_out[5] == 100 && rg_out[6] == 130 && rg_out[7] == 140,
          "RG8 pack preserves R and G channels");

    uint8_t rgba_out[16] = {};
    CHECK(linkpoint::texcomp::compress_level_rgba(src, 2, 2, linkpoint::texcomp::Format::kRgba8, rgba_out, sizeof(rgba_out)),
          "RGBA8 pack succeeded");
    CHECK(std::memcmp(src, rgba_out, sizeof(src)) == 0, "RGBA8 pack preserves all 4 channels");
}

}  // namespace

int main() {
    test_opposing_channel_opaque_block();
    test_opposing_channel_alpha_block();
    test_uniform_void_extent_fast_path();
    test_srgb_checkerboard_downsample();
    test_tangent_normal_downsample_renormalizes_and_preserves_alpha();
    test_rg8_and_rgba8_level_packing();
    std::printf("All linkpoint_texcomp tests passed!\n");
    return 0;
}
