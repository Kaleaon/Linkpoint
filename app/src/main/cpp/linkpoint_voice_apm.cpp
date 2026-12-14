#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <cstdint>
#include <cstring>
#include <mutex>

namespace {

constexpr const char* kLogTag = "LinkpointVoiceApm";

// Mirrors the official Second Life viewer's webrtc::AudioProcessing::Config
// mapping (indra/llwebrtc/llwebrtc.cpp setAudioConfig) driven by core's
// VoiceApmConfig.fromSettings(VoiceProcessingSettings).
struct LinkpointApmConfigPayload {
    bool echo_canceller_enabled;
    bool echo_canceller_mobile_mode;
    bool gain_controller1_enabled;
    bool gain_controller2_enabled;
    bool gain_controller2_adaptive_digital;
    bool high_pass_filter_enabled;
    bool transient_suppression_enabled;
    bool noise_suppression_enabled;
    int32_t noise_suppression_level;  // -1 none, 0..3 low..very_high
    bool pipeline_multi_channel_render;
    bool pipeline_multi_channel_capture;
    int32_t sample_rate_hz;
    int32_t channels;
};

// Optional dynamic-symbol bridge against libjingle_peerconnection_so.so.
// stream-webrtc-android strips / hides internal C++ AudioProcessing symbols
// (-fvisibility=hidden); resolving via dlopen(RTLD_NOLOAD) + dlsym allows
// builds with exported WebRTC APM C hooks to apply all five noise levels
// natively while cleanly falling back to MediaConstraints when symbols are
// absent or mismatched.
using CreateApmFn = void* (*)();
using ApplyConfigFn = int (*)(void* apm_ptr, const LinkpointApmConfigPayload* cfg);

struct NativeApmSymbols {
    bool probed = false;
    bool available = false;
    CreateApmFn create_apm = nullptr;
    ApplyConfigFn apply_config = nullptr;
};

std::mutex g_symbols_mutex;
NativeApmSymbols g_symbols;

void probe_symbols_locked() {
    if (g_symbols.probed) {
        return;
    }
    g_symbols.probed = true;

    void* handle = dlopen("libjingle_peerconnection_so.so", RTLD_NOLOAD | RTLD_LAZY);
    if (handle == nullptr) {
        handle = RTLD_DEFAULT;
    }

    g_symbols.create_apm = reinterpret_cast<CreateApmFn>(
        dlsym(handle, "linkpoint_webrtc_create_apm"));
    g_symbols.apply_config = reinterpret_cast<ApplyConfigFn>(
        dlsym(handle, "linkpoint_webrtc_apply_apm_config"));

    g_symbols.available =
        (g_symbols.create_apm != nullptr && g_symbols.apply_config != nullptr);

    if (!g_symbols.available) {
        __android_log_print(
            ANDROID_LOG_INFO,
            kLogTag,
            "Native WebRTC APM config symbols not exported by loaded WebRTC binary; "
            "falling back to MediaConstraints capture.");
    }
}

LinkpointApmConfigPayload make_payload(
    jboolean echo_canceller_enabled,
    jboolean echo_canceller_mobile_mode,
    jboolean gain_controller1_enabled,
    jboolean gain_controller2_enabled,
    jboolean gain_controller2_adaptive_digital,
    jboolean high_pass_filter_enabled,
    jboolean transient_suppression_enabled,
    jboolean noise_suppression_enabled,
    jint noise_suppression_level,
    jboolean pipeline_multi_channel_render,
    jboolean pipeline_multi_channel_capture,
    jint sample_rate_hz,
    jint channels) {
    LinkpointApmConfigPayload cfg{};
    cfg.echo_canceller_enabled = echo_canceller_enabled == JNI_TRUE;
    cfg.echo_canceller_mobile_mode = echo_canceller_mobile_mode == JNI_TRUE;
    cfg.gain_controller1_enabled = gain_controller1_enabled == JNI_TRUE;
    cfg.gain_controller2_enabled = gain_controller2_enabled == JNI_TRUE;
    cfg.gain_controller2_adaptive_digital = gain_controller2_adaptive_digital == JNI_TRUE;
    cfg.high_pass_filter_enabled = high_pass_filter_enabled == JNI_TRUE;
    cfg.transient_suppression_enabled = transient_suppression_enabled == JNI_TRUE;
    cfg.noise_suppression_enabled = noise_suppression_enabled == JNI_TRUE;
    cfg.noise_suppression_level = static_cast<int32_t>(noise_suppression_level);
    cfg.pipeline_multi_channel_render = pipeline_multi_channel_render == JNI_TRUE;
    cfg.pipeline_multi_channel_capture = pipeline_multi_channel_capture == JNI_TRUE;
    cfg.sample_rate_hz = static_cast<int32_t>(sample_rate_hz);
    cfg.channels = static_cast<int32_t>(channels);
    return cfg;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_app_linkpoint_viewer_voice_NativeVoiceApmBridge_nativeIsAvailable(
    JNIEnv* /* env */,
    jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_symbols_mutex);
    probe_symbols_locked();
    return g_symbols.available ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_app_linkpoint_viewer_voice_NativeVoiceApmBridge_nativeCreateAndConfigure(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jboolean echo_canceller_enabled,
    jboolean echo_canceller_mobile_mode,
    jboolean gain_controller1_enabled,
    jboolean gain_controller2_enabled,
    jboolean gain_controller2_adaptive_digital,
    jboolean high_pass_filter_enabled,
    jboolean transient_suppression_enabled,
    jboolean noise_suppression_enabled,
    jint noise_suppression_level,
    jboolean pipeline_multi_channel_render,
    jboolean pipeline_multi_channel_capture,
    jint sample_rate_hz,
    jint channels) {
    CreateApmFn create_fn = nullptr;
    ApplyConfigFn apply_fn = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_symbols_mutex);
        probe_symbols_locked();
        if (!g_symbols.available) {
            return 0;
        }
        create_fn = g_symbols.create_apm;
        apply_fn = g_symbols.apply_config;
    }

