#include <jni.h>
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstddef>
#include <dlfcn.h>
#include <memory>
#include "vendor/pd/m_pd.h"
#include "vendor/airwindows/TapeDelay2.h"
#include "PlateauReverb.h"
#include "MasterSaturation.h"
#include "ModalResonator.h"
#include "benchmark.h"

namespace {
// Resolve the same libpd instance used by Kortholt; never start a second engine.
decltype(&gensym) symbol = nullptr;
decltype(&pd_new) newObject = nullptr;
decltype(&class_new) newClass = nullptr;
decltype(&class_addmethod) addMethod = nullptr;
decltype(&class_addlist) addList = nullptr;
decltype(&class_addbang) addBang = nullptr;
decltype(&class_domainsignalin) mainSignal = nullptr;
decltype(&signalinlet_new) signalInlet = nullptr;
decltype(&outlet_new) newOutlet = nullptr;
decltype(&dsp_addv) addDsp = nullptr;
t_class* effectsClass = nullptr;
t_class* saturationClass = nullptr;
t_class* modalClass = nullptr;

bool hasSignal(const float* left, const float* right, int count, float threshold) {
    for (int i = 0; i < count; ++i) {
        if (std::abs(left[i]) > threshold || std::abs(right[i]) > threshold) return true;
    }
    return false;
}

struct TailActivity {
    bool awake = false;
    int quietSamples = 0;
    bool bypassed = false;
    bool clearPending = false;
    float bypassGain = 1.f;

    void setBypassed(bool value) {
        bypassed = value;
        // A restore can arrive before even one DSP block. Finish fading
        // the old tail to zero before letting the return fade back in.
        if (value && bypassGain > 0.f) clearPending = true;
    }

    bool settled() const {
        return !clearPending && bypassGain == (bypassed ? 0.f : 1.f);
    }

    bool fullyBypassed() const { return bypassed && bypassGain == 0.f; }

    bool needsProcessing(const float* left, const float* right, int count) {
        if (fullyBypassed()) return false;
        if (awake) return true;
        if (hasSignal(left, right, count, 1.e-12f)) {
            awake = true;
            quietSamples = 0;
        }
        return awake;
    }

    void observe(float* const* input, const float* left, const float* right, int count, float rate) {
        // Raw wet output, independent of return gain. Four seconds exceeds the
        // supported delay/predelay gaps, so silence between echoes is not a tail end.
        if (hasSignal(left, right, count, 1.e-6f)) quietSamples = 0;
        else {
            // Both processors leave the input intact and write to scratch.
            // A new dry strike resets the counter before counting this quiet block.
            if (quietSamples && hasSignal(input[0], input[1], count, 1.e-12f)) quietSamples = 0;
            quietSamples += count;
        }
        // The pending clear will put this tail to sleep and reset it once.
        if (!clearPending && quietSamples >= rate * 4.f) awake = false;
    }

    template<typename Clear>
    void applyBypass(float* left, float* right, int count, float rate, Clear clear) {
        if (settled()) return;
        const float increment = 1.f / std::max(1.f, rate * .008f);
        for (int i = 0; i < count; ++i) {
            bypassGain = clearPending ? std::max(0.f, bypassGain - increment) : std::min(1.f, bypassGain + increment);
            left[i] *= bypassGain;
            right[i] *= bypassGain;
        }
        if (clearPending && bypassGain == 0.f) {
            clear();
            clearActivity();
        }
    }

    void clearActivity() {
        awake = false;
        quietSamples = 0;
        bypassGain = bypassed || clearPending ? 0.f : 1.f;
        clearPending = false;
    }
};

struct Engine {
    TapeDelay2 delay;
    PlateauReverb reverb;
    float applied[19]{};
    bool configured = false;
    float parameters[19]{
        500.f, .45f, .5f, 0.f, 0.f, .5f,
        .5f, .5f, .8f, .45f, .1f, .5f, .1f, .5f,
        .5f, .5f, 0.f, 0.f, 1.f};
    float delayGain = 0.f, reverbGain = 0.f;
    float rate = 0.f;
    TailActivity delayActivity, reverbActivity;

    void advanceReturnGains() {
        delayGain += (parameters[5] - delayGain) * .002f;
        reverbGain += (parameters[13] - reverbGain) * .002f;
    }

