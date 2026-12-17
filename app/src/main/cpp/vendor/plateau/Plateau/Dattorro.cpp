// DMACH adaptation, 20 November 2026: see docs/records/effects.md for changes and upstream revision.
#include "Dattorro.hpp"
#include <cassert>
#include <algorithm>

Dattorro1997Tank::Dattorro1997Tank(const double initSampleRate,
                                   const double initMaxLfoDepth,
                                   const double initMaxTimeScale) :
    maxTimeScale(initMaxTimeScale) 
{
    // Maximum depth is in LFO units, each with a 16-sample excursion.
    timePadding = initMaxLfoDepth * lfoMaxExcursion;
    setSampleRate(initSampleRate);

    leftOutDCBlock.setCutoffFreq(20.0);
    rightOutDCBlock.setCutoffFreq(20.0);

    lfo1.setFrequency(lfo1Freq);
    lfo2.setFrequency(lfo2Freq);
    lfo3.setFrequency(lfo3Freq);
    lfo4.setFrequency(lfo4Freq);

    lfo2.phase = 0.25;
    lfo3.phase = 0.5;
    lfo4.phase = 0.75;

    lfo1.setRevPoint(0.5);
    lfo2.setRevPoint(0.5);
    lfo3.setRevPoint(0.5);
    lfo4.setRevPoint(0.5);
}

void Dattorro1997Tank::process(const double leftIn, const double rightIn,
                               double* leftOut, double* rightOut) {
    tickApfModulation();

    // DMach always runs the filtered tank. Freeze is not exposed.
    const double decay = decayParam;

    leftSum += leftIn;
    rightSum += rightIn;

    leftApf1.input = leftSum;
    leftDelay1.input = leftApf1.process();
    leftDelay1.process();
    leftHighCutFilter.input = leftDelay1.output;
    leftLowCutFilter.input = leftHighCutFilter.process();
    leftApf2.input = leftLowCutFilter.process() * decay;
    leftDelay2.input = leftApf2.process();
    leftDelay2.process();

    rightApf1.input = rightSum;
    rightDelay1.input = rightApf1.process();
    rightDelay1.process();
    rightHighCutFilter.input = rightDelay1.output;
    rightLowCutFilter.input =  rightHighCutFilter.process();
    rightApf2.input = rightLowCutFilter.process() * decay;
    rightDelay2.input = rightApf2.process();
    rightDelay2.process();

    rightSum = leftDelay2.output * decay;
    leftSum = rightDelay2.output * decay;

    leftOutDCBlock.input = leftApf1.output;
    leftOutDCBlock.input += leftDelay1.tap(scaledOutputTaps[L_DELAY_1_L_TAP_1]);
    leftOutDCBlock.input += leftDelay1.tap(scaledOutputTaps[L_DELAY_1_L_TAP_2]);
    leftOutDCBlock.input -= leftApf2.delay.tap(scaledOutputTaps[L_APF_2_L_TAP]);
    leftOutDCBlock.input += leftDelay2.tap(scaledOutputTaps[L_DELAY_2_L_TAP]);
    leftOutDCBlock.input -= rightDelay1.tap(scaledOutputTaps[R_DELAY_1_L_TAP]);
    leftOutDCBlock.input -= rightApf2.delay.tap(scaledOutputTaps[R_APF_2_L_TAP]);
    leftOutDCBlock.input -= rightDelay2.tap(scaledOutputTaps[R_DELAY_2_L_TAP]);

    rightOutDCBlock.input = rightApf1.output;
    rightOutDCBlock.input += rightDelay1.tap(scaledOutputTaps[R_DELAY_1_R_TAP_1]);
    rightOutDCBlock.input += rightDelay1.tap(scaledOutputTaps[R_DELAY_1_R_TAP_2]);
    rightOutDCBlock.input -= rightApf2.delay.tap(scaledOutputTaps[R_APF_2_R_TAP]);
    rightOutDCBlock.input += rightDelay2.tap(scaledOutputTaps[R_DELAY_2_R_TAP]);
    rightOutDCBlock.input -= leftDelay1.tap(scaledOutputTaps[L_DELAY_1_R_TAP]);
    rightOutDCBlock.input -= leftApf2.delay.tap(scaledOutputTaps[L_APF_2_R_TAP]);
    rightOutDCBlock.input -= leftDelay2.tap(scaledOutputTaps[L_DELAY_2_R_TAP]);

    *leftOut = leftOutDCBlock.process() * 0.5;
    *rightOut = rightOutDCBlock.process() * 0.5;
}

