#pragma once

#include <algorithm>
#include <cmath>
#include "vendor/plateau/dsp/delays/AllpassFilter.hpp"

// Shared, wet-only percussion body. Delay lengths represent propagation times
// and are derived from the transport beat or the pitched Tune range.
class ModalResonator {
public:
    void prepare(float sampleRate) {
        if (rate == sampleRate) return;
        rate = sampleRate;
        // Cap each requested Echo period at eight seconds, independent of tempo.
        const int longest = static_cast<int>(std::ceil(8.f * rate)) + 3;
        outward = InterpDelay<float>(longest);
        inward = InterpDelay<float>(longest / 2 + 3);
        branchOut = InterpDelay<float>(longest / 4 + 3);
        branchIn = InterpDelay<float>(longest / 4 + 3);
        excitation = InterpDelay<float>(static_cast<int>(.005f * rate) + 3);
        prepareDiffuser(leftSpread, 1850, -.536987f);
        prepareDiffuser(rightSpread, 1135, -.539001f);
        smoothing = 1.f - std::exp(-1.f / (.006f * rate));
        periodFadeSamples = std::max(1, static_cast<int>(std::round(.012f * rate)));
        updatePeriod();
        updateBody();
        feedback = decay * decay;
        clear();
    }

    void setParameters(bool string, int newTune, float newBody, float newDecay, float level) {
        const bool switching = stringModel != string;
        newTune = std::clamp(newTune, 0, 255);
        newBody = std::clamp(newBody, 0.f, 1.f);
        newDecay = std::clamp(newDecay, 0.f, 1.f);
        returnLevel = std::clamp(level, 0.f, 1.f);
        if (!awake && !bypassed) wetGain = returnLevel;
        const bool enteringEcho = tune >= 24 && newTune < 24;
        const double previousPeriod = targetPeriod;
        if (!switching && tune == newTune && body == newBody && decay == newDecay) return;
        const bool retune = tune != newTune;
        const bool reshape = switching || body != newBody || (string && retune);
        stringModel = string;
        tune = newTune;
        body = newBody;
        decay = newDecay;
        feedback = decay * decay;
        if (feedback != 0.f) silentString = false;
        if (rate <= 0.f) return;
        if (retune) updatePeriod();
        if (reshape) updateBody();
        // A settled pitched tap can become a clocked tap in place. Retain the
        // strike only when neither a different delay nor an old fade can replay.
        const bool samePeriod = fadingCount == 0 &&
            std::abs(previousPeriod - targetPeriod) < 1.e-5 &&
            std::abs(currentPeriod - targetPeriod) < 1.e-5;
        if (switching || (enteringEcho && !samePeriod)) clearWithFade();
        else if (enteringEcho) clocked = true;
    }

    void setTempo(float tempo) {
        const float next = std::clamp(tempo, 1.f, 1000.f);
        if (bpm == next) return;
        bpm = next;
        if (rate > 0.f && tune < 24) updatePeriod();
    }

    void setBypass(bool value) {
        if (bypassed == value) return;
        bypassed = value;
        if (bypassed) clearWithFade();
        else wetGain = returnLevel; // The old tail has already been cleared.
    }

    void clear() {
        outward.clear();
        inward.clear();
        branchOut.clear();
        branchIn.clear();
        excitation.clear();
        leftSpread.clear();
        rightSpread.clear();
        inputMemory = reflection = terminal1 = terminal2 = 0.f;
        quietSamples = 0;
        samplesSinceEcho = -1;
        awake = false;
        lastLeft = lastRight = fadeLeft = fadeRight = switchGain = 0.f;
        wetGain = bypassed ? 0.f : returnLevel;
        snapTargets();
    }

