#include <jni.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <dlfcn.h>
#include <limits>
#include "sequencer_bridge.h"
#include "live_ratchet.h"
#include "benchmark.h"
#include "vendor/pd/m_pd.h"

namespace {
// All messages and clocks execute on Pd's scheduler, serialized with its DSP.
decltype(&gensym) sym;
decltype(&pd_new) allocate;
decltype(&class_new) makeClass;
decltype(&class_addmethod) method;
decltype(&class_addlist) listMethod;
decltype(&class_domainsignalin) signalDomain;
decltype(&outlet_new) outlet;
decltype(&dsp_addv) addDsp;
decltype(&pd_list) sendList;
decltype(&pd_float) sendFloat;
decltype(&pd_bang) sendBang;
decltype(&clock_new) makeClock;
decltype(&clock_delay) delayClock;
decltype(&clock_free) freeClock;
decltype(&clock_unset) unsetClock;
decltype(&clock_getlogicaltime) logicalTime;
decltype(&clock_gettimesince) timeSince;
void (*lockPd)();
void (*unlockPd)();
t_class* oscillatorClass = nullptr;
t_class* controlClass = nullptr;
constexpr float tau = 6.28318530718f;
constexpr int oscillatorParametersCount = 3 * 11;
constexpr int lfoCount = 4;
constexpr int saturationSend = 79;
constexpr int ratchetRateDestination = 80;
constexpr int modalSend = 81;
constexpr int modalTune = 82;
constexpr int modalControlCount = 4;
constexpr int modalEcho = modalTune + modalControlCount;
constexpr int modulationParameters = modalEcho + 1;
// Saved rate IDs in slow-to-fast order, matching the Live knob detents.
constexpr int ratchetRateIds[]{6, 7, 0, 8, 1, 2, 3, 4, 5, 9};
constexpr int synthLowestNote = 24;
constexpr int synthHighestNote = 96;
constexpr int effectFirst = 64;
constexpr int returnParameterCount = 19;
constexpr int satDriveIndex = returnParameterCount;
constexpr int satMixIndex = satDriveIndex + 1;
constexpr int satBypassIndex = satMixIndex + 1;
constexpr int satTrimIndex = satBypassIndex + 1;
constexpr int effectParameterCount = satTrimIndex + 1;
// Existing pitch encoding is 48 semitones per unit; C1..C7 needs 0..1.5.
constexpr float bassPitchMaximum = 72.f / 48.f;
// Separate Big Bottom controls from the historical BASS XY IDs in saved presets.
constexpr int bassParameters[]{1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,34,40,41,42};
// Saved destination IDs follow the UI order for delay, Plateau, then saturation.
constexpr int effectParameters[]{0, 1, 2, 3, 4, 5, 6, 8, 9, 7, 12, 13, satDriveIndex, satMixIndex, satTrimIndex};

bool isGlobalEffect(int parameter) {
    const int index = parameter - effectFirst;
    return index >= 0 && index < static_cast<int>(std::size(effectParameters));
}

bool isModalControl(int parameter) {
    return parameter >= modalTune && parameter < modulationParameters;
}

float bounded(float value, float low = 0.f, float high = 1.f) { return std::clamp(value, low, high); }

struct Oscillators {
    float values[oscillatorParametersCount]{};
    float phase[3]{}, previous[3]{}, pitch[3]{1.f, 1.f, 1.f};
    float shape[3]{}, fold[3]{}, width[3]{.5f, .5f, .5f}, level[3]{};
    float rate = 48000.f;
};
struct OscillatorObject { t_object object; t_float signal; Oscillators* engine; };

float blep(float phase, float increment) {
    if (phase < increment) { const float t = phase / increment; return t + t - t * t - 1.f; }
    if (phase > 1.f - increment) { const float t = (phase - 1.f) / increment; return t * t + t + t + 1.f; }
    return 0.f;
}

void oscillatorParameters(OscillatorObject* x, t_symbol*, int count, t_atom* atoms) {
    if (count != 2 || atoms[0].a_type != A_FLOAT || atoms[1].a_type != A_FLOAT) return;
    const int id = static_cast<int>(atoms[0].a_w.w_float);
    const float value = atoms[1].a_w.w_float;
    if (id < 0 || id >= oscillatorParametersCount || !std::isfinite(value)) return;
    auto& e = *x->engine;
    e.values[id] = bounded(value);
    const int osc = id / 11, parameter = id % 11;
    if (parameter == 1 || parameter == 2) {
        e.pitch[osc] = std::exp2((48.f * e.values[osc * 11 + 1] - 24.f +
            (2.f * e.values[osc * 11 + 2] - 1.f)) / 12.f);
    }
}

int oscillatorSource(int osc, const float* p) {
    return osc == 2 && p[10] >= .5f ? 1 : 0;
}

template<bool skipUnused>
void renderOscillators(t_int* w, Oscillators& e, unsigned needed) {
    const auto* input = reinterpret_cast<t_sample*>(w[2]);
    auto* output = reinterpret_cast<t_sample*>(w[3]);
    const int count = static_cast<int>(w[4]);
    // Pd parameter messages cannot interleave with this DSP block. Keep phase,
    // smoothing and oscillator dependency evaluation in their sample order.
    int sources[3], waves[3];
    float blends[3], widthTargets[3];
    for (int osc = 0; osc < 3; ++osc) {
        const float* p = e.values + osc * 11;
        sources[osc] = oscillatorSource(osc, p);
        const float position = p[0] * 3.f;
        waves[osc] = std::min(2, static_cast<int>(position));
        blends[osc] = position - waves[osc];
        widthTargets[osc] = .05f + .9f * p[4];
    }
    for (int sample = 0; sample < count; ++sample) {
        bool wrapped[3]{};
        float mixed = 0.f;
        for (int osc = 0; osc < 3; ++osc) {
            const float* p = e.values + osc * 11;
            // Smooth continuous UI/modulation changes; disabled processing costs no nonlinear DSP.
            e.shape[osc] += (p[5] - e.shape[osc]) * .002f;
            e.fold[osc] += (p[6] - e.fold[osc]) * .002f;
            e.width[osc] += (widthTargets[osc] - e.width[osc]) * .002f;
            e.level[osc] += (p[3] - e.level[osc]) * .002f;
            const int source = sources[osc];
            float frequency = input[sample] * e.pitch[osc];
            if (osc > 0 && p[8] > 0.f) frequency *= 1.f + e.previous[source] * p[8] * 4.f;
            frequency = bounded(frequency, 1.f, e.rate * .4f);
            const float increment = frequency / e.rate;
            if (osc > 0 && p[7] >= .5f && wrapped[source]) e.phase[osc] = 0.f;
            const float phase = e.phase[osc];
            // Even a silent oscillator must advance for hard sync and later unmuting.
            e.phase[osc] += increment;
            if (e.phase[osc] >= 1.f) { e.phase[osc] -= 1.f; wrapped[osc] = true; }
            if constexpr (skipUnused) {
                if (!(needed & (1u << osc))) continue;
            }
            const int wave = waves[osc];
            const float blend = blends[osc];
            const auto waveform = [&](int kind) {
                if (kind == 0) return std::sin(tau * phase);
                if (kind == 1) return 1.f - 4.f * std::abs(phase - .5f);
                if (kind == 2) return phase * 2.f - 1.f - blep(phase, increment);
                float shifted = phase - e.width[osc];
                if (shifted < 0.f) shifted += 1.f;
                return (phase < e.width[osc] ? 1.f : -1.f) + blep(phase, increment) - blep(shifted, increment);
            };
            const float a = waveform(wave);
            float value = blend > .00001f ? a + (waveform(wave + 1) - a) * blend : a;
            if (e.shape[osc] > .0001f) {
                const float drive = 1.f + 7.f * e.shape[osc];
                // Cheap bounded soft saturation, unity gain at the waveform extrema.
                value = value * drive / (1.f + std::abs(value) * (drive - 1.f));
            }
            if (e.fold[osc] > .0001f) {
                const float folded = value * (1.f + 7.f * e.fold[osc]) + 1.f;
                float cycle = folded - 4.f * std::floor(folded / 4.f);
                value = 1.f - std::abs(cycle - 2.f);
            }
            if (osc > 0 && p[9] > 0.f) value *= 1.f - p[9] + p[9] * e.previous[source];
            e.previous[osc] = value;
            mixed += value * e.level[osc] * .18f;
        }
        output[sample] = std::isfinite(mixed) ? mixed : 0.f;
    }
}

t_int* oscillatorPerform(t_int* w) {
    DMACH_TIME_STAGE(Oscillator);
    auto& e = *reinterpret_cast<OscillatorObject*>(w[1])->engine;
    unsigned needed = 0;
    // A ring source is needed only if its consumer runs. FM also drives silent phase.
    for (int osc = 2; osc >= 0; --osc) {
        const float* p = e.values + osc * 11;
        // Only settle a zero-target ramp when another sample cannot reduce it.
        const float level = e.level[osc];
        if (p[3] == 0.f && level > 0.f && level - level * .002f == level) e.level[osc] = 0.f;
        if (p[3] != 0.f || e.level[osc] != 0.f) needed |= 1u << osc;
        if (osc > 0 && (p[8] > 0.f || (p[9] > 0.f && (needed & (1u << osc))))) {
            needed |= 1u << oscillatorSource(osc, p);
        }
    }
    if (needed == 0b111) renderOscillators<false>(w, e, needed);
    else renderOscillators<true>(w, e, needed);
    return w + 5;
}

void oscillatorDsp(OscillatorObject* x, t_signal** sp) {
    x->engine->rate = sp[0]->s_sr;
    t_int args[]{reinterpret_cast<t_int>(x), reinterpret_cast<t_int>(sp[0]->s_vec),
        reinterpret_cast<t_int>(sp[1]->s_vec), sp[0]->s_n};
    addDsp(oscillatorPerform, 4, args);
}
void destroyOscillator(OscillatorObject* x) { delete x->engine; }
void* createOscillator() {
    auto* x = reinterpret_cast<OscillatorObject*>(allocate(oscillatorClass));
    x->engine = new Oscillators();
    outlet(&x->object, sym("signal"));
    return x;
}

struct Slot { int note = -1; uint64_t age = 0; float tail = 0.f; bool on = false; };
struct BassSlot {
    t_clock* gate = nullptr;
    t_symbol* receiver = nullptr;
    t_symbol* touchGain = nullptr;
    float sentTouchGain = -1.f;
    int note = -1;
    int touch = -1;
    uint64_t age = 0;
    bool on = false, live = false;
    double offTime = 0.;
    float releaseAtOffMs = 0.f;
    float releaseMs = 125.f, velocity = 1.f;
};
struct Lfo {
    bool enabled = false, routed = false;
    bool sync = true;
    int wave = 0;
    float rate = .5f, held = 0.f, lastWave = 0.f;
    double phase = 0., phaseIncrement = 0.;
    uint32_t seed = 1, startSeed = 1;
    int routeCount = 0;
    float depth[8][modulationParameters]{};
    float effectDepth[std::size(effectParameters)]{};
    float modalDepth[modulationParameters - modalTune]{};

    bool active() const { return enabled && routed; }
};
struct Control;
using RatchetHit = live_ratchet::Hit;
struct Ratchet {
    Control* owner = nullptr;
    t_clock* clock = nullptr;
    int channel = 0, rate = 0;
    bool directHeld = false, stepHeld = false;
    live_ratchet::VoicePress voice;
    bool randomArmed = false, randomHeld = false, followingRoot = false, hasRoot = false;
    int root = 0;
    float rootDrumOffset = 0.f;
    bool rootPressed = false, drumMuted = false;
    live_ratchet::TapQueue taps;
    bool latched = false;
    RatchetHit hit, lastProgrammed, lastSounding;
    struct {
        int root = 0, base = 0, lowest = 0, highest = 0;
        int shifts[15]{}, count = 0;
    } intervals;

