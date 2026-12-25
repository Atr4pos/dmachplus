// Modified by the DMach+ project from Kortholt (Apache-2.0). See THIRD_PARTY_NOTICES.md.
#include <jni.h>
#include <cerrno>
#include <fcntl.h>
#include <sys/socket.h>
#include <unistd.h>
#include <oboe/Oboe.h>
#include "Kortholt.h"
#include "PresetBatch.h"
#ifdef DMACH_AUDIO_TRACE
#include "CallbackTrace.h"
#include "util/z_queued.h"
#include <cstring>

namespace {
thread_local int printCount;
thread_local int errorCount;
void countPrint(const char *text) {
    ++printCount;
    if (text && (std::strstr(text, "error") || std::strstr(text, "couldn't create"))) ++errorCount;
}
}
#endif

std::vector<int> convertJavaArrayToVector(
        JNIEnv *env,
        jintArray intArray
) {
    std::vector<int> v;
    if (!intArray) return v;
    jsize length = env->GetArrayLength(intArray);
    if (length > 0 && !env->ExceptionCheck()) {
        v.resize(length);
        env->GetIntArrayRegion(intArray, 0, length, v.data());
    }
    return v;
}

// The detached Oboe thread does not need a JVM attachment or global references.
// The stream's IO reader treats unexpected EOF as a terminal error.
class StreamErrors final : public oboe::AudioStreamErrorCallback {
    const int fd;
public:
    explicit StreamErrors(int socket) : fd(fcntl(socket, F_DUPFD_CLOEXEC, 0)) {}
    bool valid() const { return fd >= 0; }
    ~StreamErrors() override { if (valid()) ::close(fd); }

    bool onError(oboe::AudioStream *, oboe::Result result) override {
        const unsigned char code = result == oboe::Result::ErrorDisconnected ? 1 : 0;
        ssize_t sent;
        do {
            sent = send(fd, &code, 1, MSG_NOSIGNAL | MSG_DONTWAIT);
        } while (sent < 0 && errno == EINTR);
        if (sent != 1) shutdown(fd, SHUT_WR);
        return true; // The controller remains the sole owner of close().
    }
};

