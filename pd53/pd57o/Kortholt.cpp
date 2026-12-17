// Modified by the DMach+ project from Kortholt (Apache-2.0). See THIRD_PARTY_NOTICES.md.
#include <cinttypes>
#include <memory>
#include <cmath>
#include <android/log.h>
#include "WaveRender.h"
#include "Kortholt.h"

const int32_t DEFAULT_TICKS_FOR_STREAM = 8;
const int32_t DEFAULT_TICKS = 16;

Kortholt::Kortholt(bool live)
        : ticksPerBuffer(live ? calculateTicksPerBuffer() : DEFAULT_TICKS),
          bufferSize(ticksPerBuffer * libpd_blocksize()),
          pureDataSource(std::make_shared<PureDataSource>(ticksPerBuffer)) {}

bool Kortholt::close() {
    if (!stream) return true;
    if (stream->getState() != oboe::StreamState::Closed) {
        if (started) {
            const auto stopped = stream->stop();
            if (stopped != oboe::Result::OK && stopped != oboe::Result::ErrorDisconnected) {
                __android_log_print(ANDROID_LOG_WARN, "DMach", "Stream stop failed (%d), closing", int(stopped));
            }
            if (stopped == oboe::Result::OK) started = false;
        }
        const auto closed = stream->close();
        if (closed != oboe::Result::OK && closed != oboe::Result::ErrorClosed) return false;
    }
    stream.reset();
    return true;
}

bool Kortholt::open(std::vector<int> cpuIds,
                    std::shared_ptr<oboe::AudioStreamErrorCallback> errors, bool stems, int32_t patchRate) {
    if (stems && errors) return false;
    stemExport = stems;
    oboe::AudioStreamBuilder builder;
    auto data = std::make_shared<LatencyTuningCallback>();
    if (errors) {
        // Keep the 64-frame audio/trim delay and limiter history on one clock.
        // Oboe negotiates the device rate and converts after Pd only if needed.
        if (patchRate > 0) {
            builder.setSampleRate(patchRate)
                    ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::High);
        }
        data->setCpuIds(std::move(cpuIds));
        data->setThreadAffinityEnabled(true);
    }
    data->setSource(pureDataSource);
    auto result = builder.setSharingMode(oboe::SharingMode::Exclusive)
            ->setChannelCount(oboe::ChannelCount::Stereo)
            ->setDirection(oboe::Direction::Output)
            ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
            ->setFormat(oboe::AudioFormat::Float)
            ->setFormatConversionAllowed(true)
            ->setChannelConversionAllowed(true)
            ->setFramesPerDataCallback(bufferSize)
            ->setDataCallback(data)
            ->setErrorCallback(errors)
            ->openStream(stream);
    if (result != oboe::Result::OK || !stream || stream->getChannelCount() != 2) return false;
    int channels = stems ? wave::kStemChannels : wave::kChannels;
#ifdef DMACH_LIMITER_CAPTURE
    if (stems) return false;
    if (!errors) channels = wave::kTraceChannels;
#endif
    streamRate = stream->getSampleRate();
    if (errors && patchRate > 0 && streamRate != patchRate) return false;
    if (!pureDataSource->init(streamRate, channels)) return false;
    // Offline rendering uses the negotiated format but never starts the device.
    if (!errors) {
        return close();
    }
    stream->setBufferSizeInFrames(bufferSize);
    started = stream->start() == oboe::Result::OK;
    return started;
}

bool Kortholt::saveWaveFile(const char *fileName, int64_t frames, const char *startBang,
                            const char *stopBang, const std::function<bool()> &cancelled) {
    return bufferSize == wave::kBlock &&
           wave::render(*pureDataSource, fileName, streamRate, frames, startBang, stopBang, cancelled, stemExport);
}

int32_t Kortholt::calculateTicksPerBuffer() {
    // Calculate buffer size. A multiple of PdBase::blockSize (64) works best.
    auto blockSize = libpd_blocksize();
    auto framesPerBurst = oboe::DefaultStreamValues::FramesPerBurst;
    float bufferSize = framesPerBurst > blockSize
                       ? framesPerBurst
                       : blockSize * DEFAULT_TICKS_FOR_STREAM;
    int32_t ticksPerBuffer = static_cast<int32_t>(ceil(bufferSize / blockSize)) * 2;
    return ticksPerBuffer;
}
