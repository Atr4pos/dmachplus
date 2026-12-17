// Modified by the DMach+ project from Kortholt (Apache-2.0). See THIRD_PARTY_NOTICES.md.
#pragma once

#include <IRenderableAudio.h>
#include <z_libpd.h>

class PureDataSource : public IRenderableAudio {
public:
    explicit PureDataSource(int32_t ticks) : ticksPerBuffer(ticks) {}
    bool init(int32_t sampleRate, int32_t channelCount);
    void renderAudio(float *audioData, int32_t numFrames) override;
    void renderOffline(float *audioData, int32_t frames);
    bool sendBang(const char *dest) { return libpd_bang(dest) == 0; }

private:
    const int32_t ticksPerBuffer;
};
