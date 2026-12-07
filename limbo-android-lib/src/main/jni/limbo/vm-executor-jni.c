/*
 Copyright (C) Max Kastanas 2012

 * This program is free software; you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 2 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA  02111-1307  USA
 *
 */
#include <jni.h>
#include <stdio.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <errno.h>
#include <malloc.h>
#include <signal.h>
#include <stdbool.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <dlfcn.h>
#include <unwind.h>
#include <dlfcn.h>
#include <pthread.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include "vm-executor-jni.h"
#include "limbo_compat.h"

/*
 * limbo_logutils.h is force-included by the build and defines
 *
 *     #define TAG __FILENAME1__ ":" STR(__LINE__)
 *
 * so every LOGV/LOGE line lands in logcat under a tag like
 * "vm-executor-jni.c:332" -- one new tag per line number, which makes the JNI
 * bridge impossible to filter.  This file is the one place the Java side and
 * QEMU meet; give its lines one stable tag so "adb logcat -s Limbo QEMU"
 * shows the whole story.
 */
#undef TAG
#define TAG "Limbo"

#define MSG_BUFSIZE 1024
#define MAX_STRING_LEN 1024

static int started = 0;
void * handle = 0;

/* Applied as soon as libqemu is loaded, before qemu_init() translates any
   code; defined at the bottom of this file. */
static void guest_freq_sync(void);

/* ------------------------------------------------------------------------ *
 * QEMU output redirection.
 *
 * QEMU is linked as a shared object and driven through qemu_init(), so all of
 * its diagnostics (error_report, assert failures, glib warnings, the SDL
 * backend messages) go to the process' stderr.  Under Android fd 2 of an app
 * process points at /dev/null, which is why a failing VM used to disappear
 * without a single line in logcat.
 *
 * We install a pipe as fd 1/2 for the lifetime of the VM and pump it straight
 * into logcat (tag "QEMU"), which is also what Limbo's "View Log" window
 * reads, so there is no separate qemu.log to hunt for any more.
 * ------------------------------------------------------------------------ */

#define LIMBO_LOG_TAG "QEMU"
#define LIMBO_LOG_LINE 1024

static pthread_t limbo_log_thread_id;
static int limbo_log_pipe[2] = { -1, -1 };
static int limbo_log_saved_out = -1;
static int limbo_log_saved_err = -1;
static volatile int limbo_log_running = 0;

/*
 * logcat is the only sink.  There is deliberately no private file: an app may
 * read the log entries its own uid wrote even without READ_LOGS, and every
 * line below is written by this process, so "View Log" can simply run
 * logcat -d and get exactly these lines back (Logger.readLogcat).
 */

static void limbo_log_emit(const char *line, int len)
{
    if (len <= 0)
        return;
    __android_log_write(ANDROID_LOG_INFO, LIMBO_LOG_TAG, line);
}

/*
 * Some QEMU failures repeat the same line many times in a row (a sound card
 * that cannot open its recording voice retries for every voice and every
 * playback start).  In logcat that buries everything else, so remember the
 * last few distinct lines and fold exact repeats.
 */
#define LIMBO_LOG_DEDUP_SLOTS 8
#define LIMBO_LOG_DEDUP_TEXT  160
#define LIMBO_LOG_DEDUP_SHOW  3

struct limbo_log_dedup {
    char text[LIMBO_LOG_DEDUP_TEXT];
    int count;
};

static struct limbo_log_dedup limbo_log_dedup[LIMBO_LOG_DEDUP_SLOTS];
static int limbo_log_dedup_next = 0;

static void limbo_log_emit_dedup(const char *line, int len)
{
    int slot = -1;

    for (int i = 0; i < LIMBO_LOG_DEDUP_SLOTS; i++) {
        if (limbo_log_dedup[i].count > 0
                && strncmp(limbo_log_dedup[i].text, line,
                           LIMBO_LOG_DEDUP_TEXT - 1) == 0) {
            slot = i;
            break;
        }
    }

    if (slot < 0) {
        slot = limbo_log_dedup_next;
        limbo_log_dedup_next = (limbo_log_dedup_next + 1) % LIMBO_LOG_DEDUP_SLOTS;
        snprintf(limbo_log_dedup[slot].text, LIMBO_LOG_DEDUP_TEXT, "%s", line);
        limbo_log_dedup[slot].count = 1;
        limbo_log_emit(line, len);
        return;
    }

    limbo_log_dedup[slot].count++;
    if (limbo_log_dedup[slot].count <= LIMBO_LOG_DEDUP_SHOW)
        limbo_log_emit(line, len);
    else if (limbo_log_dedup[slot].count == LIMBO_LOG_DEDUP_SHOW + 1)
        limbo_log_emit("(the line above repeats; further copies are merged)",
                       strlen("(the line above repeats; further copies are merged)"));
}

