#pragma once

#include <stdint.h>

// Fixed labels shared by the Debug Pd graph builder and the offline dump.
static const char *const dmachLabels[] = {
    "routing", "other", "expr~", "fexpr~", "*~", "+~", "-~", "/~", "line~", "vline~",
    "vcf~", "hip~", "lop~", "bp~", "rpole~", "cpole~", "rzero~", "czero~", "biquad~",
    "tanh~", "osc~", "phasor~", "tabosc4~", "tabread4~", "sig~", "clip~", "noise~",
    "throw~", "catch~", "send~", "receive~", "limiter~", "z~", "dmach_osc~",
    "dmach_fx~", "dmach_modal~", "dmach_sat~", "block~", "pow~", "cos~", "sqrt~",
    "bob~", "unmappedOffset"
};
enum { dmachKinds = sizeof(dmachLabels) / sizeof(*dmachLabels), dmachUnmapped = dmachKinds - 1 };
typedef struct {
    int64_t ns[dmachKinds];
    uint32_t calls[dmachKinds];
    int tick, selectedBlock;
} DmachTick;

typedef struct {
    int64_t graphNs;
    DmachTick *sample;
} DmachRender;

#ifdef DMACH_UGEN_PROFILE
#include <string.h>
#include <time.h>

// Access is serialized by Pd's lock. Tag chain entries at graph construction,
// including nested canvases. No string operations or allocation during DSP.
static unsigned char dmachTags[262144], dmachOwner;
static DmachRender *dmachRender;
void dmachSetRender(DmachRender *render) { dmachRender = render; }
static unsigned char dmachKind(const char *name)
{
    for (int i = 2; i < dmachUnmapped; ++i)
        if (!strcmp(name, dmachLabels[i])) return i;
    return 1;
}
static int64_t dmachNow(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000000000 + t.tv_nsec;
}
static void dmachSampleTick(t_int *chain, int length, DmachTick *sample)
{
    for (t_int *ip = chain; ip; )
    {
        size_t index = ip - chain;
        unsigned kind = index >= sizeof(dmachTags) ? dmachUnmapped :
            index + 1 == (size_t)length ? 0 : dmachTags[index];
        int64_t start = dmachNow();
        ip = (*(t_perfroutine)(*ip))(ip);
        sample->ns[kind] += dmachNow() - start;
        ++sample->calls[kind];
    }
}
#endif