extern "C" {

int dmach_take_result(const char *path);

JNIEXPORT jint JNICALL
Java_net_simno_kortholt_KortholtPlayer_nativeTakeResult(JNIEnv *env, jobject, jstring path) {
    const char *name = env->GetStringUTFChars(path, nullptr);
    if (!name) return -1;
    const int result = dmach_take_result(name);
    env->ReleaseStringUTFChars(path, name);
    return result;
}

#ifdef DMACH_AUDIO_TRACE
JNIEXPORT jint JNICALL
Java_net_simno_kortholt_KortholtPlayer_nativeDebugDiagnostics(JNIEnv *, jobject) {
    // Called only outside streaming. Drain the bounded Pd queues, never expose text.
    printCount = errorCount = 0;
    libpd_set_queued_printhook(countPrint);
    libpd_queued_receive_pd_messages();
    libpd_queued_receive_midi_messages();
    return (errorCount << 16) | printCount;
}

JNIEXPORT void JNICALL
Java_net_simno_kortholt_KortholtPlayer_nativeMarkPlay(JNIEnv *, jobject) {
    callback_trace::mark(true);
}

JNIEXPORT jstring JNICALL
Java_net_simno_kortholt_KortholtPlayer_nativeCallbackBenchmark(JNIEnv *env, jobject, jboolean begin) {
    return env->NewStringUTF(callback_benchmark::capture(begin).c_str());
}

JNIEXPORT jstring JNICALL
Java_net_simno_kortholt_KortholtPlayer_nativeTiming(JNIEnv *env, jobject, jint phase, jint page) {
    return env->NewStringUTF(callback_trace::dump(phase, page).c_str());
}

#endif
JNIEXPORT jlong JNICALL
Java_net_simno_kortholt_KortholtPlayer_nativeCreateKortholt(JNIEnv *, jobject, jboolean live) try {
    return reinterpret_cast<jlong>(new Kortholt(live));
} catch (const std::exception &) {
    return 0;
}

JNIEXPORT jboolean JNICALL
Java_net_simno_kortholt_KortholtPlayer_nativeOpenKortholt(
        JNIEnv *env, jobject, jlong handle, jintArray jCpuIds, jint errorFd, jboolean stems, jint patchRate,
        jboolean foregroundReturn
) try {
    auto errors = errorFd >= 0 ? std::make_shared<StreamErrors>(errorFd) : nullptr;
    if (env->ExceptionCheck() || (errors && !errors->valid())) return JNI_FALSE;
    auto ids = convertJavaArrayToVector(env, jCpuIds);
    if (env->ExceptionCheck()) return JNI_FALSE;
#ifdef DMACH_AUDIO_TRACE
    if (errors) callback_trace::mark(false);
#endif
    return reinterpret_cast<Kortholt *>(handle)->open(std::move(ids), errors, stems, patchRate, foregroundReturn);
} catch (const std::exception &) {
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_net_simno_kortholt_KortholtPlayer_nativeDeleteKortholt(
        JNIEnv * /*unused*/,
        jobject /*unused*/,
        jlong kortholtHandle
) {
    auto *owner = reinterpret_cast<Kortholt *>(kortholtHandle);
    if (!owner || !owner->close()) return JNI_FALSE;
    delete owner;
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_net_simno_kortholt_KortholtPlayer_nativeSetDefaultStreamValues(
        JNIEnv * /*unused*/,
        jobject /*unused*/,
        jint sampleRate,
        jint framesPerBurst
) {
    oboe::DefaultStreamValues::SampleRate = (int32_t) sampleRate;
    oboe::DefaultStreamValues::FramesPerBurst = (int32_t) framesPerBurst;
}

JNIEXPORT jint JNICALL
Java_net_simno_kortholt_KortholtPlayer_nativeSendAxis(
        JNIEnv *, jobject, jint channel, jint parameter, jfloat value
) {
    t_atom atoms[4];
    libpd_set_float(atoms, 0.f);
    libpd_set_float(atoms + 1, static_cast<float>(channel));
    libpd_set_float(atoms + 2, static_cast<float>(parameter));
    libpd_set_float(atoms + 3, value);
    return libpd_list("dmach-performance", 4, atoms);
}

JNIEXPORT jboolean JNICALL
Java_net_simno_kortholt_KortholtPlayer_nativeCommitPreset(
        JNIEnv *env, jobject, jobjectArray names, jintArray sizes, jfloatArray values, jboolean edit
) {
    const auto count = env->GetArrayLength(names);
    if (!count || count != env->GetArrayLength(sizes)) return JNI_FALSE;
    std::vector<jint> lengths(count);
    std::vector<jfloat> data(env->GetArrayLength(values));
    env->GetIntArrayRegion(sizes, 0, count, lengths.data());
    if (!data.empty()) env->GetFloatArrayRegion(values, 0, data.size(), data.data());
    if (env->ExceptionCheck()) return JNI_FALSE;
    std::vector<std::string> receivers(count);
    for (jsize i = 0; i < count; ++i) {
        auto name = static_cast<jstring>(env->GetObjectArrayElement(names, i));
        if (!name) return JNI_FALSE;
        const char *chars = env->GetStringUTFChars(name, nullptr);
        if (!chars) return JNI_FALSE;
        receivers[i] = chars;
        env->ReleaseStringUTFChars(name, chars);
        env->DeleteLocalRef(name);
    }
    return commitPreset(receivers, lengths, data, edit);
}

JNIEXPORT jint JNICALL
Java_net_simno_kortholt_KortholtPlayer_nativeStreamRate(JNIEnv *, jobject, jlong handle) {
    if (!handle || handle == -1) return 0;
    return reinterpret_cast<Kortholt *>(handle)->rate();
}

JNIEXPORT jboolean JNICALL
Java_net_simno_kortholt_KortholtPlayer_nativeSaveWaveFile(
        JNIEnv *env, jobject, jlong handle, jstring fileName, jlong frames,
        jstring startBang, jstring stopBang, jobject cancellation
) {
    if (!handle || handle == -1) return JNI_FALSE;
    auto *owner = reinterpret_cast<Kortholt *>(handle);
    auto method = env->GetMethodID(env->GetObjectClass(cancellation), "getAsBoolean", "()Z");
    if (!method) return JNI_FALSE;
    const char *name = env->GetStringUTFChars(fileName, nullptr);
    const char *start = name ? env->GetStringUTFChars(startBang, nullptr) : nullptr;
    const char *stop = start ? env->GetStringUTFChars(stopBang, nullptr) : nullptr;
    bool ok = stop && owner->saveWaveFile(name, frames, start, stop, [=]() {
        return env->CallBooleanMethod(cancellation, method) || env->ExceptionCheck();
    });
    if (stop) env->ReleaseStringUTFChars(stopBang, stop);
    if (start) env->ReleaseStringUTFChars(startBang, start);
    if (name) env->ReleaseStringUTFChars(fileName, name);
    return ok;
}

} // extern "C"
