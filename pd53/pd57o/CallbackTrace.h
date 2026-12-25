#pragma once

#include <atomic>
#include <cstdint>
#include <sstream>
#include <time.h>
#include "CallbackBenchmark.h"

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

// Opt in before Play. One middle block at the one-based render positions
// used for the Max spike and Casual POLY overlap / release comparisons.
constexpr int probeAt[] = {1, 7, 37, 39, 45, 47, 76, 79, 82, 85, 89};
constexpr int probeCount = sizeof(probeAt) / sizeof(probeAt[0]);
struct PlayProbe {
    struct Point {
        int callback, blocks;
        int64_t elapsed, wait, graph, cpu;
        DmachTick tick;
    } points[probeCount]{};
    int renders = 0;
    std::atomic<int> published{0};
};
constexpr int firstReopen = 3;
static PlayProbe probes[firstReopen - 1];
static std::atomic<bool> armNextPlay{false};

struct Window {
    int64_t origin = 0;
    PlayProbe *probe = nullptr;
    std::atomic<int> published{0};
    Row rows[capacity]{};
};

// Keep phase 0 for startup and 1–2 for Play. A foreground return can
// reopen the stream without sending another Play command.
constexpr int windowCount = firstReopen + 8;
static Window windows[windowCount];
static std::atomic<int> phase{-1};
static std::atomic<int> streamId{0};
static std::atomic<unsigned> playGeneration{0};
static Window *current = nullptr;
static Row benchmarkRow;
static int64_t renderCpu, renderGraph;
static unsigned tickId;
static bool benchmarking = false;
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
        // Continue signalling after both diagnostic trace windows are full.
        playGeneration.fetch_add(1, std::memory_order_relaxed);
        if (nextPlay < firstReopen) {
            next = nextPlay++;
            if (armNextPlay.exchange(false)) windows[next].probe = &probes[next - 1];
        }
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
    if (selectedPhase == -2) {
        armNextPlay.store(true);
        return "Requested next Play profile (phases 1 and 2 only)\n";
    }
    if (selectedPhase == -3) {
        text << "phase,render,callbackIndex,blocks,blockIndex,pdNs,waitNs,graphNs,cpuNs,kind,calls,operatorNs\n";
        for (int p = 1; p < firstReopen; ++p) {
            const auto &probe = probes[p - 1];
            const int count = probe.published.load(std::memory_order_acquire);
            for (int i = 0; i < count; ++i) {
                const auto &r = probe.points[i];
                for (int k = 0; k < dmachKinds; ++k) {
                    if (!r.tick.calls[k]) continue;
                    text << p << ',' << probeAt[i] << ',' << r.callback << ',' << r.blocks << ','
                         << r.tick.selectedBlock << ',' << r.elapsed << ',' << r.wait << ',' << r.graph
                         << ',' << r.cpu << ',' << dmachLabels[k] << ',' << r.tick.calls[k] << ','
                         << r.tick.ns[k] << '\n';
                }
            }
        }
        return text.str();
    }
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

unsigned dmachPlayGeneration() {
    return callback_trace::playGeneration.load(std::memory_order_relaxed);
}

extern "C" bool dmachBeginCallback(int frames, int rate) {
    using namespace callback_trace;
    if (frames <= 0 || rate <= 0) return false;
    const auto generation = callback_benchmark::active.load();
    if (generation) {
        started = now();
        benchmarking = callback_benchmark::beginCallback(started, generation);
        if (benchmarking) {
            benchmarkRow = {};
            renderCpu = renderGraph = 0;
            tickId = 0;
            benchmarkRow.read[0] = benchmarkRow.read[1] = -1;
            benchmarkRow.stream = streamId.load();
            benchmarkRow.frames = frames;
            benchmarkRow.rate = rate;
        }
    }
    const int p = phase.load(std::memory_order_acquire);
    if (p < 0 || p >= windowCount) return benchmarking;
    auto &window = windows[p];
    static int finished = -1;
    if (p == finished) return benchmarking;
    if (!benchmarking) started = now();
    const int index = window.published.load(std::memory_order_relaxed);
    const auto limit = p >= firstReopen ? reopenWindowNs : windowNs;
    if (index >= capacity || started - window.origin >= limit) {
        finished = p;
        return benchmarking;
    }
    current = &window;
    window.rows[index] = {started - window.origin, 0, 0, 0, streamId.load(), frames, rate, -1, 0,
                          {}, {}, {}, 0, 0, 0};
    return true;
}

