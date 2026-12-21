#include "sequencer_bridge.h"
#include <jni.h>
#include <atomic>
#include <ctime>

namespace {
static_assert(std::atomic<uint64_t>::is_always_lock_free);
static_assert(std::atomic<uint32_t>::is_always_lock_free);
// Pd is the sole writer. Sequentially consistent atomics let the UI detect a
// publication between its data reads without ever waiting on the audio thread.
std::atomic<uint32_t> revision{0};
std::atomic<uint64_t> ratchetMillis[8]{};
std::atomic<uint64_t> positions{0};
std::atomic<uint64_t> tickMillis{0};
std::atomic<uint32_t> intervalMicros{0};
std::atomic<uint32_t> laneHits{0};
}

static uint64_t monotonicMillis() {
    timespec now{};
    clock_gettime(CLOCK_MONOTONIC, &now);
    return now.tv_sec * 1000ULL + now.tv_nsec / 1000000;
}

void publishRatchetHit(int channel) {
    ratchetMillis[channel].store(monotonicMillis(), std::memory_order_relaxed);
}

void publishPlayhead(int globalStep, uint64_t lanes, uint8_t hits, uint8_t boundaryRepeats, double durationMs) {
    const auto millis = monotonicMillis();
    ++revision;
    if (globalStep < 0) {
        for (auto& time : ratchetMillis) time.store(0);
    } else if (boundaryRepeats) {
        // Publish repeats on the step boundary with the position that produced them.
        for (int i = 0; i < 8; ++i) {
            if (boundaryRepeats & (1u << i)) ratchetMillis[i].store(millis);
        }
    }
    positions.store((uint64_t(globalStep + 1) << 48) | lanes);
    tickMillis.store(millis);
    intervalMicros.store(static_cast<uint32_t>(durationMs * 1000. + .5));
    laneHits.store(hits);
    ++revision;
}

extern "C" JNIEXPORT void JNICALL
Java_atrapos_dmach_playback_NativeSequencer_sample(JNIEnv* env, jobject, jlongArray snapshot) {
    // On contention the caller keeps its previous complete snapshot for this frame.
    const auto before = revision.load();
    if (!snapshot || (before & 1u)) return;
    const auto length = env->GetArrayLength(snapshot);
    if (length != 3 && length != 11) return;
    jlong values[11]{
        static_cast<jlong>(positions.load()),
        static_cast<jlong>(tickMillis.load())
    };
    if (length == 3) {
        values[2] = intervalMicros.load();
    } else {
        values[10] = laneHits.load();
        for (int i = 0; i < 8; ++i) values[2 + i] = ratchetMillis[i].load();
    }
    if (revision.load() != before) return;
    env->SetLongArrayRegion(snapshot, 0, length, values);
}
