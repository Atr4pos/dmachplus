// Modified by the DMach+ project from Kortholt (Apache-2.0). See THIRD_PARTY_NOTICES.md.
#pragma once

#include <oboe/Oboe.h>
#include <LatencyTuningCallback.h>
#include <functional>
#include "PureDataSource.h"

class Kortholt {
public:
    explicit Kortholt(bool live);
    bool close();
    bool open(std::vector<int> cpuIds, std::shared_ptr<oboe::AudioStreamErrorCallback> errors,
              bool stems, int32_t patchRate, bool foregroundReturn);
    int32_t rate() const { return streamRate; }
    bool saveWaveFile(const char *fileName, int64_t frames, const char *startBang,
                      const char *stopBang, const std::function<bool()> &cancelled);

private:
    static int32_t calculateTicksPerBuffer();
    const int32_t ticksPerBuffer;
    const int32_t bufferSize;
    const std::shared_ptr<PureDataSource> pureDataSource;
    std::shared_ptr<oboe::AudioStream> stream;
    int32_t streamRate = 0;
    bool started = false;
    bool stemExport = false;
};
