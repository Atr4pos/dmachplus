#pragma once

#ifndef NDEBUG
#include <atomic>
#include <chrono>
#include <cstdint>

namespace benchmark {
// Keep the JNI rows in the same order as the stage names in Benchmark.kt.
enum Stage { Returns, Modal, Saturation, Oscillator, Delay, Reverb, PeriodicModulation, PolyDispatch, StageCount };
extern std::atomic<uint32_t> session;
static_assert(std::atomic<uint32_t>::is_always_lock_free);

class Timer {
    using Clock = std::chrono::steady_clock;
    const uint32_t id;
    const Stage stage;
    const Clock::time_point start;
public:
    explicit Timer(Stage target, bool enabled = true)
        : id(enabled ? session.load(std::memory_order_relaxed) : 0), stage(target),
          start(id ? Clock::now() : Clock::time_point{}) {}
    ~Timer();
};
}
#define DMACH_TIME_STAGE(name) benchmark::Timer timer##name(benchmark::name)
#else
#define DMACH_TIME_STAGE(name) ((void)0)
#endif