void Dattorro1997Tank::setSampleRate(const double newSampleRate) {
    sampleRate = newSampleRate;
    sampleRate = sampleRate < 1.f ? 1.f : sampleRate;
    sampleRateScale = sampleRate / dattorroSampleRate;

    leftOutDCBlock.setSampleRate(sampleRate);
    rightOutDCBlock.setSampleRate(sampleRate);
    leftHighCutFilter.setSampleRate(sampleRate);
    rightHighCutFilter.setSampleRate(sampleRate);
    leftLowCutFilter.setSampleRate(sampleRate);
    rightLowCutFilter.setSampleRate(sampleRate);
    lfo1.setSamplerate(sampleRate);
    lfo2.setSamplerate(sampleRate);
    lfo3.setSamplerate(sampleRate);
    lfo4.setSamplerate(sampleRate);
    setModDepth(modDepth);

    rescaleTapTimes();
    setTimeScale(timeScale);
    initialiseDelaysAndApfs();
    clear();
}

void Dattorro1997Tank::setTimeScale(const double newTimeScale) {
    timeScale = newTimeScale;
    timeScale = std::clamp(timeScale, minTimeScale, maxTimeScale);

    rescaleApfAndDelayTimes();
}

void Dattorro1997Tank::setDecay(const double newDecay) {
    decayParam = (double)(newDecay > 1.0 ? 1.0 :
                         (newDecay < 0.0 ? 0.0 : newDecay));
}

void Dattorro1997Tank::setModSpeed(const double newModSpeed) {
    lfo1.setFrequency(lfo1Freq * newModSpeed);
    lfo2.setFrequency(lfo2Freq * newModSpeed);
    lfo3.setFrequency(lfo3Freq * newModSpeed);
    lfo4.setFrequency(lfo4Freq * newModSpeed);
}

void Dattorro1997Tank::setModDepth(const double newModDepth) {
    modDepth = newModDepth;
    lfoExcursion = newModDepth * lfoMaxExcursion * sampleRateScale;
}

void Dattorro1997Tank::setModShape(const double shape) {
    lfo1.setRevPoint(shape);
    lfo2.setRevPoint(shape);
    lfo3.setRevPoint(shape);
    lfo4.setRevPoint(shape);
}

void Dattorro1997Tank::setHighCutFrequency(const double frequency) {
    leftHighCutFilter.setCutoffFreq(frequency);
    rightHighCutFilter.setCutoffFreq(frequency);
}

void Dattorro1997Tank::setLowCutFrequency(const double frequency) {
    leftLowCutFilter.setCutoffFreq(frequency);
    rightLowCutFilter.setCutoffFreq(frequency);
}

void Dattorro1997Tank::setDiffusion(const double diffusion) {
    assert(diffusion >= 0.0 && diffusion <= 10.0);

    double diffusion1 = scale(diffusion, 0.0, 10.0, 0.0, maxDiffusion1);
    double diffusion2 = scale(diffusion, 0.0, 10.0, 0.0, maxDiffusion2);

    leftApf1.setGain(-diffusion1);
    leftApf2.setGain(diffusion2);
    rightApf1.setGain(-diffusion1);
    rightApf2.setGain(diffusion2);
}

void Dattorro1997Tank::resetModulationPhase() {
    // Match the existing all-zero startup accumulators. Live tail clears preserve phase.
    lfo1.resetPhase();
    lfo2.resetPhase();
    lfo3.resetPhase();
    lfo4.resetPhase();
}