static void *limbo_log_reader(void *arg)
{
    char chunk[4096];
    char line[LIMBO_LOG_LINE];
    int len = 0;

    (void) arg;

    for (;;) {
        ssize_t n = read(limbo_log_pipe[0], chunk, sizeof(chunk));
        if (n < 0) {
            if (errno == EINTR)
                continue;
            break;
        }
        if (n == 0)
            break;

        for (ssize_t i = 0; i < n; i++) {
            char c = chunk[i];
            if (c == '\r')
                continue;
            if (c == '\n' || len >= LIMBO_LOG_LINE - 1) {
                line[len] = '\0';
                limbo_log_emit_dedup(line, len);
                len = 0;
            } else {
                line[len++] = c;
            }
        }
    }

    line[len] = '\0';
    limbo_log_emit_dedup(line, len);
    return NULL;
}

/* Runs inside a signal handler: no stdio, no locks, no allocation. */
static void limbo_crash_write(const char *s)
{
    char tmp[256];
    size_t len = strlen(s);
    size_t n = len < sizeof(tmp) - 1 ? len : sizeof(tmp) - 1;

    /* logcat rejects embedded newlines, and the reader thread may not get a
     * chance to drain the pipe before the process dies, so write directly. */
    memcpy(tmp, s, n);
    while (n > 0 && (tmp[n - 1] == '\n' || tmp[n - 1] == '\r'))
        n--;
    tmp[n] = '\0';

    __android_log_write(ANDROID_LOG_ERROR, LIMBO_LOG_TAG, tmp);
    /* Nothing goes into the pipe: after a fatal signal this thread's reader
     * may never run again, whereas logd is a separate process, so the line
     * written above is the copy that survives the crash. */
}

struct limbo_bt_ctx {
    int depth;
};

static _Unwind_Reason_Code limbo_bt_cb(struct _Unwind_Context *ctx, void *arg)
{
    struct limbo_bt_ctx *bt = (struct limbo_bt_ctx *) arg;
    uintptr_t pc = _Unwind_GetIP(ctx);
    char buf[64];
    int n;

    n = snprintf(buf, sizeof(buf), "    #%-2d 0x%lx\n", bt->depth,
                 (unsigned long) pc);
    if (n > 0)
        limbo_crash_write(buf);

    return (++bt->depth < 24) ? _URC_NO_REASON : _URC_END_OF_STACK;
}

static void limbo_crash_handler(int sig, siginfo_t *si, void *uc)
{
    struct limbo_bt_ctx bt = { 0 };
    char buf[128];
    int n;

    (void) uc;

    n = snprintf(buf, sizeof(buf),
                 "\n*** QEMU crashed: signal %d, fault addr %p ***\n",
                 sig, si ? si->si_addr : NULL);
    if (n > 0)
        limbo_crash_write(buf);

    _Unwind_Backtrace(limbo_bt_cb, &bt);
    limbo_crash_write("*** end of backtrace ***\n");

    /* Let the default handler run so Android still writes a tombstone. */
    signal(sig, SIG_DFL);
    raise(sig);
}

static void limbo_crash_install(void)
{
    static const int sigs[] = {
        SIGSEGV, SIGABRT, SIGILL, SIGFPE, SIGBUS, SIGSYS, SIGTRAP
    };
    static char altstack[64 * 1024];
    struct sigaction sa;
    stack_t ss;

    ss.ss_sp = altstack;
    ss.ss_size = sizeof(altstack);
    ss.ss_flags = 0;
    sigaltstack(&ss, NULL);

    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = limbo_crash_handler;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&sa.sa_mask);

    for (size_t i = 0; i < sizeof(sigs) / sizeof(sigs[0]); i++) {
        struct sigaction old;

        /* Do not steal handlers QEMU (or SDL) installed itself. */
        if (sigaction(sigs[i], NULL, &old) == 0 && old.sa_handler != SIG_DFL
                && !(old.sa_flags & SA_SIGINFO))
            continue;
        sigaction(sigs[i], &sa, NULL);
    }
}

