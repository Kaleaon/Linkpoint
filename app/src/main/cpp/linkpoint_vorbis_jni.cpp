#include "linkpoint_vorbis.h"

#include <jni.h>
#include <cstdint>
#include <vector>

extern "C" {

JNIEXPORT jboolean JNICALL
Java_app_linkpoint_viewer_audio_NativeVorbisEncoder_nativeIsAvailable(
    JNIEnv* /* env */,
    jobject /* thiz */) {
    return JNI_TRUE;
}

JNIEXPORT jbyteArray JNICALL
Java_app_linkpoint_viewer_audio_NativeVorbisEncoder_nativeEncodePcm16Mono(
    JNIEnv* env,
    jobject /* thiz */,
    jshortArray pcm16_mono,
    jint sample_rate_hz,
    jfloat quality,
    jintArray out_status) {
    if (env == nullptr || out_status == nullptr || env->GetArrayLength(out_status) < 1) {
        return nullptr;
    }

    auto write_status = [&](linkpoint::vorbis::Status st) {
        if (!env->ExceptionCheck()) {
            jint code = static_cast<jint>(st);
            env->SetIntArrayRegion(out_status, 0, 1, &code);
        }
    };

    if (pcm16_mono == nullptr) {
        write_status(linkpoint::vorbis::Status::kInvalidInput);
        return nullptr;
    }

    try {
        const jsize sample_len = env->GetArrayLength(pcm16_mono);
        if (sample_len <= 0) {
            write_status(linkpoint::vorbis::Status::kInvalidInput);
            return nullptr;
        }
        if (static_cast<size_t>(sample_len) > linkpoint::vorbis::kMaxSecondLifeSamples) {
            write_status(linkpoint::vorbis::Status::kDurationTooLong);
            return nullptr;
        }

        std::vector<int16_t> pcm(static_cast<size_t>(sample_len));
        env->GetShortArrayRegion(
            pcm16_mono,
            0,
            sample_len,
            reinterpret_cast<jshort*>(pcm.data()));
        if (env->ExceptionCheck()) {
            return nullptr;
        }

        std::vector<uint8_t> ogg_bytes;
        const linkpoint::vorbis::Status status = linkpoint::vorbis::encode_pcm16_mono_to_ogg_vorbis(
            pcm.data(),
            pcm.size(),
            static_cast<int32_t>(sample_rate_hz),
            static_cast<float>(quality),
            &ogg_bytes);

        write_status(status);
        if (env->ExceptionCheck() || status != linkpoint::vorbis::Status::kOk) {
            return nullptr;
        }

        const jsize out_len = static_cast<jsize>(ogg_bytes.size());
        jbyteArray result = env->NewByteArray(out_len);
        if (result == nullptr) {
            return nullptr;
        }
        env->SetByteArrayRegion(
            result,
            0,
            out_len,
            reinterpret_cast<const jbyte*>(ogg_bytes.data()));
        if (env->ExceptionCheck()) {
            env->DeleteLocalRef(result);
            return nullptr;
        }
        return result;
    } catch (...) {
        write_status(linkpoint::vorbis::Status::kEncodeError);
        return nullptr;
    }
}

}  // extern "C"
