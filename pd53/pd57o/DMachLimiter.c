/*
 * DMach stereo limiter for the fixed "limiter~ 50 1" / "z~ 64" master patch.
 * Derived from zexy limiter~.c, (c) 1999-2011 IOhannes m zmölnig,
 * forum::für::umläute, institute of electronic music and acoustics (iem).
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
#include "m_pd.h"
#include <float.h>
#include <math.h>
#include <string.h>

// Recovery time for a gain increase of 6.02 dB after the hold.
#ifndef DMACH_LIMITER_DOUBLING_MS
#define DMACH_LIMITER_DOUBLING_MS 139
#endif

#ifdef DMACH_LIMITER_4X
// Window k-15 through k+16, leaving 48 frames until k reaches the output.
enum { HISTORY = 128, TAPS = 32, LEAD = 64 - 16, PHASES = 4, FLUSH = TAPS };

static float polyphase[PHASES - 1][TAPS];
#ifdef DMACH_LIMITER_COS36
enum { ATTACK = 36 };
static float residual[ATTACK];
#endif

static void init_coefficients(void)
{
    const double pi = 3.14159265358979323846;
#ifdef DMACH_LIMITER_COS36
    // Interior cosine points. The residual is zero at offset 36.
    for (int i = 0; i < ATTACK; ++i)
        residual[i] = 0.5 + 0.5 * cos(pi * (i + 1) / (ATTACK + 1));
#endif
    for (int p = 1; p < PHASES; ++p) {
        float *weights = polyphase[p - 1];
        double sum = 0;
        // Blackman-windowed sinc normalized for unity DC response.
        for (int j = 0; j < TAPS; ++j) {
            double x = pi * (j - 15 - (double)p / PHASES);
            double window = 0.42 + 0.5 * cos(x / 16) + 0.08 * cos(x / 8);
            double h = sin(x) / x * window;
            weights[j] = h;
            sum += h;
        }
        for (int j = 0; j < TAPS; ++j)
            weights[j] /= sum;
    }
}

static inline t_sample detect_peak(t_sample *window, t_sample input)
{
    window[TAPS - 1] = input;
    float peak = fabsf(window[15]);
    // Four partial sums per phase let Clang vectorize without fast math.
    float s[PHASES - 1][4] = {0};
    for (int j = 0; j < TAPS; j += 4)
        for (int p = 0; p < PHASES - 1; ++p)
            for (int k = 0; k < 4; ++k)
                s[p][k] += polyphase[p][j + k] * window[j + k];

    for (int p = 0; p < PHASES - 1; ++p) {
        float estimate = fabsf((s[p][0] + s[p][1]) + (s[p][2] + s[p][3]));
        if (estimate > peak)
            peak = estimate;
    }
    return peak;
}
#else
// The comparison detector also reads the old write slot after 128 frames.
enum { HISTORY = 128, TAPS = 9, LEAD = 64 - 4, FLUSH = HISTORY + 1 };

static t_sample coefficients[TAPS];

static void init_coefficients(void)
{
    const long double pi = 3.1415926535897932384626433832795029L;
    for (int j = 0; j < TAPS; ++j) {
        long double t = (3. * j - 11.) / 3.;
        coefficients[j] = cos(t * pi / 10.) * sin(pi * t) / (pi * t);
    }
}

static inline t_sample detect_peak(t_sample *window, t_sample input)
{
    // Preserve zexy's n-128 write slot and n-4 center for this comparison.
    t_sample a = 0, b = 0;
    for (int j = 0; j < TAPS; ++j) {
        a += coefficients[j] * window[j];
        b += coefficients[j] * window[TAPS - 1 - j];
    }
    t_sample peak = fabsf(window[4]);
    window[TAPS - 1] = input;
    if (fabsf(a) > peak)
        peak = fabsf(a);
    if (fabsf(b) > peak)
        peak = fabsf(b);
    return peak;
}
#endif

typedef struct {
    t_sample history[2][HISTORY + TAPS - 1];
    t_sample ceiling[LEAD];
#ifdef DMACH_LIMITER_COS36
    t_sample deferred[LEAD];
#endif
    int write, pending;
    int hold, remaining, faultFrames;
    t_float rate, recovery, gain;
} DMachLimiter;

static void init_limiter(DMachLimiter *s)
{
    memset(s, 0, sizeof(*s));
    s->gain = 1;
    for (int i = 0; i < LEAD; ++i)
        s->ceiling[i] = 1;
}

static void configure_limiter(DMachLimiter *s, t_float rate)
{
    if (s->rate == rate)
        return;
    if (s->rate > 0)
        s->remaining = (int)ceil(s->remaining * (double)rate / s->rate);
    s->rate = rate;
    s->hold = (int)ceil(0.030 * rate);
    s->recovery = exp(0.69314718056 * 1000 / ((double)DMACH_LIMITER_DOUBLING_MS * rate));
}

static inline t_sample linked_gain(DMachLimiter *s, t_sample peak)
{
    // An infinite peak or a reciprocal flushed to zero would latch the
    // multiplicative release at silence. Never feed either into the envelope.
    enum { FADE = 256 };
    if (!(peak <= 1.f / FLT_MIN && s->gain >= FLT_MIN && s->gain <= 1)) {
        s->faultFrames = FLUSH + LEAD + FADE;
        s->gain = 1;
        s->remaining = 0;
    }
    // Let the bad sample leave the interpolation window. Then run one full
    // lookahead cycle muted so both rings contain only fresh decisions.
    if (s->faultFrames > LEAD + FADE) {
        --s->faultFrames;
        return 0;
    }

    // Keep the 30122 detector envelope independent of the output constraint.
    t_sample safe = s->gain;
    if (peak * s->gain > 1) {
        s->gain = 1 / peak;
#ifdef DMACH_LIMITER_COS36
        // Sum the unapplied portions of overlapping drops. Each expires
        // 12 frames before its peak arrives, independent of later attacks.
        t_sample drop = safe - s->gain;
        for (int i = 0; i < ATTACK; ++i) {
            int slot = s->pending + i;
            if (slot >= LEAD)
                slot -= LEAD;
            s->deferred[slot] += drop * residual[i];
        }
#endif
        safe = s->gain;
        s->remaining = s->hold;
    } else if (s->remaining > 0) {
        --s->remaining;
    } else if (s->gain < 1) {
        s->gain *= s->recovery;
        if (s->gain > 1)
            s->gain = 1;
    }

    // A peak may pass the check on the very frame recovery starts. Store
    // the gain before recovery, including any attack, until its audio arrives.
    t_sample due = s->ceiling[s->pending];
    s->ceiling[s->pending] = safe;
    t_sample output = s->gain;
#ifdef DMACH_LIMITER_COS36
    output += s->deferred[s->pending];
    s->deferred[s->pending] = 0;
#endif
    if (++s->pending == LEAD)
        s->pending = 0;
    t_sample limited = due < output ? due : output;
    if (s->faultFrames) {
        int elapsed = FADE - --s->faultFrames;
        return elapsed <= 0 ? 0 : limited * (elapsed * (1.f / FADE));
    }
    return limited;
}

// Keep the detector loop separate from the serial gain recurrence.
static __attribute__((noinline)) void detect_peaks(
    DMachLimiter *s, const t_sample *left, const t_sample *right,
    t_sample *peaks, int frames)
{
#ifdef DMACH_LIMITER_4X
    // At write == HISTORY the retained window is still contiguous before wrap.
    // Check both inputs and histories before changing a possibly aliased output.
    static const t_sample silence[64] = {0};
    const size_t tail = (TAPS - 1) * sizeof(t_sample);
    if (frames == 64 && !memcmp(left, silence, sizeof(silence)) &&
        !memcmp(right, silence, sizeof(silence)) &&
        !memcmp(s->history[0] + s->write, silence, tail) &&
        !memcmp(s->history[1] + s->write, silence, tail)) {
        int end = s->write + frames;
        int stop = end > HISTORY ? HISTORY : end;
        for (int c = 0; c < 2; ++c) {
            memset(s->history[c] + s->write + TAPS - 1, 0, (stop - s->write) * sizeof(t_sample));
            if (end > HISTORY)
                memset(s->history[c], 0, tail + (end - HISTORY) * sizeof(t_sample));
        }
        s->write = end > HISTORY ? end - HISTORY : end;
        memset(peaks, 0, sizeof(silence));
        return;
    }
#endif
    for (int i = 0; i < frames; ++i) {
        if (s->write == HISTORY) {
            for (int c = 0; c < 2; ++c)
                memcpy(s->history[c], s->history[c] + HISTORY,
                       (TAPS - 1) * sizeof(t_sample));
            s->write = 0;
        }
        t_sample l = detect_peak(s->history[0] + s->write, left[i]);
        t_sample r = detect_peak(s->history[1] + s->write, right[i]);
        ++s->write;
        // A NaN on either channel must reach the shared fault guard.
        peaks[i] = l > r || isnan(l) ? l : r;
    }
}

static int unity_block(const DMachLimiter *s, const t_sample *peaks, int frames)
{
    // Gain can reach unity while a previous ceiling is still in flight.
    int settled = 1;
    for (int i = 0; i < LEAD; ++i) {
        settled &= s->ceiling[i] == 1;
#ifdef DMACH_LIMITER_COS36
        settled &= s->deferred[i] == 0;
#endif
    }
    for (int i = 0; i < frames; ++i)
        settled &= peaks[i] <= 1;
    return settled;
}

static __attribute__((noinline)) void apply_gain(DMachLimiter *s, t_sample *gain, int frames)
{
    for (int i = 0; i < frames; ++i)
        gain[i] = linked_gain(s, gain[i]);
}

static void process_limiter(DMachLimiter *s, const t_sample *left,
                            const t_sample *right, t_sample *gain, int frames)
{
    // Reuse the output vector. Both inputs are read before each peak is stored.
    detect_peaks(s, left, right, gain, frames);
    if (s->gain == 1 && !s->remaining && !s->faultFrames && unity_block(s, gain, frames)) {
        s->pending = (s->pending + frames) % LEAD;
        for (int i = 0; i < frames; ++i)
            gain[i] = 1;
        return;
    }
    apply_gain(s, gain, frames);
}

typedef struct {
    t_object object;
    t_float signal;
    DMachLimiter state;
} DMachLimiterObject;

static t_class *dmach_limiter_class;

static void *new_limiter(t_symbol *name, int argc, t_atom *argv)
{
    (void)name;
    if (argc != 2 || atom_getfloat(argv) != 50 || atom_getfloat(argv + 1) != 1) {
        pd_error(NULL, "DMach requires limiter~ 50 1");
        return NULL;
    }
    DMachLimiterObject *x = (DMachLimiterObject *)pd_new(dmach_limiter_class);
    init_limiter(&x->state);
    signalinlet_new(&x->object, 0);
    outlet_new(&x->object, gensym("signal"));
    return x;
}

static t_int *perform_limiter(t_int *w)
{
    process_limiter((DMachLimiter *)w[1], (t_sample *)w[2], (t_sample *)w[3],
                    (t_sample *)w[4], (int)w[5]);
    return w + 6;
}

static void setup_dsp(DMachLimiterObject *x, t_signal **sp)
{
    configure_limiter(&x->state, sp[0]->s_sr);
    dsp_add(perform_limiter, 5, &x->state, sp[0]->s_vec, sp[1]->s_vec,
            sp[2]->s_vec, (t_int)sp[0]->s_n);
}

void limiter_tilde_setup(void)
{
    init_coefficients();
    dmach_limiter_class = class_new(gensym("limiter~"), (t_newmethod)new_limiter,
                                   NULL, sizeof(DMachLimiterObject), CLASS_DEFAULT,
                                   A_GIMME, A_NULL);
    CLASS_MAINSIGNALIN(dmach_limiter_class, DMachLimiterObject, signal);
    class_addmethod(dmach_limiter_class, (t_method)setup_dsp, gensym("dsp"), A_CANT, A_NULL);
}