static void limbo_log_start(void)
{
    if (limbo_log_running)
        return;

    limbo_crash_install();

    /* Anything that failed before this point (a libqemu that will not
     * dlopen, say) has already gone to logcat through limbo_log_emit(). */
    if (pipe(limbo_log_pipe) != 0) {
        limbo_log_pipe[0] = limbo_log_pipe[1] = -1;
        return;
    }

    limbo_log_saved_out = dup(STDOUT_FILENO);
    limbo_log_saved_err = dup(STDERR_FILENO);

    /* QEMU prints a handful of unbuffered diagnostics during startup; without
     * this they would sit in stdio buffers and only show up at exit. */
    setvbuf(stdout, NULL, _IONBF, 0);
    setvbuf(stderr, NULL, _IONBF, 0);

    dup2(limbo_log_pipe[1], STDOUT_FILENO);
    dup2(limbo_log_pipe[1], STDERR_FILENO);

    limbo_log_running = 1;
    if (pthread_create(&limbo_log_thread_id, NULL, limbo_log_reader, NULL) != 0) {
        limbo_log_running = 0;
        dup2(limbo_log_saved_out, STDOUT_FILENO);
        dup2(limbo_log_saved_err, STDERR_FILENO);
        close(limbo_log_saved_out);
        close(limbo_log_saved_err);
        close(limbo_log_pipe[0]);
        close(limbo_log_pipe[1]);
        limbo_log_saved_out = limbo_log_saved_err = -1;
        limbo_log_pipe[0] = limbo_log_pipe[1] = -1;
    }
}

static void limbo_log_stop(void)
{
    if (!limbo_log_running)
        return;

    fflush(stdout);
    fflush(stderr);

    /* Detach fd 1/2 first, then close every writer so the reader sees EOF. */
    if (limbo_log_saved_out >= 0) {
        dup2(limbo_log_saved_out, STDOUT_FILENO);
        close(limbo_log_saved_out);
        limbo_log_saved_out = -1;
    }
    if (limbo_log_saved_err >= 0) {
        dup2(limbo_log_saved_err, STDERR_FILENO);
        close(limbo_log_saved_err);
        limbo_log_saved_err = -1;
    }
    if (limbo_log_pipe[1] >= 0) {
        close(limbo_log_pipe[1]);
        limbo_log_pipe[1] = -1;
    }

    limbo_log_running = 0;
    pthread_join(limbo_log_thread_id, NULL);

    if (limbo_log_pipe[0] >= 0) {
        close(limbo_log_pipe[0]);
        limbo_log_pipe[0] = -1;
    }
}

/* Echo the exact command line into the log first: when QEMU dies during
 * startup the arguments are often the only hint about what went wrong. */
static void limbo_log_begin(int argc, char **argv)
{
    char line[2048];
    char ts[32] = "unknown time";
    time_t now = time(NULL);
    struct tm tmv;

    limbo_log_start();

    if (localtime_r(&now, &tmv))
        strftime(ts, sizeof(ts), "%Y-%m-%d %H:%M:%S", &tmv);

    /* One separator per run: logcat still holds the entries of earlier VMs
     * (the buffer is only trimmed when it fills), so without a marker the
     * sessions read as one continuous log. */
    snprintf(line, sizeof(line), "======== limbo: session %s ========", ts);
    limbo_log_emit(line, (int) strlen(line));

    if (!limbo_log_running)
        return;

    /* Raw write, deliberately not fprintf: limbo_logutils.h is force-included
     * into this file and redirects fprintf()/printf() straight to logcat, so
     * fprintf(stderr, ...) would never reach the pipe that this line exists
     * to test.  QEMU itself does not include that header, so its stderr does
     * go through fd 2. */
    (void) write(STDERR_FILENO, "limbo: log capture ready\n",
                 strlen("limbo: log capture ready\n"));

    /* One argument per line, like the old View Log listing. */
    for (int i = 0; i < argc; i++) {
        snprintf(line, sizeof(line), "  %2d: %s", i, argv[i]);
        limbo_log_emit(line, (int) strlen(line));
    }
}