    void process(const float* left, const float* right, float* outL, float* outR, int count) {
        const float targetGain = bypassed ? 0.f : returnLevel;
        if (!awake && switchGain == 0.f) {
            int i = 0;
            while (!bypassed && i < count && std::abs(left[i] + right[i]) <= 2.e-12f) ++i;
            if (bypassed || i == count) {
                std::fill_n(outL, count, 0.f);
                std::fill_n(outR, count, 0.f);
                wetGain = targetGain;
                return;
            }
        }
        for (int i = 0; i < count; ++i) {
            float strike = .5f * (left[i] + right[i]);
            if (bypassed || !std::isfinite(strike)) strike = 0.f;
            if (std::abs(strike) > 1.e-12f) {
                if (!awake) {
                    snapTargets();
                    // A pitched String with no feedback cannot return a delayed strike.
                    silentString = stringModel && !clocked && feedback == 0.f;
                }
                awake = true;
                quietSamples = 0;
            }
            float l = 0.f, r = 0.f;
            if (awake) {
                advancePeriod();
                currentFeedback += smoothing * (feedback - currentFeedback);
                if (stringModel) {
                    if (smooth(shortDelay, targetShortDelay)) excitation.setDelayTime(shortDelay);
                    smooth(excitationFeedback, targetExcitationFeedback);
                } else {
                    smooth(reflectionPole, targetReflectionPole);
                    smooth(terminalPole, targetTerminalPole);
                    smooth(terminalGain, targetTerminalGain);
                    smooth(directMix, targetDirectMix);
                    smooth(spreadMix, targetSpreadMix);
                }
                const float resonance = softLimit(stringModel ? stringSample(strike) : tubeSample(strike));
                leftSpread.input = rightSpread.input = .5f * resonance;
                l = directMix * resonance + spreadMix * leftSpread.process();
                r = directMix * resonance + spreadMix * rightSpread.process();
                const float peak = std::max(std::abs(l), std::abs(r));
                if (peak > 1.e-7f) quietSamples = 0;
                // Detect echoes hidden by the downstream Return gain. Bound the
                // counter even when feedback sustains indefinitely.
                if (clocked && peak > .001f) samplesSinceEcho = 0;
                else if (samplesSinceEcho >= 0 && ++samplesSinceEcho > rate * 8.1f) samplesSinceEcho = -1;
                // Never shorten a ringing tail or a pending clocked echo. Once feedback
                // is used, keep the full interval even if automation later returns to zero.
                if (++quietSamples > rate * (silentString ? 2.f : 8.1f)) clear();
            }
            wetGain += smoothing * (targetGain - wetGain);
            lastLeft = l * wetGain + fadeLeft * switchGain;
            lastRight = r * wetGain + fadeRight * switchGain;
            switchGain = std::max(0.f, switchGain - 1.f / (.005f * rate));
            outL[i] = lastLeft;
            outR[i] = lastRight;
        }
    }

    bool echoPending() const {
        return awake && clocked && !bypassed && currentFeedback > 0.f &&
            samplesSinceEcho >= 0 && samplesSinceEcho <= currentPeriod + .02 * rate;
    }

private:
    void clearWithFade() {
        // Commit the clear now. A quick reversal can only resume fresh excitation.
        const float l = lastLeft, r = lastRight;
        clear();
        fadeLeft = l;
        fadeRight = r;
        if (l != 0.f || r != 0.f) switchGain = 1.f;
    }

    void snapTargets() {
        fadingCount = 0;
        currentWeight = 1.f;
        clocked = tune < 24;
        setPeriod(targetPeriod);
        currentFeedback = feedback;
        shortDelay = targetShortDelay;
        excitation.setDelayTime(shortDelay);
        excitationFeedback = targetExcitationFeedback;
        reflectionPole = targetReflectionPole;
        terminalPole = targetTerminalPole;
        terminalGain = targetTerminalGain;
        directMix = targetDirectMix;
        spreadMix = targetSpreadMix;
    }

    bool smooth(float& current, float target) const {
        if (current == target) return false;
        const float next = current + smoothing * (target - current);
        current = next == current ? target : next;
        return true;
    }

