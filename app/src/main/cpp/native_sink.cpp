// Self-built native output engine for HiRes Player.
//
// AAudio stream (LOW_LATENCY, EXCLUSIVE requested with SHARED fallback,
// Float requested with PCM16 fallback) fed by a lock-free single-producer
// ring buffer. The Kotlin decoder/DSP thread produces float samples via
// JNI; the AAudio data callback consumes them. This is the same class of
// mechanism Poweramp's AAudio / Hi-Res outputs use — there is no library
// that gives you this on Android, so it is implemented here directly
// against the NDK AAudio C API.

#include <jni.h>
#include <aaudio/AAudio.h>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <cstdlib>

struct Engine {
    AAudioStream *stream = nullptr;
    float *ring = nullptr;              // interleaved float samples
    int32_t capacityFrames = 0;
    int32_t channels = 2;
    std::atomic<int64_t> writePos{0};   // frames written (producer)
    std::atomic<int64_t> readPos{0};    // frames read (callback)
    std::atomic<bool> alive{true};
    aaudio_format_t format = AAUDIO_FORMAT_PCM_FLOAT;
    int32_t sampleRate = 0;
};

static aaudio_data_callback_result_t dataCallback(
        AAudioStream * /*stream*/, void *userData, void *audioData, int32_t numFrames) {
    auto *e = static_cast<Engine *>(userData);
    if (e == nullptr || !e->alive.load()) return AAUDIO_CALLBACK_RESULT_STOP;

    int64_t w = e->writePos.load(std::memory_order_acquire);
    int64_t r = e->readPos.load(std::memory_order_relaxed);
    int64_t avail = w - r;
    if (avail < 0) avail = 0;
    int32_t toCopy = numFrames;
    if (avail < toCopy) toCopy = static_cast<int32_t>(avail);

    // Gather from ring into a temp float view of the destination when the
    // stream is float; for PCM16 convert on the fly.
    for (int32_t f = 0; f < numFrames; f++) {
        int64_t idx = r + f;
        bool have = f < toCopy;
        for (int32_t c = 0; c < e->channels; c++) {
            float v = 0.0f;
            if (have) {
                int64_t slot = idx % e->capacityFrames;
                v = e->ring[slot * e->channels + c];
            }
            if (e->format == AAUDIO_FORMAT_PCM_FLOAT) {
                static_cast<float *>(audioData)[f * e->channels + c] = v;
            } else {
                if (v > 1.0f) v = 1.0f;
                if (v < -1.0f) v = -1.0f;
                static_cast<int16_t *>(audioData)[f * e->channels + c] =
                        static_cast<int16_t>(v * 32767.0f);
            }
        }
    }
    e->readPos.store(r + toCopy, std::memory_order_release);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void errorCallback(AAudioStream * /*stream*/, void *userData, aaudio_result_t error) {
    auto *e = static_cast<Engine *>(userData);
    if (e != nullptr && error == AAUDIO_ERROR_DISCONNECTED) {
        // Device route changed (e.g. DAC unplugged). Stop cleanly; the
        // Kotlin side falls back to AudioTrack on the next track.
        e->alive.store(false);
    }
}

static AAudioStream *openStream(Engine *e, bool exclusive, aaudio_format_t format, int32_t framesPerCallback) {
    AAudioStreamBuilder *builder = nullptr;
    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK) return nullptr;
    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setSharingMode(builder,
        exclusive ? AAUDIO_SHARING_MODE_EXCLUSIVE : AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setFormat(builder, format);
    AAudioStreamBuilder_setChannelCount(builder, e->channels);
    AAudioStreamBuilder_setSampleRate(builder, e->sampleRate);
    AAudioStreamBuilder_setSessionId(builder, AAUDIO_SESSION_ID_ALLOCATE);
    AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_MEDIA);
    AAudioStreamBuilder_setContentType(builder, AAUDIO_CONTENT_TYPE_MUSIC);
    if (framesPerCallback > 0) {
        // MMAP exclusive paths often require the callback size to match
        // the hardware burst; also keep the buffer capacity a multiple.
        AAudioStreamBuilder_setFramesPerDataCallback(builder, framesPerCallback);
        AAudioStreamBuilder_setBufferCapacityInFrames(builder, framesPerCallback * 4);
    }
    AAudioStreamBuilder_setDataCallback(builder, dataCallback, e);
    AAudioStreamBuilder_setErrorCallback(builder, errorCallback, e);
    AAudioStream *stream = nullptr;
    aaudio_result_t res = AAudioStreamBuilder_openStream(builder, &stream);
    AAudioStreamBuilder_delete(builder);
    if (res != AAUDIO_OK || stream == nullptr) return nullptr;
    return stream;
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_zya2_hiresplayer_audio_NativeSink_nativeCreate(
        JNIEnv * /*env*/, jobject /*thiz*/, jint sampleRate, jint channels,
        jboolean exclusive, jint capacityFrames, jboolean preferFloat, jint framesPerCallback) {
    auto *e = new Engine();
    e->sampleRate = sampleRate;
    e->channels = channels;
    e->capacityFrames = capacityFrames;
    e->ring = static_cast<float *>(calloc(
        static_cast<size_t>(capacityFrames) * channels, sizeof(float)));
    if (e->ring == nullptr) { delete e; return 0; }

    // Attempts (sharing, format, framesPerCallback):
    //  1. requested sharing + preferred format + burst-matched callback
    //  2. requested sharing + preferred format, default callback
    //  3. other sharing + preferred format + burst-matched callback
    //  4. other sharing + preferred format
    //  5/6. other format as a last resort
    const aaudio_format_t firstFmt = preferFloat == JNI_TRUE
        ? AAUDIO_FORMAT_PCM_FLOAT : AAUDIO_FORMAT_PCM_I16;
    const aaudio_format_t secondFmt = preferFloat == JNI_TRUE
        ? AAUDIO_FORMAT_PCM_I16 : AAUDIO_FORMAT_PCM_FLOAT;
    const bool wantExclusive = exclusive == JNI_TRUE;
    const bool exOpts[6] = {wantExclusive, wantExclusive, !wantExclusive, !wantExclusive, wantExclusive, !wantExclusive};
    const aaudio_format_t fmOpts[6] = {firstFmt, firstFmt, firstFmt, firstFmt, secondFmt, secondFmt};
    const int32_t fpcOpts[6] = {framesPerCallback, 0, framesPerCallback, 0, 0, 0};
    for (int i = 0; i < 6; i++) {
        if (i > 0 && fpcOpts[i] == fpcOpts[i - 1] && exOpts[i] == exOpts[i - 1] && fmOpts[i] == fmOpts[i - 1]) continue;
        e->stream = openStream(e, exOpts[i], fmOpts[i], fpcOpts[i]);
        if (e->stream != nullptr) {
            e->format = fmOpts[i];
            break;
        }
    }
    if (e->stream == nullptr) {
        free(e->ring);
        delete e;
        return 0;
    }
    // A larger buffer smooths Kotlin-side jitter. Keep it a multiple of
    // the burst so an MMAP path is not disturbed.
    int32_t burst = AAudioStream_getFramesPerBurst(e->stream);
    if (burst > 0) AAudioStream_setBufferSizeInFrames(e->stream, burst * 4);
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT jint JNICALL
Java_com_zya2_hiresplayer_audio_NativeSink_nativeWriteFloat(
        JNIEnv *env, jobject /*thiz*/, jlong handle, jfloatArray data,
        jint offset, jint frames) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr || !e->alive.load()) return -1;
    int64_t w = e->writePos.load(std::memory_order_relaxed);
    int64_t r = e->readPos.load(std::memory_order_acquire);
    int64_t freeFrames = e->capacityFrames - (w - r) - 1;
    if (freeFrames <= 0) return 0;
    int32_t toWrite = frames;
    if (toWrite > freeFrames) toWrite = static_cast<int32_t>(freeFrames);
    jfloat *src = env->GetFloatArrayElements(data, nullptr);
    if (src == nullptr) return -1;
    for (int32_t f = 0; f < toWrite; f++) {
        int64_t slot = (w + f) % e->capacityFrames;
        for (int32_t c = 0; c < e->channels; c++) {
            e->ring[slot * e->channels + c] = src[(offset + f) * e->channels + c];
        }
    }
    env->ReleaseFloatArrayElements(data, src, JNI_ABORT);
    e->writePos.store(w + toWrite, std::memory_order_release);
    return toWrite;
}

