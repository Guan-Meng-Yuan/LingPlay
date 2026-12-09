#include <aaudio/AAudio.h>
#include <android/log.h>
#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define LOG_TAG "starlight-aaudio"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace {

struct CaptureHandle {
    AAudioStream *stream = nullptr;
    int32_t sampleRate = 0;
    int32_t channelCount = 1;
    int32_t sessionId = 0;
};

struct BiquadStage {
    double b0, b1, b2, a1, a2;
    double x1 = 0.0, x2 = 0.0, y1 = 0.0, y2 = 0.0;
};

struct VoiceFilterHandle {
    int32_t channels = 1;
    // 2 cascaded biquads (4th-order Butterworth) per channel (max 2 channels).
    BiquadStage stages[2][2];
};

static BiquadStage makeHighPass(double sampleRate, double cutoffHz, double q) {
    const double w = 2.0 * M_PI * cutoffHz / sampleRate;
    const double alpha = sin(w) / (2.0 * q);
    const double cosW = cos(w);
    const double a0 = 1.0 + alpha;
    BiquadStage s{};
    s.b0 = (1.0 + cosW) * 0.5 / a0;
    s.b1 = -(1.0 + cosW) / a0;
    s.b2 = (1.0 + cosW) * 0.5 / a0;
    s.a1 = -2.0 * cosW / a0;
    s.a2 = (1.0 - alpha) / a0;
    return s;
}