    void* apm_ptr = create_fn();
    if (apm_ptr == nullptr) {
        return 0;
    }

    const LinkpointApmConfigPayload cfg = make_payload(
        echo_canceller_enabled,
        echo_canceller_mobile_mode,
        gain_controller1_enabled,
        gain_controller2_enabled,
        gain_controller2_adaptive_digital,
        high_pass_filter_enabled,
        transient_suppression_enabled,
        noise_suppression_enabled,
        noise_suppression_level,
        pipeline_multi_channel_render,
        pipeline_multi_channel_capture,
        sample_rate_hz,
        channels);

    if (apply_fn(apm_ptr, &cfg) != 0) {
        __android_log_print(
            ANDROID_LOG_WARN,
            kLogTag,
            "Failed to apply initial native APM config; falling back.");
        return 0;
    }

    return reinterpret_cast<jlong>(apm_ptr);
}

JNIEXPORT jboolean JNICALL
Java_app_linkpoint_viewer_voice_NativeVoiceApmBridge_nativeApplyConfig(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong apm_ptr,
    jboolean echo_canceller_enabled,
    jboolean echo_canceller_mobile_mode,
    jboolean gain_controller1_enabled,
    jboolean gain_controller2_enabled,
    jboolean gain_controller2_adaptive_digital,
    jboolean high_pass_filter_enabled,
    jboolean transient_suppression_enabled,
    jboolean noise_suppression_enabled,
    jint noise_suppression_level,
    jboolean pipeline_multi_channel_render,
    jboolean pipeline_multi_channel_capture,
    jint sample_rate_hz,
    jint channels) {
    if (apm_ptr == 0) {
        return JNI_FALSE;
    }

    ApplyConfigFn apply_fn = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_symbols_mutex);
        probe_symbols_locked();
        if (!g_symbols.available) {
            return JNI_FALSE;
        }
        apply_fn = g_symbols.apply_config;
    }

    const LinkpointApmConfigPayload cfg = make_payload(
        echo_canceller_enabled,
        echo_canceller_mobile_mode,
        gain_controller1_enabled,
        gain_controller2_enabled,
        gain_controller2_adaptive_digital,
        high_pass_filter_enabled,
        transient_suppression_enabled,
        noise_suppression_enabled,
        noise_suppression_level,
        pipeline_multi_channel_render,
        pipeline_multi_channel_capture,
        sample_rate_hz,
        channels);

    return apply_fn(reinterpret_cast<void*>(apm_ptr), &cfg) == 0 ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