void Dattorro1997Tank::clear() {
    leftApf1.clear();
    leftDelay1.clear();
    leftHighCutFilter.clear();
    leftLowCutFilter.clear();
    leftApf2.clear();
    leftDelay2.clear();

    rightApf1.clear();
    rightDelay1.clear();
    rightHighCutFilter.clear();;
    rightLowCutFilter.clear();
    rightApf2.clear();
    rightDelay2.clear();

    leftOutDCBlock.clear();
    rightOutDCBlock.clear();

    leftSum = 0.0;
    rightSum = 0.0;
}

void Dattorro1997Tank::initialiseDelaysAndApfs() {
    auto maxScaledOutputTap = *std::max_element(scaledOutputTaps.begin(),
                                                scaledOutputTaps.end());
    auto calcMaxTime = [&](double delayTime) -> long {
        // Tap offsets are already scaled. Include interpolation/wrap padding.
        return (long)std::ceil(std::max(sampleRateScale *
            (delayTime * maxTimeScale + timePadding),
            static_cast<double>(maxScaledOutputTap))) + 2;
    };

    const long kLeftApf1MaxTime = calcMaxTime(leftApf1Time);
    const long kLeftDelay1MaxTime = calcMaxTime(leftDelay1Time);
    const long kLeftApf2MaxTime = calcMaxTime(leftApf2Time);
    const long kLeftDelay2MaxTime = calcMaxTime(leftDelay2Time);
    const long kRightApf1MaxTime = calcMaxTime(rightApf1Time);
    const long kRightDelay1MaxTime = calcMaxTime(rightDelay1Time);
    const long kRightApf2MaxTime = calcMaxTime(rightApf2Time);
    const long kRightDelay2MaxTime = calcMaxTime(rightDelay2Time);

    leftApf1 = AllpassFilter<double>(kLeftApf1MaxTime);
    leftDelay1 = InterpDelay<double>(kLeftDelay1MaxTime);
    leftApf2 = AllpassFilter<double>(kLeftApf2MaxTime);
    leftDelay2 = InterpDelay<double>(kLeftDelay2MaxTime);
    rightApf1 = AllpassFilter<double>(kRightApf1MaxTime);
    rightDelay1 = InterpDelay<double>(kRightDelay1MaxTime);
    rightApf2 = AllpassFilter<double>(kRightApf2MaxTime);
    rightDelay2 = InterpDelay<double>(kRightDelay2MaxTime);
}

void Dattorro1997Tank::tickApfModulation() {
    // At zero depth keep the four phases moving, even while the delays stay fixed.
    if (fixedApfTimes && lfoExcursion == 0.0) {
        lfo1.advancePhase();
        lfo2.advancePhase();
        lfo3.advancePhase();
        lfo4.advancePhase();
        return;
    }
    fixedApfTimes = lfoExcursion == 0.0;
    leftApf1.delay.setDelayTime(lfo1.process() * lfoExcursion + scaledLeftApf1Time);
    leftApf2.delay.setDelayTime(lfo2.process() * lfoExcursion + scaledLeftApf2Time);
    rightApf1.delay.setDelayTime(lfo3.process() * lfoExcursion + scaledRightApf1Time);
    rightApf2.delay.setDelayTime(lfo4.process() * lfoExcursion + scaledRightApf2Time);
}

void Dattorro1997Tank::rescaleApfAndDelayTimes() {
    fixedApfTimes = false;
    double scaleFactor = timeScale * sampleRateScale;

    scaledLeftApf1Time = leftApf1Time * scaleFactor;
    scaledLeftDelay1Time = leftDelay1Time * scaleFactor;
    scaledLeftApf2Time = leftApf2Time * scaleFactor;
    scaledLeftDelay2Time = leftDelay2Time * scaleFactor;

    scaledRightApf1Time = rightApf1Time * scaleFactor;
    scaledRightDelay1Time = rightDelay1Time * scaleFactor;
    scaledRightApf2Time = rightApf2Time * scaleFactor;
    scaledRightDelay2Time = rightDelay2Time * scaleFactor;

    leftDelay1.setDelayTime(scaledLeftDelay1Time);
    leftDelay2.setDelayTime(scaledLeftDelay2Time);
    rightDelay1.setDelayTime(scaledRightDelay1Time);
    rightDelay2.setDelayTime(scaledRightDelay2Time);
}

