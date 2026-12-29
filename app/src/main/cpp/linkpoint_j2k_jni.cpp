#include "linkpoint_j2k.h"

#include <jni.h>
#include <cstdint>
#include <vector>

extern "C" {

JNIEXPORT jboolean JNICALL
Java_app_linkpoint_viewer_world_NativeJ2kDecoder_nativeIsAvailable(
    JNIEnv* /* env */,
    jobject /* thiz */) {
    return JNI_TRUE;
}

JNIEXPORT jbyteArray JNICALL
Java_app_linkpoint_viewer_world_NativeJ2kDecoder_nativeDecode(
    JNIEnv* env,
    jobject /* thiz */,
    jbyteArray j2k_bytes,
    jint discard_levels,
    jlong max_source_pixels,
    jintArray out_meta) {
    if (env == nullptr || j2k_bytes == nullptr || out_meta == nullptr ||
        env->GetArrayLength(out_meta) < 4) {
        return nullptr;
    }

    try {
        const jsize byte_len = env->GetArrayLength(j2k_bytes);
        if (byte_len <= 0) {
            jint meta[4] = {static_cast<jint>(linkpoint::j2k::Status::kInvalidInput), 0, 0, 0};
            env->SetIntArrayRegion(out_meta, 0, 4, meta);
            return nullptr;
        }

        std::vector<uint8_t> input(static_cast<size_t>(byte_len));
        env->GetByteArrayRegion(
            j2k_bytes,
            0,
            byte_len,
            reinterpret_cast<jbyte*>(input.data()));
        if (env->ExceptionCheck()) {
            return nullptr;
        }

        linkpoint::j2k::DecodedImage decoded;
        const linkpoint::j2k::Status status = linkpoint::j2k::decode_j2k(
            input.data(),
            input.size(),
            static_cast<int32_t>(discard_levels),
            static_cast<int64_t>(max_source_pixels),
            &decoded);

        jint meta[4] = {
            static_cast<jint>(status),
            static_cast<jint>(decoded.width),
            static_cast<jint>(decoded.height),
            static_cast<jint>(decoded.components),
        };
        env->SetIntArrayRegion(out_meta, 0, 4, meta);
        if (env->ExceptionCheck() || status != linkpoint::j2k::Status::kOk) {
            return nullptr;
        }

        const jsize out_len = static_cast<jsize>(decoded.data.size());
        jbyteArray result = env->NewByteArray(out_len);
        if (result == nullptr) {
            return nullptr;
        }
        env->SetByteArrayRegion(
            result,
            0,
            out_len,
            reinterpret_cast<const jbyte*>(decoded.data.data()));
        if (env->ExceptionCheck()) {
            env->DeleteLocalRef(result);
            return nullptr;
        }
        return result;
    } catch (...) {
        if (!env->ExceptionCheck()) {
            jint meta[4] = {static_cast<jint>(linkpoint::j2k::Status::kDecodeError), 0, 0, 0};
            env->SetIntArrayRegion(out_meta, 0, 4, meta);
        }
        return nullptr;
    }
}

}  // extern "C"