    void configure(float sampleRate) {
        if (rate != sampleRate) {
            delayActivity.quietSamples = reverbActivity.quietSamples = 0;
            rate = sampleRate;
            delay.sampleRate = rate;
            reverb.setSampleRate(rate);
            configured = false;
        }
        const auto changed = [&](int first, int count) {
            return !configured || !std::equal(parameters + first, parameters + first + count, applied + first);
        };
        // Keep receiving targets and smoothing both returns. Only defer processor
        // settings after its bypass fade completes, never during a quiet tail.
        if (!configured || !delayActivity.fullyBypassed()) {
            if (changed(0, 1)) {
                const int cycle = std::clamp(static_cast<int>(rate / 44100.f), 1, 4);
                const double processingRate = rate / cycle;
                const double speed = std::clamp(88200. / (parameters[0] * .001 * processingRate), 1., 26.);
                delay.A = std::pow((speed - 1.) / 25., .25);
                applied[0] = parameters[0];
            }
            // Bound regeneration below unity; the original full range includes 1.
            delay.B = std::min(parameters[1], .97f);
            delay.C = parameters[2]; delay.D = parameters[3]; delay.E = parameters[4];
        }
        if (!configured || !reverbActivity.fullyBypassed()) {
            if (changed(6, 7)) {
                reverb.setParameters(parameters + 6);
                std::copy_n(parameters + 6, 7, applied + 6);
            }
            if (changed(14, 5)) {
                reverb.setAdditionalParameters(parameters + 14);
                std::copy_n(parameters + 14, 5, applied + 14);
            }
        }
        configured = true;
    }
};

struct EffectsObject {
    t_object object;
    t_float signal;
    Engine* engine;
};

void parameters(EffectsObject* x, t_symbol*, int count, t_atom* atoms) {
    if (count != 19) return;
    for (int i = 0; i < count; ++i) {
        if (atoms[i].a_type != A_FLOAT || !std::isfinite(atoms[i].a_w.w_float)) return;
    }
    for (int i = 0; i < count; ++i) {
        const float value = atoms[i].a_w.w_float;
        x->engine->parameters[i] = i == 0 ? std::clamp(value, 1.f, 2000.f) : std::clamp(value, 0.f, 1.f);
    }
    if (x->engine->rate > 0.f) x->engine->configure(x->engine->rate);
}

// Pd serializes this message with DSP. Reset existing storage without allocation.
void cut(EffectsObject* x) {
    x->engine->delay.clear();
    x->engine->reverb.reset();
    x->engine->delayActivity.clearActivity();
    x->engine->reverbActivity.clearActivity();
}

void settleForExport(EffectsObject* x) {
    auto& e = *x->engine;
    e.delayGain = e.parameters[5];
    e.delay.resetExportSeeds();
    e.reverbGain = e.parameters[13];
    e.reverb.resetModulationPhase();
}

void bypass(EffectsObject* x, t_floatarg value) {
    if (!std::isfinite(value) || value < 0.f || value > 7.f) return;
    const int mask = static_cast<int>(value);
    auto& e = *x->engine;
    const bool restoring = (e.delayActivity.fullyBypassed() && !(mask & 1)) ||
                           (e.reverbActivity.fullyBypassed() && !(mask & 2));
    e.delayActivity.setBypassed((mask & 1) != 0);
    e.reverbActivity.setBypassed((mask & 2) != 0);
    // Apply the latest targets before the next audio block, even if the LFO is holding.
    if (restoring && e.rate > 0.f) e.configure(e.rate);
}

t_int* perform(t_int* w) {
    DMACH_TIME_STAGE(Returns);
    auto* e = reinterpret_cast<EffectsObject*>(w[1])->engine;
    auto* dl = reinterpret_cast<float*>(w[2]);
    auto* dr = reinterpret_cast<float*>(w[3]);
    auto* rl = reinterpret_cast<float*>(w[4]);
    auto* rr = reinterpret_cast<float*>(w[5]);
    auto* ol = reinterpret_cast<float*>(w[6]);
    auto* oright = reinterpret_cast<float*>(w[7]);
    const int length = static_cast<int>(w[8]);
    // Fixed scratch space: no allocation, JNI, I/O or locks in the callback.
    for (int offset = 0; offset < length; offset += 64) {
        const int n = std::min(64, length - offset);
        float* dIn[]{dl + offset, dr + offset};
        float* rIn[]{rl + offset, rr + offset};
        const bool runDelay = e->delayActivity.needsProcessing(dIn[0], dIn[1], n);
        const bool runReverb = e->reverbActivity.needsProcessing(rIn[0], rIn[1], n);
        if (!runDelay && !runReverb && e->delayActivity.settled() && e->reverbActivity.settled()) {
            std::fill_n(ol + offset, n, 0.f);
            std::fill_n(oright + offset, n, 0.f);
            for (int i = 0; i < n; ++i) {
                const float delay = e->delayGain, reverb = e->reverbGain;
                e->advanceReturnGains();
                if (delay == e->delayGain && reverb == e->reverbGain) break;
            }
            continue;
        }
        float dOutL[64], dOutR[64], rOutL[64], rOutR[64];
        float* dOut[]{dOutL, dOutR};
        float* rOut[]{rOutL, rOutR};
        if (runDelay) {
            DMACH_TIME_STAGE(Delay);
            e->delay.processReplacing(dIn, dOut, n);
            e->delayActivity.observe(dIn, dOutL, dOutR, n, e->rate);
            if (!e->delayActivity.awake) e->delay.snapFiltersOnWake();
        } else {
            std::fill_n(dOutL, n, 0.f);
            std::fill_n(dOutR, n, 0.f);
        }
        if (runReverb) {
            DMACH_TIME_STAGE(Reverb);
            e->reverb.process(rIn, rOut, n);
            e->reverbActivity.observe(rIn, rOutL, rOutR, n, e->rate);
            // Once the quiet tail sleeps, discard stale history and snap on wake.
            if (!e->reverbActivity.awake) e->reverb.reset();
        } else {
            std::fill_n(rOutL, n, 0.f);
            std::fill_n(rOutR, n, 0.f);
        }
        e->delayActivity.applyBypass(dOutL, dOutR, n, e->rate, [&] { e->delay.clear(); });
        e->reverbActivity.applyBypass(rOutL, rOutR, n, e->rate, [&] { e->reverb.reset(); });
        for (int i = 0; i < n; ++i) {
            e->advanceReturnGains();
            const float left = dOutL[i] * e->delayGain + rOutL[i] * e->reverbGain;
            const float right = dOutR[i] * e->delayGain + rOutR[i] * e->reverbGain;
            ol[offset + i] = std::isfinite(left) ? left : 0.f;
            oright[offset + i] = std::isfinite(right) ? right : 0.f;
        }
    }
    return w + 9;
}

void dsp(EffectsObject* x, t_signal** sp) {
    x->engine->configure(sp[0]->s_sr);
    t_int args[]{reinterpret_cast<t_int>(x), reinterpret_cast<t_int>(sp[0]->s_vec),
        reinterpret_cast<t_int>(sp[1]->s_vec), reinterpret_cast<t_int>(sp[2]->s_vec),
        reinterpret_cast<t_int>(sp[3]->s_vec), reinterpret_cast<t_int>(sp[4]->s_vec),
        reinterpret_cast<t_int>(sp[5]->s_vec), sp[0]->s_n};
    addDsp(perform, 8, args);
}

void destroy(EffectsObject* x) { delete x->engine; }
void* create() {
    auto* x = reinterpret_cast<EffectsObject*>(newObject(effectsClass));
    x->engine = new Engine();
    for (int i = 0; i < 3; ++i) signalInlet(&x->object, 0.f);
    newOutlet(&x->object, symbol("signal"));
    newOutlet(&x->object, symbol("signal"));
    return x;
}

struct ModalObject {
    t_object object;
    t_float signal;
    ModalResonator* processor;
};

void* createModal() {
    auto* x = reinterpret_cast<ModalObject*>(newObject(modalClass));
    x->processor = new ModalResonator();
    signalInlet(&x->object, 0.f);
    newOutlet(&x->object, symbol("signal"));
    newOutlet(&x->object, symbol("signal"));
    return x;
}

void destroyModal(ModalObject* x) { delete x->processor; }
// One shared MODAL return. Export reads the final block before clearing the graph.
std::atomic<bool> echoPending{false};
void clearModal(ModalObject* x) {
    x->processor->clear();
    echoPending.store(false, std::memory_order_relaxed);
}
void tempoModal(ModalObject* x, t_floatarg tempo) {
    if (std::isfinite(tempo)) x->processor->setTempo(tempo);
}
void bypassModal(ModalObject* x, t_floatarg value) {
    if (!std::isfinite(value) || value < 0.f || value > 7.f) return;
    x->processor->setBypass((static_cast<int>(value) & 4) != 0);
}

void modalParameters(ModalObject* x, t_symbol*, int count, t_atom* atoms) {
    if (count != 5) return;
    for (int i = 0; i < count; ++i) {
        if (atoms[i].a_type != A_FLOAT || !std::isfinite(atoms[i].a_w.w_float)) return;
    }
    x->processor->setParameters(atoms[0].a_w.w_float >= .5f,
        static_cast<int>(std::round(std::clamp(atoms[1].a_w.w_float, 0.f, 255.f))),
        atoms[2].a_w.w_float / 255.f, atoms[3].a_w.w_float, atoms[4].a_w.w_float);
}

t_int* performModal(t_int* w) {
    DMACH_TIME_STAGE(Modal);
    auto* processor = reinterpret_cast<ModalResonator*>(w[1]);
    processor->process(reinterpret_cast<const float*>(w[2]), reinterpret_cast<const float*>(w[3]),
        reinterpret_cast<float*>(w[4]), reinterpret_cast<float*>(w[5]), static_cast<int>(w[6]));
    echoPending.store(processor->echoPending(), std::memory_order_relaxed);
    return w + 7;
}

void modalDsp(ModalObject* x, t_signal** sp) {
    x->processor->prepare(sp[0]->s_sr);
    t_int args[]{reinterpret_cast<t_int>(x->processor), reinterpret_cast<t_int>(sp[0]->s_vec),
        reinterpret_cast<t_int>(sp[1]->s_vec), reinterpret_cast<t_int>(sp[2]->s_vec),
        reinterpret_cast<t_int>(sp[3]->s_vec), sp[0]->s_n};
    addDsp(performModal, 6, args);
}

// Separate master insert so the return-cut envelope still affects only FX tails.
struct SaturationObject {
    t_object object;
    t_float signal;
    MasterSaturation* processor;
};

void* createSaturation() {
    auto* x = reinterpret_cast<SaturationObject*>(newObject(saturationClass));
    x->processor = new MasterSaturation();
    signalInlet(&x->object, 0.f);
    signalInlet(&x->object, 1.f); // Trim input defaults to unity on the parallel return.
    newOutlet(&x->object, symbol("signal"));
    newOutlet(&x->object, symbol("signal"));
    newOutlet(&x->object, symbol("signal"));
    return x;
}

void destroySaturation(SaturationObject* x) { delete x->processor; }
void clearSaturation(SaturationObject* x) { x->processor->clear(); }

void saturationParameters(SaturationObject* x, t_symbol*, int count, t_atom* atoms) {
    // The parallel send still supplies the original three controls.
    if (count != 3 && count != 4) return;
    for (int i = 0; i < count; ++i) {
        if (atoms[i].a_type != A_FLOAT || !std::isfinite(atoms[i].a_w.w_float)) return;
    }
    x->processor->setParameters(std::clamp(atoms[0].a_w.w_float, 0.f, 1.f),
        std::clamp(atoms[1].a_w.w_float, 0.f, 1.f), atoms[2].a_w.w_float >= .5f,
        count == 4 ? std::clamp(atoms[3].a_w.w_float, -24.f, 0.f) : 0.f);
}

t_int* performSaturation(t_int* w) {
    DMACH_TIME_STAGE(Saturation);
    auto* processor = reinterpret_cast<MasterSaturation*>(w[1]);
    processor->process(reinterpret_cast<const float*>(w[2]), reinterpret_cast<const float*>(w[3]),
        reinterpret_cast<const float*>(w[4]), reinterpret_cast<float*>(w[5]),
        reinterpret_cast<float*>(w[6]), reinterpret_cast<float*>(w[7]), static_cast<int>(w[8]));
    return w + 9;
}

void saturationDsp(SaturationObject* x, t_signal** sp) {
    x->processor->prepare(sp[0]->s_sr);
    t_int args[]{reinterpret_cast<t_int>(x->processor), reinterpret_cast<t_int>(sp[0]->s_vec),
        reinterpret_cast<t_int>(sp[1]->s_vec), reinterpret_cast<t_int>(sp[2]->s_vec),
        reinterpret_cast<t_int>(sp[3]->s_vec), reinterpret_cast<t_int>(sp[4]->s_vec),
        reinterpret_cast<t_int>(sp[5]->s_vec), sp[0]->s_n};
    addDsp(performSaturation, 8, args);
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_atrapos_dmach_playback_NativeSequencer_modalEchoPending(JNIEnv*, jobject) {
    return echoPending.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_atrapos_dmach_playback_NativeSequencer_registerEffects(JNIEnv*, jobject) {
    if (effectsClass != nullptr) return JNI_TRUE;
    void* library = dlopen("libpd.so", RTLD_NOW | RTLD_LOCAL);
    if (library == nullptr) return JNI_FALSE;
#define RESOLVE(field, name) field = reinterpret_cast<decltype(field)>(dlsym(library, name)); if (!field) return JNI_FALSE
    RESOLVE(symbol, "gensym");
    RESOLVE(newObject, "pd_new");
    RESOLVE(newClass, "class_new");
    RESOLVE(addMethod, "class_addmethod");
    RESOLVE(addList, "class_addlist");
    RESOLVE(addBang, "class_addbang");
    RESOLVE(mainSignal, "class_domainsignalin");
    RESOLVE(signalInlet, "signalinlet_new");
    RESOLVE(newOutlet, "outlet_new");
    RESOLVE(addDsp, "dsp_addv");
    auto lock = reinterpret_cast<void (*)()>(dlsym(library, "sys_lock"));
    auto unlock = reinterpret_cast<void (*)()>(dlsym(library, "sys_unlock"));
    if (!lock || !unlock) return JNI_FALSE;
    lock();
    effectsClass = newClass(symbol("dmach_fx~"), reinterpret_cast<t_newmethod>(create),
        reinterpret_cast<t_method>(destroy), sizeof(EffectsObject), CLASS_DEFAULT, A_NULL);
    mainSignal(effectsClass, offsetof(EffectsObject, signal));
    addMethod(effectsClass, reinterpret_cast<t_method>(dsp), symbol("dsp"), A_CANT, A_NULL);
    addList(effectsClass, reinterpret_cast<t_method>(parameters));
    addMethod(effectsClass, reinterpret_cast<t_method>(bypass), symbol("bypass"), A_FLOAT, A_NULL);
    addMethod(effectsClass, reinterpret_cast<t_method>(settleForExport), symbol("settle"), A_NULL);
    addBang(effectsClass, reinterpret_cast<t_method>(cut));
    saturationClass = newClass(symbol("dmach_sat~"), reinterpret_cast<t_newmethod>(createSaturation),
        reinterpret_cast<t_method>(destroySaturation), sizeof(SaturationObject), CLASS_DEFAULT, A_NULL);
    mainSignal(saturationClass, offsetof(SaturationObject, signal));
    addMethod(saturationClass, reinterpret_cast<t_method>(saturationDsp), symbol("dsp"), A_CANT, A_NULL);
    addList(saturationClass, reinterpret_cast<t_method>(saturationParameters));
    addBang(saturationClass, reinterpret_cast<t_method>(clearSaturation));
    modalClass = newClass(symbol("dmach_modal~"), reinterpret_cast<t_newmethod>(createModal),
        reinterpret_cast<t_method>(destroyModal), sizeof(ModalObject), CLASS_DEFAULT, A_NULL);
    mainSignal(modalClass, offsetof(ModalObject, signal));
    addMethod(modalClass, reinterpret_cast<t_method>(modalDsp), symbol("dsp"), A_CANT, A_NULL);
    addList(modalClass, reinterpret_cast<t_method>(modalParameters));
    addMethod(modalClass, reinterpret_cast<t_method>(tempoModal), symbol("tempo"), A_FLOAT, A_NULL);
    addMethod(modalClass, reinterpret_cast<t_method>(bypassModal), symbol("bypass"), A_FLOAT, A_NULL);
    addBang(modalClass, reinterpret_cast<t_method>(clearModal));
    unlock();
    return JNI_TRUE;
}
