#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include "vendor/plateau/Plateau/Dattorro.hpp"

// One shared wet-only Plateau. No allocation in parameter updates or processing.
class PlateauReverb {
public:
    void setSampleRate(float rate) {
        if (sampleRate == rate) return;
        sampleRate = rate;
        reverb.setSampleRate(rate);
        reverb.enableInputDiffusion(true);
        reverb.setInputFilterLowCutoffPitch(lowCutPitch);
        reverb.setTankFilterLowCutFrequency(lowCutPitch);
        reverb.setTankModSpeed(1.0);
        reverb.setTankModShape(0.5);
        appliedInputDiffusion = true;
        blockSmoothing = 1.0 - std::exp(-64.0 / (0.02 * rate));
        // Leave the longest delay's read head at least 1% forward motion during expansion.
        maxSizeStep = 0.99 / (rate * Dattorro1997Tank::longestDelaySeconds());
        applied.fill(-1.0);
        additionalApplied.fill(-1.0);
        settled = false;
    }

    void setParameters(const float* parameters) {
        for (std::size_t i = 0; i < target.size(); ++i) target[i] = parameters[i];
    }

    void setAdditionalParameters(const float* parameters) {
        for (std::size_t i = 0; i < additionalTarget.size(); ++i) additionalTarget[i] = parameters[i];
        inputDiffusion = parameters[4] >= 0.5f;
    }

    void reset() {
        reverb.clear();
        settled = false;
    }

    void resetModulationPhase() { reverb.resetModulationPhase(); }

    void process(float** input, float** output, int count) {
        // Control targets update once per <=64-frame block.
        // A shorter final block uses a proportionally smaller smoothing step.
        const double smoothing = blockSmoothing * count / 64.0;
        std::array<bool, 7> changed{};
        for (std::size_t i = 0; i < current.size(); ++i) {
            const double delta = target[i] - current[i];
            // Predelay uses a crossfade between fixed taps instead of a moving tap.
            current[i] = !settled || i == 4 || std::abs(delta) < 1.e-5
                ? target[i] : current[i] + smoothing * delta;
            changed[i] = current[i] != applied[i];
        }
        const double startSize = 0.1 + 3.9 * applied[5] * applied[5];
        double size = 0.1 + 3.9 * current[5] * current[5];
        // Bound the actual delay growth after the squared knob mapping. Feed the
        // limited position back into smoothing so a reversal responds immediately.
        if (settled && size > startSize + maxSizeStep * count) {
            size = startSize + maxSizeStep * count;
            current[5] = std::sqrt((size - 0.1) / 3.9);
        }
        if (changed[0]) reverb.setTankFilterHighCutFrequency(10.0 - 6.0 * current[0]);
        if (changed[1]) reverb.setTankDiffusion(10.0 * current[1]);
        if (changed[2]) reverb.setInputFilterHighCutoffPitch(4.0 + 6.0 * current[2]);
        if (changed[3] || changed[5]) {
            // Nominal unfiltered RT60: four decay multipliers per full tank loop.
            // Actual decay also depends on filtering, diffusion and modulation.
            const double seconds = 0.3 + 29.7 * current[3] * current[3];
            const double loopSeconds = (21589.0 / 29761.0) * size;
            reverb.setDecay(std::min(std::pow(0.001, loopSeconds / (4.0 * seconds)), 0.9995));
        }
        if (changed[4]) reverb.setPreDelay(0.2 * current[4], !settled);
        // Interpolate the actual delay scale, landing exactly on the block target.
        const bool rampSize = changed[5] && settled;
        const double sizeStep = rampSize ? (size - startSize) / count : 0.0;
        if (!settled) reverb.setTimeScale(size);
        if (changed[6]) reverb.setTankModDepth(4.0 * current[6]);
        for (std::size_t i = 0; i < additionalCurrent.size(); ++i) {
            const double delta = additionalTarget[i] - additionalCurrent[i];
            additionalCurrent[i] = !settled || std::abs(delta) < 1.e-5
                ? additionalTarget[i] : additionalCurrent[i] + smoothing * delta;
            if (additionalCurrent[i] == additionalApplied[i]) continue;
            const double value = additionalCurrent[i];
            switch (i) {
                case 0: reverb.setTankModSpeed(std::pow(2.0, 4.0 * value - 2.0)); break;
                case 1: reverb.setTankModShape(value); break;
                case 2: reverb.setInputFilterLowCutoffPitch(lowCutPitch + lowCutOctaves * value); break;
                case 3: reverb.setTankFilterLowCutFrequency(lowCutPitch + lowCutOctaves * value); break;
            }
        }
        if (inputDiffusion != appliedInputDiffusion) {
            reverb.enableInputDiffusion(inputDiffusion, !settled);
            appliedInputDiffusion = inputDiffusion;
        }
        additionalApplied = additionalCurrent;
        applied = current;
        settled = true;

        for (int i = 0; i < count; ++i) {
            if (rampSize) reverb.setTimeScale(i + 1 == count ? size : startSize + (i + 1) * sizeStep);
            // Average stereo into the mono diffusion input; core sums both inputs.
            reverb.process(input[0][i] * 0.5, input[1][i] * 0.5);
            output[0][i] = static_cast<float>(reverb.getLeftOutput());
            output[1][i] = static_cast<float>(reverb.getRightOutput());
        }
    }

private:
    static constexpr double lowCutPitch = 0.5405683813627028; // 20 Hz
    static constexpr double lowCutOctaves = 6.643856189774724; // log2(2000 / 20)
    Dattorro reverb{44100.0, 4.0, 4.0};
    std::array<double, 7> target{0.5, 0.5, 0.8, 0.45, 0.1, 0.5, 0.1};
    std::array<double, 7> current{};
    std::array<double, 7> applied{};
    std::array<double, 4> additionalTarget{0.5, 0.5, 0.0, 0.0};
    std::array<double, 4> additionalCurrent{};
    std::array<double, 4> additionalApplied{};
    bool inputDiffusion = true;
    bool appliedInputDiffusion = true;
    double sampleRate = 0.0;
    double blockSmoothing = 1.0;
    double maxSizeStep = 0.0;
    bool settled = false;
};
