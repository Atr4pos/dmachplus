// Modified by the DMach+ project from Kortholt (Apache-2.0). See THIRD_PARTY_NOTICES.md.
#include "PureDataSource.h"

// The JNI player owns Pd for the patch lifetime. Never install hooks pointing
// to a per-stream C++ receiver, or reuse the staged Java list for DSP startup.
bool PureDataSource::init(int32_t sampleRate, int32_t channelCount) {
    if (sampleRate <= 0 ||
        libpd_init_audio(0, channelCount, sampleRate) != 0) return false;
    t_atom enabled;
    libpd_set_float(&enabled, 1);
    return libpd_message("pd", "dsp", 1, &enabled) == 0;
}

#ifdef DMACH_AUDIO_TRACE
void processLivePd(int ticks, float *output);
#endif

void PureDataSource::renderAudio(float *audioData, int32_t) {
#ifdef DMACH_AUDIO_TRACE
    processLivePd(ticksPerBuffer, audioData);
#else
    libpd_process_float(ticksPerBuffer, nullptr, audioData);
#endif
}

void PureDataSource::renderOffline(float *audioData, int32_t frames) {
    const auto block = libpd_blocksize();
    libpd_process_float((frames + block - 1) / block, nullptr, audioData);
}
