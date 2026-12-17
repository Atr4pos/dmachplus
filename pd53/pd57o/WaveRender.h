#pragma once

#include <algorithm>
#include <array>
#include <cstdint>
#include <fstream>
#include <string>
#include <vector>
#include <WaveFileWriter.h>

namespace wave {
constexpr int kBlock = 16 * 64;
constexpr int kChannels = 2;
constexpr int kStemPairs = 9;
constexpr int kMasterDelay = 64; // Match both z~ 64 paths before the limiter gain.
constexpr int kStemHeaderBytes = 58;
constexpr int kStemChannels = kChannels * (1 + kStemPairs);
#ifdef DMACH_LIMITER_CAPTURE
// Interleaved float32 LE: writer L/R, then the nine offline taps in KortholtPlayer.
constexpr int kTraceChannels = 11;
#endif
constexpr int kFrameBytes = 6;
constexpr int64_t kMaxFrames = (int64_t(UINT32_MAX) - 36) / kFrameBytes;

// Keep Oboe's sample conversion. Flush bounded chunks and check the final
// close as well, since a buffered write may first fail at that point.
class Output final : public WaveFileOutputStream {
    std::ofstream file;
    std::array<char, 32768> bytes;
    size_t used = 0;

    void flushChunk() {
        file.write(bytes.data(), used);
        used = 0;
    }

public:
    explicit Output(const char *path) : file(path, std::ios::binary | std::ios::trunc) {}
    bool good() const { return file.good(); }
    void write(uint8_t byte) override {
        bytes[used++] = static_cast<char>(byte);
        if (used == bytes.size()) flushChunk();
    }
    bool finish() {
        if (used) flushChunk();
        file.close();
        return good();
    }
};

template<class Source, class Cancelled>
bool render(Source &source, const char *path, int rate, int64_t frames,
            const char *start, const char *stop, Cancelled cancelled, bool stems = false) {
    if (rate < 8000 || rate > 384000 || frames <= 0 || frames > kMaxFrames) return false;
    Output output(path);
    if (!output.good() || cancelled()) return false;
    WaveFileWriter writer(&output);
    writer.setFrameRate(rate);
    writer.setSamplesPerFrame(kChannels);
    writer.setBitsPerSample(24);
    std::array<float, kBlock * kChannels> audio;
#ifdef DMACH_LIMITER_CAPTURE
    std::ofstream trace(std::string(path) + ".limiter.f32", std::ios::binary | std::ios::trunc);
    if (!trace.good()) return false;
    std::array<float, kBlock * kTraceChannels> captured;
#endif
    // Only the offline stems graph exposes extra pairs. Keep the master on
    // Oboe's usual PCM path and preserve pre-limiter peaks as float32 LE.
    std::vector<std::ofstream> tracks(stems ? kStemPairs : 0);
    std::vector<float> multi(stems ? kBlock * kStemChannels : 0);
    for (size_t i = 0; i < tracks.size(); ++i) {
        tracks[i].open(std::string(path) + ".stem" + std::to_string(i),
                       std::ios::binary | std::ios::trunc);
        // Reserve the IEEE float RIFF header. Kotlin fills it after shared tail trimming.
        tracks[i].seekp(kStemHeaderBytes);
        // Prepend the lookahead delay once and omit the same suffix below.
        const std::array<float, kMasterDelay * 2> zeros{};
        tracks[i].write(reinterpret_cast<const char *>(zeros.data()),
                        std::min<int64_t>(frames, kMasterDelay) * 2 * sizeof(float));
        if (!tracks[i]) return false;
    }
    if (!source.sendBang(start)) return false;
    int64_t remaining = frames;
    while (remaining > 0 && output.good()) {
        if (cancelled()) break;
        const int count = static_cast<int>(std::min<int64_t>(remaining, kBlock));
#ifdef DMACH_LIMITER_CAPTURE
        source.renderOffline(captured.data(), count);
        trace.write(reinterpret_cast<const char *>(captured.data()), count * kTraceChannels * sizeof(float));
        if (!trace.good()) break;
        for (int i = 0; i < count; ++i) {
            audio[2 * i] = captured[kTraceChannels * i];
            audio[2 * i + 1] = captured[kTraceChannels * i + 1];
        }
#else
        if (stems) {
            source.renderOffline(multi.data(), count);
            std::array<float, kBlock * kChannels> pair;
            const int stemFrames = static_cast<int>(
                    std::min<int64_t>(count, std::max<int64_t>(0, remaining - kMasterDelay)));
            for (int channel = 0; channel < kStemChannels; channel += 2) {
                if (channel && !stemFrames) break;
                auto &dest = channel == 0 ? audio : pair;
                const int samples = channel == 0 ? count : stemFrames;
                for (int i = 0; i < samples; ++i) {
                    const int offset = i * kStemChannels + channel;
                    dest[2 * i] = multi[offset];
                    dest[2 * i + 1] = multi[offset + 1];
                }
                if (channel) {
                    auto &track = tracks[channel / 2 - 1];
                    track.write(reinterpret_cast<const char *>(pair.data()), samples * 2 * sizeof(float));
                    if (!track) {
                        source.sendBang(stop);
                        return false;
                    }
                }
            }
        } else {
            source.renderOffline(audio.data(), count);
        }
#endif
        writer.write(audio.data(), 0, count * kChannels);
        remaining -= count;
    }
    const bool stopped = source.sendBang(stop);
    writer.close();
#ifdef DMACH_LIMITER_CAPTURE
    trace.close();
    if (!trace.good()) return false;
#endif
    for (auto &track : tracks) {
        track.close();
        if (!track.good()) return false;
    }
    return output.finish() && remaining == 0 && stopped;
}
} // namespace wave
