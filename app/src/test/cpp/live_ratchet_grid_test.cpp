#include "../../main/cpp/live_ratchet.h"

#include <array>
#include <cassert>
#include <cmath>
#include <vector>

int main() {
    live_ratchet::TapQueue taps;
    std::list<live_ratchet::Hit> storage(4);
    live_ratchet::Hit quiet, accent;
    quiet.velocity = .25f;
    quiet.drumSemitone = -2;
    accent.velocity = 1.f;
    accent.drumSemitone = 5;
    taps.push(quiet, storage);
    taps.push(accent, storage);
    const auto first = taps.pop();
    taps.push(quiet, storage);
    const auto second = taps.pop();
    assert(first.velocity == .25f && first.drumSemitone == -2);
    assert(second.velocity == 1.f && second.drumSemitone == 5);
    assert(taps.pop().velocity == .25f && taps.empty());
    taps.push(accent, storage);
    taps.clear();
    assert(taps.empty());
    taps.reclaim(storage);
    assert(storage.size() == 4);

    live_ratchet::VoicePress press{quiet};
    assert(press.needsTap());
    press.held = true;
    assert(press.needsTap());
    press.sounded(true); // A queued tap belonged to an earlier press.
    assert(press.needsTap());
    press.sounded(false);
    assert(!press.needsTap());
    press = {};
    assert(!press.needsTap());

    // One full eight-step phase and the first step after wrap, in twelfths.
    constexpr std::array<int, 10> periods{24, 12, 8, 6, 4, 3, 48, 32, 16, 2};
    for (int rate = 0; rate < 10; ++rate) {
        std::vector<int> expected, actual;
        for (int tick = 0; tick < 9 * 12; tick += periods[rate]) expected.push_back(tick);
        for (int step = 0; step <= 8; ++step) {
            const int phase = step % 8;
            if (live_ratchet::onBoundary(phase, rate)) actual.push_back(12 * step);
            for (int position = 0; position < 12;) {
                const int next = live_ratchet::nextBoundary(phase, rate, position / 12.0);
                assert(next > position && next <= 12);
                if (next < 12) actual.push_back(12 * step + next);
                position = next;
            }
        }
        assert(actual == expected);
    }
    assert(live_ratchet::nextBoundary(2, 7, 0.51) == 8);
    assert(live_ratchet::nextBoundary(1, 8, 0.10) == 4);
    assert(live_ratchet::nextBoundary(7, 9, 0.50) == 8);

    // Switching from 1/32 to 1/16T mid-roll rejoins the triplet grid.
    assert(live_ratchet::nextBoundary(0, 2, 0.51) == 8);
    assert(live_ratchet::nextBoundary(1, 2, 0.10) == 4);

    auto duration = [](int step, int length) {
        return live_ratchet::stepDurationMs(step, length, 120.0, 0.5, (step & 1) * 0.5);
    };
    assert(std::abs(duration(0, 16) - 187.5) < 0.001);
    assert(std::abs(duration(1, 16) - 62.5) < 0.001);
    // An odd pattern wraps from its last even step to another undelayed step.
    assert(std::abs(duration(14, 15) - 125.0) < 0.001);
    // Swing was turned off while this odd tick was already delayed by half a step.
    assert(std::abs(live_ratchet::stepDurationMs(1, 16, 120., 0., 0.5) - 62.5) < 0.001);
    for (double bpm : {60., 120., 240.}) {
        const double left = live_ratchet::stepDurationMs(1, 16, bpm, .5, .5, 125.);
        assert(187.5 + left / 2 == 218.75);
        assert(live_ratchet::stepDurationMs(2, 16, bpm, .5, 0.) == 22500. / bpm);
    }
    // A length change also moved the current tick to an even step.
    assert(std::abs(live_ratchet::stepDurationMs(0, 15, 120., 0.25, 0.5) - 93.75) < 0.001);
}