    bool holding() const { return directHeld || latched || stepHeld || voice.held; }
    bool active() const { return holding() || !taps.empty(); }
    bool rolling() const { return !taps.empty() || (holding() && hit.sounding()); }
    bool randomEnabled() const;
    void setRandomArmed(bool armed) {
        randomArmed = armed;
        if (!armed) rootPressed = followingRoot = hasRoot = false;
    }
    void captureRoot(const RatchetHit& source) {
        if (!source.sounding()) return;
        root = channel < 6 ? source.drumSemitone : source.notes[0];
        rootDrumOffset = source.drumOffset;
        hasRoot = true;
    }
};
// In the same order as the Kotlin RatchetCommand.
enum class RatchetCommand { StepHold, StepRelease, VoicePress, VoiceTap, VoiceHold, VoiceRelease, Rate, Clear, Reserved8, Reserved9, RootPress, RootRelease, RootTap, LatchHit, DirectHold, DirectRelease, DirectRandomHold, DirectRandomRelease, RootFollow };
struct Control {
    Ratchet ratchets[8];
    uint32_t pitchSeed = 1, exportPitchSeed = 1;
    double stepTime = 0., stepDuration = 125., swing = 0.;
    int stepPhase = 0;
    t_clock* tick = nullptr;
    t_clock* gate = nullptr;
    bool tickPending = false;
    t_symbol* channels[8]{};
    t_symbol* polyOscillators{};
    t_symbol* polyFilters{};
    t_symbol* polyShared{};
    t_symbol* pans[8]{};
    t_symbol* delaySends[8]{};
    t_symbol* reverbSends[8]{};
    t_symbol* saturationSends[8]{};
    float deliveredSaturationSend[8]{};
    t_symbol* modalSends[8]{};
    t_symbol* saturationActive = nullptr;
    t_symbol* saturationTrim = nullptr;
    bool saturationRailBypassed = false;
    bool saturationReturnAwake = false;
    int lastSaturationActive = -1;
    bool saturationActivityPending = true;
    t_symbol* effects = nullptr;
    t_symbol* tempoReceiver = nullptr;
    t_symbol* exportSettle = nullptr;
    t_symbol* monitorGain = nullptr;
    bool monitorMuted = false, focusGrantedOnce = false;
    bool lifecyclePaused = false, focusSuspended = false;
    t_symbol* saturation = nullptr;
    t_symbol* modal = nullptr;
    t_symbol* notes[8]{};
    t_symbol* list = nullptr;
    t_symbol *bassControls = nullptr, *bassPitch = nullptr;
    t_symbol* velocityReceivers[6]{};
    t_symbol* hitReceivers[7]{};
    t_symbol* drumTriggers[6]{};
    t_symbol* drumTuning[6]{};
    int liveSemitones[6]{};
    float liveBend[8]{};
    int fillChannel = -1, fillSemitone = 0;
    int drumSemitones[6][64]{};
    uint64_t filledSteps[6]{};
    float velocities[8][64]{};
    float drumPitchOffsets[6][64]{}, activeDrumPitchOffsets[6]{};
    int stepNotes[2][64]{};
    int stepChords[64][8]{}, stepChordCounts[64]{};
    int bassChords[64][4]{}, bassChordCounts[64]{};
    int sequenceChord[8]{}, sequenceChordCount = 0;
    bool occupied[8][64]{};
    bool audibleStep[8][64]{};
    std::array<int, 8> laneSteps{};
    uint64_t nextTick = 0;
    t_symbol* nextStep = nullptr;
    t_symbol* stepReceiver = nullptr;
    int dispatchLane = -1;
    uint8_t triggeredLanes = 0;
    std::array<int, 8> lengthOverrides{};
    t_symbol* laneReceivers[8]{};
    int gateStep = -1, sequencePitch = -1, gateShift = 0;
    bool liveBassOpen = false;
    BassSlot bassVoices[4];
    bool bassKeys[128]{};
    bool bassTouches[4]{}, bassPhysicalTouches[4]{};
    int bassTouchPitch[4]{};
    float bassTouchLevel[4]{};
    uint64_t bassTouchAge[4]{}, bassKeyAge[128]{};
    int bassAllocation = 2, bassPolyphony = 2, bassPriority = 0;
    int bassOctave = 0, bassTranspose = 0;
    bool bassHold = false, bassSustain = false;
    bool bassSuppressedTouches[4]{};
    uint64_t bassAge = 0;
    float bassGate = .8f;
    bool bassLegato = false, bassGlideLegato = false, bassMuted = false;
    float sequenceVelocity = 1.f;
    Lfo lfo[lfoCount];
    Lfo recalledLfos[lfoCount];
    int recallSlots = 0;
    Slot voices[8];
    bool live[128]{}, held[128]{}, requested[128]{};
    int heldNotes[8]{}, heldCount = 0;
    struct LivePad {
        int channel = -1, ids[2]{};
        float values[2]{};
        uint64_t order = 0;
    } livePads[2];
    uint64_t padOrder = 0;
    float directBassBase[65]{};
    float base[8][modulationParameters]{}, last[8][modulationParameters]{};
    bool valid[8][modulationParameters]{};
    uint8_t routed[8][modulationParameters]{};
    // One bit per contributing LFO. Preserve channel/parameter order on the Pd thread.
    static_assert(lfoCount <= 8 && modulationParameters <= 256);
    struct Destination { uint8_t channel, parameter, sources; };
    Destination destinations[8 * modulationParameters]{};
    int destinationCount = 0;
    unsigned effectSources = 0, modalSources = 0;
    bool refreshModulation = false;
    float effectBase[effectParameterCount]{}, effectLast[effectParameterCount]{};
    bool effectsValid = false;
    bool modalValid = false, echoRouted = false;
    bool stagingPreset = false;
    float modalModel = 0.f;
    float modalPitch = 127.f, modalEchoPosition = 0.f;
    float modalBase[modalControlCount]{}, modalLast[modalControlCount + 1]{};
    int polyphony = 8;
    int lastPlayedNote = 48; // Command 23 mirrors the patch's POLY fallback.
    int gateFallbackNote = 48; // A gate may outlive its step and subsequent Focus edits.
    int stepFallbackNote = 48;
    uint64_t age = 0;
    float tempo = 120.f;
    int steps = 16;
    bool playing = false, open = false, muted = false, suspended = false, exporting = false;
};
struct ControlObject { t_object object; Control* engine; };

bool Ratchet::randomEnabled() const {
    return randomArmed || (randomHeld && !owner->exporting);
}

void bassOff(BassSlot* slot) {
    unsetClock(slot->gate);
    if (!slot->on) return;
    t_atom atom; SETSYMBOL(&atom, sym("off"));
    if (slot->receiver->s_thing) sendList(slot->receiver->s_thing, sym("list"), 1, &atom);
    slot->on = false;
    // Pd latches the AMP release on off. Later edits affect only future releases.
    slot->offTime = logicalTime();
    slot->releaseAtOffMs = slot->releaseMs;
}

void clearBass(Control& e) {
    // Preset/focus/export boundaries must not carry the old sound's release
    // into the next state. The voice fades for 5 ms before sleeping.
    for (auto& slot : e.bassVoices) {
        unsetClock(slot.gate);
        t_atom atom; SETSYMBOL(&atom, sym("panic"));
        if (slot.receiver->s_thing) sendList(slot.receiver->s_thing, e.list, 1, &atom);
        slot.on = false; slot.note = -1; slot.touch = -1;
        slot.sentTouchGain = -1.f;
    }
    std::fill(std::begin(e.bassKeys), std::end(e.bassKeys), false);
    std::fill(std::begin(e.bassTouches), std::end(e.bassTouches), false);
    auto* reset = sym("dmbb_reset");
    if (reset->s_thing) sendFloat(reset->s_thing, 1.f);
    e.liveBassOpen = false;
    e.bassHold = false; e.bassSustain = false;
    std::fill(std::begin(e.bassPhysicalTouches), std::end(e.bassPhysicalTouches), false);
    std::fill(std::begin(e.bassSuppressedTouches), std::end(e.bassSuppressedTouches), false);
}

void setBassTouchGain(BassSlot& slot, float gain) {
    if (slot.sentTouchGain == gain || !slot.touchGain->s_thing) return;
    sendFloat(slot.touchGain->s_thing, gain);
    slot.sentTouchGain = gain;
}

void bassStart(Control& e, BassSlot& slot, int note, float velocity, bool live, bool move = false) {
    const bool overlapping = slot.on && live && slot.live;
    if (!move) {
        unsetClock(slot.gate);
        slot.velocity = velocity;
        slot.touch = -1;
        setBassTouchGain(slot, 1.f);
    }
    t_atom atoms[5]; SETSYMBOL(atoms, sym("on"));
    SETFLOAT(atoms + 1, static_cast<float>(std::clamp(note + 12 * e.bassOctave + e.bassTranspose, 0, 127)));
    SETFLOAT(atoms + 2, bounded(slot.velocity) * 127.f);
    SETFLOAT(atoms + 3, move || (overlapping && e.bassLegato) ? 0.f : 1.f);
    SETFLOAT(atoms + 4, slot.note >= 0 && (move || !e.bassGlideLegato || overlapping) ? 1.f : 0.f);
    if (slot.receiver->s_thing) sendList(slot.receiver->s_thing, e.list, 5, atoms);
    slot.note = note; slot.live = live; slot.on = true;
    if (!move) slot.age = ++e.bassAge;
    if (!live && !move) delayClock(slot.gate, 15000. / e.tempo * std::max(.05f, e.bassGate));
}

BassSlot* bassOn(Control& e, int note, float velocity, bool live) {
    if (e.bassAllocation == 1) {
        for (auto& slot : e.bassVoices) bassStart(e, slot, note, velocity, live);
        return &e.bassVoices[0];
    }
    const int limit = e.bassAllocation == 0 ? 1 : e.bassPolyphony;
    auto* chosen = &e.bassVoices[0];
    BassSlot* silent = nullptr;
    for (int i = 0; i < limit; ++i) {
        auto& slot = e.bassVoices[i];
        if (!slot.on) {
            // Prefer a sleeping voice, then one in Pd's 60 ms post-envelope margin.
            const double elapsed = slot.note < 0 ? 0. : timeSince(slot.offTime);
            if (slot.note < 0 || elapsed >= slot.releaseAtOffMs + 60.) {
                silent = &slot;
                break;
            }
            if (elapsed >= slot.releaseAtOffMs && (!silent || slot.age < silent->age)) silent = &slot;
        }
        if (slot.age < chosen->age) chosen = &slot;
    }
    if (silent) chosen = silent;
    bassStart(e, *chosen, note, velocity, live);
    return chosen;
}

bool bassPreferred(const Control& e, int note, uint64_t age, int oldNote, uint64_t oldAge) {
    if (oldNote < 0) return true;
    if (e.bassPriority == 1) return note < oldNote;
    if (e.bassPriority == 2) return note > oldNote;
    return age > oldAge;
}

void bassTouchNotes(Control& e, const bool (&next)[4], const int (&notes)[4], const float (&gains)[4]) {
    bool pressed[4]{};
    for (int id = 0; id < 4; ++id) {
        pressed[id] = next[id] && !e.bassPhysicalTouches[id];
        if (next[id]) {
            const bool toggle = pressed[id] && e.bassHold && e.bassTouches[id] && e.bassTouchPitch[id] == notes[id];
            if (toggle) e.bassSuppressedTouches[id] = true;
            e.bassTouches[id] = !e.bassSuppressedTouches[id];
            e.bassTouchPitch[id] = notes[id]; e.bassTouchLevel[id] = gains[id];
            if (pressed[id]) e.bassTouchAge[id] = ++e.bassAge;
        } else {
            e.bassSuppressedTouches[id] = false;
            if (!e.bassHold && !e.bassSustain) e.bassTouches[id] = false;
        }
        e.bassPhysicalTouches[id] = next[id];
    }
    if (e.bassAllocation != 2) {
        int winner = -1;
        for (int id = 0; id < 4; ++id) if (e.bassTouches[id] &&
            (winner < 0 || bassPreferred(e, e.bassTouchPitch[id], e.bassTouchAge[id],
                e.bassTouchPitch[winner], e.bassTouchAge[winner]))) winner = id;
        if (winner < 0) {
            for (auto& slot : e.bassVoices) if (slot.live) { bassOff(&slot); slot.touch = -1; }
        } else {
            auto& first = e.bassVoices[0];
            if (!first.on || !first.live || first.touch != winner || pressed[winner]) {
                bassOn(e, e.bassTouchPitch[winner], 1.f, true);
            }
            const int limit = e.bassAllocation == 1 ? 4 : 1;
            for (int i = 0; i < limit; ++i) {
                auto& slot = e.bassVoices[i];
                slot.touch = winner;
                if (slot.note != e.bassTouchPitch[winner]) bassStart(e, slot, e.bassTouchPitch[winner], 1.f, true, true);
                setBassTouchGain(slot, e.bassTouchLevel[winner]);
            }
        }
    } else {
        for (auto& slot : e.bassVoices) if (slot.touch >= 0 && (!e.bassTouches[slot.touch] || pressed[slot.touch])) {
            bassOff(&slot); slot.touch = -1;
        }
        for (int id = 0; id < 4; ++id) {
            if (!e.bassTouches[id]) continue;
            BassSlot* voice = nullptr;
            if (pressed[id]) {
                voice = bassOn(e, notes[id], 1.f, true);
                voice->touch = id;
            } else {
                for (auto& slot : e.bassVoices) if (slot.on && slot.touch == id) voice = &slot;
                if (voice && voice->note != e.bassTouchPitch[id]) bassStart(e, *voice, e.bassTouchPitch[id], 1.f, true, true);
            }
            if (voice) setBassTouchGain(*voice, e.bassTouchLevel[id]);
        }
    }
    e.liveBassOpen = std::any_of(std::begin(e.bassTouches), std::end(e.bassTouches), [](bool held) { return held; });
}

void bassHeldNotes(Control& e, const bool (&next)[128], const int* pressed, int count) {
    for (int i = 0; i < count; ++i) if (!e.bassKeys[pressed[i]]) e.bassKeyAge[pressed[i]] = ++e.bassAge;
    if (e.bassAllocation != 2) {
        int winner = -1;
        for (int note = 0; note < 128; ++note) if (next[note] &&
            bassPreferred(e, note, e.bassKeyAge[note], winner, winner < 0 ? 0 : e.bassKeyAge[winner])) winner = note;
        if (winner >= 0) {
            if (!e.bassVoices[0].on || e.bassVoices[0].note != winner) {
                bassOn(e, winner, 1.f, true);
            } else if (!e.bassVoices[0].live) {
                // Transfer a sequenced note and its unison voices without a second attack.
                for (auto& slot : e.bassVoices) if (slot.on && slot.note == winner) {
                    unsetClock(slot.gate);
                    slot.live = true;
                }
            }
        } else for (auto& slot : e.bassVoices) if (slot.live) bassOff(&slot);
    } else {
        for (auto& slot : e.bassVoices) if (slot.on && slot.live && !next[slot.note]) bassOff(&slot);
        for (int i = 0; i < count; ++i) if (!e.bassKeys[pressed[i]]) bassOn(e, pressed[i], 1.f, true);
    }
    std::copy(std::begin(next), std::end(next), std::begin(e.bassKeys));
    e.liveBassOpen = std::any_of(std::begin(next), std::end(next), [](bool held) { return held; });
}
Control* activeControl = nullptr;

void clearRatchet(Ratchet& r) {
    r.directHeld = r.latched = r.stepHeld = false;
    r.voice = {};
    r.taps.clear();
    r.hit = {};
    if (r.clock) unsetClock(r.clock);
}

void clearRatchets(Control& e) {
    for (auto& r : e.ratchets) {
        clearRatchet(r);
        r.lastProgrammed = {};
        r.lastSounding = {};
        // The preset owns randomArmed across transport resets. Temporary gestures end here.
        r.randomHeld = r.rootPressed = r.followingRoot = r.hasRoot = false;
    }
}

// Set the cold inlet of Pd's step register before the next metro pulse.
void sendNextStep(const Control& e) {
    if (e.nextStep->s_thing) sendFloat(e.nextStep->s_thing, static_cast<float>(e.nextTick % e.steps));
}

void rewindPlayhead(Control& e) {
    clearRatchets(e);
    e.nextTick = 0;
    e.laneSteps.fill(-1);
    publishPlayhead(-1, 0);
}

float envelopeScale(const Control& e) {
    // Fit the active pattern's sixteenth notes; preserve the 1 ms attack floor.
    return std::min(1.f, (15000.f * e.steps / e.tempo - 1.f) / 10499.f);
}

float envelopeNoteMilliseconds(const Control& e) {
    // Use the current (possibly modulated) ADSRs at the trigger. Both envelopes
    // reach their sustain levels before the shared note-off starts Release.
    const auto value = [&](int parameter) {
        return std::isfinite(e.last[7][parameter]) ? e.last[7][parameter] : e.base[7][parameter];
    };
    const auto duration = [&](int attack) {
        return 1.f + (1499.f * value(attack) + 2500.f * value(attack + 1)) * envelopeScale(e);
    };
    return std::max(duration(39), duration(43));
}

const float* heldPadValue(const Control& e, int channel, int parameter) {
    const float* value = nullptr;
    uint64_t latest = 0;
    for (const auto& pad : e.livePads) {
        if (pad.channel != channel || pad.order <= latest) continue;
        for (int axis = 0; axis < 2; ++axis) {
            if (pad.ids[axis] == parameter) {
                value = &pad.values[axis];
                latest = pad.order;
            }
        }
    }
    return value;
}

void sendDirectBass(Control& e, int id, float value) {
    if (auto* held = heldPadValue(e, 6, 64 + id)) value = *held;
    if (id == 48 || id == 49 || id == 31) {
        const int choice = std::min(id == 49 ? 3 : 2, static_cast<int>(value * (id == 49 ? 4 : 3)));
        const bool changed = id == 48 ? e.bassAllocation != choice : id == 49 ? e.bassPolyphony != choice + 1 : e.bassPriority != choice;
        if (changed) clearBass(e);
        if (id == 48) e.bassAllocation = choice;
        if (id == 49) e.bassPolyphony = choice + 1;
        if (id == 31) e.bassPriority = choice;
    }
    if (id == 32 || id == 33) {
        int& current = id == 32 ? e.bassOctave : e.bassTranspose;
        const int next = id == 32 ? std::min(6, static_cast<int>(value * 7)) - 3
                                  : std::min(48, static_cast<int>(value * 49)) - 24;
        if (next != current) {
            current = next;
            for (auto& voice : e.bassVoices) if (voice.on) bassStart(e, voice, voice.note, 1.f, voice.live, true);
        }
    }
    // These controls are fully handled above and have no Pd route.
    if (id == 31 || id == 32 || id == 33 || id == 49) return;
    t_atom params[2]; SETFLOAT(params, static_cast<float>(id)); SETFLOAT(params + 1, value);
    auto* receiver = e.bassControls;
    if (receiver->s_thing) sendList(receiver->s_thing, e.list, 2, params);
}

// Direct BASS controls use a separate receiver above the modulation slot range.
int livePadParameter(int channel, int id) {
    if (channel != 6) return id >= 0 && id < 64 ? id : -1;
    if (id == 31 || id == 32 || id == 33 || id == 35 || id == 36 || id == 48 || id == 49 || id == 53) return 64 + id;
    if (id == 64) return 54;
    if (id == 43 || id == 44) return 55 + id - 43;
    const auto* found = std::find(std::begin(bassParameters), std::end(bassParameters), id);
    return found == std::end(bassParameters) ? -1 : 20 + static_cast<int>(found - bassParameters);
}

void scheduleRatchet(Ratchet& r);

int ratchetDivision(float value) {
    return ratchetRateIds[static_cast<int>(std::round(bounded(value) * 9.f))];
}

void sendParameter(Control& e, int channel, int parameter, float value) {
    const auto* held = heldPadValue(e, channel, parameter);
    if (held) value = *held;
    // Retired BASS effect destinations remain inert for older saved LFO routes.
    if (channel == 6 && parameter >= 57 && parameter <= 59) return;
    if (channel == 6 && parameter == 0) {
        auto* pitch = e.bassPitch;
        if (pitch->s_thing) sendFloat(pitch->s_thing, (value - e.base[6][0]) * 48.f + e.liveBend[6] / 100.f);
    } else if (channel == 6 && parameter >= 55 && parameter <= 56) {
        auto* receiver = e.bassControls;
        t_atom params[2]; SETFLOAT(params, static_cast<float>(43 + parameter - 55)); SETFLOAT(params + 1, value);
        if (receiver->s_thing) sendList(receiver->s_thing, e.list, 2, params);
    } else if (channel == 6 && parameter == 20 + static_cast<int>(std::size(bassParameters))) {
        e.bassGate = value;
    } else if (channel == 6 && parameter >= 20 && parameter < 20 + static_cast<int>(std::size(bassParameters))) {
        const int id = bassParameters[parameter - 20];
        if (id == 28) e.bassLegato = value >= .5f;
        if (id == 30) e.bassGlideLegato = value >= .5f;
        if (id == 27) {
            const float releaseMs = 5.f * std::pow(1600.f, value);
            for (auto& slot : e.bassVoices) slot.releaseMs = releaseMs;
        }
        auto* receiver = e.bassControls;
        t_atom params[2]; SETFLOAT(params, static_cast<float>(id)); SETFLOAT(params + 1, value);
        if (receiver->s_thing) sendList(receiver->s_thing, e.list, 2, params);
    } else if (parameter == 61 || parameter == 62) {
        auto* receiver = parameter == 61 ? e.delaySends[channel] : e.reverbSends[channel];
        if (receiver->s_thing) sendFloat(receiver->s_thing, value);
    } else if (parameter == ratchetRateDestination) {
        auto& r = e.ratchets[channel];
        const int rate = ratchetDivision(value);
        if (rate != r.rate) {
            r.rate = rate;
            if (r.rolling()) {
                unsetClock(r.clock);
                scheduleRatchet(r);
            }
        }
    } else if (parameter == saturationSend) {
        auto* receiver = e.saturationSends[channel];
        // e.last retains the unmasked modulation for release. Repeated zeros
        // would restart the send bus shutdown timer on every bypassed tick.
        const float delivered = e.saturationRailBypassed ? 0.f : value;
        if (receiver->s_thing && delivered != e.deliveredSaturationSend[channel]) {
            sendFloat(receiver->s_thing, delivered);
            e.deliveredSaturationSend[channel] = delivered;
            e.saturationActivityPending = true;
        }
        if (e.saturationActivityPending && e.saturationActive->s_thing) {
            const bool active = std::any_of(std::begin(e.deliveredSaturationSend), std::end(e.deliveredSaturationSend),
                [](float gain) { return gain > 0.f; });
            if (active != e.lastSaturationActive) {
                if (active) e.saturationReturnAwake = true;
                sendFloat(e.saturationActive->s_thing, active ? 1.f : 0.f);
                e.lastSaturationActive = active;
            }
            e.saturationActivityPending = false;
        }
    } else if (parameter == modalSend) {
        auto* receiver = e.modalSends[channel];
        if (receiver->s_thing) sendFloat(receiver->s_thing, value);
    } else if (parameter == 63) {
        if (e.pans[channel]->s_thing) sendFloat(e.pans[channel]->s_thing, value);
    } else if (e.channels[channel]->s_thing) {
        // Apply the existing hi-hat safety ranges after modulation as well as UI edits.
        float engineValue = value;
        if (channel < 6 && parameter == 0 && !held) engineValue = bounded(value + e.activeDrumPitchOffsets[channel]);
        if (channel == 7 && parameter >= 39 && parameter <= 46 && parameter != 41 && parameter != 45) {
            engineValue *= envelopeScale(e);
        }
        if (channel == 5 && parameter == 7) engineValue *= std::log(1000.f) / std::log(10000.f);
        if (channel == 5 && parameter == 6) engineValue *= std::log(29.f) / std::log(1000.f);
        t_atom atoms[2]; SETFLOAT(atoms, static_cast<float>(parameter)); SETFLOAT(atoms + 1, engineValue);
#ifndef NDEBUG
        // Count only delivered POLY parameter lists. Includes edits and recall.
        benchmark::Timer dispatch(benchmark::PolyDispatch, channel == 7 && parameter < 61);
#endif
        auto* receiver = e.channels[channel];
        if (channel == 7) {
            // Each voice still receives edits while asleep. Only resonance and
            // mode belong to the shared patch. Older patches listen on syn.
            auto* target = parameter < oscillatorParametersCount ? e.polyOscillators :
                (parameter == 37 || parameter == 50) ? e.polyShared : e.polyFilters;
            if (target->s_thing) receiver = target;
        }
        sendList(receiver->s_thing, e.list, 2, atoms);
    }
    e.last[channel][parameter] = value;
}

void releaseBassPad(Control& e) {
    if (!e.liveBassOpen) return;
    for (auto& slot : e.bassVoices) if (slot.on && slot.live) bassOff(&slot);
    e.liveBassOpen = false;
    const float pitch = std::isfinite(e.last[6][0]) ? e.last[6][0] : e.base[6][0];
    sendParameter(e, 6, 0, pitch);
}

bool hasActiveLfo(const Control& e) {
    return std::any_of(std::begin(e.lfo), std::end(e.lfo), [](const Lfo& lfo) { return lfo.active(); });
}

void voiceMessage(Control& e, int voice, int note, float velocity) {
    if (!e.notes[voice]->s_thing) return;
    t_atom atoms[2]; SETFLOAT(atoms, static_cast<float>(note)); SETFLOAT(atoms + 1, velocity);
    sendList(e.notes[voice]->s_thing, e.list, 2, atoms);
}

void release(Control& e, int i) {
    auto& slot = e.voices[i];
    if (slot.on) voiceMessage(e, i, slot.note, 0.f);
    slot.on = false;
    slot.tail = 5000.f * e.base[7][42] * envelopeScale(e) + 10.f;
}

enum class VoiceEvent { Update, Hit, Resize };

void reconcile(Control& e, VoiceEvent event = VoiceEvent::Update) {
    bool wanted[128]{};
    const bool hasChord = e.sequenceChordCount == 0 && e.sequencePitch < 0 && e.heldCount != 0;
    const bool sequenceNote = e.playing && e.open && !hasChord;
    const int sequencePitch = e.sequencePitch >= 0 ? e.sequencePitch : e.gateFallbackNote;
    bool chord[128]{};
    if (sequenceNote) {
        for (int i = 0; i < e.sequenceChordCount; ++i) {
            const int pitch = e.sequenceChord[i];
            if (pitch >= 0 && pitch < 128) chord[pitch] = true;
        }
    }
    const auto sequenced = [&](int note) {
        return sequenceNote && (e.sequenceChordCount > 0 ? chord[note] : note == sequencePitch);
    };
    const auto hitNote = [&](int note) {
        return event == VoiceEvent::Hit && (hasChord ? e.held[note] : sequenced(note));
    };
    const auto velocity = [&](int note) {
        return !e.live[note] && e.playing && e.open ? 100.f * e.sequenceVelocity : 100.f;
    };
    for (int note = synthLowestNote; note <= synthHighestNote; ++note) {
        wanted[note] = !e.muted && ((!e.suspended && e.live[note]) ||
            (e.held[note] && (e.playing ? (e.open && hasChord) : (!e.suspended && !e.exporting))) ||
            sequenced(note));
    }
    for (int i = 0; i < 8; ++i) {
        auto& slot = e.voices[i];
        if (!slot.on) continue;
        if (i >= e.polyphony || !wanted[slot.note]) {
            release(e, i);
        } else if (hitNote(slot.note) ||
                   (event == VoiceEvent::Resize && (e.held[slot.note] || sequenced(slot.note)))) {
            voiceMessage(e, i, slot.note, velocity(slot.note));
        }
    }
    for (int note = synthLowestNote; note <= synthHighestNote; ++note) {
        // A step can retrigger its own pitches, never a LIVE key it just displaced.
        if (!wanted[note] || (e.requested[note] && event != VoiceEvent::Resize && !hitNote(note))) continue;
        bool sounding = false;
        for (int i = 0; i < e.polyphony; ++i) if (e.voices[i].on && e.voices[i].note == note) sounding = true;
        if (sounding) continue;
        int target = -1;
        for (int i = 0; i < e.polyphony; ++i) {
            if (!e.voices[i].on && (target < 0 || e.voices[i].tail < e.voices[target].tail)) target = i;
        }
        if (target < 0) {
            // Keep sounding members of this chord. If the chord itself exceeds
            // capacity, retain the usual oldest-first stealing within it.
            int oldest = 0;
            for (int i = 0; i < e.polyphony; ++i) {
                if (e.voices[i].age < e.voices[oldest].age) oldest = i;
                if (!hitNote(e.voices[i].note) && (target < 0 || e.voices[i].age < e.voices[target].age)) target = i;
            }
            if (target < 0) target = oldest;
        }
        if (e.voices[target].on) release(e, target);
        e.voices[target] = {note, ++e.age, 0.f, true};
        voiceMessage(e, target, note, velocity(note));
    }
    std::copy(std::begin(wanted), std::end(wanted), e.requested);
}

float randomValue(Lfo& lfo) {
    lfo.seed ^= lfo.seed << 13; lfo.seed ^= lfo.seed >> 17; lfo.seed ^= lfo.seed << 5;
    return static_cast<float>(lfo.seed & 0xffffffu) / 8388607.5f - 1.f;
}

void updateLfoRate(Control& e, int index) {
    const float beats[]{static_cast<float>(e.steps), 16.f, 8.f, 4.f, 2.f, 1.f, .5f, .25f, .125f, .0625f, .03125f};
    auto& lfo = e.lfo[index];
    const double hz = lfo.sync ? e.tempo / (60.0 * beats[static_cast<int>(std::round(lfo.rate * 10.f))]) :
        index == 3 ? .01f + 4.99f * lfo.rate :
        (lfo.rate <= .667f ? .01f + 15.99f * (lfo.rate / .667f) :
            16.f * std::pow(2.5f, (lfo.rate - .667f) / (1.f - .667f)));
    lfo.phaseIncrement = hz / 200.0;
}

void resetRouteSums(Lfo& lfo) {
    lfo.routed = false;
    std::fill(std::begin(lfo.effectDepth), std::end(lfo.effectDepth), 0.f);
    std::fill(std::begin(lfo.modalDepth), std::end(lfo.modalDepth), 0.f);
}

void addRouteDepth(Lfo& lfo, int parameter, float depth) {
    if (depth == 0.f) return;
    lfo.routed = true;
    if (isGlobalEffect(parameter)) lfo.effectDepth[parameter - effectFirst] += depth;
    else if (isModalControl(parameter)) lfo.modalDepth[parameter - modalTune] += depth;
}

void rebuildDestinations(Control& e, bool membershipChanged) {
    // Depth edits can cancel shared effect sums without changing membership.
    e.effectSources = e.modalSources = 0;
    e.echoRouted = false;
    const auto nonzero = [](float depth) { return depth != 0.f; };
    for (int i = 0; i < lfoCount; ++i) {
        const auto& lfo = e.lfo[i];
        if (!lfo.active()) continue;
        if (std::any_of(std::begin(lfo.effectDepth), std::end(lfo.effectDepth), nonzero)) e.effectSources |= 1u << i;
        if (std::any_of(std::begin(lfo.modalDepth), std::end(lfo.modalDepth), nonzero)) e.modalSources |= 1u << i;
        // Echo owns the clocked range even if opposing voice depths sum to zero.
        e.echoRouted |= std::any_of(std::begin(lfo.depth), std::end(lfo.depth),
            [](const auto& channel) { return channel[modalEcho] != 0.f; });
    }
    if (!membershipChanged) return;
    e.destinationCount = 0;
    for (int channel = 0; channel < 8; ++channel) {
        for (int parameter = 0; parameter < modulationParameters; ++parameter) {
            if (isGlobalEffect(parameter) || isModalControl(parameter)) continue;
            uint8_t sources = 0;
            for (int i = 0; i < lfoCount; ++i) {
                if (e.lfo[i].active() && e.lfo[i].depth[channel][parameter] != 0.f) sources |= 1u << i;
            }
            if (sources) {
                e.destinations[e.destinationCount++] = {static_cast<uint8_t>(channel), static_cast<uint8_t>(parameter), sources};
            } else if (e.routed[channel][parameter] && e.valid[channel][parameter]) {
                // Restore only after the last enabled LFO leaves this target.
                sendParameter(e, channel, parameter, e.base[channel][parameter]);
            }
            e.routed[channel][parameter] = sources;
        }
    }
}

template<size_t N>
void sendChangedControls(Control& e, t_symbol* receiver, const float (&values)[N], float* last,
                         bool changed = false) {
    for (size_t i = 0; !changed && i < N; ++i)
        changed = !std::isfinite(last[i]) || (values[i] == 0.f && last[i] != 0.f) ||
                   std::abs(values[i] - last[i]) > .00001f;
    if (!changed) return;
    if (!receiver->s_thing) {
        last[0] = std::numeric_limits<float>::quiet_NaN();
        return;
    }
    t_atom atoms[N];
    for (size_t i = 0; i < N; ++i) SETFLOAT(atoms + i, values[i]);
    sendList(receiver->s_thing, e.list, N, atoms);
    std::copy_n(values, N, last);
}

float lfoValue(const Lfo& lfo) {
    return lfo.wave == 4 ? std::sin(tau * lfo.phase) :
        lfo.wave == 0 ? 1.f - 2.f * lfo.phase : lfo.wave == 1 ? 2.f * lfo.phase - 1.f :
        lfo.wave == 2 ? (lfo.phase < .5f ? 1.f : -1.f) : lfo.held;
}

void modulateDestination(Control& e, int channel, int parameter, unsigned sources) {
    if (e.livePads[0].channel == channel || e.livePads[1].channel == channel) {
        if (const auto* held = heldPadValue(e, channel, parameter)) {
            if (*held != e.last[channel][parameter]) sendParameter(e, channel, parameter, *held);
            return;
        }
    }
    float value = e.base[channel][parameter];
    // Sum all contributors, including steady ones, in the original LFO order.
    for (unsigned bits = sources; bits; bits &= bits - 1) {
        const auto& lfo = e.lfo[__builtin_ctz(bits)];
        value += lfo.lastWave * lfo.depth[channel][parameter];
    }
    value = bounded(value, 0.f, channel == 6 && parameter == 0 ? bassPitchMaximum : 1.f);
    const float last = e.last[channel][parameter];
    // Even a sub-threshold gain can hold a switched return awake.
    const bool voiceSend = parameter == 61 || parameter == 62 || parameter == saturationSend || parameter == modalSend;
    const bool closeSend = voiceSend && value == 0.f && last != 0.f;
    if (closeSend || !std::isfinite(last) || std::abs(value - last) > .00001f ||
        (parameter == ratchetRateDestination && ratchetDivision(value) != e.ratchets[channel].rate)) {
        sendParameter(e, channel, parameter, value);
    }
}

void modulate(Control& e, bool advance) {
    // Only periodic ticks may skip work. Edits and restore events use the current phase immediately.
    const bool refresh = !advance || e.refreshModulation;
    e.refreshModulation = false;
    unsigned changedSources = 0;
    for (int i = 0; i < lfoCount; ++i) {
        auto& lfo = e.lfo[i];
        if (!lfo.active()) continue;
        // Keep phase and sample-and-hold at the last published tick between edits.
        if (advance) {
            lfo.phase += lfo.phaseIncrement;
            // At 1000 BPM and 1/128 a tick crosses at most three boundaries.
            while (lfo.phase >= 1.0 - 1.e-12) {
                lfo.phase = std::max(0.0, lfo.phase - 1.0);
                lfo.held = randomValue(lfo);
            }
        }
        const float wave = lfoValue(lfo);
        if (refresh || wave != lfo.lastWave) changedSources |= 1u << i;
        lfo.lastWave = wave;
    }
    for (int target = 0; changedSources && target < e.destinationCount; ++target) {
        const auto [channel, parameter, sources] = e.destinations[target];
        if (!(sources & changedSources)) continue;
        if (!e.valid[channel][parameter]) continue;
        modulateDestination(e, channel, parameter, sources);
    }
    // A missing receiver leaves its cache invalid. Retry even on a steady waveform.
    if (e.effectsValid && (refresh || (changedSources & e.effectSources) ||
        !std::isfinite(e.effectLast[0]) || !std::isfinite(e.effectLast[satDriveIndex]) ||
        !std::isfinite(e.effectLast[satTrimIndex]))) {
        float values[effectParameterCount];
        std::copy_n(e.effectBase, effectParameterCount, values);
        for (size_t target = 0; target < std::size(effectParameters); ++target) {
            const int parameter = effectParameters[target];
            for (unsigned bits = e.effectSources; bits; bits &= bits - 1) {
                const auto& lfo = e.lfo[__builtin_ctz(bits)];
                values[parameter] += lfo.lastWave * lfo.effectDepth[target];
            }
            values[parameter] = bounded(values[parameter]);
        }
        // Modulate continuous effective milliseconds after BPM-sync resolution.
        values[0] = 80.f + values[0] * 1720.f;
        float returns[returnParameterCount];
        std::copy_n(values, returnParameterCount, returns);
        sendChangedControls(e, e.effects, returns, e.effectLast);
        // Keep trim through the parallel return's fade. Export starts with cleared sends and history.
        const bool bypassRail = e.saturationRailBypassed && (!e.saturationReturnAwake || e.exporting);
        const float bypass = bypassRail || values[satBypassIndex] >= .5f ? 1.f : 0.f;
        // Give the master the paired target while Pd keeps its normal trim ramp.
        const float trim = (values[satTrimIndex] - 1.f) * 24.f;
        const float previousTrim = e.effectLast[satTrimIndex];
        const bool changed = !std::isfinite(previousTrim) || std::abs(trim - previousTrim) > .00001f;
        const float sat[]{values[satDriveIndex], values[satMixIndex], bypass, changed ? trim : previousTrim};
        // Even a tiny positive Mix enables dry alignment. The common check
        // already sends the reverse transition back to exactly zero.
        const bool openMix = e.effectLast[satMixIndex] == 0.f && values[satMixIndex] > 0.f;
        sendChangedControls(e, e.saturation, sat, e.effectLast + returnParameterCount, openMix);
        if (changed) {
            if (e.saturationTrim->s_thing) sendFloat(e.saturationTrim->s_thing, trim);
            else e.effectLast[satTrimIndex] = std::numeric_limits<float>::quiet_NaN();
        }
    }
    if (!e.stagingPreset && e.modalValid && (refresh || (changedSources & e.modalSources) ||
        !std::isfinite(e.modalLast[0]))) {
        float values[modalControlCount + 1]{e.modalModel};
        float echo = e.modalEchoPosition;
        for (unsigned bits = e.modalSources; bits; bits &= bits - 1) {
            const auto& lfo = e.lfo[__builtin_ctz(bits)];
            echo += 24.f * lfo.lastWave * lfo.modalDepth[modalEcho - modalTune];
        }
        for (int target = 0; target < modalControlCount; ++target) {
            float value = e.modalBase[target];
            if (target == 0 && e.echoRouted) value = e.modalPitch / 255.f;
            for (unsigned bits = e.modalSources; bits; bits &= bits - 1) {
                const auto& lfo = e.lfo[__builtin_ctz(bits)];
                value += lfo.lastWave * lfo.modalDepth[target];
            }
            values[target + 1] = bounded(value);
        }
        // The Pd receiver takes Tune and Body on a 0..255 scale. Only Tune is discrete.
        values[1] = std::round(values[1] * 255.f);
        if (e.echoRouted) {
            const float step = std::round(std::clamp(echo, 0.f, 24.f));
            values[1] = step > 0.f ? 24.f - step : std::max(24.f, values[1]);
        }
        values[2] *= 255.f;
        sendChangedControls(e, e.modal, values, e.modalLast);
    }
}

void updateClock(Control& e) {
    const bool needed = hasActiveLfo(e) ||
        std::any_of(std::begin(e.voices), std::end(e.voices), [](const Slot& slot) {
            return !slot.on && slot.tail > 0.f;
        });
    if (needed && !e.tickPending) delayClock(e.tick, 5.);
    else if (!needed && e.tickPending) unsetClock(e.tick);
    e.tickPending = needed;
}

void tick(ControlObject* x) {
    auto& e = *x->engine;
    e.tickPending = false;
    if (hasActiveLfo(e)) {
        DMACH_TIME_STAGE(PeriodicModulation);
        modulate(e, true);
    }
    for (auto& slot : e.voices) if (!slot.on) slot.tail = std::max(0.f, slot.tail - 5.f);
    updateClock(e);
}

void tuneDrum(Control& e, int channel, int semitone) {
    if (e.liveSemitones[channel] == semitone) return;
    e.liveSemitones[channel] = semitone;
    auto* receiver = e.drumTuning[channel]->s_thing;
    if (receiver) sendFloat(receiver, std::exp2((semitone + e.liveBend[channel] / 100.f) / 12.f));
}

void prepareDrumAttack(Control& e, int channel, int semitone, float pitchOffset) {
    tuneDrum(e, channel, semitone);
    e.activeDrumPitchOffsets[channel] = pitchOffset;
    const float pitch = std::isfinite(e.last[channel][0]) ? e.last[channel][0] : e.base[channel][0];
    sendParameter(e, channel, 0, pitch);
    // Snap the Pd pitch ramp before the trigger, including auditions and repeats.
    if (auto* receiver = e.hitReceivers[channel]->s_thing) sendFloat(receiver, 1.f);
}

void auditionDrum(Control& e, int channel, int semitone = 0, float pitchOffset = 0.f) {
    prepareDrumAttack(e, channel, semitone, pitchOffset);
    if (e.velocityReceivers[channel]->s_thing) sendFloat(e.velocityReceivers[channel]->s_thing, 1.f);
    if (e.drumTriggers[channel]->s_thing) sendBang(e.drumTriggers[channel]->s_thing);
}

void auditionPad(Control& e, int channel, int semitone) {
    const int step = e.laneSteps[channel];
    if (e.playing && step >= 0) {
        auditionDrum(e, channel, semitone + e.drumSemitones[channel][step], e.drumPitchOffsets[channel][step]);
    } else {
        auditionDrum(e, channel, semitone);
    }
}

void closeGate(ControlObject* x) {
    x->engine->open = false;
    x->engine->gateStep = -1;
    reconcile(*x->engine);
    updateClock(*x->engine);
}

void scheduleRatchet(Ratchet& r) {
    auto& e = *r.owner;
    const double elapsed = timeSince(e.stepTime);
    const int boundary = live_ratchet::nextBoundary(e.stepPhase, r.rate, elapsed / e.stepDuration);
    if (boundary < 12) delayClock(r.clock, e.stepDuration * boundary / 12. - elapsed);
}

void playBassChord(Control& e, const RatchetHit& r) {
    if (e.bassAllocation == 2) {
        for (int i = 0; i < std::min(r.noteCount, e.bassPolyphony); ++i)
            bassOn(e, r.notes[i], r.velocity, false);
    } else {
        int note = r.notes[r.noteCount - 1];
        for (int i = 0; i < r.noteCount; ++i) {
            if (e.bassPriority == 1) note = std::min(note, r.notes[i]);
            if (e.bassPriority == 2) note = std::max(note, r.notes[i]);
        }
        bassOn(e, note, r.velocity, false);
    }
}

// Draw a uniform interval that fits the whole chord without clipping its voicing.
void randomizeHit(Ratchet& r, RatchetHit& hit) {
    if (!r.randomEnabled() || !hit.sounding()) return;
    if (r.followingRoot) r.captureRoot(hit);
    constexpr int pool[]{-24, -19, -17, -12, -7, -5, -3, 0, 3, 5, 7, 12, 17, 19, 24};
    const bool drum = r.channel < 6;
    const int base = drum ? hit.drumSemitone : hit.notes[0];
    const int root = r.hasRoot ? r.root : base;
    int lowest = base, highest = base;
    for (int i = 1; i < hit.noteCount; ++i) {
        lowest = std::min(lowest, hit.notes[i]);
        highest = std::max(highest, hit.notes[i]);
    }
    const int low = drum ? -24 : synthLowestNote;
    const int high = drum ? 24 : synthHighestNote;
    auto& cache = r.intervals;
    static_assert(sizeof(cache.shifts) == sizeof(pool));
    // Legality depends only on the transposed extremes. Each ratchet owns one fixed lane.
    if (!cache.count || cache.root != root || cache.base != base ||
        cache.lowest != lowest || cache.highest != highest) {
        cache.root = root;
        cache.base = base;
        cache.lowest = lowest;
        cache.highest = highest;
        cache.count = 0;
        // Fall back to the original voicing if a wide chord cannot fit around the latched root.
        for (int anchor : {root, base}) {
            for (int interval : pool) {
                const int shift = anchor + interval - base;
                if (lowest + shift >= low && highest + shift <= high) cache.shifts[cache.count++] = shift;
            }
            if (cache.count) break;
        }
    }
    if (!cache.count) return;
    auto& seed = r.owner->exporting ? r.owner->exportPitchSeed : r.owner->pitchSeed;
    seed = seed * 1664525u + 1013904223u;
    const int shift = cache.shifts[(uint64_t(seed) * cache.count) >> 32];
    if (drum) {
        hit.drumSemitone += shift;
        if (r.hasRoot) hit.drumOffset = r.rootDrumOffset;
    } else {
        for (int i = 0; i < hit.noteCount; ++i) hit.notes[i] += shift;
    }
}

RatchetHit programmedHit(const Control& e, int channel, int step) {
    RatchetHit hit;
    const float velocity = e.velocities[channel][step];
    if (velocity <= 0.f) return hit;
    hit.playedTick = e.nextTick;
    hit.velocity = velocity;
    if (channel < 6) {
        hit.drumOffset = e.drumPitchOffsets[channel][step];
        hit.drumSemitone = e.drumSemitones[channel][step];
    } else if (channel == 6) {
        const int programmed = e.stepNotes[0][step];
        const float pitch = e.base[6][0];
        const int baseNote = static_cast<int>(24.f + pitch * 48.f + .5f);
        const int size = e.bassChordCounts[step];
        hit.noteCount = std::max(1, size);
        if (size) std::copy_n(e.bassChords[step], size, hit.notes);
        else hit.notes[0] = programmed >= 0 ? programmed : baseNote;
    } else {
        const int pitch = e.stepNotes[1][step];
        hit.velocity = e.muted ? 0.f : velocity;
        hit.noteCount = e.stepChordCounts[step];
        std::copy_n(e.stepChords[step], hit.noteCount, hit.notes);
        if (!hit.noteCount && pitch < 0 && e.heldCount) {
            hit.noteCount = e.heldCount;
            std::copy_n(e.heldNotes, hit.noteCount, hit.notes);
        }
        if (!hit.noteCount) hit.notes[hit.noteCount++] = pitch < 0 ? e.lastPlayedNote : pitch;
    }
    return hit;
}

// The synchronous Pd callback normally consumes the source prepared by command 19.
// Standalone triggers still need their own lookup.
void loadProgrammedHit(Control& e, Ratchet& r, int step) {
    if (e.dispatchLane == r.channel && r.lastProgrammed.playedTick == e.nextTick) r.hit = r.lastProgrammed;
    else r.hit = programmedHit(e, r.channel, step);
}

bool playRatchet(Ratchet& r) {
    auto& e = *r.owner;
    const int channel = r.channel;
    if (r.drumMuted) return false;
    const bool queuedTap = !r.taps.empty();
    const auto source = queuedTap ? r.taps.pop() : r.hit;
    const auto sounded = [&] {
        r.lastSounding = source;
        r.voice.sounded(queuedTap);
        return true;
    };
    auto hit = source;
    randomizeHit(r, hit);
    if (channel < 6) {
        prepareDrumAttack(e, channel, hit.drumSemitone, hit.drumOffset);
        if (e.velocityReceivers[channel]->s_thing) sendFloat(e.velocityReceivers[channel]->s_thing, hit.velocity);
        if (e.drumTriggers[channel]->s_thing) {
            sendBang(e.drumTriggers[channel]->s_thing);
            return sounded();
        }
    } else if (channel == 6) {
        if (!e.bassMuted && !e.liveBassOpen) {
            playBassChord(e, hit);
            return sounded();
        }
    } else if (!e.muted) {
        e.gateStep = -1;
        e.sequenceVelocity = hit.velocity;
        e.sequencePitch = hit.notes[0];
        e.sequenceChordCount = hit.noteCount;
        std::copy_n(hit.notes, hit.noteCount, e.sequenceChord);
        e.open = true;
        reconcile(e, VoiceEvent::Hit);
        delayClock(e.gate, envelopeNoteMilliseconds(e));
        updateClock(e);
        return sounded();
    }
    return false;
}

void ratchetTick(Ratchet* r) {
    if (r->rolling()) {
        if (playRatchet(*r)) publishRatchetHit(r->channel);
        if (r->rolling()) scheduleRatchet(*r);
    }
}

void updateRatchetBaseRate(Control& e, int channel, int rate) {
    const auto position = std::find(std::begin(ratchetRateIds), std::end(ratchetRateIds), rate);
    if (position == std::end(ratchetRateIds)) return;
    const float base = static_cast<float>(position - std::begin(ratchetRateIds)) / 9.f;
    if (!e.valid[channel][ratchetRateDestination] || base != e.base[channel][ratchetRateDestination]) {
        e.valid[channel][ratchetRateDestination] = true;
        e.base[channel][ratchetRateDestination] = base;
        if (e.routed[channel][ratchetRateDestination]) modulate(e, false);
        else sendParameter(e, channel, ratchetRateDestination, base);
    }
}

void setMonitorGain(Control& e, bool immediate) {
    if (!e.monitorGain->s_thing) return;
    t_atom values[2];
    SETFLOAT(values, (e.exporting || !e.monitorMuted) ? 1.f : 0.f);
    SETFLOAT(values + 1, immediate ? 0.f : 8.f);
    sendList(e.monitorGain->s_thing, e.list, 2, values);
}

void dispatchControlMessage(Control& e, int count, t_atom* atoms) {
    if (count < 1) return;
    for (int i = 0; i < count; ++i) if (atoms[i].a_type != A_FLOAT || !std::isfinite(atoms[i].a_w.w_float)) return;
    const auto v = [&](int i) { return atoms[i].a_w.w_float; };
    const auto n = [&](int i) { return static_cast<int>(v(i)); };
    const int command = n(0);
    if (command == 45 && count == 2) {
        // The entire batch holds Pd's lock. A transient Echo entry can erase
        // pending strikes even without a DSP tick, so publish MODAL only once
        // the incoming routes, bases and synchronous tempo message have landed.
        if (v(1) == 1.f) e.stagingPreset = true;
        else if (v(1) == 0.f && e.stagingPreset) {
            e.stagingPreset = false;
            if (e.modalValid) modulate(e, false);
        }
        return;
    }
    if (command == 0 && count == 4) {
        const int channel = n(1), parameter = n(2);
        if (channel < 0 || channel > 7 || parameter < 0 ||
            (parameter > 63 && parameter != saturationSend && parameter != modalSend)) return;
        e.base[channel][parameter] = bounded(v(3), 0.f, channel == 6 && parameter == 0 ? bassPitchMaximum : 1.f);
        e.valid[channel][parameter] = true;
        if (channel < 6 && parameter == 0 && !e.playing) e.activeDrumPitchOffsets[channel] = 0.f;
        // The BASS pitch bus carries a delta from its current base, so an
        // unchanged modulated absolute value still needs sending after a base edit.
        if (channel == 6 && parameter == 0) e.last[6][0] = std::numeric_limits<float>::quiet_NaN();
        if (!e.routed[channel][parameter]) {
            sendParameter(e, channel, parameter, e.base[channel][parameter]);
        // A staged base edit uses the current routes until command 42 commits
        // their replacement. That commit refreshes all targets, as do retries.
        } else if (e.refreshModulation ||
                   (e.effectsValid && (!std::isfinite(e.effectLast[0]) || !std::isfinite(e.effectLast[satDriveIndex]) ||
                    !std::isfinite(e.effectLast[satTrimIndex]))) || (e.modalValid && !std::isfinite(e.modalLast[0]))) {
            modulate(e, false);
        } else {
            modulateDestination(e, channel, parameter, e.routed[channel][parameter]);
        }
    } else if ((command == 2 || command == 3) && count <= 9) {
        bool* destination = command == 2 ? e.held : e.live;
        // LIVE and Focus share key messages. Only a patch edit or recall changes the fallback.
        std::fill(destination, destination + 128, false);
        for (int i = 1; i < count; ++i) if (n(i) >= synthLowestNote && n(i) <= synthHighestNote) destination[n(i)] = true;
        if (command == 2) {
            // Command 2 carries at most eight notes. Cache unique pitches in ascending order.
            e.heldCount = 0;
            for (int note = synthLowestNote; note <= synthHighestNote; ++note)
                if (e.held[note]) e.heldNotes[e.heldCount++] = note;
        }
        reconcile(e);
    } else if (command == 4 && count == 2) {
        const int polyphony = n(1) == 4 ? 4 : 8;
        if (e.polyphony != polyphony) {
            e.polyphony = polyphony;
            reconcile(e, VoiceEvent::Resize);
        }
    } else if (command == 40 && count == 5 && n(1) >= 0 && n(1) < lfoCount) {
        auto& lfo = e.lfo[n(1)];
        const int wave = std::clamp(n(4), 0, 4);
        const bool changedWave = wave != lfo.wave;
        lfo.sync = v(2) != 0.f;
        lfo.rate = bounded(v(3));
        lfo.wave = wave;
        updateLfoRate(e, n(1));
        if (changedWave && lfo.active()) modulate(e, false);
    } else if ((command == 27 || command == 41 || command == 42) && count >= 6 && n(1) >= 0 && n(1) < lfoCount) {
        // A recall stages four ordered snapshots. Live edits still publish individually.
        const bool recall = command == 42;
        const int index = n(1);
        if (!recall || index == 0) e.recallSlots = 0;
        if (recall && index != e.recallSlots) return;
        const int first = command == 27 ? 6 : 7;
        if (count < first || count > first + 64 * 3 || (count - first) % 3 != 0) return;
        const int startSeed = command == 27 ? index + 1 : n(6);
        if (startSeed < 1 || startSeed > lfoCount) return;
        auto& lfo = recall ? e.recalledLfos[index] : e.lfo[index];
        const int routes = (count - first) / 3;
        if (recall && v(5) != 0.f && v(5) != 1.f) return;
        const bool enabled = v(5) != 0.f;
        bool membershipChanged = recall || lfo.enabled != enabled || routes != lfo.routeCount;
        bool canonical = true;
        int previous = -1;
        for (int i = first; i < count; i += 3) {
            const int channel = n(i), parameter = n(i + 1);
            if (channel < 0 || channel >= 8 || parameter < 0 || parameter >= modulationParameters) return;
            const int key = channel * modulationParameters + parameter;
            // PureData sorts nonzero routes. Fall back to a full rebuild for other senders.
            canonical &= key > previous && v(i + 2) != 0.f;
            membershipChanged |= !canonical || lfo.depth[channel][parameter] == 0.f;
            previous = key;
        }
        if (recall || lfo.startSeed != static_cast<uint32_t>(startSeed)) {
            lfo.seed = lfo.startSeed = startSeed;
            lfo.held = randomValue(lfo);
        }
        lfo.sync = v(2) != 0.f; lfo.rate = bounded(v(3)); lfo.wave = std::clamp(n(4), 0, 4);
        lfo.enabled = enabled;
        lfo.routeCount = routes;
        if (membershipChanged) {
            for (auto& channel : lfo.depth) std::fill(std::begin(channel), std::end(channel), 0.f);
        }
        resetRouteSums(lfo);
        for (int i = first; i < count; i += 3) {
            const int parameter = n(i + 1);
            const float depth = bounded(v(i + 2), -1.f, 1.f);
            lfo.depth[n(i)][parameter] = depth;
            if (canonical) addRouteDepth(lfo, parameter, depth);
        }
        if (!canonical) {
            // Duplicate entries use the last value. Sum the final matrix in channel order.
            for (const auto& channel : lfo.depth) {
                for (int p = 0; p < modulationParameters; ++p) addRouteDepth(lfo, p, channel[p]);
            }
        }
        if (recall) {
            if (++e.recallSlots < lfoCount) return;
            e.recallSlots = 0;
            for (int i = 0; i < lfoCount; ++i) {
                auto& next = e.recalledLfos[i];
                // The old generators may have advanced between messages.
                next.phase = e.lfo[i].phase;
                if (next.startSeed == e.lfo[i].startSeed) {
                    next.seed = e.lfo[i].seed;
                    next.held = e.lfo[i].held;
                }
                e.lfo[i] = next;
                updateLfoRate(e, i);
            }
        } else {
            updateLfoRate(e, index);
        }
        rebuildDestinations(e, membershipChanged);
        modulate(e, false);
    } else if (command == 8) {
        if (e.exporting) e.exportPitchSeed = 1;
        e.sequenceChordCount = 0;
        rewindPlayhead(e); e.gateStep = -1; e.sequencePitch = -1;
        e.playing = true; e.open = false; unsetClock(e.gate);
        for (int i = 0; i < lfoCount; ++i) {
            auto& lfo = e.lfo[i];
            lfo.phase = 0.f;
            lfo.seed = lfo.startSeed;
            lfo.held = randomValue(lfo);
        }
        if (hasActiveLfo(e) || e.exporting) {
            // Publish before the first hit. updateClock schedules a full 5 ms to the next tick.
            if (e.tickPending) unsetClock(e.tick);
            e.tickPending = false;
            modulate(e, false);
        }
        // Both WAV paths start here, after the opening LFO values and before the first metro tick.
        if (e.exporting && e.exportSettle->s_thing) sendBang(e.exportSettle->s_thing);
        reconcile(e);
    } else if (command == 9) {
        e.fillChannel = -1;
        for (auto& slot : e.bassVoices) if (!slot.live) bassOff(&slot);
        e.sequenceChordCount = 0;
        rewindPlayhead(e); e.gateStep = -1; e.sequencePitch = -1;
        e.playing = false; e.open = false; unsetClock(e.gate); reconcile(e);
    } else if (command == 10 && e.playing) {
        const int step = e.laneSteps[7];
        if (step < 0 || e.velocities[7][step] <= 0.f) return;
        if (!e.muted) e.triggeredLanes |= 1u << 7;
        e.gateStep = step;
        e.gateFallbackNote = e.lastPlayedNote;
        e.gateShift = 0;
        e.sequenceVelocity = e.velocities[7][step];
        e.sequencePitch = e.stepNotes[1][step];
        e.sequenceChordCount = e.stepChordCounts[step];
        std::copy_n(e.stepChords[step], e.sequenceChordCount, e.sequenceChord);
        auto& r = e.ratchets[7];
        auto& hit = r.hit;
        loadProgrammedHit(e, r, step);
        if (hit.sounding()) r.lastSounding = hit;
        if (r.randomEnabled() && hit.sounding()) {
            auto pitched = hit;
            randomizeHit(r, pitched);
            e.gateShift = pitched.notes[0] - hit.notes[0];
            e.sequencePitch = pitched.notes[0];
            e.sequenceChordCount = pitched.noteCount;
            std::copy_n(pitched.notes, pitched.noteCount, e.sequenceChord);
        }
        unsetClock(e.gate);
        e.open = true; reconcile(e, VoiceEvent::Hit);
        delayClock(e.gate, envelopeNoteMilliseconds(e));
    } else if (command == 11) {
        clearRatchets(e);
        e.fillChannel = -1;
        std::fill_n(e.filledSteps, 6, uint64_t{0});
        clearBass(e);
        e.sequenceChordCount = 0;
        e.gateStep = -1; e.sequencePitch = -1; e.sequenceVelocity = 1.f; e.lastPlayedNote = 48;
        std::fill(std::begin(e.live), std::end(e.live), false);
        std::fill(std::begin(e.held), std::end(e.held), false);
        e.heldCount = 0;
        e.open = false; unsetClock(e.gate); reconcile(e);
    } else if (command == 12 && count == 2) { e.muted = v(1) != 0.f; reconcile(e); }
    else if ((command == 13 || command == 46) && count == 2) {
        // Activity resume may precede the Machine screen or return to the preset browser.
        if (command == 46) e.lifecyclePaused = v(1) != 0.f;
        else e.focusSuspended = v(1) != 0.f;
        e.suspended = e.lifecyclePaused || e.focusSuspended;
        if (e.suspended && !e.exporting) { e.fillChannel = -1; clearBass(e); clearRatchets(e); }
        if (e.suspended) std::fill(std::begin(e.live), std::end(e.live), false);
        if (!e.exporting) reconcile(e);
    } else if (command == 44 && count == 2) {
        const bool muted = v(1) == 0.f;
        if (muted != e.monitorMuted) {
            e.monitorMuted = muted;
            // Avoid fading the first attack when opening a silent patch.
            if (!e.exporting) setMonitorGain(e, !e.focusGrantedOnce);
        }
        if (!muted) e.focusGrantedOnce = true;
    } else if ((command == 14 || command == 17) && count == 2) {
        if (command == 14) e.tempo = bounded(v(1), 1.f, 1000.f);
        else {
            e.steps = std::clamp(n(1), 8, 64);
            sendNextStep(e);
        }
        for (int i = 0; i < lfoCount; ++i) updateLfoRate(e, i);
        for (int parameter = 39; parameter <= 46; ++parameter) {
            if (e.valid[7][parameter]) sendParameter(e, 7, parameter, e.base[7][parameter]);
        }
        // The tempo-scaled envelopes above temporarily replace their modulated values.
        e.refreshModulation = true;
    } else if (command == 15 && count == 2) {
        e.exporting = v(1) != 0.f;
        e.refreshModulation = true;
        // Offline WAV capture uses the DAC and must start at unity. Restore
        // the latest focus decision before restarting the device stream.
        setMonitorGain(e, true);
        if (e.exporting) { e.fillChannel = -1; clearBass(e); clearRatchets(e); }
        reconcile(e);
    }
    else if (command == 43 && count == 1) {
        // Pd confirms shutdown only if a new send did not cancel its timer.
        if (e.lastSaturationActive == 0) {
            e.saturationReturnAwake = false;
            if (e.saturationRailBypassed) modulate(e, false);
        }
    }
    else if (command == 37 && count == 2) {
        const bool bypass = n(1) != 0;
        if (e.saturationRailBypassed == bypass) return;
        e.saturationRailBypassed = bypass;
        for (int channel = 0; channel < 8; ++channel) {
            const float send = e.last[channel][saturationSend];
            if (std::isfinite(send)) sendParameter(e, channel, saturationSend, send);
        }
        modulate(e, false);
    }
    else if (command == 25 && (count == effectParameterCount + 1 || count == effectParameterCount + 2)) {
        e.effectBase[0] = bounded((v(1) - 80.f) / 1720.f);
        for (int i = 1; i < effectParameterCount; ++i) e.effectBase[i] = bounded(v(i + 1));
        e.effectsValid = true;
        // Pd updates the metro, MODAL and command 14 synchronously under this same audio lock.
        if (count == effectParameterCount + 2 && e.tempoReceiver->s_thing) {
            sendFloat(e.tempoReceiver->s_thing, v(effectParameterCount + 1));
        }
        modulate(e, false);
    }
    else if (command == 38 && (count == 6 || count == 7)) {
        e.modalModel = v(1) >= .5f ? 1.f : 0.f;
        e.modalBase[0] = bounded(v(2) / 255.f);
        e.modalEchoPosition = std::clamp(24.f - v(2), 0.f, 24.f);
        e.modalPitch = count == 7 ? std::clamp(v(6), 24.f, 255.f) : (v(2) < 24.f ? 127.f : v(2));
        e.modalBase[1] = bounded(v(3) / 255.f);
        e.modalBase[2] = bounded(v(4));
        e.modalBase[3] = bounded(v(5));
        e.modalValid = true;
        modulate(e, false);
    } else if (command == 18 && count >= 5 && count <= 7) {
        const int channel = n(1), step = n(2), note = n(4);
        if (channel < 0 || channel >= 8 || step < 0 || step >= 64) return;
        if (channel == 6 && !(note == -1 || (note >= 24 && note <= 96))) return;
        if (channel == 7 && !(note == -1 || (note >= synthLowestNote && note <= synthHighestNote))) return;
        e.velocities[channel][step] = bounded(v(3));
        if (channel < 6) {
            e.drumPitchOffsets[channel][step] = count >= 6 ? bounded(v(5), -1.f, 1.f) : 0.f;
            e.drumSemitones[channel][step] = count == 7 ? std::clamp(n(6), -24, 24) : 0;
        }
        if (channel >= 6) e.stepNotes[channel - 6][step] = note;
    } else if (command == 19 && count >= 2 && count <= 4) {
        const int scheduledStep = n(1);
        if (scheduledStep < 0 || scheduledStep >= 64) {
            rewindPlayhead(e);
            return;
        }
        const uint64_t tickIndex = e.nextTick++;
        const int globalStep = static_cast<int>(tickIndex % e.steps);
        sendNextStep(e);
        e.stepTime = logicalTime();
        // Pd delivers the queued swing before the odd tick. Even ticks bypass the pipe
        // and must ignore the previous odd tick's value retained by pack.
        const double queuedSwing = count >= 3 ? bounded(v(2), 0.f, .5f) : e.swing;
        const double spentSwing = (scheduledStep & 1) ? queuedSwing : 0.;
        const double queuedPeriod = count == 4 && (scheduledStep & 1) ? v(3) : 0.;
        e.stepDuration = live_ratchet::stepDurationMs(globalStep, e.steps, e.tempo, e.swing, spentSwing, queuedPeriod);
        e.stepPhase = static_cast<int>(tickIndex % 8);
        uint64_t positions = 0;
        for (int lane = 0; lane < 8; ++lane) {
            const int length = e.lengthOverrides[lane] ? std::min(e.steps, e.lengthOverrides[lane]) : e.steps;
            e.laneSteps[lane] = static_cast<int>(tickIndex % length);
            positions |= uint64_t(e.laneSteps[lane]) << (lane * 6);
        }
        e.triggeredLanes = 0;
        const int drum = e.fillChannel;
        if (drum >= 0 && e.playing && !e.suspended && !e.exporting && !e.ratchets[drum].rolling()) {
            const int step = e.laneSteps[drum];
            if (!e.occupied[drum][step]) {
                e.filledSteps[drum] |= uint64_t{1} << step;
                auto& r = e.ratchets[drum];
                RatchetHit source;
                source.playedTick = e.nextTick;
                source.velocity = 1.f;
                source.drumSemitone = e.fillSemitone;
                auto pitched = source;
                randomizeHit(r, pitched);
                auditionDrum(e, drum, pitched.drumSemitone, pitched.drumOffset);
                if (e.drumTriggers[drum]->s_thing) {
                    // Repeat the fill before randomization. Latch recapture still uses lastProgrammed.
                    r.lastSounding = source;
                    e.triggeredLanes |= 1u << drum;
                }
            }
        }
        e.stepFallbackNote = e.lastPlayedNote;
        uint8_t boundaryRepeats = 0;
        for (auto& r : e.ratchets) {
            const int step = e.laneSteps[r.channel];
            if (e.audibleStep[r.channel][step]) {
                const auto source = programmedHit(e, r.channel, step);
                if (source.sounding()) r.lastProgrammed = source;
            }
            // Taps carry their own source. Never carry the previous step through a tap-only queue.
            if (!r.holding()) r.hit = {};
            if (r.rolling()) {
                unsetClock(r.clock);
                if (live_ratchet::onBoundary(e.stepPhase, r.rate) && playRatchet(r)) {
                    boundaryRepeats |= 1u << r.channel;
                }
            } else {
                r.hit = {};
                if (e.laneReceivers[r.channel]->s_thing) {
                    e.dispatchLane = r.channel;
                    sendFloat(e.laneReceivers[r.channel]->s_thing, step);
                    e.dispatchLane = -1;
                }
                // A hold begun on silence lets the first programmed hit play, then repeats it.
                if (r.directHeld && r.lastSounding.sounding()) r.hit = r.lastSounding;
            }
            if (r.rolling()) scheduleRatchet(r);
        }
        // Synchronous lane receivers have now reported the hits that passed their gates.
        publishPlayhead(globalStep, positions, e.triggeredLanes, boundaryRepeats, e.stepDuration);
    } else if (command == 39 && count == 3 && n(1) >= 0 && n(1) < 6) {
        auto& r = e.ratchets[n(1)];
        r.drumMuted = n(2) != 0;
        if (r.drumMuted) {
            if (e.fillChannel == n(1)) e.fillChannel = -1;
            clearRatchet(r);
        }
    } else if (command == 47 && count == 2 && n(1) >= 0 && n(1) <= 255) {
        const int mask = n(1);
        for (int channel = 0; channel < 8; ++channel) {
            e.ratchets[channel].setRandomArmed((mask & (1 << channel)) != 0);
        }
    } else if (command == 36 && count == 2) {
        e.swing = bounded(v(1), 0.f, .5f);
    } else if (command == 35 && (count == 3 || count == 4) && n(1) >= 0 && n(1) < 8) {
        e.lengthOverrides[n(1)] = std::clamp(n(2), 0, 64);
        if (count == 4) updateRatchetBaseRate(e, n(1), n(3));
    } else if (command == 20 && count == 2) {
        const int channel = n(1);
        if (channel < 0 || channel >= 7) return;
        const int step = e.laneSteps[channel];
        if (step < 0) return;
        if (channel == 6 && e.liveBassOpen) return;
        const float velocity = e.velocities[channel][step];
        auto& r = e.ratchets[channel];
        auto& hit = r.hit;
        if (channel == 6) {
            if (velocity <= 0.f || (e.suspended && !e.exporting) || e.bassMuted) return;
            loadProgrammedHit(e, r, step);
            auto pitched = hit;
            randomizeHit(r, pitched);
            playBassChord(e, pitched);
            r.lastSounding = hit;
            e.triggeredLanes |= 1u << channel;
            return;
        }
        if (velocity > 0.f) {
            loadProgrammedHit(e, r, step);
            auto pitched = hit;
            randomizeHit(r, pitched);
            prepareDrumAttack(e, channel, pitched.drumSemitone, pitched.drumOffset);
        } else if (e.hitReceivers[channel]->s_thing) {
            sendFloat(e.hitReceivers[channel]->s_thing, 0.f);
        }
        if (velocity > 0.f && e.hitReceivers[channel]->s_thing) {
            r.lastSounding = hit;
            e.triggeredLanes |= 1u << channel;
        }
        // A silent step must not rescale the preceding hit's tail.
        if (velocity <= 0.f) return;
        if (e.velocityReceivers[channel]->s_thing) sendFloat(e.velocityReceivers[channel]->s_thing, velocity);
    } else if (command == 22 && (count == 4 || count == 5)) {
        const int group = n(1), step = n(2), mask = n(3), audible = count == 5 ? n(4) : mask;
        if (group < 0 || group >= 3 || step < 0 || step >= 64 || mask < 0 || mask > 7 || audible < 0 || audible > 7) return;
        for (int bit = 0; bit < 3 && group * 3 + bit < 8; ++bit) {
            e.occupied[group * 3 + bit][step] = (mask & (1 << bit)) != 0;
            e.audibleStep[group * 3 + bit][step] = (audible & (1 << bit)) != 0;
        }
        // Write the same audible mask to Pd before this command releases the audio lock.
        if (auto* receiver = e.stepReceiver->s_thing) {
            t_atom pattern[3];
            SETFLOAT(pattern, static_cast<float>(group));
            SETFLOAT(pattern + 1, static_cast<float>(step));
            SETFLOAT(pattern + 2, static_cast<float>(audible));
            sendList(receiver, e.list, 3, pattern);
        }
    } else if (command == 23 && count == 2 && n(1) >= synthLowestNote && n(1) <= synthHighestNote) {
        e.lastPlayedNote = n(1);
    } else if (command == 24 && count >= 2 && count <= 10) {
        const int step = n(1);
        if (step < 0 || step >= 64) return;
        for (int i = 2; i < count; ++i) if (n(i) < synthLowestNote || n(i) > synthHighestNote) return;
        e.stepChordCounts[step] = count - 2;
        for (int i = 2; i < count; ++i) e.stepChords[step][i - 2] = n(i);
    } else if (command == 26 && count == 2 && !e.exporting && n(1) == -1) {
        releaseBassPad(e);
    } else if (command == 29 && count == 3) {
        const int id = n(1);
        if (id < 0 || id > 64) return;
        const float value = bounded(v(2));
        const int slot = livePadParameter(6, id);
        if (slot >= 64) {
            e.directBassBase[id] = value;
            sendDirectBass(e, id, value);
        } else if (slot >= 0) {
            e.base[6][slot] = value; e.valid[6][slot] = true;
            if (!e.routed[6][slot]) sendParameter(e, 6, slot, value);
            else modulate(e, false);
        }
    } else if (command == 28 && count <= 9) {
        if (e.suspended || e.exporting || e.bassMuted) return;
        bool next[128]{};
        int pressed[8]{};
        for (int i = 1; i < count; ++i) {
            if (n(i) < 24 || n(i) > 96 || v(i) != n(i) || next[n(i)]) return;
            next[n(i)] = true;
            pressed[i - 1] = n(i);
        }
        bassHeldNotes(e, next, pressed, count - 1);
    } else if (command == 32 && count >= 1 && count <= 13 && (count - 1) % 3 == 0) {
        if (count > 1 && (e.suspended || e.exporting || e.bassMuted)) return;
        bool next[4]{};
        int notes[4]{};
        float gains[4]{};
        for (int i = 1; i < count; i += 3) {
            const int id = n(i), note = n(i + 1);
            if (id < 0 || id >= 4 || v(i) != id || next[id] || v(i + 1) != note ||
                !((note >= 24 && note <= 96)) ||
                !std::isfinite(v(i + 2)) || v(i + 2) < 0.f || v(i + 2) > 1.f) return;
            next[id] = true; notes[id] = note; gains[id] = v(i + 2);
        }
        bassTouchNotes(e, next, notes, gains);
    } else if (command == 34 && count >= 2 && count <= 6) {
        const int step = n(1);
        if (step < 0 || step >= 64) return;
        for (int i = 2; i < count; ++i) if (v(i) != n(i) || n(i) < 24 || n(i) > 96) return;
        e.bassChordCounts[step] = count - 2;
        for (int i = 2; i < count; ++i) e.bassChords[step][i - 2] = n(i);
    } else if (command == 33 && count == 3) {
        e.bassHold = v(1) != 0.f; e.bassSustain = v(2) != 0.f;
        bool physical[4]; std::copy_n(e.bassPhysicalTouches, 4, physical);
        bassTouchNotes(e, physical, e.bassTouchPitch, e.bassTouchLevel);
    } else if (command == 30 && count == 2) {
        e.bassMuted = v(1) != 0.f;
        if (e.bassMuted) clearBass(e);
    }
    updateClock(e);
}

void controlMessage(ControlObject* x, t_symbol*, int count, t_atom* atoms) {
    dispatchControlMessage(*x->engine, count, atoms);
}

void destroyControl(ControlObject* x) {
    if (activeControl == x->engine) {
        activeControl = nullptr;
        publishPlayhead(-1, 0);
    }
    for (auto& r : x->engine->ratchets) { unsetClock(r.clock); freeClock(r.clock); }
    for (auto& slot : x->engine->bassVoices) {
        unsetClock(slot.gate); freeClock(slot.gate);
    }
    unsetClock(x->engine->tick); unsetClock(x->engine->gate);
    freeClock(x->engine->tick); freeClock(x->engine->gate); delete x->engine;
}
void* createControl() {
    auto* x = reinterpret_cast<ControlObject*>(allocate(controlClass));
    x->engine = new Control();
    auto& e = *x->engine;
    activeControl = &e;
    rewindPlayhead(e);
    for (auto& lane : e.velocities) std::fill(std::begin(lane), std::end(lane), 1.f);
    for (auto& lane : e.stepNotes) std::fill(std::begin(lane), std::end(lane), -1);
    const char* channels[]{"bd", "sd", "cp", "tt", "cb", "hh", "bas", "syn"};
    e.list = sym("list");
    e.polyOscillators = sym("syn-osc");
    e.polyFilters = sym("syn-filter");
    e.polyShared = sym("syn-shared");
    e.bassControls = sym("dmach-bass-controls");
    e.bassPitch = sym("dmach-bass-pitch");
    e.effects = sym("dmach-fx");
    e.tempoReceiver = sym("tempo");
    e.exportSettle = sym("dmach-export-settle");
    e.monitorGain = sym("dmach-monitor-gain");
    e.saturationActive = sym("dmach-sat-send-active");
    e.saturationTrim = sym("dmach-sat-output-db");
    e.saturation = sym("dmach-sat-controls");
    e.modal = sym("dmach-modal");
    e.nextStep = sym("dmach-next-step");
    e.stepReceiver = sym("step");
    for (int i = 0; i < 4; ++i) {
        char receiver[32]; std::snprintf(receiver, sizeof(receiver), "dmbb_vc%d", i + 1);
        e.bassVoices[i].receiver = sym(receiver);
        std::snprintf(receiver, sizeof(receiver), "dmbb_touchgain%d", i + 1);
        e.bassVoices[i].touchGain = sym(receiver);
        e.bassVoices[i].gate = makeClock(&e.bassVoices[i], reinterpret_cast<t_method>(bassOff));
    }
    std::fill(std::begin(e.effectLast), std::end(e.effectLast), std::numeric_limits<float>::quiet_NaN());
    std::fill(std::begin(e.modalLast), std::end(e.modalLast), std::numeric_limits<float>::quiet_NaN());
    for (int i = 0; i < 8; ++i) {
        char name[32];
        auto& r = e.ratchets[i];
        r.owner = &e;
        r.channel = i;
        r.clock = makeClock(&r, reinterpret_cast<t_method>(ratchetTick));
        std::snprintf(name, sizeof(name), "dmach-lane-%d", i); e.laneReceivers[i] = sym(name);
        e.channels[i] = sym(channels[i]);
        if (i < 6) {
            std::snprintf(name, sizeof(name), "dmach-live-tune-%d", i); e.drumTuning[i] = sym(name);
            std::snprintf(name, sizeof(name), "%si", channels[i]); e.drumTriggers[i] = sym(name);
            std::snprintf(name, sizeof(name), "dmach-velocity-%s", channels[i]); e.velocityReceivers[i] = sym(name);
        }
        std::snprintf(name, sizeof(name), "%sp", channels[i]); e.pans[i] = sym(name);
        std::snprintf(name, sizeof(name), "%sdly", channels[i]); e.delaySends[i] = sym(name);
        std::snprintf(name, sizeof(name), "%ssat", channels[i]); e.saturationSends[i] = sym(name);
        std::snprintf(name, sizeof(name), "%srev", channels[i]); e.reverbSends[i] = sym(name);
        std::snprintf(name, sizeof(name), "%smodal", channels[i]); e.modalSends[i] = sym(name);
        std::snprintf(name, sizeof(name), "syn-note-%d", i); e.notes[i] = sym(name);
        if (i < 7) {
            std::snprintf(name, sizeof(name), "dmach-hit-%d", i); e.hitReceivers[i] = sym(name);
        }
        e.deliveredSaturationSend[i] = std::numeric_limits<float>::quiet_NaN();
        std::fill(std::begin(e.last[i]), std::end(e.last[i]), std::numeric_limits<float>::quiet_NaN());
    }
    e.tick = makeClock(x, reinterpret_cast<t_method>(tick));
    e.gate = makeClock(x, reinterpret_cast<t_method>(closeGate));
    for (int i = 0; i < lfoCount; ++i) {
        e.lfo[i].seed = e.lfo[i].startSeed = i + 1;
        e.lfo[i].held = randomValue(e.lfo[i]);
        updateLfoRate(e, i);
    }
    return x;
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_atrapos_dmach_playback_NativeSequencer_registerPerformance(JNIEnv*, jobject) {
    if (controlClass) return JNI_TRUE;
    void* library = dlopen("libpd.so", RTLD_NOW | RTLD_LOCAL);
    if (!library) return JNI_FALSE;
#define LOAD(field, name) field = reinterpret_cast<decltype(field)>(dlsym(library, name)); if (!field) return JNI_FALSE
    LOAD(lockPd, "sys_lock"); LOAD(unlockPd, "sys_unlock");
    LOAD(sym, "gensym"); LOAD(allocate, "pd_new"); LOAD(makeClass, "class_new");
    LOAD(method, "class_addmethod"); LOAD(listMethod, "class_addlist");
    LOAD(signalDomain, "class_domainsignalin"); LOAD(outlet, "outlet_new"); LOAD(addDsp, "dsp_addv");
    LOAD(sendList, "pd_list"); LOAD(sendFloat, "pd_float"); LOAD(sendBang, "pd_bang");
    LOAD(makeClock, "clock_new"); LOAD(delayClock, "clock_delay"); LOAD(freeClock, "clock_free"); LOAD(unsetClock, "clock_unset");
    LOAD(logicalTime, "clock_getlogicaltime"); LOAD(timeSince, "clock_gettimesince");
#undef LOAD
    lockPd();
    oscillatorClass = makeClass(sym("dmach_osc~"), reinterpret_cast<t_newmethod>(createOscillator),
        reinterpret_cast<t_method>(destroyOscillator), sizeof(OscillatorObject), CLASS_DEFAULT, A_NULL);
    signalDomain(oscillatorClass, offsetof(OscillatorObject, signal));
    method(oscillatorClass, reinterpret_cast<t_method>(oscillatorDsp), sym("dsp"), A_CANT, A_NULL);
    listMethod(oscillatorClass, reinterpret_cast<t_method>(oscillatorParameters));
    controlClass = makeClass(sym("dmach_control"), reinterpret_cast<t_newmethod>(createControl),
        reinterpret_cast<t_method>(destroyControl), sizeof(ControlObject), CLASS_DEFAULT, A_NULL);
    listMethod(controlClass, reinterpret_cast<t_method>(controlMessage));
    unlockPd();
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_atrapos_dmach_playback_NativeSequencer_liveBend(JNIEnv*, jobject, jint channel, jfloat cents) {
    if (!lockPd || !unlockPd || channel < 0 || channel >= 8 || !std::isfinite(cents)) return;
    lockPd();
    if (auto* e = activeControl) {
        e->liveBend[channel] = std::clamp(cents, -200.f, 200.f);
        if (channel < 6) {
            int semitones = e->liveSemitones[channel];
            auto* receiver = e->drumTuning[channel]->s_thing;
            if (receiver) sendFloat(receiver, std::exp2((semitones + e->liveBend[channel] / 100.f) / 12.f));
        } else if (channel == 6) {
            float pitch = e->last[6][0];
            sendParameter(*e, 6, 0, std::isfinite(pitch) ? pitch : e->base[6][0]);
        } else {
            auto* receiver = sym("dmach-poly-bend")->s_thing;
            if (receiver) sendFloat(receiver, std::exp2(e->liveBend[7] / 1200.f));
        }
    }
    unlockPd();
}

// Read the sequencer independently of any other finger still overriding this axis.
float sequencerPadValue(const Control& e, int channel, int id) {
    if (id >= 64) return e.directBassBase[id - 64];
    float value = e.base[channel][id];
    if (e.routed[channel][id]) {
        for (const auto& lfo : e.lfo) {
            if (lfo.active()) value += lfoValue(lfo) * lfo.depth[channel][id];
        }
    }
    return bounded(value, 0.f, channel == 6 && id == 0 ? bassPitchMaximum : 1.f);
}

void refreshPadAxes(Control& e, const Control::LivePad& pad) {
    if (pad.channel < 0) return;
    for (int id : pad.ids) {
        if (id >= 64) sendDirectBass(e, id - 64, e.directBassBase[id - 64]);
        else {
            const auto* held = heldPadValue(e, pad.channel, id);
            sendParameter(e, pad.channel, id, held ? *held : sequencerPadValue(e, pad.channel, id));
        }
    }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_atrapos_dmach_playback_NativeSequencer_livePad(
    JNIEnv* env, jobject, jint slot, jint channel, jint x, jint y, jfloat vx, jfloat vy) {
    if (!lockPd || !unlockPd || slot < 0 || slot > 1 || channel < -1 || channel > 7) return nullptr;
    const int ix = livePadParameter(channel, x), iy = livePadParameter(channel, y);
    if (channel >= 0 && (ix < 0 || iy < 0 || !std::isfinite(vx) || !std::isfinite(vy))) return nullptr;
    float released[2];
    bool captured = false;
    lockPd();
    if (auto* e = activeControl) {
        auto& pad = e->livePads[slot];
        const auto previous = pad;
        if (channel == -1 && previous.channel >= 0) {
            for (int axis = 0; axis < 2; ++axis) {
                const int id = previous.ids[axis];
                released[axis] = sequencerPadValue(*e, previous.channel, id);
                if (previous.channel < 6 && id == 0)
                    released[axis] = bounded(released[axis] + e->activeDrumPitchOffsets[previous.channel]);
            }
            captured = true;
        }
        pad.channel = channel;
        if (channel >= 0 && !e->suspended && !e->exporting) {
            pad.ids[0] = ix; pad.ids[1] = iy;
            pad.values[0] = bounded(vx); pad.values[1] = bounded(vy);
            pad.order = ++e->padOrder;
        } else pad.channel = -1;
        if (previous.channel != pad.channel || previous.ids[0] != ix || previous.ids[1] != iy)
            refreshPadAxes(*e, previous);
        refreshPadAxes(*e, pad);
    }
    unlockPd();
    if (!captured) return nullptr;
    auto result = env->NewFloatArray(2);
    if (result) env->SetFloatArrayRegion(result, 0, 2, released);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_atrapos_dmach_playback_NativeSequencer_liveRatchet(
    JNIEnv*, jobject, jint channel, jint command, jint rate) {
    if (!lockPd || !unlockPd || channel < 0 || channel >= 8 || rate < 0 || rate >= 10) return;
    const auto gesture = static_cast<RatchetCommand>(command);
    // Only the preset-aware command 47 changes persistent RND arms.
    if (gesture == RatchetCommand::Reserved8 || gesture == RatchetCommand::Reserved9) return;
    std::list<RatchetHit> storage;
    if (gesture == RatchetCommand::VoiceTap) storage.emplace_back();
    lockPd();
    if (auto* e = activeControl) {
        auto& r = e->ratchets[channel];
        if (gesture == RatchetCommand::Rate) {
            updateRatchetBaseRate(*e, channel, rate);
        } else if (!e->playing || e->suspended || e->exporting || r.drumMuted) {
            clearRatchet(r);
            r.randomHeld = r.rootPressed = r.followingRoot = r.hasRoot = false;
        } else if (gesture == RatchetCommand::Clear) {
            const auto current = r.hit;
            const bool directHeld = r.directHeld;
            clearRatchet(r);
            if (directHeld) {
                r.directHeld = true;
                r.hit = current;
                if (r.rolling()) scheduleRatchet(r);
            }
            if (current.playedTick == e->nextTick) r.hit = current;
        } else if (gesture == RatchetCommand::DirectRandomHold || gesture == RatchetCommand::DirectRandomRelease) {
            r.randomHeld = gesture == RatchetCommand::DirectRandomHold;
            if (!r.randomEnabled()) r.rootPressed = r.followingRoot = r.hasRoot = false;
        } else if (gesture == RatchetCommand::RootPress) {
            r.rootPressed = r.randomArmed;
            r.followingRoot = false;
            if (r.rootPressed && r.hit.playedTick == e->nextTick) r.captureRoot(r.hit);
        } else if (gesture == RatchetCommand::RootFollow) {
            r.followingRoot = r.rootPressed && r.randomArmed;
        } else if (gesture == RatchetCommand::RootTap || gesture == RatchetCommand::RootRelease) {
            r.rootPressed = r.followingRoot = false;
        } else if (gesture == RatchetCommand::LatchHit) {
            if (r.lastProgrammed.sounding()) {
                r.hit = r.lastProgrammed;
                r.latched = true;
                unsetClock(r.clock);
                scheduleRatchet(r);
            }
        } else if (gesture == RatchetCommand::VoicePress) {
            // Keep the press-time source while the UI distinguishes a tap from a hold.
            r.voice = {r.lastSounding};
        } else {
            const bool wasActive = r.active();
            switch (gesture) {
                case RatchetCommand::DirectHold:
                    if (!r.holding() || !r.hit.sounding()) r.hit = r.lastSounding;
                    r.directHeld = true;
                    break;
                case RatchetCommand::DirectRelease: r.directHeld = false; break;
                case RatchetCommand::StepHold: r.stepHeld = true; break;
                case RatchetCommand::StepRelease: r.stepHeld = false; break;
                case RatchetCommand::VoiceTap:
                    if (r.voice.needsTap()) r.taps.push(r.voice.source, storage);
                    r.voice = {};
                    break;
                case RatchetCommand::VoiceHold:
                    if (!r.voice.held && r.voice.source.sounding()) {
                        if (!r.holding() || !r.hit.sounding()) r.hit = r.voice.source;
                        r.voice.held = true;
                    }
                    break;
                case RatchetCommand::VoiceRelease:
                    r.voice = {};
                    break;
                default: break;
            }
            if (wasActive && !r.holding() && r.hit.playedTick != e->nextTick) r.hit = {};
            if (wasActive || r.active()) {
                unsetClock(r.clock);
                if (r.rolling()) scheduleRatchet(r);
            }
        }
        r.taps.reclaim(storage);
    }
    unlockPd();
}

extern "C" JNIEXPORT void JNICALL
Java_atrapos_dmach_playback_NativeSequencer_liveDrumHit(
    JNIEnv*, jobject, jint channel, jint semitone) {
    if (!lockPd || !unlockPd || channel < 0 || channel >= 6 || semitone < -24 || semitone > 24) return;
    lockPd();
    if (auto* e = activeControl; e && !e->suspended && !e->exporting) {
        auditionPad(*e, channel, semitone);
    }
    unlockPd();
}

// Gesture commands are serialized with Pd. The audio clock collects crossed steps
// in a bit mask so delayed UI frames cannot skip lane positions.
extern "C" JNIEXPORT jlong JNICALL
Java_atrapos_dmach_playback_NativeSequencer_drumHit(
    JNIEnv*, jobject, jint channel, jint command, jint semitone) {
    if (!lockPd || !unlockPd || channel < 0 || channel >= 6 || semitone < -24 || semitone > 24) return 0;
    uint64_t filled = 0;
    lockPd();
    if (auto* e = activeControl) {
        if (command == 0 && !e->suspended && !e->exporting) {
            const int step = e->laneSteps[channel];
            if (e->playing && step >= 0 && step < e->steps && !e->occupied[channel][step]) {
                // A fill already heard on this step owns its pitch until collection.
                filled = (uint64_t{1} << step) & ~e->filledSteps[channel];
            }
            // Recording replaces both pitch fields, even if a removed hit left expression behind.
            if (filled) auditionDrum(*e, channel, semitone);
            else auditionPad(*e, channel, semitone);
        }
        if (command == 1 && e->playing && !e->suspended && !e->exporting && !e->ratchets[channel].drumMuted) {
            e->fillChannel = channel;
            e->fillSemitone = semitone;
        }
        if (command == 2 || command == 3) {
            if (command == 3 && e->fillChannel == channel) e->fillChannel = -1;
            filled = e->filledSteps[channel];
            e->filledSteps[channel] = 0;
        }
    }
    unlockPd();
    return static_cast<jlong>(filled);
}

namespace {
int captureLiveNotes(Control& e, int channel, int step, const jint* input, int count,
                     int owned, bool overdub, jint* recorded) {
    const bool bass = channel == 6;
    // Keep contact order for the saved chord, but let the audition allocator
    // decide membership, including LAST/LOW/HIGH, slides and stolen voices.
    int active[8], activeCount = 0;
    for (int i = 0; i < count; ++i) {
        if (!(owned & (1 << i))) continue;
        const int note = input[i];
        if (bass) {
            for (const auto& voice : e.bassVoices) {
                if (voice.on && voice.live && voice.note == note) {
                    active[activeCount++] = note;
                    break; // UNISON has multiple voices for one pitch.
                }
            }
        } else {
            for (const auto& voice : e.voices) {
                if (voice.on && voice.note == note) {
                    active[activeCount++] = note;
                    break;
                }
            }
        }
    }
    if (!activeCount) return 0;

    int* chord = bass ? e.bassChords[step] : e.stepChords[step];
    int& size = bass ? e.bassChordCounts[step] : e.stepChordCounts[step];
    int& pitch = e.stepNotes[channel - 6][step];
    const int limit = bass ? (e.bassAllocation == 2 ? e.bassPolyphony : 1) : e.polyphony;
    if (!overdub || !e.occupied[channel][step]) size = 0;
    else if (size == 0) {
        // Include the audible fallback pitch of an unpitched legacy step.
        const int fallback = bass ? static_cast<int>(24.f + e.base[6][0] * 48.f + .5f) : e.stepFallbackNote;
        chord[size++] = pitch >= 0 ? pitch : fallback;
    }
    // Playback capacity limits additions, never the stored overdub chord.
    for (int i = 0; i < activeCount && size < limit; ++i) {
        if (std::find(chord, chord + size, active[i]) == chord + size) chord[size++] = active[i];
    }
    pitch = chord[0];
    if (!e.occupied[channel][step] || e.velocities[channel][step] <= 0.f) e.velocities[channel][step] = .75f;
    e.occupied[channel][step] = true;
    recorded[0] = step;
    std::copy_n(chord, size, recorded + 1);
    if (!bass && e.open && e.gateStep == step) {
        // Keep the gate's original random draw. Fit the entire new voicing
        // inside the playable range without changing the recorded pitches.
        const auto bounds = std::minmax_element(chord, chord + size);
        const int shift = std::clamp(e.gateShift, synthLowestNote - *bounds.first,
            synthHighestNote - *bounds.second);
        e.sequencePitch = chord[0] + shift;
        e.sequenceChordCount = size;
        for (int i = 0; i < size; ++i) e.sequenceChord[i] = chord[i] + shift;
        reconcile(e, VoiceEvent::Hit);
        // ROLL starts from the replacement before RND. Latch keeps its programmed history.
        if (!e.muted && !e.suspended) {
            auto& source = e.ratchets[7].lastSounding;
            source = programmedHit(e, 7, step);
            source.velocity = e.sequenceVelocity;
        }
        updateClock(e);
    }
    return size + 1;
}
}

extern "C" JNIEXPORT jintArray JNICALL
Java_atrapos_dmach_playback_NativeSequencer_recordLiveNotes(
    JNIEnv* env, jobject, jint channel, jintArray sounding, jint owned, jboolean overdub) {
    const int count = env->GetArrayLength(sounding);
    if (!lockPd || !unlockPd || (channel != 6 && channel != 7) || count < 1 || count > 8)
        return env->NewIntArray(0);
    jint input[8], recorded[9];
    env->GetIntArrayRegion(sounding, 0, count, input);
    if (env->ExceptionCheck()) return nullptr;
    const bool bass = channel == 6;
    t_atom message[9];
    SETFLOAT(message, bass ? 28.f : 3.f);
    for (int i = 0; i < count; ++i) {
        if (input[i] < synthLowestNote || input[i] > synthHighestNote) return env->NewIntArray(0);
        SETFLOAT(message + i + 1, static_cast<float>(input[i]));
    }

    // One scheduler lock covers the attack, voice stealing and lane position.
    // JNI arrays are read and allocated outside this section.
    int recordedCount = 0;
    lockPd();
    if (activeControl && !activeControl->exporting) {
        auto& e = *activeControl;
        dispatchControlMessage(e, count + 1, message);
        const int step = e.laneSteps[channel];
        if (e.playing && !e.suspended && step >= 0 && step < e.steps && !(bass ? e.bassMuted : e.muted)) {
            recordedCount = captureLiveNotes(e, channel, step, input, count, owned, overdub, recorded);
        }
    }
    unlockPd();
    jintArray result = env->NewIntArray(recordedCount);
    if (result) env->SetIntArrayRegion(result, 0, recordedCount, recorded);
    return result;
}

