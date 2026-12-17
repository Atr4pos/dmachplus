// DMACH adapter for Chris Johnson's MIT-licensed TapeDelay2 processing source.
// DMach uses float buffers, double internal processing and a separate dry bus.
// Keep the wet return and float dither when updating the upstream source.
// Frequency/resonance changes are smoothed over 20 ms to avoid filter-state
// amplification during automation; initial configuration and CUT snap to target.
#pragma once
#define __TapeDelay2_H
#include <cmath>
#include <algorithm>
#include <cstdint>
using VstInt32 = int32_t;

class TapeDelay2 {
public:
    double A = 1., B = .45, C = .5, D = 0., E = 0.;
    double sampleRate = 48000.;
    double getSampleRate() const { return sampleRate; }
    void processReplacing(float**, float**, VstInt32);
    // Sleep stops coefficient smoothing. Leave tape and Flutter phase intact.
    void snapFiltersOnWake() { coefficientsValid = false; }

    void resetExportSeeds() {
        fpdL = initialSeedL;
        fpdR = initialSeedR;
    }

    void clear() {
        dL.clear();
        dR.clear();
        prevSampleL = delayL = sweepL = 0.;
        prevSampleR = delayR = sweepR = 0.;
        std::fill_n(regenFilterL, 9, 0.);
        std::fill_n(regenFilterR, 9, 0.);
        std::fill_n(outFilterL, 9, 0.);
        std::fill_n(outFilterR, 9, 0.);
        resetInterpolation();
        cycle = 0;
        coefficientsValid = false;
    }
private:
    void resetInterpolation() {
        std::fill_n(lastRefL, 9, 0.);
        std::fill_n(lastRefR, 9, 0.);
    }

    void prepare(int sampleFrames);
    double smoothFrequency = 0., smoothResonance = 0.;
    double smoothingRate = 0., smoothingAmount = 0.;
    int smoothingFrames = 0;
    bool coefficientsValid = false;
    double coefficientInputs[6]{};
    int cycleEnd = 1;
    // At most four input frames per tape tick. Keep every phase of the input
    // in the low-pass history, including frames at a block boundary.
    struct InputFilter {
        static constexpr int halfLength = 12;
        static constexpr int capacity = 2 * halfLength * 4 + 1;
        double weights[halfLength * 4 + 1]{};
        double left[2 * capacity]{}, right[2 * capacity]{};
        int radius = 0, write = 0;

        void reset(int factor);
        void push(double l, double r) {
            const int size = 2 * radius + 1;
            left[write] = left[write + size] = l;
            right[write] = right[write + size] = r;
            if (++write == size) write = 0;
        }

        void read(double& l, double& r) const {
            const int center = write + radius;
            l = left[center] * weights[0];
            r = right[center] * weights[0];
            for (int i = 1; i <= radius; ++i) {
                l += (left[center - i] + left[center + i]) * weights[i];
                r += (right[center - i] + right[center + i]) * weights[i];
            }
        }
    } inputFilter;
    double baseSpeed = 0., feedback = 0., vibSpeed = 0.;
    struct TapeBuffer {
        static constexpr int length = 88200;
        double samples[length]{};
        // Eighths of a cell per processing sample, including Flutter (under 30 cells).
        uint8_t writtenSpeed[length]{};
        bool firstLapAfterClear = false;

        void clear() {
            samples[0] = 0.;
            firstLapAfterClear = true;
        }

        double readAhead(int start, int end, double speed) const {
            // Until the first wrap, unwritten cells still contain the previous tail.
            if (firstLapAfterClear && end != 0 && (start == 0 || end < start)) return 0.;
            const double recorded = writtenSpeed[end] * .125;
            const double direct = samples[end];
            if (recorded == 0. || speed <= 1.5 * recorded) return direct;

            // Low-pass the old tape before skipping cells. A symmetric triangular
            // window spans two head strides and keeps the original read position.
            double sum = direct * speed;
            double weight = speed;
            for (int i = 1; i < speed; ++i) {
                const double tap = speed - i;
                int behind = end + i, ahead = end - i;
                if (behind >= length) behind -= length;
                if (ahead < 0) ahead += length;
                // At the first wrap only cells from start through zero have been written.
                const double past = firstLapAfterClear && behind > 0 && behind < start ? 0. : samples[behind];
                sum += (past + samples[ahead]) * tap;
                weight += 2. * tap;
            }
            const double mix = std::min(1., (speed / recorded - 1.5) * 2.);
            return direct + mix * (sum / weight - direct);
        }

        double advance(int start, int end, double previous, double increment, double speed) {
            const auto tag = static_cast<uint8_t>(speed * 8. + .5);
            if (start == end) {
                writtenSpeed[start] = tag;
                samples[start] = firstLapAfterClear ? 0. : previous;
                return samples[start];
            }
            const double wet = readAhead(start, end, speed);
            int pos = start;
            while (pos != end) {
                samples[pos] = previous;
                writtenSpeed[pos] = tag;
                previous += increment;
                if (--pos < 0) pos += length;
            }
            if (end == 0 || (start != 0 && end > start)) firstLapAfterClear = false;
            // The next feedback read uses this same filtered value before overwriting it.
            samples[end] = wet;
            return wet;
        }
    };
    TapeBuffer dL, dR;
    double prevSampleL = 0., delayL = 0., sweepL = 0.;
    double prevSampleR = 0., delayR = 0., sweepR = 0.;
    double regenFilterL[9]{}, regenFilterR[9]{}, outFilterL[9]{}, outFilterR[9]{};
    double lastRefL[9]{}, lastRefR[9]{};
    int cycle = 0;
    static constexpr uint32_t initialSeedL = 17389, initialSeedR = 29873;
    uint32_t fpdL = initialSeedL, fpdR = initialSeedR;
};

