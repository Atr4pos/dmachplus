"""Prepare the isolated pd57o build from local, pinned source archives."""
from contextlib import ExitStack
from hashlib import sha256
from shutil import copyfileobj
from io import BytesIO
from pathlib import Path
import sys
from zipfile import ZipFile

PROJECT = Path(__file__).resolve().parents[1]
PINS = {
    "cyclone": "7101dc5701b5dbe0f8f21bc67fc277bc0f91f294c255f870d7a661dbaab77a5d",
    "kortholt": "d4772120dc3534df2dc0495ff9412289f7cb82efa3da89b42bd775b6db14000d",
    "libpd": "5e6af597ee5989abae486b1e1befb30bc979c3f32a780e59abe4094f43925602",
    "oboe": "97d678079c7211358eea8244f497d49e0fd0af4da7af0f3cd07795a1817d6f1e",
    "pd57": "c656aeec3abf4b7fe16c320b8585d5d5ea9521f3191a0ad0d47617be57829af3",
    "zexy": "473601d90eb86674f345970692b55589b0782867dda7c22346e8d66bb50c6a26",
}


def prepare(archives, output):
    with ExitStack() as stack:
        prepare_inputs(archives, output, stack)


def matches(path, source):
    if not path.exists():
        return False
    with path.open("rb") as current:
        while chunk := source.read(65536):
            if current.read(len(chunk)) != chunk:
                return False
        return not current.read(1)


