#pragma once

#include <atomic>
#include <cstdint>
#include <sstream>
#include <time.h>

// pd57o Debug only. There is one live AAudio output per process. The callback
// publishes immutable rows, and only the dumpsys reader formats them.
namespace callback_trace {
constexpr int capacity = 4096;
constexpr int64_t windowNs = 4000000000LL;
constexpr int64_t reopenWindowNs = 12000000000LL;

struct Row {
    int64_t offset, duration, pdWait, pdTime;
    int stream, frames, rate, xruns, renders;
    int64_t written[2], read[2];
    int size[2], capacityFrames, burst, pdFrames;
};

struct Window {
    int64_t origin = 0;
    std::atomic<int> published{0};
    Row rows[capacity]{};
};

// Keep phase 0 for startup and 1–2 for Play. A foreground return can
// reopen the stream without sending another Play command.
constexpr int firstReopen = 3;
constexpr int windowCount = firstReopen + 8;
static Window windows[windowCount];
static std::atomic<int> phase{-1};
static std::atomic<int> streamId{0};
static Window *current = nullptr;
static int64_t started;

inline int64_t now() {
    timespec stamp{};
    clock_gettime(CLOCK_MONOTONIC, &stamp);
    return int64_t(stamp.tv_sec) * 1000000000LL + stamp.tv_nsec;
}

// Called under the controller stream mutex. Never recycle a published row.
inline void mark(bool play) {
    static int nextPlay = 1;
    static int nextReopen = firstReopen;
    int next = -1;
    if (play) {
        if (nextPlay < firstReopen) next = nextPlay++;
    } else if (++streamId == 1) {
        next = 0;
    } else if (nextPlay > 1 && nextReopen < windowCount) {
        next = nextReopen++;
    }
    if (next >= 0) windows[next].origin = now();
    phase.store(next, std::memory_order_release);
}

inline std::string dump(int selectedPhase = -1, int page = -1) {
    constexpr int pageSize = 800;
    std::ostringstream text;
    text << "phase,stream,offsetNs,frames,rate,durationNs,budgetNs,overBudget,pdCalls,pdNs,pdLockWaitNs,xruns,"
            "written0,read0,size0,written1,read1,size1,capacity,burst,pdFrames\n";
    for (int p = 0; p < windowCount; ++p) {
        if (selectedPhase >= 0 && p != selectedPhase) continue;
        const auto &window = windows[p];
        const int count = window.published.load(std::memory_order_acquire);
        if (page > capacity / pageSize) continue;
        const int first = page < 0 ? 0 : page * pageSize;
        const int end = page < 0 ? count : first + pageSize;
        for (int i = first; i < count && i < end; ++i) {
            const Row &r = window.rows[i];
            const int64_t budget = int64_t(r.frames) * 1000000000LL / r.rate;
            text << p << ',' << r.stream << ',' << r.offset << ',' << r.frames << ',' << r.rate
                 << ',' << r.duration << ',' << budget << ',' << (r.duration > budget)
                 << ',' << r.renders << ',' << r.pdTime << ',' << r.pdWait << ',' << r.xruns
                 << ',' << r.written[0] << ',' << r.read[0] << ',' << r.size[0]
                 << ',' << r.written[1] << ',' << r.read[1] << ',' << r.size[1]
                 << ',' << r.capacityFrames << ',' << r.burst << ',' << r.pdFrames << '\n';
        }
    }
    return text.str();
}
} // namespace callback_trace

extern "C" bool dmachBeginCallback(int frames, int rate) {
    using namespace callback_trace;
    const int p = phase.load(std::memory_order_acquire);
    if (p < 0 || p >= windowCount || frames <= 0 || rate <= 0) return false;
    auto &window = windows[p];
    static int finished = -1;
    if (p == finished) return false;
    started = now();
    const int index = window.published.load(std::memory_order_relaxed);
    const auto limit = p >= firstReopen ? reopenWindowNs : windowNs;
    if (index >= capacity || started - window.origin >= limit) {
        finished = p;
        return false;
    }
    current = &window;
    window.rows[index] = {started - window.origin, 0, 0, 0, streamId.load(), frames, rate, -1, 0,
                          {}, {}, {}, 0, 0, 0};
    return true;
}

extern "C" void dmachQueue(int edge, int64_t written, int64_t read, int size, int capacityFrames, int burst) {
    using namespace callback_trace;
    auto &row = current->rows[current->published.load(std::memory_order_relaxed)];
    row.written[edge] = written;
    row.read[edge] = read;
    row.size[edge] = size;
    row.capacityFrames = capacityFrames;
    row.burst = burst;
}

extern "C" void dmachEndCallback(int xruns) {
    using namespace callback_trace;
    const int index = current->published.load(std::memory_order_relaxed);
    auto &row = current->rows[index];
    row.duration = now() - started;
    row.xruns = xruns < 0 ? -1 : xruns;
    current->published.store(index + 1, std::memory_order_release);
    current = nullptr;
}

extern "C" int dmachProcessTimed(int ticks, const float *input, float *output, int64_t *wait);

void processLivePd(int ticks, float *output) {
    using namespace callback_trace;
    if (!current) {
        libpd_process_float(ticks, nullptr, output);
        return;
    }
    auto &row = current->rows[current->published.load(std::memory_order_relaxed)];
    const auto begin = now();
    dmachProcessTimed(ticks, nullptr, output, &row.pdWait);
    row.pdTime += now() - begin;
    ++row.renders;
    row.pdFrames += ticks * libpd_blocksize();
}
