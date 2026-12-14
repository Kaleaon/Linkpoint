#include "linkpoint_texcomp.h"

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

}  // namespace

int main() {
    test_opposing_channel_opaque_block();
    test_opposing_channel_alpha_block();
    test_uniform_void_extent_fast_path();
    std::printf("All linkpoint_texcomp ASTC PCA tests passed!\n");
    return 0;
}
