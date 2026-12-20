#ifndef LINKPOINT_J2K_H_
#define LINKPOINT_J2K_H_

#include <cstddef>
#include <cstdint>
#include <vector>

namespace linkpoint::j2k {

enum class Status : int32_t {
    kOk = 0,
    kInvalidInput = 1,
    kImageTooLarge = 2,
    kUnsupported = 3,
    kDecodeError = 4,
};

struct DecodedImage {
    int32_t width = 0;
    int32_t height = 0;
    int32_t components = 0;
    std::vector<uint8_t> data;
};

/**
 * Decode a raw JPEG 2000 codestream or JP2 container using OpenJPEG.
 *
 * Enforces [max_source_pixels] from the SIZ header before allocating any tile or
 * pixel decode buffers, returning [Status::kImageTooLarge] if exceeded.
 * [discard_levels] maps to OpenJPEG's `cp_reduce` (each level halves width/height).
 */
Status decode_j2k(
    const uint8_t* bytes,
    size_t size,
    int32_t discard_levels,
    int64_t max_source_pixels,
    DecodedImage* out);

}  // namespace linkpoint::j2k

#endif  // LINKPOINT_J2K_H_
