#pragma once

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <sstream>
#include <vector>
#include "DspProfile.h"

// Only the live AAudio output writes. Activity dumps on the main thread open
// and close a generation, then read its immutable published prefix. A callback
// in flight at close can finish its own row without touching that prefix.
namespace callback_benchmark {
constexpr uint32_t limit = 65535;
constexpr uint32_t increment = limit + 1;
struct Sample {
    int64_t start, duration, pdTime, pdWait;
    int stream, frames, rate, size, burst, xruns;
    int renders, pdFrames, entrySize, entryQueue, queued;
    int64_t cpuNs, graphNs;
    unsigned tickId;
};
constexpr int unknownQueue = INT32_MIN;
inline int queueFrames(int64_t written, int64_t read, int capacity) {
    if (written < 0 || read < 0 || capacity <= 0) return unknownQueue;
    const auto delta = written - read;
    return delta < -capacity || delta > capacity ? unknownQueue : static_cast<int>(delta);
}
static Sample samples[limit];
static std::atomic<uint32_t> active{0}, published{0};
static uint32_t recording = 0; // audio thread only

// At most one profiled block per 64 callbacks, outside startup. Publish
// the slot only with its completed callback. Never reuse it in this window.
static DmachTick ticks[limit / 64 + 1];
inline unsigned selectTick(int64_t start, int blocks) {
    static uint32_t previous = 0;
    const auto index = recording & limit;
    const auto group = recording / 64;
    if (!index || blocks <= 0 || start - samples[0].start < 6000000000LL || group == previous)
        return 0;
    // Vary both offsets without using the musical RNG. Leave at least eight
    // callbacks for a render at the observed 1,920/240-frame cadence.
    const uint32_t spread = group * 0x9e3779b9u;
    if (index % 64 < (spread >> 29) * 8) return 0;
    previous = group;
    auto &tick = ticks[index / 64];
    tick = {};
    tick.selectedBlock = tick.tick = (spread >> 8) % blocks;
    return index / 64 + 1;
}

inline bool beginCallback(int64_t start, uint32_t generation) {
    // The high half identifies the window, the low half counts complete rows.
    if ((recording & ~limit) != generation) recording = generation;
    const auto index = recording & limit;
    if (index == limit || (index && start - samples[0].start >= 90000000000LL)) {
        active.compare_exchange_strong(generation, 0);
        return false;
    }
    return true;
}

inline void publish(const Sample &sample) {
    samples[recording & limit] = sample;
    published.store(++recording, std::memory_order_release);
}

// Sorting and JSON formatting occur only after capture on the dump thread.
inline void distribution(std::ostringstream &out, std::vector<int64_t> &ns, int64_t &sortNs) {
    if (ns.empty()) {
        out << "null";
        return;
    }
    const auto start = std::chrono::steady_clock::now();
    std::sort(ns.begin(), ns.end());
    sortNs += std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now() - start).count();
    const auto percentile = [&](size_t p) { return ns[(ns.size() * p - 1) / 100] / 1000.0; };
    out << R"({"count":)" << ns.size() << R"(,"min":)" << ns.front() / 1000.0
        << R"(,"p01":)" << percentile(1) << R"(,"p50":)" << percentile(50)
        << R"(,"p95":)" << percentile(95) << R"(,"p99":)" << percentile(99)
        << R"(,"max":)" << ns.back() / 1000.0 << '}';
}

// A counter increase can follow the depleted callback. Include both edges of
// the preceding and current callbacks without copying a whole trace to dumpsys.
inline void writeEventRow(std::ostringstream &out, uint32_t i) {
    const auto &s = samples[i];
    out << R"({"index":)" << i << R"(,"offsetUs":)" << (s.start - samples[0].start) / 1000.0
        << R"(,"durationUs":)" << s.duration / 1000.0 << R"(,"pdUs":)" << s.pdTime / 1000.0
        << R"(,"pdCpuNs":)" << s.cpuNs << R"(,"graphNs":)" << s.graphNs
        << R"(,"lockUs":)" << s.pdWait / 1000.0 << R"(,"renders":)" << s.renders
        << R"(,"pdFrames":)" << s.pdFrames << R"(,"xruns":)" << s.xruns
        << R"(,"entryBuffer":)" << s.entrySize << R"(,"exitBuffer":)" << s.size
        << R"(,"entryQueueFrames":)";
    if (s.entryQueue == unknownQueue) out << "null"; else out << s.entryQueue;
    out << R"(,"exitQueueFrames":)";
    if (s.queued == unknownQueue) out << "null"; else out << s.queued;
    out << '}';
}

