/* ========================================
 *  TapeDelay2 - TapeDelay2.h
 *  Copyright (c) 2016 airwindows, Airwindows uses the MIT license
 * ======================================== */

#ifndef __TapeDelay2_H
#include "TapeDelay2.h"
#endif

// Symmetric Blackman-windowed sinc before decimation. Normalize for unity DC
// gain and keep the cutoff below the reduced rate's Nyquist frequency.
void TapeDelay2::InputFilter::reset(int factor) {
    write = 0;
    if (factor == 1) return;
    std::fill_n(left, 2 * capacity, 0.);
    std::fill_n(right, 2 * capacity, 0.);
    if (radius == halfLength * factor) return;
    radius = halfLength * factor;
    const double cutoff = .42 / factor;
    double sum = weights[0] = 2. * cutoff;
    for (int i = 1; i <= radius; ++i) {
        const double angle = M_PI * i / radius;
        const double window = .42 + .5 * std::cos(angle) + .08 * std::cos(2. * angle);
        weights[i] = window * std::sin(2. * M_PI * cutoff * i) / (M_PI * i);
        sum += 2. * weights[i];
    }
    for (int i = 0; i <= radius; ++i) weights[i] /= sum;
}

// DMACH: smooth automated filter controls; cache parameter/rate-derived work.
// Wet return only. The mixer supplies the dry signal separately.
void TapeDelay2::prepare(int sampleFrames)
{
    const double rate = getSampleRate();
    const bool rateChanged = coefficientInputs[5] != rate;
    // Initialize immediately after clear/rate setup. During normal automation,
    // approach the targets before deriving coefficients, retaining filter state.
    if (!coefficientsValid || rateChanged) {
        smoothFrequency = C;
        smoothResonance = D;
    } else {
        if (smoothingRate != rate || smoothingFrames != sampleFrames) {
            smoothingRate = rate;
            smoothingFrames = sampleFrames;
            smoothingAmount = 1.0 - std::exp(-sampleFrames / (0.020 * rate));
        }
        const auto smooth = [&](double value, double target) {
            return std::abs(target - value) < 1.e-6 ? target : value + smoothingAmount * (target - value);
        };
        smoothFrequency = smooth(smoothFrequency, C);
        smoothResonance = smooth(smoothResonance, D);
    }
    const double next[]{A, B, smoothFrequency, smoothResonance, E, rate};
    if (coefficientsValid && std::equal(next, next + 6, coefficientInputs)) return;
    const bool reset = !coefficientsValid || rateChanged;
    const bool timeChanged = reset || A != coefficientInputs[0];
    const bool frequencyChanged = reset || smoothFrequency != coefficientInputs[2];
    if (reset) {
        // A new stream cadence invalidates the output endpoints and averaging
        // stages. Keep the tape, filters and Flutter phase across rate changes.
        if (rateChanged) resetInterpolation();
        cycleEnd = std::clamp(static_cast<int>(floor((1.0 / 44100.0) * rate)), 1, 4);
        inputFilter.reset(cycleEnd);
        cycle = 0;
    }
    // Preserve the head-speed arithmetic. Small differences accumulate over long repeats.
    if (timeChanged) baseSpeed = (pow(A,4)*25.0)+1.0;
    if (reset || B != coefficientInputs[1]) feedback = pow(B,2);
    if (frequencyChanged || smoothResonance != coefficientInputs[3]) {
        //[0] is frequency: 0.000001 to 0.499999 is near-zero to near-Nyquist
        //[1] is resonance, 0.7071 is Butterworth. Also can't be zero
        regenFilterL[0] = regenFilterR[0] = ((pow(smoothFrequency,3)*0.4)+0.0001);
        regenFilterL[1] = regenFilterR[1] = pow(smoothResonance,2)+0.01; //resonance
        double K = tan(M_PI * regenFilterR[0]);
        double norm = 1.0 / (1.0 + K / regenFilterR[1] + K * K);
        regenFilterL[2] = regenFilterR[2] = K / regenFilterR[1] * norm;
        regenFilterL[4] = regenFilterR[4] = -regenFilterR[2];
        regenFilterL[5] = regenFilterR[5] = 2.0 * (K * K - 1.0) * norm;
        regenFilterL[6] = regenFilterR[6] = (1.0 - K / regenFilterR[1] + K * K) * norm;

        //[0] is frequency: 0.000001 to 0.499999 is near-zero to near-Nyquist
        //[1] is resonance, 0.7071 is Butterworth. Also can't be zero
        outFilterL[0] = outFilterR[0] = regenFilterR[0];
        outFilterL[1] = outFilterR[1] = regenFilterR[1] * 1.618033988749894848204586; //resonance
        // outFilterR[0] equals regenFilterR[0]; reuse the identical tangent K.
        norm = 1.0 / (1.0 + K / outFilterR[1] + K * K);
        outFilterL[2] = outFilterR[2] = K / outFilterR[1] * norm;
        outFilterL[4] = outFilterR[4] = -outFilterR[2];
        outFilterL[5] = outFilterR[5] = 2.0 * (K * K - 1.0) * norm;
        outFilterL[6] = outFilterR[6] = (1.0 - K / outFilterR[1] + K * K) * norm;
    }
    if (timeChanged || frequencyChanged || E != coefficientInputs[4]) {
        vibSpeed = pow(E,5) * baseSpeed * ((regenFilterR[0]*0.09)+0.025);
    }
    std::copy_n(next, 6, coefficientInputs);
    coefficientsValid = true;
}

