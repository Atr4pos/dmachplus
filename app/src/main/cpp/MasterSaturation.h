// SPDX-License-Identifier: GPL-3.0-only
// Adapted from ChowDSP ADAASoftClipper and ADAAWaveshaper (2.4.0).
// See assets/licenses/ChowDSP.txt for upstream revision and changes.
#pragma once

#include <algorithm>
#include <cmath>

class MasterSaturation {
public:
    void prepare(float sampleRate) {
        rampLength = std::max(1, static_cast<int>(sampleRate * .008f));
        highPassCoefficient = -std::expm1(-6.28318530718f * 10.f / sampleRate);
        clear();
    }

    void clear() {
        leftState = {};
        rightState = {};
        historyPending = false;
        drive.finish();
        mix.finish();
        alignedPath.finish();
        active.finish();
        pairedLevel.finish();
        startPair = false;
    }

    void setParameters(float drive01, float mix01, bool bypass, float trimDb = 0.f) {
        const bool opposed = (drive01 - driveSetting) * (trimDb - trimSetting) < 0.f;
        if ((drive01 != driveSetting || trimDb != trimSetting) &&
            (opposed || startPair || pairedLevel.remaining > 0)) {
            // Retarget from the last rendered gain, including rapid paired LFO edits.
            startPair = true;
        }
        trimSetting = trimDb;
        if (drive01 != driveSetting) {
            driveSetting = drive01;
            drive.set(std::pow(10.f, std::clamp(drive01, 0.f, 1.f) * 1.2f), rampLength);
        }
        mix.set(std::clamp(mix01, 0.f, 1.f), rampLength);
        // Only a wet contribution needs the one-sample ADAA alignment and DC filter.
        // Fade that path with Mix so crossing zero never jumps between samples.
        alignedPath.set(mix.target == 0.f ? 0.f : 1.f, rampLength);
        active.set(bypass ? 0.f : 1.f, rampLength);
    }

    void process(const float* left, const float* right, const float* trim,
                 float* outL, float* outR, float* outTrim, int count) {
        if (count <= 0) return;
        if (active.target == 0.f && active.value == 0.f) {
            startPair = false;
            pairedLevel.remaining = 0;
        }
        if (startPair) {
            startPair = false;
            // Interpolate the product instead of multiplying two opposing linear
            // ramps. Even equal endpoint products need the full transition time.
            if (pairedLevel.remaining == 0) pairedLevel.value = drive.value * validTrim(trim[0]);
            pairedLevel.target = drive.target * std::pow(10.f, trimSetting * .05f);
            pairedLevel.step = (pairedLevel.target - pairedLevel.value) / rampLength;
            pairedLevel.remaining = rampLength;
        }
        if (std::abs(leftState.lowPass) < 1e-20f) leftState.lowPass = 0.f;
        if (std::abs(rightState.lowPass) < 1e-20f) rightState.lowPass = 0.f;
        for (int i = 0; i < count; ++i) {
            // Read each needed input before writing potentially aliased Pd buffers.
            const float l = finiteInput(left[i]), r = finiteInput(right[i]);
            drive.advance();
            mix.advance();
            alignedPath.advance();
            active.advance();
            const bool paired = pairedLevel.remaining > 0;
            if (paired) pairedLevel.advance();
            const float a = std::clamp(active.value, 0.f, 1.f);
            // Pd keeps the trim ramp current for restore. Bypass needs only dry history.
            if (a == 0.f) {
                outTrim[i] = 1.f;
                outL[i] = trackDry(l, leftState);
                outR[i] = trackDry(r, rightState);
                historyPending = true;
                continue;
            }
            float gain = validTrim(trim[i]);
            if (paired && mix.value > 0.f) {
                // Leave the dry contribution on the original Pd trim trajectory.
                const float dry = 1.f - mix.value;
                const float corrected = (dry * gain + mix.value * pairedLevel.value) / (dry + mix.value * drive.value);
                // A trim retarget can outlast the Drive ramp. Respect the -24..0 dB trim range.
                gain = std::clamp(corrected, .063095734f, 1.f);
            }
            // Keep trim after the limiter. Without limiting, the two contributions
            // after trim are (1-a)*input and a*gain*filtered throughout the fade.
            const float post = (1.f - a) + a * gain;
            outTrim[i] = post;
            if (mix.value == 0.f) {
                outL[i] = trackDry(l, leftState);
                outR[i] = trackDry(r, rightState);
                historyPending = true;
                continue;
            }
            const float blend = (a == 1.f ? a : a * gain / post) * alignedPath.value;
            if (historyPending) {
                restoreHistory(leftState);
                restoreHistory(rightState);
                historyPending = false;
            }
            outL[i] = channel(l, leftState, blend);
            outR[i] = channel(r, rightState, blend);
        }
    }

private:
    static float validTrim(float gain) {
        return std::isfinite(gain) && gain > 0.f ? gain : 1.f;
    }