void * loadLib(const char* lib_filename, const char * lib_path_str) {

	char res_msg[MAX_STRING_LEN];
	sprintf(res_msg, "Loading lib: %s", lib_path_str);
	LOGV("%s", res_msg);
	limbo_log_emit(res_msg, (int) strlen(res_msg));
	void *ldhandle = dlopen(lib_filename, RTLD_LAZY);
    if(ldhandle == NULL) {
        /* The usual cause is a missing dependency of libqemu, and dlerror()
         * is the only place that says which one.  It used to go to logcat
         * only, so View Log showed nothing at all for a VM that never
         * started. */
        snprintf(res_msg, sizeof(res_msg), "dlopen(%s) failed: %s",
                 lib_filename, dlerror());
        limbo_log_emit(res_msg, (int) strlen(res_msg));
        snprintf(res_msg, sizeof(res_msg), "trying loading with full path: %s",
                 lib_path_str);
        limbo_log_emit(res_msg, (int) strlen(res_msg));
        ldhandle = dlopen(lib_path_str, RTLD_LAZY);
    }
	return ldhandle;

}

void setup_jni(JNIEnv* env, jobject thiz, jstring storage_dir, jstring base_dir) {

    const char *base_dir_str = NULL;
    const char *storage_dir_str = NULL;

    if (base_dir != NULL)
		base_dir_str = (*env)->GetStringUTFChars(env, base_dir, 0);

    if (storage_dir != NULL)
		storage_dir_str = (*env)->GetStringUTFChars(env, storage_dir, 0);

	jclass c = (*env)->GetObjectClass(env, thiz);
	set_jni(env, thiz, c, storage_dir_str, base_dir_str);
}

int get_qemu_var(JNIEnv* env, jobject thiz, const char * var) {
    char res_msg[MSG_BUFSIZE + 1] = { 0 };
    
	dlerror();
    void * obj = dlsym (handle, var);
    const char *dlsym_error = dlerror();
    if (dlsym_error) {
        /* Optional compatibility hooks: older Limbo exported these, QEMU 11
         * does not. Missing them is expected, so keep it out of logcat. */
        LOGV("Cannot load symbol %s: %s\n", var, dlsym_error);
    	return -1;
    }
    int * var_ptr = (int *) obj;
    return *var_ptr;
}

void set_qemu_var(JNIEnv* env, jobject thiz, const char * var, jint jvalue){
	int value_int = (jint) jvalue;

	dlerror();
    void * obj = dlsym (handle, var);
    const char *dlsym_error = dlerror();
    if (dlsym_error) {
        /* Optional compatibility hooks: older Limbo exported these, QEMU 11
         * does not. Missing them is expected, so keep it out of logcat. */
        LOGV("Cannot load symbol %s: %s\n", var, dlsym_error);
    	return;
    }
    int * var_ptr = (int *) obj;
    *var_ptr = value_int;
}

/* ------------------------------------------------------------------------ *
 * Limbo display backend (ldsp): Surface hand-over.
 *
 * The activity owns the Surface, QEMU renders into it with EGL.  Two caches
 * are needed because either side can come up first: this layer parks the
 * window until libqemu is loaded, and libqemu parks it again until
 * "-display ldsp" has initialised its backend.  For the SDL backend the
 * symbol exists but does nothing, so calling it unconditionally is safe.
 * ------------------------------------------------------------------------ */

static jobject limbo_display_surface;
static ANativeWindow *limbo_display_window;

static void limbo_display_apply(void)
{
    typedef void (*limbo_set_window_t)(ANativeWindow *);
    limbo_set_window_t fn;

    if (!handle) {
        return;
    }
    fn = (limbo_set_window_t) dlsym(handle, "limbo_ldsp_set_window");
    if (fn) {
        fn(limbo_display_window);
    }
}

/*
 * Called from SurfaceHolder.Callback.  Passing null means the Surface is
 * gone (activity paused or destroyed) and QEMU must stop drawing.
 */