    void prepareDiffuser(AllpassFilter<float>& filter, int samples48k, float gain) {
        const int length = std::max(1, static_cast<int>(std::round(samples48k * rate / 48000.f)));
        filter.delay = InterpDelay<float>(length + 2, length - 1);
        filter.setGain(gain);
    }

    float pitchedTune() const { return std::max(0.f, (tune - 24.f) / 231.f); }

    void updatePeriod() {
        // Match ModalControls.requestedEchoSeconds without rounding triplet divisions.
        constexpr int twelfths[]{3, 4, 6, 8, 9, 12};
        if (tune < 24) {
            const int index = 23 - tune;
            const int length = 12 * (index / 6) + twelfths[index % 6];
            targetPeriod = rate * std::min(8.0, length * 5.0 / bpm);
        } else {
            const float pitched = pitchedTune();
            targetPeriod = rate / (20.f + 1980.f * pitched * pitched);
        }
    }

    void updateBody() {
        targetSpreadMix = stringModel ? .4f : .5f + .41254f * body;
        targetDirectMix = stringModel ? 1.f : 1.f - .29205f * body;
        if (stringModel) {
            const float pitched = pitchedTune();
            const float onset = .5f * (1.f - pitched * pitched);
            const float shortLength = (38.4f + 153.6f * std::max(0.f, body - onset)) * rate / 48000.f;
            targetShortDelay = std::max(0.f, shortLength - 1.f);
            targetExcitationFeedback = .4f + .45f * body;
            return;
        }
        const float radius = .001f + .020f * (1.f - body);
        targetReflectionPole = std::exp(-343.f * (1.f - radius) / (2.f * radius * rate));
        const float opening = .01f + .49f * (1.f - body);
        const float omega = (2.1393f / opening - .5f) * 343.f / rate;
        targetTerminalPole = std::exp(-omega);
        const float scale = omega / (1.f - targetTerminalPole);
        targetTerminalGain = -.958f * scale * scale * targetTerminalPole;
    }

    static float softLimit(float x) {
        x = std::clamp(x, -1.f, 1.f);
        return x * (1.f - .125f * x * x);
    }

    void advancePeriod() {
        // Each displaced tap keeps its own 12 ms deadline. The newest tap
        // receives the weight released by all previous taps, even at 5 ms ticks.
        if (fadingCount > 0) {
            float remaining = 0.f;
            for (int i = 0; i < fadingCount;) {
                auto& tap = fading[i];
                if (--tap.samples == 0) {
                    tap = fading[--fadingCount];
                    continue;
                }
                tap.weight = tap.step * tap.samples;
                remaining += tap.weight;
                ++i;
            }
            currentWeight = std::max(0.f, 1.f - remaining);
        }
        const bool wasClocked = clocked;
        const bool nextClocked = tune < 24;
        const double delta = targetPeriod - currentPeriod;
        if ((nextClocked || wasClocked) && std::abs(delta) > .006 * rate) {
            // Faster manual edits can fill the fixed slots. Keep only the latest
            // requested period until a slot opens, without dropping audible taps.
            if (fadingCount == maxFadingTaps) return;
            fading[fadingCount++] = {currentPeriod, currentWeight, currentWeight / periodFadeSamples, periodFadeSamples};
            currentWeight = 0.f;
            setPeriod(targetPeriod);
        } else if (delta != 0.0) {
            // Double precision keeps the end of long glides below one fractional tap.
            setPeriod(std::abs(delta) < 1.e-5 ? targetPeriod : currentPeriod + smoothing * delta);
        }
        clocked = nextClocked;
    }

    float readPeriod(const InterpDelay<float>& line, float fraction) const {
        if (fadingCount == 0) return line.output;
        // The loop reads before writing. tap(1) is the last written sample.
        float output = currentWeight * line.output;
        for (int i = 0; i < fadingCount; ++i) {
            const auto& tap = fading[i];
            const float distance = std::max(1.f, static_cast<float>(tap.period * fraction));
            const int offset = static_cast<int>(distance);
            output += tap.weight * linterp(line.tap(offset), line.tap(offset + 1), distance - offset);
        }
        return output;
    }

