// Modified by the DMach+ project from Kortholt (Apache-2.0). See THIRD_PARTY_NOTICES.md.
#include <cinttypes>
#include <memory>
#include <cmath>
#include <android/log.h>
#include "WaveRender.h"
#include "Kortholt.h"

#ifdef DMACH_AUDIO_TRACE
#include <time.h>

unsigned dmachPlayGeneration();

// Bind Oboe's existing tuner before starting the stream. Its constructor resets
// the target to two bursts, so apply the temporary reserve after that reset.
void LatencyTuningCallback::useStream(std::shared_ptr<oboe::AudioStream> stream) {
    mStream = stream.get();
    mLatencyTuner = std::make_unique<oboe::LatencyTuner>(*mStream);
}

namespace {
class ReturnCallback final : public LatencyTuningCallback {
    static constexpr int burst = 240;
    static constexpr int64_t second = 1000000000LL;
    static constexpr int64_t burstNs = 5000000;
    int target = 0;
    bool protectPlay = false;
    unsigned lastPlay = 0;
    int64_t first = 0, safeSince = 0, previous = 0;

    static int64_t now() {
        timespec ts{};
        clock_gettime(CLOCK_MONOTONIC, &ts);
        return int64_t(ts.tv_sec) * second + ts.tv_nsec;
    }

    void reserve(oboe::AudioStream *stream) {
        first = safeSince = previous = 0;
        target = 0;
        const int size = stream->getBufferSizeInFrames();
        if (size == 4 * burst) {
            target = size;
        } else if (size > 0 && size < 4 * burst) {
            const auto requested = stream->setBufferSizeInFrames(4 * burst);
            if (requested && requested.value() == 4 * burst) target = requested.value();
        }
    }

public:
    void prepare(const std::shared_ptr<oboe::AudioStream> &stream, bool foregroundReturn, bool play) {
        if (stream->getAudioApi() != oboe::AudioApi::AAudio ||
            stream->getDirection() != oboe::Direction::Output ||
            stream->getSampleRate() != 48000 || stream->getFramesPerBurst() != burst ||
            stream->getBufferCapacityInFrames() < 4 * burst) return;
        useStream(stream);
        protectPlay = play;
        lastPlay = dmachPlayGeneration();
        if (foregroundReturn) reserve(stream.get());
    }

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream *stream, void *data, int32_t frames) override {
        // Only the callback owns the recovery timers after stream start.
        if (protectPlay) {
            const auto play = dmachPlayGeneration();
            if (play != lastPlay) {
                lastPlay = play;
                reserve(stream);
            }
        }
        if (!target) return LatencyTuningCallback::onAudioReady(stream, data, frames);
        const auto start = now();
        const auto result = LatencyTuningCallback::onAudioReady(stream, data, frames);
        if (!first) first = start;

        // Leave one burst free at the proposed smaller size. Require two
        // continuous seconds of headroom after a slow render or a size change.
        const int next = target - burst;
        const auto limit = (next / burst - 1) * burstNs;
        if (start - previous > second / 10 || now() - start > limit) safeSince = 0;
        else if (!safeSince) safeSince = start;
        previous = start;
        if (!safeSince || start - first < 4 * second || start - safeSince < 2 * second) return result;

        // Never undo a tuner increase. Stop trying if the device refuses or
        // rounds the request. Oboe keeps monitoring xruns after recovery.
        target = 0;
        const auto xruns = stream->getXRunCount();
        if (xruns && xruns.value() == 0 && stream->getBufferSizeInFrames() == next + burst) {
            const auto size = stream->setBufferSizeInFrames(next);
            if (size && size.value() == next && next > 2 * burst) target = next;
        }
        safeSince = 0;
        return result;
    }
};
} // namespace
#endif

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
                    std::shared_ptr<oboe::AudioStreamErrorCallback> errors, bool stems, int32_t patchRate,
                    bool foregroundReturn) {
    if (stems && errors) return false;
    stemExport = stems;
    oboe::AudioStreamBuilder builder;
#ifdef DMACH_AUDIO_TRACE
    auto data = std::make_shared<ReturnCallback>();
#else
    auto data = std::make_shared<LatencyTuningCallback>();
#endif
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
#ifdef DMACH_AUDIO_TRACE
    if (foregroundReturn || bufferSize == 1920) data->prepare(stream, foregroundReturn, bufferSize == 1920);
#endif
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