JNIEXPORT void JNICALL
Java_com_zya2_hiresplayer_audio_NativeSink_nativeStart(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e != nullptr && e->stream != nullptr) AAudioStream_requestStart(e->stream);
}

JNIEXPORT void JNICALL
Java_com_zya2_hiresplayer_audio_NativeSink_nativePause(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e != nullptr && e->stream != nullptr) AAudioStream_requestPause(e->stream);
}

JNIEXPORT void JNICALL
Java_com_zya2_hiresplayer_audio_NativeSink_nativeDestroy(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr) return;
    e->alive.store(false);
    if (e->stream != nullptr) {
        AAudioStream_requestStop(e->stream);
        AAudioStream_close(e->stream);
        e->stream = nullptr;
    }
    free(e->ring);
    delete e;
}

JNIEXPORT jint JNICALL
Java_com_zya2_hiresplayer_audio_NativeSink_nativeSharingMode(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr || e->stream == nullptr) return -1;
    return AAudioStream_getSharingMode(e->stream) == AAUDIO_SHARING_MODE_EXCLUSIVE ? 1 : 0;
}

JNIEXPORT jint JNICALL
Java_com_zya2_hiresplayer_audio_NativeSink_nativeFormat(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr || e->stream == nullptr) return -1;
    return AAudioStream_getFormat(e->stream) == AAUDIO_FORMAT_PCM_FLOAT ? 1 : 0;
}

JNIEXPORT jint JNICALL
Java_com_zya2_hiresplayer_audio_NativeSink_nativeActualRate(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr || e->stream == nullptr) return -1;
    return AAudioStream_getSampleRate(e->stream);
}

JNIEXPORT jint JNICALL
Java_com_zya2_hiresplayer_audio_NativeSink_nativeBufferFrames(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr || e->stream == nullptr) return 0;
    return AAudioStream_getBufferSizeInFrames(e->stream);
}

JNIEXPORT jint JNICALL
Java_com_zya2_hiresplayer_audio_NativeSink_nativeSessionId(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr || e->stream == nullptr) return -1;
    return AAudioStream_getSessionId(e->stream);
}

JNIEXPORT jint JNICALL
Java_com_zya2_hiresplayer_audio_NativeSink_nativeXRunCount(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e == nullptr || e->stream == nullptr) return -1;
    return AAudioStream_getXRunCount(e->stream);
}

JNIEXPORT jboolean JNICALL
Java_com_zya2_hiresplayer_audio_NativeSink_nativeAlive(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    return (e != nullptr && e->alive.load()) ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