JNIEXPORT void JNICALL
Java_com_max2idea_android_limbo_jni_VMExecutor_setDisplaySurface(
        JNIEnv *env, jclass clazz, jobject surface)
{
    if (limbo_display_window) {
        ANativeWindow_release(limbo_display_window);
        limbo_display_window = NULL;
    }
    if (limbo_display_surface) {
        (*env)->DeleteGlobalRef(env, limbo_display_surface);
        limbo_display_surface = NULL;
    }

    if (surface) {
        limbo_display_surface = (*env)->NewGlobalRef(env, surface);
        limbo_display_window = ANativeWindow_fromSurface(env, surface);
    }
    limbo_display_apply();
}

/* ------------------------------------------------------------------------ *
 * Limbo display backend (ldsp): input.
 *
 * The SDL backend turns Android keys into SDL events and lets QEMU's SDL
 * frontend translate them.  With ldsp there is no SDL frontend at all, so
 * the events go straight into QEMU's input layer instead: the key code is
 * mapped to a Linux key code inside QEMU and injected on the main loop.
 *
 * Both symbols are looked up on every call - a key press costs one dlsym(),
 * which is nothing next to the round trip into the guest, and it keeps this
 * layer correct when the library is unloaded and loaded again between VM
 * runs.
 * ------------------------------------------------------------------------ */