inline std::string capture(bool begin) {
    static uint32_t generation = 0;
    if (begin) {
        generation += increment;
        if (!generation) generation = increment;
        active.store(generation);
        return R"({"status":"armed"})";
    }
    const auto id = active.exchange(0);
    const auto prefix = published.load(std::memory_order_acquire);
    if (!id) return R"({"status":"expired or full"})";
    const auto count = prefix & limit;
    if ((prefix & ~limit) != id || !count) return R"({"status":"no callbacks"})";
    const auto &first = samples[0];
    const auto &last = samples[count - 1];
    std::vector<int64_t> duration, margin, queue, delay;
    std::vector<int64_t> pd, lock, work, outside, noRender;
    std::vector<int64_t> offCpu, sampled, ordinary;
    DmachTick totals{};
    std::ostringstream positions;
    int64_t cpuNs = 0, pairedNs = 0, graphNs = 0;
    int64_t callbackNs = 0, pdNs = 0, lockNs = 0, renderedFrames = 0, outputFrames = 0;
    int renderCalls = 0, multiple = 0, longRenders = 0, zeroQueue = 0, negativeQueue = 0;
    constexpr uint32_t eventLimit = 4;
    uint32_t events[eventLimit]{}, increases = 0;
    int minSize = first.size, maxSize = first.size;
    int minFrames = first.frames, maxFrames = first.frames;
    int overruns = 0, late = 0;
    bool reset = false, missing = false;
    for (uint32_t i = 0; i < count; ++i) {
        const auto &s = samples[i];
        if (s.stream != first.stream || s.rate != first.rate || s.burst != first.burst)
            return R"({"status":"stream changed"})";
        const auto period = int64_t(s.frames) * 1000000000LL / s.rate;
        if (s.pdWait < 0 || s.pdTime < s.pdWait || s.duration < s.pdTime)
            return R"({"status":"invalid Pd timing"})";
        callbackNs += s.duration;
        outputFrames += s.frames;
        if (s.renders) {
            renderCalls += s.renders;
            renderedFrames += s.pdFrames;
            if (s.renders > 1) ++multiple;
            if (s.duration > period) ++longRenders;
            pdNs += s.pdTime;
            graphNs += s.graphNs;
            if (s.cpuNs >= 0) {
                cpuNs += s.cpuNs;
                pairedNs += s.pdTime;
                offCpu.push_back(s.pdTime - s.cpuNs);
            }
            if (s.tickId && ticks[s.tickId - 1].tick < 0) {
                const auto &tick = ticks[s.tickId - 1];
                if (!sampled.empty()) positions << ',';
                positions << '[' << i << ',' << s.start - first.start << ',' << pd.size() + 1
                          << ',' << tick.selectedBlock << ',' << s.pdTime << ']';
                for (int k = 0; k < dmachKinds; ++k) {
                    totals.ns[k] += tick.ns[k];
                    totals.calls[k] += tick.calls[k];
                }
                sampled.push_back(s.pdTime);
            } else ordinary.push_back(s.pdTime);
            lockNs += s.pdWait;
            pd.push_back(s.pdTime);
            lock.push_back(s.pdWait);
            work.push_back(s.pdTime - s.pdWait);
            outside.push_back(s.duration - s.pdTime);
        } else {
            noRender.push_back(s.duration);
        }
        duration.push_back(s.duration);
        margin.push_back(period - s.duration);
        if (s.duration > period) ++overruns;
        if (s.queued == 0) ++zeroQueue;
        if (s.queued < 0 && s.queued != unknownQueue) ++negativeQueue;
        if (s.queued >= 0) queue.push_back(int64_t(s.queued) * 1000000000LL / s.rate);
        minSize = std::min(minSize, s.size);
        maxSize = std::max(maxSize, s.size);
        minFrames = std::min(minFrames, s.frames);
        maxFrames = std::max(maxFrames, s.frames);
        if (s.xruns < 0) missing = true;
        if (!i) continue;
        const auto &prev = samples[i - 1];
        if (s.xruns >= 0 && s.xruns < prev.xruns) reset = true;
        if (prev.xruns >= 0 && s.xruns > prev.xruns) {
            if (increases < eventLimit) events[increases] = i;
            ++increases;
        }
        const int64_t expected = int64_t(prev.frames) * 1000000000LL / prev.rate;
        const int64_t extra = s.start - prev.start - expected;
        delay.push_back(std::max<int64_t>(0, extra));
        if (extra >= expected) ++late;
    }
    std::ostringstream out;
    int64_t sortNs = 0;
    out.precision(12);
    out << R"({"status":"ok","stream":)" << first.stream << R"(,"rate":)" << first.rate
        << R"(,"framesMin":)" << minFrames << R"(,"framesMax":)" << maxFrames
        << R"(,"bufferMin":)" << minSize << R"(,"bufferMax":)" << maxSize
        << R"(,"burst":)" << first.burst << R"(,"overBudget":)" << overruns
        << R"(,"lateByPeriod":)" << late << R"(,"xrunReset":)" << (reset ? "true" : "false")
        << R"(,"xruns":)";
    if (missing || reset || count < 2) out << "null";
    else out << last.xruns - first.xruns;
    out << R"(,"durationUs":)";
    distribution(out, duration, sortNs);
    out << R"(,"periodMarginUs":)";
    distribution(out, margin, sortNs);
    out << R"(,"queueAtReturnUs":)";
    distribution(out, queue, sortNs);
    out << R"(,"arrivalDelayUs":)";
    distribution(out, delay, sortNs);
    // Per rendering callback, summing all Pd calls within it. Lock acquisition
    // is nested in pdTime. Subtract on each row before computing percentiles.
    // Keep absolute endpoints so separate windows on the same live stream
    // can expose a counter rise in the gap without extending either window.
    out << R"(,"pipeline":{"firstXruns":)";
    if (first.xruns < 0) out << "null"; else out << first.xruns;
    out << R"(,"lastXruns":)";
    if (last.xruns < 0) out << "null"; else out << last.xruns;
    out << R"(,"firstBuffer":)" << first.entrySize << R"(,"lastBuffer":)" << last.size
        << R"(,"renderCallbacks":)" << pd.size() << R"(,"renderCalls":)" << renderCalls
        << R"(,"multipleRenderCallbacks":)" << multiple << R"(,"renderFrames":)" << renderedFrames
        << R"(,"outputFrames":)" << outputFrames << R"(,"renderOverBudget":)" << longRenders
        << R"(,"callbackTotalNs":)" << callbackNs << R"(,"pdTotalNs":)" << pdNs
        << R"(,"lockTotalNs":)" << lockNs << R"(,"zeroQueue":)" << zeroQueue
        << R"(,"negativeQueue":)" << negativeQueue << R"(,"pdUs":)";
    distribution(out, pd, sortNs);
    out << R"(,"lockUs":)";
    distribution(out, lock, sortNs);
    out << R"(,"pdExcludingLockUs":)";
    distribution(out, work, sortNs);
    out << R"(,"outsidePdUs":)";
    distribution(out, outside, sortNs);
    out << R"(,"noRenderUs":)";
    distribution(out, noRender, sortNs);
    out << R"(,"pdCpuNs":)" << cpuNs << R"(,"pairedWallNs":)" << pairedNs
        << R"(,"graphNs":)" << graphNs << R"(,"wallMinusCpuUs":)";
    distribution(out, offCpu, sortNs);
    out << R"(,"sampledRenderUs":)";
    distribution(out, sampled, sortNs);
    out << R"(,"ordinaryRenderUs":)";
    distribution(out, ordinary, sortNs);
    out << R"(,"sortNs":)" << sortNs << R"(,"samplePositions":[)" << positions.str() << R"(],"sampledOps":{)";
    bool comma = false;
    for (int k = 0; k < dmachKinds; ++k) {
        if (!totals.calls[k]) continue;
        if (comma) out << ',';
        comma = true;
        out << '"' << dmachLabels[k] << R"(":{"calls":)" << totals.calls[k]
            << R"(,"ns":)" << totals.ns[k] << '}';
    }
    out << R"(},"xrunIncreases":)" << increases << R"(,"xrunEvents":[)";
    for (uint32_t j = 0; j < std::min(increases, eventLimit); ++j) {
        if (j) out << ',';
        out << R"({"previous":)";
        writeEventRow(out, events[j] - 1);
        out << R"(,"current":)";
        writeEventRow(out, events[j]);
        out << '}';
    }
    out << "]}}";
    return out.str();
}
} // namespace callback_benchmark