static BiquadStage makeLowPass(double sampleRate, double cutoffHz, double q) {
    const double w = 2.0 * M_PI * cutoffHz / sampleRate;
    const double alpha = sin(w) / (2.0 * q);
    const double cosW = cos(w);
    const double a0 = 1.0 + alpha;
    BiquadStage s{};
    s.b0 = (1.0 - cosW) * 0.5 / a0;
    s.b1 = (1.0 - cosW) / a0;
    s.b2 = (1.0 - cosW) * 0.5 / a0;
    s.a1 = -2.0 * cosW / a0;
    s.a2 = (1.0 - alpha) / a0;
    return s;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_shilapi_xcertplay_media_StarlightNativeAudio_nativeOpenCapture(
        JNIEnv *env, jclass clazz, jint sampleRate, jint channels) {
    (void) env;
    (void) clazz;
    if (sampleRate <= 0 || channels <= 0 || channels > 2) return 0;

    AAudioStreamBuilder *builder = nullptr;
    aaudio_result_t res = AAudio_createStreamBuilder(&builder);
    if (res != AAUDIO_OK || builder == nullptr) {
        LOGW("AAudio_createStreamBuilder failed: %d", res);
        return 0;
    }

    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_INPUT);
    AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setSampleRate(builder, sampleRate);
    AAudioStreamBuilder_setChannelCount(builder, channels);
    AAudioStreamBuilder_setInputPreset(builder, AAUDIO_INPUT_PRESET_VOICE_COMMUNICATION);
    AAudioStreamBuilder_setSessionId(builder, AAUDIO_SESSION_ID_ALLOCATE);

    AAudioStream *stream = nullptr;
    res = AAudioStreamBuilder_openStream(builder, &stream);
    AAudioStreamBuilder_delete(builder);
    if (res != AAUDIO_OK || stream == nullptr) {
        LOGW("AAudioStreamBuilder_openStream failed: %d", res);
        return 0;
    }

    int32_t actualRate = AAudioStream_getSampleRate(stream);
    int32_t actualChannels = AAudioStream_getChannelCount(stream);
    if (actualRate != sampleRate || actualChannels != channels) {
        LOGW("AAudio format mismatch req=%d/%d got=%d/%d; closing",
             sampleRate, channels, actualRate, actualChannels);
        AAudioStream_close(stream);
        return 0;
    }

    auto *handle = static_cast<CaptureHandle *>(calloc(1, sizeof(CaptureHandle)));
    if (!handle) {
        AAudioStream_close(stream);
        return 0;
    }
    handle->stream = stream;
    handle->sampleRate = actualRate;
    handle->channelCount = actualChannels;
    handle->sessionId = AAudioStream_getSessionId(stream);
    LOGI("AAudio capture opened rate=%d ch=%d burst=%d cap=%d session=%d",
         actualRate, actualChannels,
         AAudioStream_getFramesPerBurst(stream),
         AAudioStream_getBufferCapacityInFrames(stream),
         handle->sessionId);
    return reinterpret_cast<jlong>(handle);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_shilapi_xcertplay_media_StarlightNativeAudio_nativeSessionId(
        JNIEnv *env, jclass clazz, jlong ptr) {
    (void) env;
    (void) clazz;
    auto *h = reinterpret_cast<CaptureHandle *>(ptr);
    return h ? h->sessionId : 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_shilapi_xcertplay_media_StarlightNativeAudio_nativeStartCapture(
        JNIEnv *env, jclass clazz, jlong ptr) {
    (void) env;
    (void) clazz;
    auto *h = reinterpret_cast<CaptureHandle *>(ptr);
    if (!h || !h->stream) return JNI_FALSE;
    aaudio_result_t res = AAudioStream_requestStart(h->stream);
    if (res != AAUDIO_OK) {
        LOGW("AAudioStream_requestStart failed: %d", res);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_shilapi_xcertplay_media_StarlightNativeAudio_nativeStopCapture(
        JNIEnv *env, jclass clazz, jlong ptr) {
    (void) env;
    (void) clazz;
    auto *h = reinterpret_cast<CaptureHandle *>(ptr);
    if (h && h->stream) {
        AAudioStream_requestStop(h->stream);
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_shilapi_xcertplay_media_StarlightNativeAudio_nativeReadCapture(
        JNIEnv *env, jclass clazz, jlong ptr, jbyteArray buffer, jint offset, jint sizeBytes) {
    (void) clazz;
    auto *h = reinterpret_cast<CaptureHandle *>(ptr);
    if (!h || !h->stream || !buffer || sizeBytes <= 0) return -3;
    const int32_t frameBytes = h->channelCount * 2;
    const int32_t framesWanted = sizeBytes / frameBytes;
    if (framesWanted <= 0) return 0;

    jbyte *bytes = env->GetByteArrayElements(buffer, nullptr);
    if (!bytes) return -3;
    // Wait up to 100 ms for a full blocking read.
    aaudio_result_t framesRead = AAudioStream_read(
            h->stream, bytes + offset, framesWanted, 100000000LL);
    env->ReleaseByteArrayElements(buffer, bytes, framesRead > 0 ? 0 : JNI_ABORT);
    if (framesRead < 0) return framesRead;
    return framesRead * frameBytes;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_shilapi_xcertplay_media_StarlightNativeAudio_nativeGetTimestamp(
        JNIEnv *env, jclass clazz, jlong ptr, jlongArray outPosAndNs) {
    (void) clazz;
    auto *h = reinterpret_cast<CaptureHandle *>(ptr);
    if (!h || !h->stream || !outPosAndNs) return JNI_FALSE;
    int64_t pos = 0;
    int64_t timeNs = 0;
    aaudio_result_t res = AAudioStream_getTimestamp(h->stream, CLOCK_MONOTONIC, &pos, &timeNs);
    if (res != AAUDIO_OK || timeNs <= 0) return JNI_FALSE;
    jlong values[2] = {pos, timeNs};
    env->SetLongArrayRegion(outPosAndNs, 0, 2, values);
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_shilapi_xcertplay_media_StarlightNativeAudio_nativeCloseCapture(
        JNIEnv *env, jclass clazz, jlong ptr) {
    (void) env;
    (void) clazz;
    auto *h = reinterpret_cast<CaptureHandle *>(ptr);
    if (!h) return;
    if (h->stream) {
        AAudioStream_close(h->stream);
        h->stream = nullptr;
    }
    free(h);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_shilapi_xcertplay_media_StarlightNativeAudio_nativeCreateVoiceFilter(
        JNIEnv *env, jclass clazz, jint sampleRate, jint channels, jdouble cutoffHz) {
    (void) env;
    (void) clazz;
    if (sampleRate <= 0 || channels <= 0 || channels > 2) return 0;
    auto *f = static_cast<VoiceFilterHandle *>(calloc(1, sizeof(VoiceFilterHandle)));
    if (!f) return 0;
    f->channels = channels;
    const double q[2] = {0.5411961, 1.3065630};
    for (int ch = 0; ch < channels; ++ch) {
        f->stages[ch][0] = makeHighPass(sampleRate, cutoffHz, q[0]);
        f->stages[ch][1] = makeHighPass(sampleRate, cutoffHz, q[1]);
    }
    return reinterpret_cast<jlong>(f);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_shilapi_xcertplay_media_StarlightNativeAudio_nativeCreateBandpassFilter(
        JNIEnv *env, jclass clazz, jint sampleRate, jint channels, jdouble lowCutHz, jdouble highCutHz) {
    (void) env;
    (void) clazz;
    if (sampleRate <= 0 || channels <= 0 || channels > 2) return 0;
    if (lowCutHz <= 0.0 || highCutHz >= sampleRate * 0.49 || lowCutHz >= highCutHz) return 0;
    auto *f = static_cast<VoiceFilterHandle *>(calloc(1, sizeof(VoiceFilterHandle)));
    if (!f) return 0;
    f->channels = channels;
    constexpr double kButterworth2Q = 0.7071067811865476;
    for (int ch = 0; ch < channels; ++ch) {
        f->stages[ch][0] = makeHighPass(sampleRate, lowCutHz, kButterworth2Q);
        f->stages[ch][1] = makeLowPass(sampleRate, highCutHz, kButterworth2Q);
    }
    return reinterpret_cast<jlong>(f);
}

extern "C" JNIEXPORT void JNICALL
Java_com_shilapi_xcertplay_media_StarlightNativeAudio_nativeProcessVoiceFilter(
        JNIEnv *env, jclass clazz, jlong ptr, jbyteArray pcm, jint offset, jint length) {
    (void) clazz;
    auto *f = reinterpret_cast<VoiceFilterHandle *>(ptr);
    if (!f || !pcm || length <= 0) return;
    jbyte *data = env->GetByteArrayElements(pcm, nullptr);
    if (!data) return;
    const int32_t chCount = f->channels;
    const int32_t frameBytes = chCount * 2;
    const int32_t frames = length / frameBytes;
    auto *samples = reinterpret_cast<int16_t *>(data + offset);
    for (int32_t i = 0; i < frames; ++i) {
        for (int32_t ch = 0; ch < chCount; ++ch) {
            double x = static_cast<double>(samples[i * chCount + ch]);
            for (int st = 0; st < 2; ++st) {
                BiquadStage &s = f->stages[ch][st];
                const double y = s.b0 * x + s.b1 * s.x1 + s.b2 * s.x2 - s.a1 * s.y1 - s.a2 * s.y2;
                s.x2 = s.x1;
                s.x1 = x;
                s.y2 = s.y1;
                s.y1 = y;
                x = y;
            }
            if (x > 32767.0) x = 32767.0;
            else if (x < -32768.0) x = -32768.0;
            samples[i * chCount + ch] = static_cast<int16_t>(x);
        }
    }
    env->ReleaseByteArrayElements(pcm, data, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_shilapi_xcertplay_media_StarlightNativeAudio_nativeDestroyVoiceFilter(
        JNIEnv *env, jclass clazz, jlong ptr) {
    (void) env;
    (void) clazz;
    free(reinterpret_cast<VoiceFilterHandle *>(ptr));
}