extern "C" void dmachQueue(int edge, int64_t written, int64_t read, int size, int capacityFrames, int burst) {
    using namespace callback_trace;
    if (benchmarking) {
        benchmarkRow.written[edge] = written;
        benchmarkRow.read[edge] = read;
        benchmarkRow.size[edge] = size;
        benchmarkRow.capacityFrames = capacityFrames;
        benchmarkRow.burst = burst;
    }
    if (!current) return;
    auto &row = current->rows[current->published.load(std::memory_order_relaxed)];
    row.written[edge] = written;
    row.read[edge] = read;
    row.size[edge] = size;
    row.capacityFrames = capacityFrames;
    row.burst = burst;
}

extern "C" void dmachEndCallback(int xruns) {
    using namespace callback_trace;
    const auto duration = now() - started;
    if (benchmarking) {
        const auto &r = benchmarkRow;
        // AAudio hasn't committed this callback's new frames yet.
        const auto queue = [&](int edge) {
            return callback_benchmark::queueFrames(r.written[edge], r.read[edge], r.capacityFrames);
        };
        callback_benchmark::publish({started, duration, r.pdTime, r.pdWait,
                                     r.stream, r.frames, r.rate, r.size[1], r.burst, xruns,
                                     r.renders, r.pdFrames, r.size[0], queue(0), queue(1),
                                     renderCpu, renderGraph, tickId});
        benchmarking = false;
    }
    if (!current) return;
    const int index = current->published.load(std::memory_order_relaxed);
    auto &row = current->rows[index];
    row.duration = duration;
    row.xruns = xruns < 0 ? -1 : xruns;
    current->published.store(index + 1, std::memory_order_release);
    current = nullptr;
}

extern "C" int dmachProcessTimed(int ticks, const float *input, float *output,
                                 int64_t *wait, DmachRender *render);

static int64_t threadCpuNs() {
    timespec stamp{};
    if (clock_gettime(CLOCK_THREAD_CPUTIME_ID, &stamp)) return -1;
    return int64_t(stamp.tv_sec) * 1000000000LL + stamp.tv_nsec;
}

void processLivePd(int ticks, float *output) {
    using namespace callback_trace;
    if (!current && !benchmarking) {
        libpd_process_float(ticks, nullptr, output);
        return;
    }
    // Startup/Play traces can overlap the benchmark. Time the same render once.
    int64_t wait = 0;
    DmachRender render{};
    auto *probe = current ? current->probe : nullptr;
    const int slot = probe ? probe->published.load(std::memory_order_relaxed) : 0;
    if (probe && ticks > 0) ++probe->renders;
    const bool sampling = probe && slot < probeCount && probe->renders == probeAt[slot];
    if (sampling) {
        render.sample = &probe->points[slot].tick;
        render.sample->selectedBlock = render.sample->tick = ticks / 2;
    }
    if (benchmarking && !current && !tickId) {
        tickId = callback_benchmark::selectTick(started, ticks);
        if (tickId) render.sample = &callback_benchmark::ticks[tickId - 1];
    }
    const auto begin = now();
    const bool timing = benchmarking || sampling;
    const auto cpuStart = timing ? threadCpuNs() : -1;
    dmachProcessTimed(ticks, nullptr, output, &wait, timing ? &render : nullptr);
    const auto cpuEnd = timing ? threadCpuNs() : -1;
    const auto elapsed = now() - begin;
    if (sampling) {
        auto &r = probe->points[slot];
        r.callback = current->published.load(std::memory_order_relaxed);
        r.blocks = ticks;
        r.elapsed = elapsed;
        r.wait = wait;
        r.graph = render.graphNs;
        r.cpu = cpuStart < 0 || cpuEnd < cpuStart ? -1 : cpuEnd - cpuStart;
        probe->published.store(slot + 1, std::memory_order_release);
    }
    if (benchmarking) {
        if (cpuStart < 0 || cpuEnd < cpuStart) renderCpu = -1;
        else if (renderCpu >= 0) renderCpu += cpuEnd - cpuStart;
        renderGraph += render.graphNs;
    }
    const int frames = ticks * libpd_blocksize();
    const auto record = [&](Row &row) {
        row.pdWait += wait;
        row.pdTime += elapsed;
        ++row.renders;
        row.pdFrames += frames;
    };
    if (benchmarking) record(benchmarkRow);
    if (current) record(current->rows[current->published.load(std::memory_order_relaxed)]);
}
