// DMACH adaptation, 20 November 2026: see docs/records/effects.md for changes and upstream revision.
/**
 * @file AllpassFilter.hpp
 * @author Dale Johnson
 * @date ...uhhh
 */

#pragma once
#include "InterpDelay.hpp"
#include <cassert>
#include <cmath>

template<class T>
class AllpassFilter {
public:
    AllpassFilter() = default;

    AllpassFilter(long maxDelay, long initDelay = 0, T gain = 0)
        : delay(maxDelay, initDelay), gain(gain) {}

    T inline process() {
        _inSum = input + delay.output * gain;
        if (std::abs(_inSum) < 1.e-30) _inSum = 0.0;
        output = delay.output + _inSum * gain * -1;
        delay.input = _inSum;
        delay.process();
        return output;
    }

    void clear() {
        input = 0;
        output = 0;
        _inSum = 0;
        delay.clear();
    }

    void setGain(const T newGain) {
        assert(newGain >= -1.0);
        assert(newGain <= 1.0);

        gain = newGain;
    }

    T input = 0;
    T output = 0;
    InterpDelay<T> delay;

private:
    T gain = 0;
    T _inSum = 0;
};

template<class T>
class NestedAllPassType1 {
public:
    NestedAllPassType1() {
        gain1 = 0;
        gain2 = 0;
        decay1 = 0;
        decay2 = 0;
        clear();
    }

    NestedAllPassType1(long maxDelay, long delayTime1, long delayTime2) {
        delay1 = InterpDelay<T>(maxDelay, delayTime1);
        delay2 = InterpDelay<T>(maxDelay, delayTime2);
        gain1 = 0;
        gain2 = 0;
        decay1 = 0;
        decay2 = 0;
        clear();
    }

    T inline process() {
        _inSum1 = input + delay1.output * gain1;
        _inSum2 = _inSum1 + delay2.output * gain2;
        delay2.input = _inSum2;
        delay1.input = delay2.output * decay2 + _inSum2 * -gain2;
        output = delay1.output * decay1 + _inSum1 * -gain1;
        delay1.process();
        delay2.process();
        return output;
    }

    void clear() {
        input = 0;
        output = 0;
        _inSum1 = 0;
        _inSum2 = 0;
        delay1.clear();
        delay2.clear();
    }

    T input;
    T gain1, gain2;;
    T output;
    T decay1, decay2;
    InterpDelay<T> delay1, delay2;
private:
    T _inSum1, _inSum2;
};