def prepare_inputs(archives, output, stack):
    members = {}

    # Only transformed inputs need to stay expanded while applying the edits.
    class Edits(dict):
        def __missing__(self, key):
            archive, entry = members[key]
            self[key] = archive.read(entry)
            return self[key]

    files = Edits()

    def unpack(name, dest, prefix=""):
        path = archives / (name + ".zip")
        handle = stack.enter_context(path.open("rb"))
        hasher = sha256()
        while chunk := handle.read(65536):
            hasher.update(chunk)
        digest = hasher.hexdigest()
        if digest != PINS[name]:
            raise ValueError(f"{path}: expected {PINS[name]}, got {digest}")
        archive = stack.enter_context(ZipFile(handle))
        for entry in archive.infolist():
            relative = entry.filename.partition("/")[2]
            if not entry.is_dir() and relative.startswith(prefix):
                members[dest + relative[len(prefix):]] = archive, entry

    unpack("kortholt", "", "lib/src/main/")
    unpack("oboe", "cpp/oboe/")
    unpack("libpd", "cpp/libpd/")
    unpack("pd57", "cpp/libpd/pure-data/")
    unpack("cyclone", "cyclone/")
    unpack("zexy", "zexy/")

    def replace(name, old, new):
        if old not in files[name]:
            raise ValueError(f"{name}: missing {old!r}")
        files[name] = files[name].replace(old, new)

    # z~ advances by one. Keep the write before the read, including aliased vectors.
    replace("zexy/src/z~.c", b"*out++ = buf[ph %= bufsize];",
            b"if (ph == bufsize) ph = 0;\n      *out++ = buf[ph];")
    replace("cpp/CMakeLists.txt", b"util/ringbuffer.", b"util/z_ringbuffer.")
    replace("cpp/CMakeLists.txt", b"HAVE_UNISTD_H=1", b"HAVE_UNISTD_H=1 HAVE_ENDIAN_H=1 HAVE_ALLOCA_H=1")
    files["cpp/libpd/libpd_wrapper/s_libpdmidi.c"] = files["cpp/libpd/pure-data/src/s_libpdmidi.c"]
    # Allocate both queues before installing callbacks that dereference them.
    # libpd_init() returns -1 on a second attempt, which is not a queue failure.
    util = "cpp/libpd/libpd_wrapper/util/"
    queued = util + "z_queued.c"
    begin = files[queued].index(b"  libpd_set_printhook(internal_printhook);")
    end = files[queued].index(b"  t_libpdimp *imp = LIBPDSTUFF;", begin)
    callbacks = files[queued][begin:end]
    replace(queued, callbacks, b"")
    replace(queued, b"  return ret;\ncleanup:\n  libpd_queued_release();",
            callbacks + b"  return ret;\ncleanup:\n  if (queued) queued_stuff_free(queued);")
    replace(queued, b"  if (!imp->i_queued) {\n    queued_stuff *queued =",
            b"  queued_stuff *queued = NULL;\n  if (!imp->i_queued) {\n    queued =")
    replace(queued, b"rb_free(queued->midi_receive_buffer);", b"rb_free(queued->midi_receive_buffer);\n  free(queued);")
    for suffix in ("c", "h"):
        replace(util + "z_print_util." + suffix, b"void libpd_set_concatenated_printhook(",
                b"int libpd_set_concatenated_printhook(")
    replace(util + "z_print_util.c", b"imp->i_print_util = calloc(1, sizeof(print_util));",
            b"imp->i_print_util = calloc(1, sizeof(print_util));\n      if (!imp->i_print_util) return 0;")
    replace(util + "z_print_util.c", b"\n}\n\nvoid libpd_print_concatenator",
            b"\n  return 1;\n}\n\nvoid libpd_print_concatenator")
    jni = "cpp/libpd/jni/z_jni_shared.c"
    # The unmodified pure-data/src copy otherwise precedes the wrapper include directory.
    replace(jni, b'#include "z_print_util.h"', b'#include "util/z_print_util.h"')
    replace(jni, b'''  libpd_queued_init();

  objClass = LIBPD_CLASS_REF("java/lang/Object");
  floatClass = LIBPD_CLASS_REF("java/lang/Float");
  floatInit = (*env)->GetMethodID(env, floatClass, "<init>", "(F)V");

  libpd_set_queued_printhook(libpd_print_concatenator);
  libpd_set_concatenated_printhook(java_printhook);''',
            b'''  if (objClass && floatClass && floatInit) return;
  jclass object = (*env)->FindClass(env, "java/lang/Object");
  if (!object) return;
  jclass number = (*env)->FindClass(env, "java/lang/Float");
  if (!number) return;
  jmethodID ctor = (*env)->GetMethodID(env, number, "<init>", "(F)V");
  if (!ctor) return;
  jclass objects = (*env)->NewGlobalRef(env, object);
  jclass numbers = objects ? (*env)->NewGlobalRef(env, number) : NULL;
  if (!numbers || libpd_queued_init() == -2 || !libpd_set_concatenated_printhook(java_printhook)) {
    if (objects) (*env)->DeleteGlobalRef(env, objects);
    if (numbers) (*env)->DeleteGlobalRef(env, numbers);
    if (!(*env)->ExceptionCheck(env)) {
      jclass error = (*env)->FindClass(env, "java/lang/IllegalStateException");
      if (error) (*env)->ThrowNew(env, error, "Pd initialization failed");
    }
    return;
  }
  objClass = objects;
  floatClass = numbers;
  floatInit = ctor;
  libpd_set_queued_printhook(libpd_print_concatenator);''')
    replace(jni, b"GetStringUTFChars(env, jpath, NULL);", b"GetStringUTFChars(env, jpath, NULL);\n  if (!cpath) return;")
    replace(jni, b"GetStringUTFChars(env, jpatch, NULL);", b"GetStringUTFChars(env, jpatch, NULL);\n  if (!cpatch) return 0;")
    replace(jni, b"GetStringUTFChars(env, jdir, NULL);", b"""GetStringUTFChars(env, jdir, NULL);
  if (!cdir) {
    (*env)->ReleaseStringUTFChars(env, jpatch, cpatch);
    return 0;
  }""")
    # The child retains our shared error callback directly. Routing it through
    # a raw FilterAudioStream pointer would outlive the parent during shutdown.
    replace("cpp/oboe/src/common/FilterAudioStream.h",
            b"""        if (builder.isErrorCallbackSpecified()) {
            mErrorCallback = mChildStream->swapErrorCallback(this);
        }""",
            b"        // Leave error handling with the shared child callback.")
    # Keep tuner work live, but query the trace label only for an active section.
    callback = "cpp/oboe/samples/hello-oboe/src/main/cpp/LatencyTuningCallback.cpp"
    replace(callback,
            b"""    auto underrunCountResult = oboeStream->getXRunCount();
    int bufferSize = oboeStream->getBufferSizeInFrames();""",
            b"    const bool tracing = Trace::isEnabled();")
    replace(callback, b"    if (Trace::isEnabled()) Trace::beginSection(",
            b"""    if (tracing) {
        auto underrunCountResult = oboeStream->getXRunCount();
        int bufferSize = oboeStream->getBufferSizeInFrames();
        Trace::beginSection(""")
    replace(callback, b"        numFrames, underrunCountResult.value(), bufferSize);",
            b"            numFrames, underrunCountResult.value(), bufferSize);\n    }")
    replace(callback, b"if (Trace::isEnabled()) Trace::endSection();", b"if (tracing) Trace::endSection();")
    # The encoder counts every byte, including when it emits streaming headers.
    replace("cpp/oboe/apps/OboeTester/app/src/main/cpp/util/WaveFileWriter.h",
            b"int32_t mBytesWritten = 0;", b"int64_t mBytesWritten = 0;")
    # A float biased by 2^23 loses fractional bits before the integer cast.
    # Keep the writer's scale and clipping, rounding signed samples only once.
    writer = "cpp/oboe/apps/OboeTester/app/src/main/cpp/util/WaveFileWriter.cpp"
    replace(writer, b'#include "WaveFileWriter.h"', b'#include "WaveFileWriter.h"\n#include <cmath>')
    replace(writer, b'''    // Offset before casting so that we can avoid using floor().
    // Also round by adding 0.5 so that very small signals go to zero.
    float temp = (PCM24_MAX * value) + 0.5 - PCM24_MIN;
    int32_t sample = ((int) temp) + PCM24_MIN;
    // clip to 24-bit range
    if (sample > PCM24_MAX) {
        sample = PCM24_MAX;
    } else if (sample < PCM24_MIN) {
        sample = PCM24_MIN;
    }''', b'''    const double scaled = static_cast<double>(value) * PCM24_MAX;
    const int32_t sample = scaled >= PCM24_MAX ? PCM24_MAX :
            scaled <= PCM24_MIN ? PCM24_MIN : static_cast<int32_t>(std::round(scaled));''')
    # Measure the actual AAudio callback, including buffer adaptation and tuning.
    # Read xruns from its valid AAudio handle without acquiring another Oboe lock.
    aaudio = "cpp/oboe/src/aaudio/AudioStreamAAudio.cpp"
    replace(aaudio, b"DataCallbackResult AudioStreamAAudio::callOnAudioReady(AAudioStream * /*stream*/,",
            b'''extern "C" bool dmachBeginCallback(int, int);
extern "C" void dmachEndCallback(int);
extern "C" void dmachQueue(int, int64_t, int64_t, int, int, int);
DataCallbackResult AudioStreamAAudio::callOnAudioReady(AAudioStream *stream,''')
    replace(aaudio, b"DataCallbackResult result = fireDataCallback(audioData, numFrames);",
            b'''
#ifdef DMACH_AUDIO_TRACE
    const bool measuring = dmachBeginCallback(numFrames, getSampleRate());
    auto queue = [&](int edge) {
        const auto written = mLibLoader->stream_getFramesWritten(stream);
        const auto read = mLibLoader->stream_getFramesRead(stream);
        dmachQueue(edge, written, read, mLibLoader->stream_getBufferSize(stream),
                   mLibLoader->stream_getBufferCapacity(stream), mLibLoader->stream_getFramesPerBurst(stream));
    };
    if (measuring) queue(0);
    DataCallbackResult result = fireDataCallback(audioData, numFrames);
    if (measuring) queue(1);
    if (measuring) dmachEndCallback(mLibLoader->stream_getXRunCount(stream));
#else
    DataCallbackResult result = fireDataCallback(audioData, numFrames);
#endif''')
    # DMach: settled filter controls can supply a whole block of identical inputs.
    # Compare representations (including signed zero) and keep Pd's vector result
    # even for nested expressions. Never reuse results across blocks.
    expr = "cpp/libpd/pure-data/src/x_vexp_fun.c"
    marker = b"/*\n * ex_pow -- the power of"
    replace(expr, marker, b'''static int dmach_uniform(const struct ex_ex *arg, int n)
{
        if (n < 2 || (arg->ex_type != ET_VEC && arg->ex_type != ET_VI))
                return 0;
        const t_float *v = arg->ex_vec;
        return v[0] == v[1] && !memcmp(v, v + 1, (n - 1) * sizeof(*v));
}

static void dmach_fill(struct ex_ex *out, int n, t_float value)
{
        if (out->ex_type != ET_VEC) {
                out->ex_type = ET_VEC;
                out->ex_vec = (t_float *)fts_malloc(sizeof(t_float) * n);
        }
        ex_mkvector(out->ex_vec, value, n);
}

''' + marker)
    for fn in ("exp", "sin", "cos"):
        call = f"        FUNC_EVAL_UNARY(left, {fn}, (double), optr, 1);".encode()
        replace(expr, call, f'''        if (dmach_uniform(left, e->exp_vsize)) {{
                dmach_fill(optr, e->exp_vsize, (t_float){fn}((double)left->ex_vec[0]));
                return;
        }}
'''.encode() + call)
    power = b"        FUNC_EVAL(left, right, pow, (double), (double), optr, 1);"
    replace(expr, power, b'''        if (optr->ex_type != ET_VI) {
                if (right->ex_type == ET_FLT && dmach_uniform(left, e->exp_vsize)) {
                        dmach_fill(optr, e->exp_vsize,
                            (t_float)pow((double)left->ex_vec[0], (double)right->ex_flt));
                        return;
                }
                if (left->ex_type == ET_INT && dmach_uniform(right, e->exp_vsize)) {
                        dmach_fill(optr, e->exp_vsize,
                            (t_float)pow((double)(t_float)left->ex_int, (double)right->ex_vec[0]));
                        return;
                }
        }
''' + power)
    # Attribute a sparse sample of actual graph calls to their owning Pd class.
    ugen = "cpp/libpd/pure-data/src/d_ugen.c"
    replace(ugen, b"void dsp_add(t_perfroutine f, int n, ...)", b'''#ifdef DMACH_AUDIO_TRACE
#define DMACH_UGEN_PROFILE
#include "../../../DspProfile.h"
#endif
void dsp_add(t_perfroutine f, int n, ...)''')
    slot = b"    THIS->u_dspchain[THIS->u_dspchainsize-1] = (t_int)f;"
    replace(ugen, slot, slot + b'''
#ifdef DMACH_AUDIO_TRACE
    if ((size_t)(THIS->u_dspchainsize-1) < sizeof(dmachTags))
        dmachTags[THIS->u_dspchainsize-1] = dmachOwner;
#endif''')
    dispatch = b'    mess1(&u->u_obj->ob_pd, gensym("dsp"), insig);'
    replace(ugen, dispatch, b'''#ifdef DMACH_AUDIO_TRACE
    unsigned char previousOwner = dmachOwner;
    dmachOwner = dmachKind(class_getname(class));
#endif
''' + dispatch + b'''
#ifdef DMACH_AUDIO_TRACE
    dmachOwner = previousOwner;
#endif''')
    loop = b"        for (ip = THIS->u_dspchain; ip; ) ip = (*(t_perfroutine)(*ip))(ip);"
    replace(ugen, loop, b'''#ifdef DMACH_AUDIO_TRACE
        int64_t start = dmachRender ? dmachNow() : 0;
        if (dmachRender && dmachRender->sample && dmachRender->sample->tick-- == 0)
            dmachSampleTick(THIS->u_dspchain, THIS->u_dspchainsize, dmachRender->sample);
        else
#endif
''' + loop + b'''
#ifdef DMACH_AUDIO_TRACE
        if (dmachRender) dmachRender->graphNs += dmachNow() - start;
#endif''')
    # Install and clear the render context inside the existing Pd lock.
    pd = "cpp/libpd/libpd_wrapper/z_libpd.c"
    replace(pd, b"#define PROCESS(_x, _y)", b'''#ifdef DMACH_AUDIO_TRACE
#include <time.h>
#include "../../DspProfile.h"
extern void dmachSetRender(DmachRender *);
static void dmachTimedLock(int64_t *wait, DmachRender *render) {
    struct timespec a, b;
    clock_gettime(CLOCK_MONOTONIC, &a);
    sys_lock();
    clock_gettime(CLOCK_MONOTONIC, &b);
    *wait += (b.tv_sec - a.tv_sec) * 1000000000LL + b.tv_nsec - a.tv_nsec;
    dmachSetRender(render);
}
#endif
#define PROCESS(_x, _y) DMACH_PROCESS(_x, _y, sys_lock(), sys_unlock())
#define DMACH_PROCESS(_x, _y, acquire, release)''')
    pointers = b"  t_sample *p0, *p1; " + bytes([92, 10])
    replace(pd, pointers + b"  sys_lock();", pointers + b"  acquire;")
    unlock = b"  sys_unlock(); " + bytes([92, 10]) + b"  return 0;\n\nint libpd_process_short("
    replace(pd, unlock, unlock.replace(b"sys_unlock()", b"release"))
    replace(pd, b"int libpd_process_float(", b'''#ifdef DMACH_AUDIO_TRACE
int dmachProcessTimed(int ticks, const float *inBuffer, float *outBuffer, int64_t *wait, DmachRender *render) {
    DMACH_PROCESS(,,dmachTimedLock(wait, render), (dmachSetRender(NULL), sys_unlock()))
}
#endif

int libpd_process_float(''')
    # Propagate start, argument and receiver errors from the pinned list wrapper.
    base = "java/org/puredata/core/PdBase.kt"
    replace(base, b"fun sendList(receiver: String, vararg args: Any) {",
            b"fun sendList(receiver: String, vararg args: Any): Int {")
    replace(base, b"                finishList(receiver)", b"                return finishList(receiver)")
    replace(base, b"        }\n    }\n\n    private external fun startMessage",
            b"        }\n        return -1\n    }\n\n    private external fun startMessage")

    # Mark changed Apache-licensed files in the generated tree as well as the notices.
    notice = b" Modified by the DMach+ project. See THIRD_PARTY_NOTICES.md.\n"
    for name in files:
        if name.startswith("cpp/oboe/") or name == base:
            files[name] = b"//" + notice + files[name]
    files["cpp/CMakeLists.txt"] = b"#" + notice + files["cpp/CMakeLists.txt"]

    # Keep Pd's parser, PCM conversion, WAV operations and class registration.
    # Only the optimized build uses the single-producer LIVE writer.
    overlay = PROJECT / "pd53/pd57o"
    soundfile = "cpp/libpd/pure-data/src/d_soundfile.c"
    begin = files[soundfile].index(b"static t_class *writesf_class;") + len(b"static t_class *writesf_class;")
    end = files[soundfile].index(b"static void writesf_setup(void)", begin)
    files[soundfile] = files[soundfile][:begin] + b'\n#include "LiveWriter.h"\n\n' + files[soundfile][end:]
    files["cpp/libpd/pure-data/src/LiveWriter.h"] = (overlay / "LiveWriter.h").read_bytes()
    for name in ("Kortholt.cpp", "Kortholt.h", "PureDataSource.cpp", "PureDataSource.h",
                 "jni_bridge.cpp", "WaveRender.h", "PresetBatch.h", "CallbackTrace.h", "CallbackBenchmark.h",
                 "DspProfile.h"):
        files["cpp/" + name] = (overlay / name).read_bytes()
    files["java/net/simno/kortholt/KortholtPlayer.kt"] = (overlay / "KortholtPlayer.kt").read_bytes()

    # Keep legacy and comparison engines on the original patches.
    for name in ("perk-cowbell.pd", "dmach.pd"):
        files["patches/" + name] = (PROJECT / "app/src/main/pd" / name).read_bytes()
    replace("patches/dmach.pd", b"writesf~ 2;", b"writesf~ 2 2097152;")
    # A creation argument makes the right inlet scalar, rejecting the Mix ramps.
    for x in (80, 190):
        replace("patches/perk-cowbell.pd", f"#X obj {x} 155 *~ 1;".encode(),
                f"#X obj {x} 155 *~;".encode())
    # Reset already clears the returns. Also bang master and send saturation.
    replace("patches/dmach.pd", b"#X connect 161 0 157 0;",
            b"#X connect 161 0 157 0;\n#X connect 161 0 140 0;\n#X connect 161 0 154 2;")

    # Extra dac~ channels exist only in the isolated stem render. The ordinary
    # patch keeps its original graph, including both master output connections.
    main = "patches/dmach-stems.pd"
    poly = "patches/dmach-performance-stems.pd"
    files[main] = files["patches/dmach.pd"]
    files[poly] = (PROJECT / "app/src/main/pd/dmach-performance.pd").read_bytes()
    replace(main, b"1000 400 dmach-performance;", b"1000 400 dmach-performance-stems;")
    replace(main, b"dac~ 1 2;", b"dac~ 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 19 20;")
    # Tap each dry pair after mixer gain, and the shared return after FX cut.
    objects = [line for line in files[main].splitlines() if line.startswith(b"#X ")]
    for index, name in enumerate(["bd", "sd", "cp", "tt", "cb", "hh", "bas", "fx"]):
        source = 133 if name == "fx" else 105 + index
        expected = "dmach-fx-cut" if name == "fx" else "dmach-send " + name
        if not objects[source].endswith((expected + ";").encode()):
            raise ValueError(f"Unexpected stem source {source}: expected {expected}")
        for side in range(2):
            files[main] += f"\n#X connect {source} {side} 0 {2 + 2 * index + side};".encode()
    files[main] += b"\n"
    if not files[poly].splitlines()[23].endswith(b"dmach-send syn;"):
        raise ValueError("Unexpected POLY send")
    replace(poly, b"#X connect 25 0 26 0;", b"#X obj 20 300 dac~ 17 18;\n#X connect 25 0 26 0;")
    files[poly] += b"\n#X connect 22 0 28 0;\n#X connect 22 1 28 1;\n"

    # Never trust a previous preparation marker or consume untracked sources.
    names = members.keys() | files.keys()
    for path in output.rglob("*"):
        if path.is_file() and path.relative_to(output).as_posix() not in names:
            raise ValueError(f"Unexpected pd57o input: {path}")
    changed = 0
    for name in sorted(names):
        path = output / name
        if name in files:
            source = BytesIO(files[name])
        else:
            archive, entry = members[name]
            source = archive.open(entry)
        with source:
            if matches(path, source):
                continue
            source.seek(0)
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("wb") as target:
                copyfileobj(source, target, 65536)
            changed += 1
    print(f"pd57o: {len(names)} verified inputs, {changed} written")


if __name__ == "__main__":
    prepare(Path(sys.argv[1]), PROJECT / "build/prepared-pd57o")
