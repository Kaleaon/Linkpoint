#include "linkpoint_j2k.h"

#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <string>
#include <vector>

namespace fs = std::filesystem;

namespace {

bool read_file(const fs::path& path, std::vector<uint8_t>* out) {
    std::ifstream in(path, std::ios::binary | std::ios::ate);
    if (!in) return false;
    const auto sz = in.tellg();
    if (sz < 0) return false;
    out->resize(static_cast<size_t>(sz));
    in.seekg(0);
    return static_cast<bool>(in.read(reinterpret_cast<char*>(out->data()), sz));
}

struct Pnm {
    int32_t width = 0;
    int32_t height = 0;
    int32_t components = 0;
    std::vector<uint8_t> data;
};

bool read_pnm(const fs::path& path, Pnm* out) {
    std::vector<uint8_t> buf;
    if (!read_file(path, &buf)) return false;
    size_t p = 0;
    auto next_token = [&]() -> std::string {
        while (p < buf.size() && std::isspace(buf[p])) ++p;
        size_t s = p;
        while (p < buf.size() && !std::isspace(buf[p])) ++p;
        return std::string(reinterpret_cast<const char*>(buf.data() + s), p - s);
    };
    std::string magic = next_token();
    out->width = std::stoi(next_token());
    out->height = std::stoi(next_token());
    (void)next_token();  // maxval
    if (p < buf.size()) ++p;  // single whitespace byte
    out->components = (magic == "P6") ? 3 : 1;
    out->data.assign(buf.begin() + static_cast<std::ptrdiff_t>(p), buf.end());
    return true;
}

fs::path find_reference(const fs::path& dir, const std::string& stem) {
    fs::path ppm = dir / (stem + ".ppm");
    if (fs::exists(ppm)) return ppm;
    fs::path pgm = dir / (stem + ".pgm");
    if (fs::exists(pgm)) return pgm;
    return {};
}

bool check_fixture(const fs::path& dir, const std::string& name, const std::string& suffix, int32_t discard) {
    fs::path ref_path = find_reference(dir, name + suffix);
    if (ref_path.empty()) {
        std::cerr << "FAIL: missing reference for " << name << suffix << "\n";
        return false;
    }
    Pnm ref;
    if (!read_pnm(ref_path, &ref)) {
        std::cerr << "FAIL: could not read reference " << ref_path << "\n";
        return false;
    }
    std::vector<uint8_t> j2k;
    if (!read_file(dir / (name + ".j2k"), &j2k)) {
        std::cerr << "FAIL: could not read " << name << ".j2k\n";
        return false;
    }
    linkpoint::j2k::DecodedImage img;
    const auto status = linkpoint::j2k::decode_j2k(
        j2k.data(), j2k.size(), discard, 16LL * 1024 * 1024, &img);
    if (status != linkpoint::j2k::Status::kOk) {
        std::cerr << "FAIL: " << name << suffix << " decode status=" << static_cast<int>(status) << "\n";
        return false;
    }
    if (img.width != ref.width || img.height != ref.height || img.components != ref.components) {
        std::cerr << "FAIL: " << name << suffix << " dims mismatch got "
                  << img.width << "x" << img.height << "x" << img.components
                  << " expected " << ref.width << "x" << ref.height << "x" << ref.components << "\n";
        return false;
    }
    if (img.data.size() != ref.data.size()) {
        std::cerr << "FAIL: " << name << suffix << " byte size mismatch\n";
        return false;
    }
    int max_diff = 0;
    uint64_t sum_diff = 0;
    for (size_t i = 0; i < img.data.size(); ++i) {
        int d = std::abs(static_cast<int>(img.data[i]) - static_cast<int>(ref.data[i]));
        if (d > max_diff) max_diff = d;
        sum_diff += static_cast<uint64_t>(d);
    }
    const double mean_diff = static_cast<double>(sum_diff) / static_cast<double>(img.data.size());
    if (max_diff > 1) {
        std::cerr << "FAIL: " << name << suffix << " max_diff=" << max_diff
                  << " mean_diff=" << mean_diff << "\n";
        return false;
    }
    return true;
}

std::vector<uint8_t> make_jp2_box(const char type[4], const std::vector<uint8_t>& payload) {
    uint32_t len = static_cast<uint32_t>(payload.size() + 8);
    std::vector<uint8_t> out(8 + payload.size());
    out[0] = static_cast<uint8_t>((len >> 24) & 0xFF);
    out[1] = static_cast<uint8_t>((len >> 16) & 0xFF);
    out[2] = static_cast<uint8_t>((len >> 8) & 0xFF);
    out[3] = static_cast<uint8_t>(len & 0xFF);
    std::memcpy(out.data() + 4, type, 4);
    std::memcpy(out.data() + 8, payload.data(), payload.size());
    return out;
}

void push_be16(std::vector<uint8_t>& out, uint16_t v) {
    out.push_back(static_cast<uint8_t>((v >> 8) & 0xFF));
    out.push_back(static_cast<uint8_t>(v & 0xFF));
}

void push_be32(std::vector<uint8_t>& out, uint32_t v) {
    out.push_back(static_cast<uint8_t>((v >> 24) & 0xFF));
    out.push_back(static_cast<uint8_t>((v >> 16) & 0xFF));
    out.push_back(static_cast<uint8_t>((v >> 8) & 0xFF));
    out.push_back(static_cast<uint8_t>(v & 0xFF));
}

std::vector<uint8_t> make_siz_codestream(
    uint32_t xsiz,
    uint32_t ysiz,
    uint32_t xosiz,
    uint32_t yosiz,
    uint32_t xtsiz,
    uint32_t ytsiz,
    uint32_t xtosiz,
    uint32_t ytosiz,
    uint16_t csiz,
    uint8_t prec,
    uint8_t dx,
    uint8_t dy,
    uint16_t table_entries = 0xFFFF) {
    const uint16_t entries = (table_entries == 0xFFFF) ? csiz : table_entries;
    const uint16_t lsiz = static_cast<uint16_t>(38u + entries * 3u);
    std::vector<uint8_t> out;
    push_be16(out, 0xFF4F);  // SOC
    push_be16(out, 0xFF51);  // SIZ
    push_be16(out, lsiz);
    push_be16(out, 0);       // Rsiz
    push_be32(out, xsiz);
    push_be32(out, ysiz);
    push_be32(out, xosiz);
    push_be32(out, yosiz);
    push_be32(out, xtsiz);
    push_be32(out, ytsiz);
    push_be32(out, xtosiz);
    push_be32(out, ytosiz);
    push_be16(out, csiz);
    for (uint16_t i = 0; i < entries; ++i) {
        out.push_back(static_cast<uint8_t>((prec - 1u) & 0x7Fu));
        out.push_back(dx);
        out.push_back(dy);
    }
    push_be16(out, 0xFFD9);  // EOC
    return out;
}

}  // namespace

