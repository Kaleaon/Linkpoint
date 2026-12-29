#include "linkpoint_texcomp.h"

#include <jni.h>
#include <algorithm>
#include <cstdint>
#include <limits>
#include <vector>

namespace {

using linkpoint::texcomp::Format;
using linkpoint::texcomp::Usage;

bool parse_format(jint wire_id, Format* out_format) {
    switch (wire_id) {
        case 0:
            *out_format = Format::kRgba8;
            return true;
        case 1:
            *out_format = Format::kAstc4x4;
            return true;
        case 2:
            *out_format = Format::kEtc2EacRgba8;
            return true;
        case 3:
            *out_format = Format::kEtc2Rgb8;
            return true;
        case 4:
            *out_format = Format::kRg8;
            return true;
        default:
            return false;
    }
}

bool parse_usage(jint wire_id, Usage* out_usage) {
    switch (wire_id) {
        case 0:
            *out_usage = Usage::kSrgbColor;
            return true;
        case 1:
            *out_usage = Usage::kLinearData;
            return true;
        case 2:
            *out_usage = Usage::kTangentNormal;
            return true;
        default:
            return false;
    }
}

bool is_block_compressed(Format format) {
    return format == Format::kAstc4x4 ||
           format == Format::kEtc2EacRgba8 ||
           format == Format::kEtc2Rgb8;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_app_linkpoint_viewer_world_NativeTextureCompressor_nativeIsAvailable(
    JNIEnv* /* env */,
    jobject /* thiz */) {
    return JNI_TRUE;
}

JNIEXPORT jobjectArray JNICALL
Java_app_linkpoint_viewer_world_NativeTextureCompressor_nativeCompressMipChain(
    JNIEnv* env,
    jobject /* thiz */,
    jbyteArray rgba_top_down,
    jint width,
    jint height,
    jint format_wire_id,
    jint usage_wire_id) {
    if (env == nullptr || rgba_top_down == nullptr || width <= 0 || height <= 0) {
        return nullptr;
    }

    try {
        Format format = Format::kAstc4x4;
        if (!parse_format(format_wire_id, &format)) {
            return nullptr;
        }
        Usage usage = Usage::kLinearData;
        if (!parse_usage(usage_wire_id, &usage)) {
            return nullptr;
        }
        // Never pass tangent-space normal maps through lossy 3-bit RGB block encoders.
        if (usage == Usage::kTangentNormal && is_block_compressed(format)) {
            return nullptr;
        }

        constexpr uint64_t kMaxJsize = static_cast<uint64_t>(std::numeric_limits<jsize>::max());
        constexpr uint64_t kMaxSizeT = static_cast<uint64_t>(std::numeric_limits<size_t>::max());
        const uint64_t expected_rgba_bytes_u64 =
            static_cast<uint64_t>(width) * static_cast<uint64_t>(height) * 4ULL;
        if (expected_rgba_bytes_u64 == 0 ||
            expected_rgba_bytes_u64 > kMaxJsize ||
            expected_rgba_bytes_u64 > kMaxSizeT) {
            return nullptr;
        }
        const jsize expected_rgba_bytes = static_cast<jsize>(expected_rgba_bytes_u64);
        if (env->GetArrayLength(rgba_top_down) < expected_rgba_bytes) {
            return nullptr;
        }

        jclass byte_array_cls = env->FindClass("[B");
        if (byte_array_cls == nullptr) {
            return nullptr;
        }

        const int32_t levels = linkpoint::texcomp::mip_level_count(width, height);
        jobjectArray result = env->NewObjectArray(levels, byte_array_cls, nullptr);
        env->DeleteLocalRef(byte_array_cls);
        if (result == nullptr) {
            return nullptr;
        }

        std::vector<uint8_t> cur_rgba(static_cast<size_t>(expected_rgba_bytes_u64));
        env->GetByteArrayRegion(
            rgba_top_down,
            0,
            expected_rgba_bytes,
            reinterpret_cast<jbyte*>(cur_rgba.data()));
        if (env->ExceptionCheck()) {
            return nullptr;
        }

        std::vector<uint8_t> next_rgba;
        std::vector<uint8_t> compressed_buf;

        int32_t cw = width;
        int32_t ch = height;
        for (int32_t level = 0; level < levels; ++level) {
            const size_t out_bytes = linkpoint::texcomp::compressed_level_bytes(cw, ch, format);
            if (out_bytes == 0 || static_cast<uint64_t>(out_bytes) > kMaxJsize) {
                return nullptr;
            }
            compressed_buf.resize(out_bytes);
            if (!linkpoint::texcomp::compress_level_rgba(
                    cur_rgba.data(), cw, ch, format, compressed_buf.data(), compressed_buf.size())) {
                return nullptr;
            }

            const jsize out_bytes_jsize = static_cast<jsize>(out_bytes);
            jbyteArray level_arr = env->NewByteArray(out_bytes_jsize);
            if (level_arr == nullptr) {
                return nullptr;
            }
            env->SetByteArrayRegion(
                level_arr,
                0,
                out_bytes_jsize,
                reinterpret_cast<const jbyte*>(compressed_buf.data()));
            env->SetObjectArrayElement(result, level, level_arr);
            env->DeleteLocalRef(level_arr);
            if (env->ExceptionCheck()) {
                return nullptr;
            }

            if (level + 1 < levels) {
                const int32_t nw = std::max(1, cw / 2);
                const int32_t nh = std::max(1, ch / 2);
                const uint64_t next_rgba_bytes_u64 =
                    static_cast<uint64_t>(nw) * static_cast<uint64_t>(nh) * 4ULL;
                if (next_rgba_bytes_u64 == 0 || next_rgba_bytes_u64 > kMaxSizeT) {
                    return nullptr;
                }
                next_rgba.resize(static_cast<size_t>(next_rgba_bytes_u64));
                linkpoint::texcomp::downsample_rgba_2x2(cur_rgba.data(), cw, ch, next_rgba.data(), usage);
                cur_rgba.swap(next_rgba);
                cw = nw;
                ch = nh;
            }
        }

        return result;
    } catch (...) {
        // Leave any pending JVM exception intact; do not make further JNI calls without checking ExceptionCheck().
        if (env->ExceptionCheck()) {
            return nullptr;
        }
        return nullptr;
    }
}

}  // extern "C"
