/* Adapted from Pd d_soundfile.c, Copyright (c) 1997-1999 Miller Puckette.
 * Updated 2019 Dan Wilcox. See Pure Data LICENSE.txt.
 * Included in Pd's d_soundfile.c for the optimized engine only.
 * The patch owns one stereo writesf~. Pd serializes open/start/perform/
 * dsp/stop. The disk thread alone owns the descriptor and file position. */
#include <semaphore.h>
#include <stdatomic.h>

_Static_assert(ATOMIC_INT_LOCK_FREE == 2, "LIVE needs lock-free int cursors");

/* Preserve the fields used by Pd's constructor, argument parser and DSP setup.
 * Keep the reader's synchronization and storage completely separate. */
typedef struct {
    t_object x_obj;
    t_canvas *x_canvas;
    char *x_buf;
    int x_bufsize, x_nchannels, x_ninlets, x_vecsize, x_fifosize;
    t_sample *x_vec[MAXSFCHANS];
    t_soundfile_state x_state;
    t_float x_insamplerate, x_f;
    t_soundfile_request x_requestcode;
    const char *x_filename;
    t_soundfile x_sf;
    pthread_mutex_t x_mutex;
    pthread_cond_t x_requestcondition;
    pthread_t x_childthread;
    int started, quitting;
#ifdef PDINSTANCE
    t_pdinstance *x_pd_this;
#endif
    atomic_int head, tail, result;
    sem_t ready;
    int until_wake;
} t_writesf;

/* Result codes shared with LiveTakeStatus. Positive values are new rates. */
enum { TAKE_RUNNING = -3, TAKE_FULL = -2, TAKE_FAILED = -1, TAKE_OK = 0 };
static pthread_mutex_t dmach_take_mutex = PTHREAD_MUTEX_INITIALIZER;
static const char *dmach_last_path; /* Pd filename symbols are permanent. */
static int dmach_last_result;

int dmach_take_result(const char *path)
{
    pthread_mutex_lock(&dmach_take_mutex);
    int result = dmach_last_path && !strcmp(path, dmach_last_path)
        ? dmach_last_result : TAKE_FAILED;
    pthread_mutex_unlock(&dmach_take_mutex);
    return result;
}

static void dmach_finish(t_writesf *x, int reason)
{
    if (x->x_state == STATE_IDLE) return;
    x->x_state = STATE_IDLE;
    int expected = TAKE_RUNNING;
    if (atomic_compare_exchange_strong(&x->result, &expected, reason))
        sem_post(&x->ready);
}

static void writesf_stop(t_writesf *x)
{
    dmach_finish(x, TAKE_OK);
}

static t_int *writesf_perform(t_int *w)
{
    t_writesf *x = (t_writesf *)w[1];
    if (x->x_state != STATE_STREAM) return w + 2;
    if (atomic_load_explicit(&x->result, memory_order_acquire) != TAKE_RUNNING) {
        x->x_state = STATE_IDLE;
        return w + 2;
    }

    /* Single producer. Keep one byte vacant so equal cursors always mean
       empty. Only reuse a span after the writer has finished reading it. */
    int head = atomic_load_explicit(&x->head, memory_order_relaxed);
    int tail = atomic_load_explicit(&x->tail, memory_order_acquire);
    int room = tail - head;
    if (room <= 0) room += x->x_fifosize;
    int bytes = x->x_vecsize * x->x_sf.sf_bytesperframe;
    if (room <= bytes || bytes > x->x_fifosize - head) {
        dmach_finish(x, TAKE_FULL);
        return w + 2;
    }
    soundfile_xferout_sample(&x->x_sf, x->x_nchannels, x->x_vec,
        (unsigned char *)(x->x_buf + head), x->x_vecsize, 0, 1.);
    head += bytes;
    atomic_store_explicit(&x->head, head == x->x_fifosize ? 0 : head, memory_order_release);
    if ((x->until_wake -= bytes) <= 0) {
        x->until_wake += WRITESIZE;
        sem_post(&x->ready);
    }
    return w + 2;
}

/* No Pd mutex across file operations. A wake is retained even if the disk
   thread hasn't opened the file yet. Stop drains the last short batch. */