JNIEXPORT jboolean JNICALL
Java_com_max2idea_android_limbo_jni_VMExecutor_nativeLdspActive(
        JNIEnv *env, jclass clazz)
{
    typedef bool (*active_t)(void);
    active_t fn;

    if (!handle) {
        return JNI_FALSE;
    }
    fn = (active_t) dlsym(handle, "limbo_ldsp_active");
    return (fn && fn()) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_max2idea_android_limbo_jni_VMExecutor_nativeLdspKey(
        JNIEnv *env, jclass clazz, jint keycode, jint down)
{
    typedef void (*ldsp_key_t)(int, int);
    ldsp_key_t fn;

    if (!handle) {
        return;
    }
    fn = (ldsp_key_t) dlsym(handle, "limbo_ldsp_key");
    if (fn) {
        fn(keycode, down);
    }
}

JNIEXPORT void JNICALL
Java_com_max2idea_android_limbo_jni_VMExecutor_nativeLdspMouse(
        JNIEnv *env, jclass clazz, jint button, jint action, jint relative,
        jint x, jint y)
{
    typedef void (*ldsp_mouse_t)(int, int, int, int, int);
    ldsp_mouse_t fn;

    if (!handle) {
        return;
    }
    fn = (ldsp_mouse_t) dlsym(handle, "limbo_ldsp_mouse");
    if (fn) {
        fn(button, action, relative, x, y);
    }
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *pvt) {
	return JNI_VERSION_1_2;
}

JNIEXPORT void JNICALL Java_com_max2idea_android_limbo_jni_VMExecutor_nativeRefreshScreen(
                JNIEnv* env, jobject thiz, jint jvalue) {
    if(handle == NULL) {
    	return;
    }
    set_qemu_var(env, thiz, "limbo_vga_full_update", jvalue);
}

JNIEXPORT void JNICALL Java_com_max2idea_android_limbo_jni_VMExecutor_setvncrefreshrate(
		JNIEnv* env, jobject thiz, jint jvalue) {
    set_qemu_var(env, thiz, "vnc_refresh_interval_inc", jvalue);
    set_qemu_var(env, thiz, "vnc_refresh_interval_base", jvalue);
}


/*
 * Refresh rates, in Hz.
 *
 * These used to poke "gui_refresh_interval_default"/"gui_refresh_interval_idle",
 * globals that only existed in Limbo's old QEMU fork. QEMU 11 has neither, so
 * dlsym() failed, the getter returned -1 and the UI happily printed
 * 1000 / -1 = -1000 Hz while every slider move did nothing. The symbols below
 * are exported by ui/sdl2.c in this tree.
 */
JNIEXPORT void JNICALL Java_com_max2idea_android_limbo_jni_VMExecutor_setSDLRefreshRateDefault(
		JNIEnv* env, jobject thiz, jint jvalue) {
    set_qemu_var(env, thiz, "limbo_sdl_refresh_rate_busy", jvalue);
}

JNIEXPORT void JNICALL Java_com_max2idea_android_limbo_jni_VMExecutor_setSDLRefreshRateIdle(
		JNIEnv* env, jobject thiz, jint jvalue) {
    set_qemu_var(env, thiz, "limbo_sdl_refresh_rate_idle", jvalue);
}


JNIEXPORT jint JNICALL Java_com_max2idea_android_limbo_jni_VMExecutor_getSDLRefreshRateDefault(
		JNIEnv* env, jobject thiz) {

    return get_qemu_var(env, thiz, "limbo_sdl_refresh_rate_busy");
}

JNIEXPORT jint JNICALL Java_com_max2idea_android_limbo_jni_VMExecutor_getSDLRefreshRateIdle(
		JNIEnv* env, jobject thiz) {

    return get_qemu_var(env, thiz, "limbo_sdl_refresh_rate_idle");
}



JNIEXPORT jint JNICALL Java_com_max2idea_android_limbo_jni_VMExecutor_getvncrefreshrate(
		JNIEnv* env, jobject thiz) {

    int res = get_qemu_var(env, thiz, "vnc_refresh_interval_inc");
    return res;
}

JNIEXPORT void JNICALL Java_com_max2idea_android_limbo_jni_VMExecutor_nativeIgnoreBreakpointInvalidate(
		JNIEnv* env, jobject thiz, jint jvalue) {
    if(handle == NULL) {
    	return;
    }
    set_qemu_var(env, thiz, "limbo_ignore_breakpoint_invalidate", jvalue);
}

JNIEXPORT jstring JNICALL Java_com_max2idea_android_limbo_jni_VMExecutor_start(
        JNIEnv* env, jobject thiz,
		jstring storage_dir, jstring base_dir,
		jstring lib_filename, jstring lib_path,
		jint sdl_scale_hint, jstring log_path,
		jobjectArray params) {
	int res;
	char res_msg[MSG_BUFSIZE + 1] = { 0 };

	if (started) {
		sprintf(res_msg, "VM Already started");
		LOGV("%s", res_msg);
		return (*env)->NewStringUTF(env, res_msg);
	}

(void) log_path;

	LOGV("Processing params");

	int MAX_PARAMS = 256;
	int argc = 0;
	char ** argv;

	argc = (*env)->GetArrayLength(env, params);

	argv = (char **) malloc((argc + 1) * sizeof(*argv));

	for (int i = 0; i < argc; i++) {
        jstring string = (jstring)((*env)->GetObjectArrayElement(env, params, i));
		const char *param_str = (*env)->GetStringUTFChars(env, string, 0);
		int length = strlen(param_str)+1;
        argv[i] = (char *) malloc(length * sizeof(char));
		strcpy(argv[i], param_str);
		(*env)->ReleaseStringUTFChars(env, string, param_str);
	}

	//XXX: Do not remove
	argv[argc] = NULL;

	limbo_log_emit("limbo: starting vm", (int) strlen("limbo: starting vm"));
    started = 1;

    //LOAD LIB
	const char *lib_filename_str = NULL;
	if (lib_filename!= NULL)
		lib_filename_str = (*env)->GetStringUTFChars(env, lib_filename, 0);
    const char *lib_path_str = NULL;
    if (lib_path != NULL)
        lib_path_str = (*env)->GetStringUTFChars(env, lib_path, 0);

	if (handle == NULL) {
		handle = loadLib(lib_filename_str, lib_path_str);
	}

	if (!handle) {
		sprintf(res_msg, "Error opening lib: %s :%s", lib_path_str, dlerror());
		LOGV("%s", res_msg);
		limbo_log_emit(res_msg, (int) strlen(res_msg));
		return (*env)->NewStringUTF(env, res_msg);
	}

	/* Apply the frequency readout switch now: the setting is only read when
	   a block is translated, so it must be in place before qemu_init(). */
	guest_freq_sync();

	/* The activity hands the Surface over in surfaceCreated(), which runs
	 * before the VM is started, so libqemu is still unmapped at that point
	 * and limbo_display_apply() had nowhere to send it.  Replay it now. */
	limbo_display_apply();

	setup_jni(env, thiz, storage_dir, base_dir);
    set_qemu_var(env, thiz, "limbo_sdl_scale_hint", sdl_scale_hint);

	typedef void (*main_t)(int argc, char **argv, char **envp);
    typedef void (*qemu_main_loop_t)();
	typedef void (*qemu_cleanup_t)();

    qemu_main_loop_t qemu_main_loop = NULL;
    qemu_cleanup_t qemu_cleanup = NULL;

	dlerror();
	main_t qemu_main = (main_t) dlsym(handle, "qemu_init");
	const char *dlsym_error = dlerror();
	if (dlsym_error) { //older versions of qemu
		LOGE("Cannot find qemu symbol 'qemu_init' trying 'main': %s\n", dlsym_error);
	    qemu_main = (main_t) dlsym(handle, "main");
	    dlsym_error = dlerror();
	    if (dlsym_error) {
        	LOGE("Cannot find qemu symbol 'qemu_init' or 'main': %s\n", dlsym_error);
        	dlclose(handle);
        	handle = NULL;
        	return (*env)->NewStringUTF(env, dlsym_error);
        }
        limbo_log_begin(argc, argv);
        qemu_main(argc, argv, NULL);
        limbo_log_emit("limbo: qemu stopped", (int) strlen("limbo: qemu stopped"));
        limbo_log_stop();
    } else { // new versions of qemu
        qemu_main_loop = (qemu_main_loop_t) dlsym(handle, "qemu_main_loop");
	    dlsym_error = dlerror();
	    if (dlsym_error) {
        	LOGE("Cannot find qemu symbol 'qemu_main_loop': %s\n", dlsym_error);
        	dlclose(handle);
        	handle = NULL;
        	return (*env)->NewStringUTF(env, dlsym_error);
        }

        qemu_cleanup = (qemu_cleanup_t) dlsym(handle, "qemu_cleanup");
	    dlsym_error = dlerror();
	    if (dlsym_error) {
        	LOGE("Cannot find qemu symbol 'qemu_cleanup': %s\n", dlsym_error);
        	dlclose(handle);
        	handle = NULL;
        	return (*env)->NewStringUTF(env, dlsym_error);
        }

        limbo_log_begin(argc, argv);
        qemu_main(argc, argv, NULL);
        qemu_main_loop();
        qemu_cleanup();
        limbo_log_emit("limbo: qemu stopped", (int) strlen("limbo: qemu stopped"));
        limbo_log_stop();
	}

	sprintf(res_msg, "Closing lib: %s", lib_path_str);
	LOGV("%s", res_msg);
	dlclose(handle);
	handle = NULL;
	started = 0;

    (*env)->ReleaseStringUTFChars(env, lib_path, lib_path_str);

	sprintf(res_msg, "VM shutdown");
	LOGV("%s", res_msg);
    return (*env)->NewStringUTF(env, res_msg);
}


JNIEXPORT jstring JNICALL Java_com_max2idea_android_limbo_jni_VMExecutor_stop(
		JNIEnv* env, jobject thiz, jint jint_restart) {
	char res_msg[MSG_BUFSIZE + 1] = { 0 };

	int restart_int = jint_restart;

    if(restart_int) {
        typedef void (*reset_vm_t)(int);
        dlerror();
        reset_vm_t qemu_system_reset_request = (reset_vm_t) dlsym(handle, "qemu_system_reset_request");
        const char *dlsym_error = dlerror();
        if (dlsym_error) {
            LOGE("Cannot load symbol 'qemu_system_reset_request': %s\n", dlsym_error);
            return (*env)->NewStringUTF(env, res_msg);
        }
        qemu_system_reset_request(6); //SHUTDOWN_CAUSE_GUEST_RESET
        sprintf(res_msg, "VM Restart Request");
    } else {
        typedef void (*stop_vm_t)(int);
        dlerror();
        stop_vm_t qemu_system_shutdown_request = (stop_vm_t) dlsym(handle, "qemu_system_shutdown_request");
        const char *dlsym_error = dlerror();
        if (dlsym_error) {
            LOGE("Cannot load symbol 'qemu_system_shutdown_request': %s\n", dlsym_error);
            return (*env)->NewStringUTF(env, res_msg);
        }
        qemu_system_shutdown_request(3); //SHUTDOWN_CAUSE_HOST_SIGNAL
        sprintf(res_msg, "VM Stop Request");
	}

	LOGV("%s", res_msg);

	started = restart_int;

	return (*env)->NewStringUTF(env, res_msg);
}

/* ------------------------------------------------------------------------ *
 * Guest CPU frequency readout.
 *
 * libqemu keeps a per-vCPU instruction counter that the generated code
 * bumps at the entry of every translation block (chained blocks included).
 * limbo_cpu_freq_total() sums them; instructions per microsecond is
 * numerically MHz, so the sample below needs no scaling.  Java divides by
 * the core count for a per-core figure.
 * ------------------------------------------------------------------------ */

static uint64_t guest_freq_last_insns;
static int64_t guest_freq_last_us;
static int guest_freq_last_mhz;

/* Requested switch state, and what the currently loaded QEMU library has
   actually been told.  The activity sets the switch while it is being
   created, but libqemu is only dlopen()ed when the VM itself starts, so a
   request that arrives too early has to be replayed later. */
static int guest_freq_wanted = -1;
static void *guest_freq_applied_handle;
static int guest_freq_applied_on = -1;

static void guest_freq_sync(void) {
    typedef void (*limbo_freq_set_t)(int);
    limbo_freq_set_t set_fn;

    if (handle == NULL || guest_freq_wanted < 0)
        return;
    if (handle == guest_freq_applied_handle
            && guest_freq_wanted == guest_freq_applied_on)
        return;

    set_fn = (limbo_freq_set_t) dlsym(handle, "limbo_cpu_freq_set");
    if (set_fn == NULL)
        return;

    set_fn(guest_freq_wanted);
    guest_freq_applied_handle = handle;
    guest_freq_applied_on = guest_freq_wanted;

    /* A fresh library means a fresh VM: its counters start at zero, so the
       sampling baseline has to be dropped as well. */
    guest_freq_last_insns = 0;
    guest_freq_last_us = 0;
    guest_freq_last_mhz = 0;
}

/* Report the first few samples so a device log shows the counter growing
   and the computed figure; on == -1 means the runtime has no accounting
   (the 2.9.1 library is prebuilt and was never instrumented). */
static void guest_freq_report(uint64_t total, int mhz) {
    static int n;
    int on = -1;
    int *on_p;

    if (n >= 8 || handle == NULL)
        return;

    on_p = (int *) dlsym(handle, "limbo_cpu_freq_on");
    if (on_p != NULL)
        on = *on_p;

    fprintf(stderr, "limbo-freq: n=%d want=%d on=%d total=%llu mhz=%d\n",
            n, guest_freq_wanted, on, (unsigned long long)total, mhz);
    n++;
}

JNIEXPORT void JNICALL
Java_com_max2idea_android_limbo_jni_VMExecutor_setGuestCpuFreqEnabled(
        JNIEnv *env, jclass clazz, jboolean on) {
    guest_freq_wanted = on ? 1 : 0;
    guest_freq_applied_on = -1;
    guest_freq_applied_handle = NULL;

    guest_freq_last_insns = 0;
    guest_freq_last_us = 0;
    guest_freq_last_mhz = 0;

    guest_freq_sync();
}

JNIEXPORT jint JNICALL
Java_com_max2idea_android_limbo_jni_VMExecutor_getGuestCpuMhz(
        JNIEnv *env, jclass clazz) {
    uint64_t total = 0;
    struct timespec ts;
    int64_t now_us;

    /* The library handle only appears once the VM has been started, which
       happens after the activity asked for the readout. */
    guest_freq_sync();

    if (handle == NULL)
        return 0;

    typedef uint64_t (*limbo_freq_total_t)(void);
    limbo_freq_total_t total_fn =
            (limbo_freq_total_t) dlsym(handle, "limbo_cpu_freq_total");

    if (total_fn == NULL)
        return 0;

    total = total_fn();

    clock_gettime(CLOCK_MONOTONIC, &ts);
    now_us = (int64_t)ts.tv_sec * 1000000 + ts.tv_nsec / 1000;

    if (guest_freq_last_us != 0 && now_us > guest_freq_last_us
            && total >= guest_freq_last_insns) {
        uint64_t delta = total - guest_freq_last_insns;
        guest_freq_last_mhz =
                (int)(delta / (uint64_t)(now_us - guest_freq_last_us));
    }
    guest_freq_last_us = now_us;
    guest_freq_last_insns = total;

    guest_freq_report(total, guest_freq_last_mhz);
    return guest_freq_last_mhz;
}

// JNI End