void Dattorro1997Tank::rescaleTapTimes() {
    for (size_t i = 0; i < scaledOutputTaps.size(); ++i) {
        scaledOutputTaps[i] = (long)((double)kOutputTaps[i] * sampleRateScale);
    }
}

Dattorro::Dattorro(const double initMaxSampleRate,
                   const double initMaxLfoDepth,
                   const double initMaxTimeScale)
    : tank(initMaxSampleRate, initMaxLfoDepth, initMaxTimeScale)
{
    sampleRate = initMaxSampleRate;
    dattorroScaleFactor = sampleRate / dattorroSampleRate;

    initialiseInputDelays();

    inputLpf = OnePoleLPFilter(22000.0);
    inputHpf = OnePoleHPFilter(0.0);

    leftInputDCBlock.setCutoffFreq(20.0);
    rightInputDCBlock.setCutoffFreq(20.0);
}

void Dattorro::process(double leftInput, double rightInput) {
    leftInputDCBlock.input = leftInput;
    rightInputDCBlock.input = rightInput;
    inputLpf.input = leftInputDCBlock.process() + rightInputDCBlock.process();
    inputHpf.input = inputLpf.process();
    inputHpf.process();
    preDelay.input = inputHpf.output;
    preDelay.process();
    const double delayed = nextPreDelayTime == preDelayTime ? preDelay.output : crossfadePreDelay();
    inApf1.input = delayed;
    inApf2.input = inApf1.process();
    inApf3.input = inApf2.process();
    inApf4.input = inApf3.process();
    if (diffuseInput < diffusionTarget) {
        diffuseInput = std::min(diffusionTarget, diffuseInput + diffusionStep);
    } else if (diffuseInput > diffusionTarget) {
        diffuseInput = std::max(diffusionTarget, diffuseInput - diffusionStep);
    }
    tankFeed = delayed * (1.0 - diffuseInput) + inApf4.process() * diffuseInput;

    tank.process(tankFeed, tankFeed, &leftOut, &rightOut);
}

void Dattorro::clear() {
    leftInputDCBlock.clear();
    rightInputDCBlock.clear();

    inputLpf.clear();
    inputHpf.clear();
    preDelay.clear();
    setPreDelay(preDelayTarget);
    diffuseInput = diffusionTarget;
    inApf1.clear();
    inApf2.clear();
    inApf3.clear();
    inApf4.clear();

    tank.clear();
}

void Dattorro::setTimeScale(double timeScale) {
    constexpr double minTimeScale = 0.0001;
    timeScale = timeScale < minTimeScale ? minTimeScale : timeScale;
    tank.setTimeScale(timeScale);
}

void Dattorro::setPreDelay(double t, bool immediate) {
    preDelayTarget = std::clamp(t, 0.0, 0.2);
    if (immediate) {
        preDelayTime = nextPreDelayTime = preDelayTarget;
        preDelayFade = 0.0;
        preDelay.setDelayTime(preDelayTime * sampleRate);
    } else if (nextPreDelayTime == preDelayTime || preDelayFade == 0.0) {
        nextPreDelayTime = preDelayTarget;
    } else if (preDelayTarget == preDelayTime) {
        // Reverse from the current mix, keeping both read positions fixed.
        std::swap(preDelayTime, nextPreDelayTime);
        preDelayFade = 1.0 - preDelayFade;
        preDelay.setDelayTime(preDelayTime * sampleRate);
    }
}

double Dattorro::crossfadePreDelay() {
    // A third tap waits until the current pair has finished fading.
    // process() advanced the write head, so tap(1) is the sample just written.
    const double samples = nextPreDelayTime * sampleRate;
    const auto offset = static_cast<int64_t>(samples);
    const double fraction = samples - offset;
    double next = preDelay.tap(offset + 1);
    if (fraction > 0.0) next = linterp(next, preDelay.tap(offset + 2), fraction);
    preDelayFade += preDelayFadeStep;
    if (preDelayFade < 1.0) return linterp(preDelay.output, next, preDelayFade);
    preDelayTime = nextPreDelayTime;
    preDelay.setDelayTime(samples);
    nextPreDelayTime = preDelayTarget;
    preDelayFade = 0.0;
    return next;
}

