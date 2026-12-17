#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <list>

namespace live_ratchet {
struct Hit {
    uint64_t playedTick = 0;
    float velocity = 0.f, drumOffset = 0.f;
    int drumSemitone = 0;
    int notes[8]{}, noteCount = 0;

    bool sounding() const { return velocity > 0.f; }
};

// A delayed up event can turn a provisional hold back into a tap. Only a
// successful repeat from this hold counts, never a previously queued tap.
struct VoicePress {
    Hit source;
    bool held = false;
    bool repeated = false;

    void sounded(bool queuedTap) {
        if (held && !queuedTap) repeated = true;
    }

    bool needsTap() const { return source.sounding() && !repeated; }
};

class TapQueue {
    std::list<Hit> hits, retired;

public:
    bool empty() const { return hits.empty(); }

    // The JNI input caller supplies a node allocated before locking Pd.
    void push(const Hit& hit, std::list<Hit>& storage) {
        storage.front() = hit;
        hits.splice(hits.end(), storage, storage.begin());
    }

    Hit pop() {
        const auto hit = hits.front();
        retired.splice(retired.end(), hits, hits.begin());
        return hit;
    }

    void clear() {
        retired.splice(retired.end(), hits);
    }

    void reclaim(std::list<Hit>& storage) {
        storage.splice(storage.end(), retired);
    }
};

// Twelfths of a sixteenth represent both the straight and triplet detents.
constexpr int spacing[]{24, 12, 8, 6, 4, 3, 48, 32, 16, 2};

inline bool onBoundary(int stepPhase, int rate) {
    return (stepPhase * 12) % spacing[rate] == 0;
}

inline int nextBoundary(int stepPhase, int rate, double elapsedFraction) {
    const int origin = stepPhase * 12;
    const int passed = origin + static_cast<int>(std::floor(std::clamp(elapsedFraction, 0., 1.) * 12. + 1e-8));
    return std::min(12, (passed / spacing[rate] + 1) * spacing[rate] - origin);
}

inline double stepDurationMs(int globalStep, int length, double bpm, double swing, double spentSwing,
                             double queuedPeriod = 0.) {
    const int next = (globalStep + 1) % length;
    // A tempo edit changes the following metro interval, not its pending deadline.
    const double current = 15000. / bpm;
    const double period = queuedPeriod > 0. ? queuedPeriod : current;
    return period * (1. - spentSwing) + (next & 1) * current * swing;
}
}