static int dmach_drain(t_writesf *x, t_soundfile *sf, size_t *frames)
{
    int tail = 0;
    for (;;) {
        int result = atomic_load_explicit(&x->result, memory_order_acquire);
        int head = atomic_load_explicit(&x->head, memory_order_acquire);
        int available = head - tail;
        if (available < 0) available += x->x_fifosize;
        if (result != TAKE_RUNNING && !available) return result;
        if (result == TAKE_RUNNING && available < WRITESIZE) {
            while (sem_wait(&x->ready) != 0)
                if (errno != EINTR) return TAKE_FAILED;
            continue;
        }
        int bytes = available < WRITESIZE ? available : WRITESIZE;
        if (bytes > x->x_fifosize - tail) bytes = x->x_fifosize - tail;
        ssize_t written;
        do {
            written = write(sf->sf_fd, x->x_buf + tail, bytes);
        } while (written < 0 && errno == EINTR);
        if (written != bytes) return TAKE_FAILED;
        tail += bytes;
        if (tail == x->x_fifosize) tail = 0;
        atomic_store_explicit(&x->tail, tail, memory_order_release);
        *frames += bytes / sf->sf_bytesperframe;
        /* Preserve Pd's recoverable checkpoint after each complete write. */
        off_t pos = lseek(sf->sf_fd, 0, SEEK_CUR);
        if (pos <= 0 || !sf->sf_type->t_updateheaderfn(sf, *frames) ||
            lseek(sf->sf_fd, pos, SEEK_SET) != pos) return TAKE_FAILED;
    }
}

static void *writesf_child_main(void *arg)
{
    t_writesf *x = arg;
#ifdef PDINSTANCE
    pd_this = x->x_pd_this;
#endif
    pthread_mutex_lock(&x->x_mutex);
    for (;;) {
        while (x->x_requestcode == REQUEST_NOTHING && !x->quitting)
            pthread_cond_wait(&x->x_requestcondition, &x->x_mutex);
        if (x->x_requestcode == REQUEST_NOTHING) break;
        x->x_requestcode = REQUEST_BUSY;
        const char *path = x->x_filename;
        t_soundfile sf;
        soundfile_copy(&sf, &x->x_sf);
        pthread_mutex_unlock(&x->x_mutex);

        pthread_mutex_lock(&dmach_take_mutex);
        dmach_last_path = NULL;
        pthread_mutex_unlock(&dmach_take_mutex);
        if (create_soundfile(x->x_canvas, path, &sf, 0) >= 0) {
            size_t frames = 0;
            int result = dmach_drain(x, &sf, &frames);
            if (result == TAKE_FAILED) atomic_store(&x->result, TAKE_FAILED);
            /* A FileObserver can query the result immediately after close. */
            pthread_mutex_lock(&dmach_take_mutex);
            dmach_last_result = sys_close(sf.sf_fd) == 0 ? result : TAKE_FAILED;
            dmach_last_path = path;
            pthread_mutex_unlock(&dmach_take_mutex);
        } else {
            atomic_store(&x->result, TAKE_FAILED);
        }
        pthread_mutex_lock(&x->x_mutex);
        x->x_requestcode = REQUEST_NOTHING;
    }
    pthread_mutex_unlock(&x->x_mutex);
    return NULL;
}

static void writesf_free(t_writesf *x)
{
    if (!x->started) return;
    dmach_finish(x, TAKE_FAILED);
    pthread_mutex_lock(&x->x_mutex);
    x->quitting = 1;
    pthread_cond_signal(&x->x_requestcondition);
    pthread_mutex_unlock(&x->x_mutex);
    pthread_join(x->x_childthread, NULL);
    sem_destroy(&x->ready);
    pthread_cond_destroy(&x->x_requestcondition);
    pthread_mutex_destroy(&x->x_mutex);
    freebytes(x->x_buf, x->x_bufsize);
}