void TapeDelay2::processReplacing(float **inputs, float **outputs, VstInt32 sampleFrames) 
{
    float* in1  =  inputs[0];
    float* in2  =  inputs[1];
    float* out1 = outputs[0];
    float* out2 = outputs[1];

    prepare(sampleFrames);
    if (cycle > cycleEnd-1) cycle = cycleEnd-1; // Preserve per-block cycle sanity.

    // Validate the persistent head state before sin() or a tape index cast.
    // Finite float inputs square safely in double and the controls bound speed.
    if (!std::isfinite(sweepL)) sweepL = 0.;
    if (!std::isfinite(sweepR)) sweepR = 0.;
    if (!(delayL >= 0. && delayL < TapeBuffer::length)) delayL = 0.;
    if (!(delayR >= 0. && delayR < TapeBuffer::length)) delayR = 0.;

    while (--sampleFrames >= 0)
    {
		double inputSampleL = *in1;
		double inputSampleR = *in2;
		// Treat invalid input exactly like silence before it enters either history.
		if (!std::isfinite(inputSampleL) || fabs(inputSampleL)<1.18e-23) inputSampleL = fpdL * 1.18e-17;
		if (!std::isfinite(inputSampleR) || fabs(inputSampleR)<1.18e-23) inputSampleR = fpdR * 1.18e-17;
		
		if (cycleEnd > 1) inputFilter.push(inputSampleL, inputSampleR);
		cycle++;
		if (cycle == cycleEnd) {
			if (cycleEnd > 1) inputFilter.read(inputSampleL, inputSampleR);
			double speedL = baseSpeed, speedR = baseSpeed;
			if (vibSpeed != 0.0) {
				speedL += vibSpeed * (sin(sweepL)+1.0);
				speedR += vibSpeed * (sin(sweepR)+1.0);
			}
			sweepL += (0.05*inputSampleL*inputSampleL); if (sweepL > 6.283185307179586) sweepL -= 6.283185307179586;
			sweepR += (0.05*inputSampleR*inputSampleR); if (sweepR > 6.283185307179586) sweepR -= 6.283185307179586;
			
			//begin left channel
			int pos = floor(delayL);
			double newSample = inputSampleL + dL.samples[pos]*feedback;
			double tempSample = (newSample * regenFilterL[2]) + regenFilterL[7];
			regenFilterL[7] = -(tempSample * regenFilterL[5]) + regenFilterL[8];
			regenFilterL[8] = (newSample * regenFilterL[4]) - (tempSample * regenFilterL[6]);
			newSample = tempSample;
			
			delayL -= speedL;
			if (delayL < 0) {
				delayL += TapeBuffer::length;
				if (delayL == TapeBuffer::length) delayL = 0.;
			}
			double increment = (newSample - prevSampleL) / speedL;
			inputSampleL = dL.advance(pos, static_cast<int>(delayL), prevSampleL, increment, speedL);
			prevSampleL = newSample;
			tempSample = (inputSampleL * outFilterL[2]) + outFilterL[7];
			outFilterL[7] = -(tempSample * outFilterL[5]) + outFilterL[8];
			outFilterL[8] = (inputSampleL * outFilterL[4]) - (tempSample * outFilterL[6]);
			inputSampleL = tempSample;
			//end left channel
			//begin right channel
			pos = floor(delayR);
			newSample = inputSampleR + dR.samples[pos]*feedback;
			tempSample = (newSample * regenFilterR[2]) + regenFilterR[7];
			regenFilterR[7] = -(tempSample * regenFilterR[5]) + regenFilterR[8];
			regenFilterR[8] = (newSample * regenFilterR[4]) - (tempSample * regenFilterR[6]);
			newSample = tempSample;
			
			delayR -= speedR;
			if (delayR < 0) {
				delayR += TapeBuffer::length;
				if (delayR == TapeBuffer::length) delayR = 0.;
			}
			increment = (newSample - prevSampleR) / speedR;
			inputSampleR = dR.advance(pos, static_cast<int>(delayR), prevSampleR, increment, speedR);
			prevSampleR = newSample;
			tempSample = (inputSampleR * outFilterR[2]) + outFilterR[7];
			outFilterR[7] = -(tempSample * outFilterR[5]) + outFilterR[8];
			outFilterR[8] = (inputSampleR * outFilterR[4]) - (tempSample * outFilterR[6]);
			inputSampleR = tempSample;
			//end right channel
			
			if (cycleEnd == 4) {
				lastRefL[0] = lastRefL[4]; //start from previous last
				lastRefL[2] = (lastRefL[0] + inputSampleL)/2; //half
				lastRefL[1] = (lastRefL[0] + lastRefL[2])/2; //one quarter
				lastRefL[3] = (lastRefL[2] + inputSampleL)/2; //three quarters
				lastRefL[4] = inputSampleL; //full
				lastRefR[0] = lastRefR[4]; //start from previous last
				lastRefR[2] = (lastRefR[0] + inputSampleR)/2; //half
				lastRefR[1] = (lastRefR[0] + lastRefR[2])/2; //one quarter
				lastRefR[3] = (lastRefR[2] + inputSampleR)/2; //three quarters
				lastRefR[4] = inputSampleR; //full
			}
			if (cycleEnd == 3) {
				lastRefL[0] = lastRefL[3]; //start from previous last
				lastRefL[2] = (lastRefL[0]+lastRefL[0]+inputSampleL)/3; //third
				lastRefL[1] = (lastRefL[0]+inputSampleL+inputSampleL)/3; //two thirds
				lastRefL[3] = inputSampleL; //full
				lastRefR[0] = lastRefR[3]; //start from previous last
				lastRefR[2] = (lastRefR[0]+lastRefR[0]+inputSampleR)/3; //third
				lastRefR[1] = (lastRefR[0]+inputSampleR+inputSampleR)/3; //two thirds
				lastRefR[3] = inputSampleR; //full
			}
			if (cycleEnd == 2) {
				lastRefL[0] = lastRefL[2]; //start from previous last
				lastRefL[1] = (lastRefL[0] + inputSampleL)/2; //half
				lastRefL[2] = inputSampleL; //full
				lastRefR[0] = lastRefR[2]; //start from previous last
				lastRefR[1] = (lastRefR[0] + inputSampleR)/2; //half
				lastRefR[2] = inputSampleR; //full
			}
			if (cycleEnd == 1) {
				lastRefL[0] = inputSampleL;
				lastRefR[0] = inputSampleR;
			}
			cycle = 0; //reset
			inputSampleL = lastRefL[cycle];
			inputSampleR = lastRefR[cycle];
		} else {
			inputSampleL = lastRefL[cycle];
			inputSampleR = lastRefR[cycle];
			//we are going through our references now
		}
		switch (cycleEnd) //multi-pole average using lastRef[] variables
		{
			case 4:
				lastRefL[8] = inputSampleL; inputSampleL = (inputSampleL+lastRefL[7])*0.5;
				lastRefL[7] = lastRefL[8]; //continue, do not break
				lastRefR[8] = inputSampleR; inputSampleR = (inputSampleR+lastRefR[7])*0.5;
				lastRefR[7] = lastRefR[8]; //continue, do not break
			case 3:
				lastRefL[8] = inputSampleL; inputSampleL = (inputSampleL+lastRefL[6])*0.5;
				lastRefL[6] = lastRefL[8]; //continue, do not break
				lastRefR[8] = inputSampleR; inputSampleR = (inputSampleR+lastRefR[6])*0.5;
				lastRefR[6] = lastRefR[8]; //continue, do not break
			case 2:
				lastRefL[8] = inputSampleL; inputSampleL = (inputSampleL+lastRefL[5])*0.5;
				lastRefL[5] = lastRefL[8]; //continue, do not break
				lastRefR[8] = inputSampleR; inputSampleR = (inputSampleR+lastRefR[5])*0.5;
				lastRefR[5] = lastRefR[8]; //continue, do not break
			case 1:
				break; //no further averaging
		}
		
		//begin 32 bit stereo floating point dither
		int expon; frexpf((float)inputSampleL, &expon);
		fpdL ^= fpdL << 13; fpdL ^= fpdL >> 17; fpdL ^= fpdL << 5;
		inputSampleL += ((double(fpdL)-uint32_t(0x7fffffff)) * 5.5e-36l * pow(2,expon+62));
		frexpf((float)inputSampleR, &expon);
		fpdR ^= fpdR << 13; fpdR ^= fpdR >> 17; fpdR ^= fpdR << 5;
		inputSampleR += ((double(fpdR)-uint32_t(0x7fffffff)) * 5.5e-36l * pow(2,expon+62));
		//end 32 bit stereo floating point dither
		
		*out1 = inputSampleL;
		*out2 = inputSampleR;

		in1++;
		in2++;
		out1++;
		out2++;
    }
}