    void setPeriod(double period) {
        currentPeriod = period;
        // The loop consumes each delay's output one sample after writing it.
        const float mainLength = static_cast<float>(stringModel ? period : .5 * period);
        outward.setDelayTime(std::max(0.f, mainLength - 1.f));
        if (!stringModel) {
            inward.setDelayTime(std::max(0.f, mainLength - 1.f));
            const float branchLength = std::max(0.f, static_cast<float>(.25 * period) - 1.f);
            branchOut.setDelayTime(branchLength);
            branchIn.setDelayTime(branchLength);
        }
    }

    static void send(InterpDelay<float>& line, float signal) {
        line.input = signal;
        line.process();
    }

    float tubeSample(float input) {
        const float forward = readPeriod(outward, .5f);
        const float backward = readPeriod(inward, .5f);
        const float opening = readPeriod(branchOut, .25f);
        const float returning = readPeriod(branchIn, .25f);
        inputMemory = .70795f * input + .76733f * inputMemory;
        const float drive = softLimit(.32788f * inputMemory - currentFeedback * backward);
        reflection = reflectionPole * reflection - .89125f * (1.f - reflectionPole) * (forward - returning);
        const float reflected = returning + reflection;
        // Factor the repeated pole into two unity-DC sections. The normalization
        // lives in the gain so a Body change never rescales unbounded old state.
        const float terminal = terminalGain * terminal2;
        terminal1 += (1.f - terminalPole) * (opening - terminal1);
        terminal2 += (1.f - terminalPole) * (terminal1 - terminal2);
        send(outward, drive);
        send(inward, reflected);
        send(branchOut, .44668f * (reflection + forward));
        send(branchIn, terminal);
        return 1.99526f * (terminal + opening + reflected);
    }

    float stringSample(float input) {
        const float reflected = softLimit(.998f * currentFeedback * readPeriod(outward, 1.f));
        excitation.input = .70795f * input + excitationFeedback * excitation.output;
        excitation.process();
        send(outward, 1.2f * excitation.input + reflected);
        return reflected;
    }

    InterpDelay<float> outward, inward, branchOut, branchIn, excitation;
    AllpassFilter<float> leftSpread, rightSpread;
    bool stringModel = false, bypassed = false, awake = false, silentString = false;
    int tune = 127, quietSamples = 0, samplesSinceEcho = -1;
    float rate = 0.f, bpm = 120.f, body = 128.f / 255.f, decay = .8f, returnLevel = .5f;
    float feedback = 0.f, currentFeedback = 0.f;
    double targetPeriod = 0., currentPeriod = 0.;
    bool clocked = false;
    struct FadingTap {
        double period;
        float weight, step;
        int samples;
    };
    static constexpr int maxFadingTaps = 4;
    FadingTap fading[maxFadingTaps]{};
    int fadingCount = 0, periodFadeSamples = 1;
    float currentWeight = 1.f;
    float shortDelay = 0.f, targetShortDelay = 0.f;
    float excitationFeedback = 0.f, targetExcitationFeedback = 0.f;
    float targetReflectionPole = 0.f, targetTerminalPole = 0.f, targetTerminalGain = 0.f;
    float targetDirectMix = 1.f, targetSpreadMix = 0.f;
    float reflectionPole = 0.f, terminalPole = 0.f, terminalGain = 0.f;
    float inputMemory = 0.f, reflection = 0.f, terminal1 = 0.f, terminal2 = 0.f;
    float directMix = 1.f, spreadMix = 0.f, smoothing = 0.f, wetGain = .5f;
    float fadeLeft = 0.f, fadeRight = 0.f, switchGain = 0.f, lastLeft = 0.f, lastRight = 0.f;
};