static void *writesf_new(t_floatarg channels, t_floatarg buffer)
{
    int n = channels < 1 ? 1 : channels > MAXSFCHANS ? MAXSFCHANS : (int)channels;
    int bytes = buffer <= 0 ? DEFBUFPERCHAN * n :
        buffer < MINBUFSIZE ? MINBUFSIZE : buffer > MAXBUFSIZE ? MAXBUFSIZE : (int)buffer;
    t_writesf *x = (t_writesf *)pd_new(writesf_class);
    x->started = x->quitting = 0;
    x->x_canvas = canvas_getcurrent();
    x->x_nchannels = x->x_ninlets = n;
    for (int i = 1; i < n; ++i) signalinlet_new(&x->x_obj, 0);
    x->x_state = STATE_IDLE;
    x->x_requestcode = REQUEST_NOTHING;
    x->x_bufsize = bytes;
    x->x_buf = getbytes(bytes);
    soundfile_clear(&x->x_sf);
    atomic_init(&x->head, 0);
    atomic_init(&x->tail, 0);
    atomic_init(&x->result, TAKE_FAILED);
#ifdef PDINSTANCE
    x->x_pd_this = pd_this;
#endif
    if (!x->x_buf) goto failed;
    if (pthread_mutex_init(&x->x_mutex, NULL)) goto release;
    if (pthread_cond_init(&x->x_requestcondition, NULL)) goto mutex;
    if (sem_init(&x->ready, 0, 0)) goto condition;
    if (!pthread_create(&x->x_childthread, NULL, writesf_child_main, x)) {
        x->started = 1;
        return x;
    }
    sem_destroy(&x->ready);
condition:
    pthread_cond_destroy(&x->x_requestcondition);
mutex:
    pthread_mutex_destroy(&x->x_mutex);
release:
    freebytes(x->x_buf, bytes);
failed:
    pd_free(&x->x_obj.ob_pd);
    return NULL;
}

static void writesf_open(t_writesf *x, t_symbol *s, int argc, t_atom *argv)
{
    t_soundfiler_writeargs wa = {0};
    if (soundfiler_parsewriteargs(x, &argc, &argv, &wa) || wa.wa_ascii) {
        pd_error(x, "[writesf~]: invalid open arguments");
        return;
    }
    pthread_mutex_lock(&x->x_mutex);
    /* A second open cannot repurpose the queue while a take drains. */
    if (x->x_requestcode == REQUEST_NOTHING) {
        x->x_filename = wa.wa_filesym->s_name;
        x->x_sf.sf_type = wa.wa_type;
        x->x_sf.sf_nchannels = x->x_nchannels;
        x->x_sf.sf_samplerate = wa.wa_samplerate > 0 ? wa.wa_samplerate :
            x->x_insamplerate > 0 ? x->x_insamplerate : sys_getsr();
        x->x_sf.sf_bytespersample = wa.wa_bytespersample > 2 ? wa.wa_bytespersample : 2;
        x->x_sf.sf_bigendian = wa.wa_bigendian;
        x->x_sf.sf_bytesperframe = x->x_nchannels * x->x_sf.sf_bytespersample;
        int alignment = x->x_sf.sf_bytesperframe * MAXVECSIZE;
        x->x_fifosize = x->x_bufsize - x->x_bufsize % alignment;
        x->until_wake = WRITESIZE;
        atomic_store(&x->head, 0);
        atomic_store(&x->tail, 0);
        atomic_store(&x->result, TAKE_RUNNING);
        x->x_state = STATE_STARTUP;
        x->x_requestcode = REQUEST_OPEN;
        pthread_cond_signal(&x->x_requestcondition);
    }
    pthread_mutex_unlock(&x->x_mutex);
}

static void writesf_start(t_writesf *x)
{
    if (x->x_state == STATE_STARTUP) x->x_state = STATE_STREAM;
}

static void writesf_dsp(t_writesf *x, t_signal **sp)
{
    int rate = (int)sp[0]->s_sr;
    if (x->x_state != STATE_IDLE && rate != x->x_sf.sf_samplerate)
        dmach_finish(x, rate > 0 ? rate : TAKE_FAILED);
    x->x_insamplerate = rate;
    x->x_vecsize = sp[0]->s_n;
    int n = 0;
    for (int i = 0; i < x->x_ninlets; ++i)
        for (int j = 0; j < sp[i]->s_nchans && n < MAXSFCHANS; ++j)
            x->x_vec[n++] = sp[i]->s_vec + j * x->x_vecsize;
    if (n != x->x_nchannels) dmach_finish(x, TAKE_FAILED);
    x->x_nchannels = n;
    dsp_add(writesf_perform, 1, x);
}

static void writesf_print(t_writesf *x)
{
    post("state %d, fifo %d/%d (%d bytes)", x->x_state,
        atomic_load(&x->head), atomic_load(&x->tail), x->x_fifosize);
}