int main(int argc, char** argv) {
    fs::path corpus_dir = (argc > 1)
        ? fs::path(argv[1])
        : fs::path("core/src/test/resources/j2k");
    if (!fs::exists(corpus_dir)) {
        std::cerr << "FAIL: corpus dir not found: " << corpus_dir << "\n";
        return 1;
    }

    int checked = 0;
    int failures = 0;
    for (const auto& entry : fs::directory_iterator(corpus_dir)) {
        if (entry.path().extension() != ".j2k") continue;
        std::string name = entry.path().stem().string();
        ++checked;
        if (!check_fixture(corpus_dir, name, "", 0)) {
            ++failures;
        }
    }
    if (checked < 30) {
        std::cerr << "FAIL: expected >= 30 fixtures, found " << checked << "\n";
        return 1;
    }

    // Reduced-resolution discard levels (cp_reduce).
    for (const char* name : {"rev5", "irrev5", "tiles", "prog_rpcl"}) {
        for (int d = 1; d <= 2; ++d) {
            if (!check_fixture(corpus_dir, name, ".reduce" + std::to_string(d), d)) {
                ++failures;
            }
        }
    }

    // Excessive discardLevels must clamp cleanly rather than failing.
    {
        std::vector<uint8_t> rev5;
        if (!read_file(corpus_dir / "rev5.j2k", &rev5)) return 1;
        linkpoint::j2k::DecodedImage clamped;
        const auto st = linkpoint::j2k::decode_j2k(
            rev5.data(), rev5.size(), 12, 16LL * 1024 * 1024, &clamped);
        if (st != linkpoint::j2k::Status::kOk || clamped.width <= 0 || clamped.height <= 0) {
            std::cerr << "FAIL: excessive discardLevels should clamp cleanly\n";
            ++failures;
        }
    }

    // JP2 wrapper extraction must match raw codestream byte-for-byte.
    {
        std::vector<uint8_t> cs;
        if (!read_file(corpus_dir / "rev5.j2k", &cs)) return 1;
        std::vector<uint8_t> jp2;
        auto b1 = make_jp2_box("jP  ", {0x0d, 0x0a, 0x87, 0x0a});
        auto b2 = make_jp2_box("ftyp", {'j', 'p', '2', ' ', 0, 0, 0, 0, 0, 0, 0, 0});
        auto b3 = make_jp2_box("jp2c", cs);
        jp2.insert(jp2.end(), b1.begin(), b1.end());
        jp2.insert(jp2.end(), b2.begin(), b2.end());
        jp2.insert(jp2.end(), b3.begin(), b3.end());

        linkpoint::j2k::DecodedImage a, b;
        if (linkpoint::j2k::decode_j2k(jp2.data(), jp2.size(), 0, 16LL * 1024 * 1024, &a) != linkpoint::j2k::Status::kOk ||
            linkpoint::j2k::decode_j2k(cs.data(), cs.size(), 0, 16LL * 1024 * 1024, &b) != linkpoint::j2k::Status::kOk ||
            a.data != b.data) {
            std::cerr << "FAIL: JP2 wrapper output mismatch\n";
            ++failures;
        }
    }

    // maxSourcePixels enforcement before decode buffer allocation.
    {
        std::vector<uint8_t> rev5;
        if (!read_file(corpus_dir / "rev5.j2k", &rev5)) return 1;
        // rev5.j2k is 61x37 = 2257 pixels.
        linkpoint::j2k::DecodedImage img;
        const auto st = linkpoint::j2k::decode_j2k(rev5.data(), rev5.size(), 0, 2256, &img);
        if (st != linkpoint::j2k::Status::kImageTooLarge) {
            std::cerr << "FAIL: expected kImageTooLarge for maxSourcePixels=2256, got "
                      << static_cast<int>(st) << "\n";
            ++failures;
        }
    }

    // Crafted hostile SIZ headers must be rejected BEFORE opj_read_header() allocates memory.
    {
        auto expect_status = [&](const char* label, const std::vector<uint8_t>& cs,
                                 int64_t max_pixels, linkpoint::j2k::Status expected) {
            linkpoint::j2k::DecodedImage img;
            const auto st = linkpoint::j2k::decode_j2k(cs.data(), cs.size(), 0, max_pixels, &img);
            if (st != expected) {
                std::cerr << "FAIL: " << label << " expected status=" << static_cast<int>(expected)
                          << " got " << static_cast<int>(st) << "\n";
                ++failures;
            }
        };

        constexpr int64_t kDefaultMaxPixels = 16LL * 1024 * 1024;

        // Tile count > 4096 (65x65 = 4225 tiles, and 128x128 with 1x1 tiles = 16384 tiles).
        expect_status(
            "too many tiles (65x65)",
            make_siz_codestream(65, 65, 0, 0, 1, 1, 0, 0, 3, 8, 1, 1),
            kDefaultMaxPixels,
            linkpoint::j2k::Status::kUnsupported);
        expect_status(
            "too many tiles (128x128 1x1)",
            make_siz_codestream(128, 128, 0, 0, 1, 1, 0, 0, 3, 8, 1, 1),
            kDefaultMaxPixels,
            linkpoint::j2k::Status::kUnsupported);

        // Invalid component counts (0, 5, and huge 65535 with short table).
        expect_status(
            "0 components",
            make_siz_codestream(64, 64, 0, 0, 64, 64, 0, 0, 0, 8, 1, 1, 0),
            kDefaultMaxPixels,
            linkpoint::j2k::Status::kUnsupported);
        expect_status(
            "5 components",
            make_siz_codestream(64, 64, 0, 0, 64, 64, 0, 0, 5, 8, 1, 1),
            kDefaultMaxPixels,
            linkpoint::j2k::Status::kUnsupported);
        expect_status(
            "65535 components",
            make_siz_codestream(64, 64, 0, 0, 64, 64, 0, 0, 65535, 8, 1, 1, 3),
            kDefaultMaxPixels,
            linkpoint::j2k::Status::kUnsupported);

        // Invalid precision (> 16) and sub-sampled components (dx != 1 or dy != 1).
        expect_status(
            "precision 17",
            make_siz_codestream(64, 64, 0, 0, 64, 64, 0, 0, 3, 17, 1, 1),
            kDefaultMaxPixels,
            linkpoint::j2k::Status::kUnsupported);
        expect_status(
            "subsampled dx=2",
            make_siz_codestream(64, 64, 0, 0, 64, 64, 0, 0, 3, 8, 2, 1),
            kDefaultMaxPixels,
            linkpoint::j2k::Status::kUnsupported);
        expect_status(
            "subsampled dy=2",
            make_siz_codestream(64, 64, 0, 0, 64, 64, 0, 0, 3, 8, 1, 2),
            kDefaultMaxPixels,
            linkpoint::j2k::Status::kUnsupported);

        // Oversized pixel dimensions including 32-bit overflow-provoking dimensions.
        expect_status(
            "oversized 5000x5000",
            make_siz_codestream(5000, 5000, 0, 0, 5000, 5000, 0, 0, 3, 8, 1, 1),
            kDefaultMaxPixels,
            linkpoint::j2k::Status::kImageTooLarge);
        expect_status(
            "32-bit overflow 65536x65536",
            make_siz_codestream(65536, 65536, 0, 0, 65536, 65536, 0, 0, 3, 8, 1, 1),
            kDefaultMaxPixels,
            linkpoint::j2k::Status::kImageTooLarge);
        expect_status(
            "extreme 0x7FFFFFFFx0x7FFFFFFF",
            make_siz_codestream(0x7FFFFFFFu, 0x7FFFFFFFu, 0, 0, 0x7FFFFFFFu, 0x7FFFFFFFu, 0, 0, 3, 8, 1, 1),
            kDefaultMaxPixels,
            linkpoint::j2k::Status::kImageTooLarge);

        // Invalid SIZ geometry.
        expect_status(
            "zero tile size",
            make_siz_codestream(64, 64, 0, 0, 0, 64, 0, 0, 3, 8, 1, 1),
            kDefaultMaxPixels,
            linkpoint::j2k::Status::kInvalidInput);
        expect_status(
            "xosiz >= xsiz",
            make_siz_codestream(64, 64, 64, 0, 64, 64, 0, 0, 3, 8, 1, 1),
            kDefaultMaxPixels,
            linkpoint::j2k::Status::kInvalidInput);
    }

    // Invalid inputs must fail cleanly without crashing.
    {
        const uint8_t bad[] = {1, 2, 3, 4, 5, 6, 7, 8, 9};
        linkpoint::j2k::DecodedImage img;
        if (linkpoint::j2k::decode_j2k(bad, sizeof(bad), 0, 16LL * 1024 * 1024, &img) == linkpoint::j2k::Status::kOk) {
            std::cerr << "FAIL: invalid bytes decoded as ok\n";
            ++failures;
        }
    }

    if (failures > 0) {
        std::cerr << "linkpoint_j2k_test FAILED with " << failures << " failure(s)\n";
        return 1;
    }
    std::cout << "linkpoint_j2k_test OK (" << checked << " corpus fixtures + reduce1/2 + JP2 + maxSourcePixels + SIZ validation)\n";
    return 0;
}