void Dattorro::setSampleRate(double newSampleRate) {
    assert(newSampleRate > 0.);

    sampleRate = newSampleRate;
    tank.setSampleRate(sampleRate);
    dattorroScaleFactor = sampleRate / dattorroSampleRate;
    initialiseInputDelays();
    inApf1.delay.setDelayTime(dattorroScale(kInApf1Time));
    inApf2.delay.setDelayTime(dattorroScale(kInApf2Time));
    inApf3.delay.setDelayTime(dattorroScale(kInApf3Time));
    inApf4.delay.setDelayTime(dattorroScale(kInApf4Time));

    leftInputDCBlock.setSampleRate(sampleRate);
    rightInputDCBlock.setSampleRate(sampleRate);
    inputLpf.setSampleRate(sampleRate);
    inputHpf.setSampleRate(sampleRate);
    inputLpf.setCutoffFreq(std::min(inputHighCut, inputLpf.getMaxCutoffFreq()));

    clear();
}

void Dattorro::setInputFilterLowCutoffPitch(double pitch) {
    inputLowCut = 440.0 * std::pow(2.0, pitch - 5.0);
    inputHpf.setCutoffFreq(std::min(inputLowCut, sampleRate * 0.49));
}

void Dattorro::setInputFilterHighCutoffPitch(double pitch) {
    inputHighCut = 440.0 * std::pow(2.0, pitch - 5.0);
    inputLpf.setCutoffFreq(std::min(inputHighCut, sampleRate * 0.49));
}

void Dattorro::enableInputDiffusion(bool enable, bool immediate) {
    diffusionTarget = enable ? 1.0 : 0.0;
    if (immediate) diffuseInput = diffusionTarget;
}

void Dattorro::setDecay(double newDecay) {
    decay = newDecay;
    assert(decay <= 1.0);
    tank.setDecay(decay);
}

void Dattorro::setTankDiffusion(const double diffusion) {
    tank.setDiffusion(diffusion);
}

void Dattorro::setTankFilterHighCutFrequency(const double pitch) {
    auto frequency = 440.0 * std::pow(2.0, pitch - 5.0);
    tank.setHighCutFrequency(std::min(frequency, sampleRate * 0.49));
}

void Dattorro::setTankFilterLowCutFrequency(const double pitch) {
    auto frequency = 440.0 * std::pow(2.0, pitch - 5.0);
    tank.setLowCutFrequency(std::min(frequency, sampleRate * 0.49));
}

void Dattorro::setTankModSpeed(const double modSpeed) {
    tank.setModSpeed(modSpeed);
}

void Dattorro::setTankModDepth(const double modDepth) {
    tank.setModDepth(modDepth);
}

void Dattorro::setTankModShape(const double modShape) {
    tank.setModShape(modShape);
}

double Dattorro::dattorroScale(double delayTime) {
    return delayTime * dattorroScaleFactor;
}

// Construction/sample-rate setup only; never called by process or UI messages.
void Dattorro::initialiseInputDelays() {
    preDelayFadeStep = 1.0 / (0.020 * sampleRate);
    diffusionStep = 1.0 / (0.008 * sampleRate);
    preDelay = InterpDelay<double>(static_cast<long>(std::ceil(sampleRate * 0.2)) + 2);
    const auto makeAllpass = [&](long time, double gain) {
        const auto length = static_cast<long>(std::ceil(dattorroScale(time))) + 2;
        return AllpassFilter<double>(length, static_cast<long>(dattorroScale(time)), gain);
    };
    inApf1 = makeAllpass(kInApf1Time, inputDiffusion1);
    inApf2 = makeAllpass(kInApf2Time, inputDiffusion1);
    inApf3 = makeAllpass(kInApf3Time, inputDiffusion2);
    inApf4 = makeAllpass(kInApf4Time, inputDiffusion2);
}

