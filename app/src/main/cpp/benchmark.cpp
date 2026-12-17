#include "benchmark.h"
#ifndef NDEBUG
#include <algorithm>
#include <array>
#include <jni.h>

namespace benchmark {
std::atomic<uint32_t> session{0};
static std::atomic<uint32_t> writers{0};
static uint32_t generation = 0;
static constexpr unsigned overflow = 4096;
struct Timing {
    std::array<uint32_t, overflow + 1> bins{};
    uint64_t count = 0;
    uint64_t totalNs = 0;
    uint64_t maxNs = 0;

    // Upper edge in microseconds. The open-ended bucket has no upper edge.
    jlong percentile(unsigned percent) const {
        uint64_t cumulative = 0;
        for (unsigned i = 0; i < overflow; ++i) {
            cumulative += bins[i];
            if (count && cumulative * 100 >= count * percent) return i;
        }
        return -1;
    }
};
static Timing stages[StageCount];
static std::chrono::steady_clock::time_point expires;

Timer::~Timer() {
    if (!id) return;
    const auto end = Clock::now();
    // Pd serializes DSP. The control thread closes admission before reading.
    // A timer spanning a stop/restart cannot contribute to the new generation.
    ++writers;
    if (session.load() == id) {
        if (end >= expires) {
            auto expected = id;
            session.compare_exchange_strong(expected, 0);
        } else {
            auto& timing = stages[stage];
            const uint64_t ns = std::chrono::duration_cast<std::chrono::nanoseconds>(end - start).count();
            ++timing.bins[std::min<uint64_t>((ns + 999) / 1000, overflow)];
            ++timing.count;
            timing.totalNs += ns;
            timing.maxNs = std::max(timing.maxNs, ns);
        }
    }
    --writers;
}

// Activity dumps are serialized on the Android main thread. Never wait for DSP.
extern "C" JNIEXPORT jlongArray JNICALL
Java_atrapos_dmach_playback_NativeSequencer_benchmark(JNIEnv* env, jobject, jboolean begin) {
    // Only the main thread owns these flags. A busy read must not consume
    // a closed generation, and a new begin must not erase its measurements.
    static bool collecting = false;
    static bool pending = false;
    const auto status = [env](jlong value) {
        auto result = env->NewLongArray(1);
        if (result) env->SetLongArrayRegion(result, 0, 1, &value);
        return result;
    };
    if (collecting) {
        const bool expired = std::chrono::steady_clock::now() >= expires;
        if (begin && !expired) return status(-4); // already active
        pending = session.exchange(0) != 0 && !expired;
        collecting = false;
        if (!pending && !begin) return status(-2); // expired
    }
    if (begin && pending) return status(-3); // collect the previous result first
    if (writers.load() != 0) return status(-1); // busy
    if (begin) {
        auto result = env->NewLongArray(0);
        if (!result) return nullptr;
        for (auto& stage : stages) stage = {};
        expires = std::chrono::steady_clock::now() + std::chrono::seconds(90);
        if (++generation == 0) ++generation;
        session.store(generation);
        collecting = true;
        return result;
    }
    if (!pending) return nullptr;
    std::array<jlong, StageCount * 6> values{};
    size_t i = 0;
    for (const auto& timing : stages) {
        values[i++] = timing.count;
        values[i++] = timing.totalNs;
        values[i++] = timing.maxNs;
        values[i++] = timing.percentile(95);
        values[i++] = timing.percentile(99);
        values[i++] = timing.bins[overflow];
    }
    auto result = env->NewLongArray(values.size());
    if (result) {
        env->SetLongArrayRegion(result, 0, values.size(), values.data());
        if (!env->ExceptionCheck()) pending = false;
    }
    return result;
}
}
#endif