    struct Ramp {
        explicit Ramp(float initial) : value(initial), target(initial) {}
        float value, target, step = 0.f;
        int remaining = 0;

        void set(float next, int length) {
            if (target == next) return;
            target = next;
            remaining = length;
            step = (target - value) / length;
        }

        void finish() {
            value = target;
            remaining = 0;
        }

        void advance() {
            if (remaining == 0) return;
            --remaining;
            value = remaining == 0 ? target : value + step;
        }
    };

    // Closed-form primitives of ChowDSP's degree-three MinusX residual.
    // The clipping knees are at +/-1.5; primitives are continuous there.
    static double residual(double x) {
        if (std::abs(x) > 1.5) return std::copysign(1., x) - x;
        return -(4. / 27.) * x * x * x;
    }

    static double first(double x) {
        const double square = x * x;
        if (std::abs(x) > 1.5) return std::abs(x) - .5 * square - .5625;
        return -square * square / 27.;
    }

    static double second(double x) {
        const double square = x * x;
        if (std::abs(x) > 1.5)
            return std::copysign(.5 * square + .225, x) - x * (square / 6. + .5625);
        return -square * square * x / 135.;
    }

    struct Channel {
        double x1{}, x2{}, previousSecond{}, previousSlope{};
        float dry{}, lowPass{};
    } leftState, rightState;

    bool historyPending = false;
    static constexpr double tolerance = .01;

    static float finiteInput(float sample) {
        return std::isfinite(sample) ? sample : 0.f;
    }

    // Keep the last two driven samples at their actual gains, even with a Drive LFO.
    // Reconstruct the nonlinear history only when wet processing resumes.
    float trackDry(float input, Channel& state) const {
        state.x2 = state.x1;
        state.x1 = std::clamp(input * drive.value, -10.f, 10.f);
        state.dry = input;
        highPass(input, state);
        return input;
    }

    static double primitiveSlope(double x, double previous, double primitive, double previousPrimitive) {
        return std::abs(x - previous) < tolerance
            ? first(.5 * (x + previous))
            : (primitive - previousPrimitive) / (x - previous);
    }

    static void restoreHistory(Channel& state) {
        state.previousSecond = second(state.x1);
        state.previousSlope = primitiveSlope(state.x1, state.x2, state.previousSecond, second(state.x2));
    }

    float highPass(float input, Channel& state) const {
        state.lowPass += highPassCoefficient * (input - state.lowPass);
        return input - state.lowPass;
    }

    float channel(float input, Channel& state, float blend) const {
        const double x = std::clamp(input * drive.value, -10.f, 10.f);
        const double primitive = second(x);
        const double slope = primitiveSlope(x, state.x1, primitive, state.previousSecond);
        double correction;
        if (std::abs(x - state.x2) < tolerance) {
            const double mid = .5 * (x + state.x2);
            const double delta = mid - state.x1;
            correction = std::abs(delta) < tolerance
                ? residual(.5 * (mid + state.x1))
                : 2. / delta * (first(mid) + (state.previousSecond - second(mid)) / delta);
        } else {
            correction = 2. * (slope - state.previousSlope) / (x - state.x2);
        }
        const float wet = static_cast<float>(correction + state.x1);
        const float blended = (1.f - mix.value) * state.dry + mix.value * wet;
        state.x2 = state.x1;
        state.x1 = x;
        state.previousSecond = primitive;
        state.previousSlope = slope;
        state.dry = input;
        const float filtered = highPass(blended, state);
        return blend == 1.f ? filtered : (1.f - blend) * input + blend * filtered;
    }

    int rampLength = 384;
    float highPassCoefficient = 0.f;
    float driveSetting = 0.f, trimSetting = 0.f;
    bool startPair = false;
    Ramp pairedLevel{1.f};
    Ramp drive{1.f}, mix{1.f}, alignedPath{1.f}, active{0.f};
};
