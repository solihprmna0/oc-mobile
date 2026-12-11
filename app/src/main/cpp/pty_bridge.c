#include <jni.h>
#include <stdint.h>
#include <pty.h>
#include <termios.h>
#include <sys/ioctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <sys/stat.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>

#define LOG_TAG "ocmp_pty"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

/*
 * LocalPty JNI bridge.
 *
 * The Kotlin side declares *instance* native methods on
 * ai.opencode.mobilepro.terminal.LocalPty:
 *   nativeCreate(String cwd, String[] env, int rows, int cols): long
 *   nativeResize(long handle, int rows, int cols): boolean
 *   nativeWrite(long handle, byte[] data): int
 *   nativeRead(long handle, int maxBytes): byte[]
 *   nativeClose(long handle): boolean
 *   nativeIsAlive(long handle): boolean
 *   nativePid(long handle): int
 *   nativeWait(long handle): int
 *
 * nativeCreate forks /system/bin/sh attached to a fresh pty slave (as its
 * controlling terminal, via openpty + setsid + opening the slave) and returns
 * the address of a heap-allocated session struct cast to jlong. Callers must
 * pass that handle back verbatim; nativeClose frees it.
 */

struct pty_session {
    pid_t pid;
    int master_fd;
    volatile int exited;
    int exit_status; /* raw waitpid status, valid once exited != 0 */
};

static struct pty_session *to_session(jlong handle) {
    return (struct pty_session *)(uintptr_t)handle;
}

/* Reap the child without blocking if it has exited; record its status. */
static void reap_if_done(struct pty_session *s) {
    if (s == NULL || s->exited) return;
    int status = 0;
    pid_t r = waitpid(s->pid, &status, WNOHANG);
    if (r == s->pid || r == -1) {
        s->exit_status = status;
        s->exited = 1;
    }
}

static int exit_code_from_status(int status) {
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return -WTERMSIG(status);
    return -1;
}

static void throw_io_exception(JNIEnv *env, const char *msg) {
    jclass cls = (*env)->FindClass(env, "java/io/IOException");
    if (cls != NULL) {
        (*env)->ThrowNew(env, cls, msg);
        (*env)->DeleteLocalRef(env, cls);
    }
}

static void throw_illegal_state(JNIEnv *env, const char *msg) {
    jclass cls = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (cls != NULL) {
        (*env)->ThrowNew(env, cls, msg);
        (*env)->DeleteLocalRef(env, cls);
    }
}

/*
 * Parse a Java String[] of "KEY=VALUE" entries into a NULL-terminated
 * char** envp for execve. Returns NULL on allocation failure.
 */
static char **build_envp(JNIEnv *env, jobjectArray envArray) {
    if (envArray == NULL) {
        char **envp = (char **)calloc(1, sizeof(char *));
        return envp;
    }
    jsize count = (*env)->GetArrayLength(env, envArray);
    if (count < 0) count = 0;
    char **envp = (char **)calloc((size_t)count + 1, sizeof(char *));
    if (envp == NULL) return NULL;
    jsize out = 0;
    for (jsize i = 0; i < count; i++) {
        jobject item = (*env)->GetObjectArrayElement(env, envArray, i);
        if (item == NULL) continue;
        jstring js = (jstring)item;
        const char *utf = (*env)->GetStringUTFChars(env, js, NULL);
        if (utf == NULL) {
            (*env)->DeleteLocalRef(env, item);
            continue;
        }
        char *copy = strdup(utf);
        (*env)->ReleaseStringUTFChars(env, js, utf);
        (*env)->DeleteLocalRef(env, item);
        if (copy == NULL) continue;
        envp[out++] = copy;
    }
    envp[out] = NULL;
    return envp;
}

static void free_envp(char **envp) {
    if (envp == NULL) return;
    for (int i = 0; envp[i] != NULL; i++) free(envp[i]);
    free(envp);
}

JNIEXPORT jlong JNICALL
Java_ai_opencode_mobilepro_terminal_LocalPty_nativeCreate(
    JNIEnv *env, jobject thiz, jstring cwd, jobjectArray envArray,
    jint rows, jint cols) {
    (void)thiz;

    const char *cwd_utf = NULL;
    if (cwd != NULL) cwd_utf = (*env)->GetStringUTFChars(env, cwd, NULL);
    const char *cwd_path = (cwd_utf != NULL && cwd_utf[0] != '\0') ? cwd_utf : ".";

    char **envp = build_envp(env, envArray);
    if (envp == NULL) {
        if (cwd_utf != NULL) (*env)->ReleaseStringUTFChars(env, cwd, cwd_utf);
        throw_io_exception(env, "nativeCreate: out of memory");
        return 0;
    }

    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
    ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);
    ws.ws_xpixel = 0;
    ws.ws_ypixel = 0;

    int master_fd = -1;
    int slave_fd = -1;
    char slave_name[256];
    slave_name[0] = '\0';

    /* openpty sets up raw-ish termios defaults via NULL termios; we pass a
       sane cooked-mode termios so echo/canonical editing works like a
       normal terminal. */
    struct termios tio;
    memset(&tio, 0, sizeof(tio));
    tio.c_iflag = BRKINT | ICRNL | IXON | IMAXBEL;
    tio.c_oflag = OPOST | ONLCR;
    tio.c_cflag = CS8 | CREAD | CLOCAL;
    tio.c_lflag = ICANON | ECHO | ECHOE | ECHOK | ISIG | IEXTEN;
    tio.c_line = 0;
    tio.c_cc[VINTR] = 3;
    tio.c_cc[VERASE] = 127;
    tio.c_cc[VKILL] = 21;
    tio.c_cc[VEOF] = 4;
    tio.c_cc[VTIME] = 0;
    tio.c_cc[VMIN] = 1;
    tio.c_cc[VSTART] = 17;
    tio.c_cc[VSTOP] = 19;
    tio.c_cc[VSUSP] = 26;
    cfsetispeed(&tio, B38400);
    cfsetospeed(&tio, B38400);

    if (openpty(&master_fd, &slave_fd, slave_name, &tio, &ws) != 0) {
        LOGE("openpty failed: errno=%d", errno);
        free_envp(envp);
        if (cwd_utf != NULL) (*env)->ReleaseStringUTFChars(env, cwd, cwd_utf);
        throw_io_exception(env, "nativeCreate: openpty failed");
        return 0;
    }

    pid_t pid = fork();
    if (pid < 0) {
        LOGE("fork failed: errno=%d", errno);
        close(master_fd);
        close(slave_fd);
        free_envp(envp);
        if (cwd_utf != NULL) (*env)->ReleaseStringUTFChars(env, cwd, cwd_utf);
        throw_io_exception(env, "nativeCreate: fork failed");
        return 0;
    }

    if (pid == 0) {
        /* ---- child: become session leader with the slave as ctty ---- */
        close(master_fd);
        if (setsid() < 0) _exit(127);

        /* Acquire the slave as controlling terminal. Opening it after
           setsid() makes it the ctty on Linux/Android. */
        int tty_fd = open(slave_name, O_RDWR);
        if (tty_fd < 0) {
            if (slave_fd >= 0) tty_fd = slave_fd;
            else _exit(127);
        }
        /* TIOCSCTTY is belt-and-braces if the open did not claim it. */
        ioctl(tty_fd, TIOCSCTTY, 0);

        dup2(tty_fd, STDIN_FILENO);
        dup2(tty_fd, STDOUT_FILENO);
        dup2(tty_fd, STDERR_FILENO);
        if (tty_fd > STDERR_FILENO) close(tty_fd);
        if (slave_fd > STDERR_FILENO) close(slave_fd);

        if (chdir(cwd_path) != 0) {
            /* Fall back to HOME, then root; failure to chdir anywhere is
               still better than exiting — the shell starts in "/". */
            const char *home = getenv("HOME");
            if (home != NULL && chdir(home) != 0) chdir("/");
        }

        /* Reset signals to default (the app may have them blocked/ignored). */
        signal(SIGPIPE, SIG_DFL);
        signal(SIGINT, SIG_DFL);
        signal(SIGQUIT, SIG_DFL);
        signal(SIGHUP, SIG_DFL);
        signal(SIGTSTP, SIG_DFL);
        signal(SIGTTIN, SIG_DFL);
        signal(SIGTTOU, SIG_DFL);
        signal(SIGCHLD, SIG_DFL);

        char *argv[2];
        argv[0] = "/system/bin/sh";
        argv[1] = NULL;
        execve("/system/bin/sh", argv, envp);
        /* Fallbacks if /system/bin/sh is somehow unavailable */
        execvp("sh", argv);
        _exit(127);
    }

    /* ---- parent ---- */
    close(slave_fd);
    reap_if_done(NULL); /* no-op; keeps -Wunused quiet on some toolchains */
    free_envp(envp);
    if (cwd_utf != NULL) (*env)->ReleaseStringUTFChars(env, cwd, cwd_utf);

    /* Non-blocking master reads. */
    int flags = fcntl(master_fd, F_GETFL, 0);
    if (flags >= 0) fcntl(master_fd, F_SETFL, flags | O_NONBLOCK);

    struct pty_session *s = (struct pty_session *)calloc(1, sizeof(*s));
    if (s == NULL) {
        close(master_fd);
        kill(pid, SIGKILL);
        waitpid(pid, NULL, 0);
        throw_io_exception(env, "nativeCreate: out of memory");
        return 0;
    }
    s->pid = pid;
    s->master_fd = master_fd;
    s->exited = 0;
    s->exit_status = 0;
    return (jlong)(intptr_t)s;
}

JNIEXPORT jboolean JNICALL
Java_ai_opencode_mobilepro_terminal_LocalPty_nativeResize(
    JNIEnv *env, jobject thiz, jlong handle, jint rows, jint cols) {
    (void)env; (void)thiz;
    struct pty_session *s = to_session(handle);
    if (s == NULL || s->master_fd < 0) return JNI_FALSE;
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
    ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);
    if (ioctl(s->master_fd, TIOCSWINSZ, &ws) != 0) return JNI_FALSE;
    /* The line discipline sends SIGWINCH to the foreground pgrp itself. */
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_ai_opencode_mobilepro_terminal_LocalPty_nativeWrite(
    JNIEnv *env, jobject thiz, jlong handle, jbyteArray data) {
    (void)thiz;
    struct pty_session *s = to_session(handle);
    if (s == NULL || s->master_fd < 0 || data == NULL) return -1;
    reap_if_done(s);
    if (s->exited) return -1;

    jsize len = (*env)->GetArrayLength(env, data);
    if (len <= 0) return 0;
    jbyte *buf = (*env)->GetByteArrayElements(env, data, NULL);
    if (buf == NULL) return -1;

    /* Write in full, tolerating EAGAIN with a short poll (master reads are
       non-blocking, writes are blocking-mode on the fd flags we set only
       O_NONBLOCK for reads — writes to a pty master block until the slave
       consumes; loop anyway for partial writes). */
    size_t off = 0;
    int total = 0;
    while (off < (size_t)len) {
        ssize_t n = write(s->master_fd, (const char *)buf + off, (size_t)len - off);
        if (n > 0) {
            off += (size_t)n;
            total += (int)n;
            continue;
        }
        if (n < 0 && errno == EINTR) continue;
        if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
            /* Brief wait for the slave side to drain. */
            struct timeval tv;
            tv.tv_sec = 0;
            tv.tv_usec = 10000;
            fd_set rfds;
            FD_ZERO(&rfds);
            FD_SET(s->master_fd, &rfds);
            select(s->master_fd + 1, &rfds, NULL, NULL, &tv);
            continue;
        }
        break;
    }
    (*env)->ReleaseByteArrayElements(env, data, buf, JNI_ABORT);
    if (total == 0 && off == 0) return -errno;
    return total;
}

JNIEXPORT jbyteArray JNICALL
Java_ai_opencode_mobilepro_terminal_LocalPty_nativeRead(
    JNIEnv *env, jobject thiz, jlong handle, jint maxBytes) {
    (void)thiz;
    jclass cls = (*env)->FindClass(env, "[B");
    jbyteArray empty = (*env)->NewByteArray(env, 0);
    if (cls != NULL) (*env)->DeleteLocalRef(env, cls);
    struct pty_session *s = to_session(handle);
    if (s == NULL || s->master_fd < 0 || maxBytes <= 0) return empty;
    reap_if_done(s);

    int cap = maxBytes;
    if (cap > 65536) cap = 65536;
    char *tmp = (char *)malloc((size_t)cap);
    if (tmp == NULL) return empty;

    ssize_t n;
    do {
        n = read(s->master_fd, tmp, (size_t)cap);
    } while (n < 0 && errno == EINTR);

    if (n <= 0) {
        /* EAGAIN: nothing pending. 0/EIO: slave closed (child exited). */
        if (n == 0 || errno == EIO) {
            /* Mark exited if the child has really gone (best effort). */
            reap_if_done(s);
        }
        free(tmp);
        return empty;
    }

    jbyteArray out = (*env)->NewByteArray(env, (jsize)n);
    if (out != NULL) {
        (*env)->SetByteArrayRegion(env, out, 0, (jsize)n, (const jbyte *)tmp);
    }
    free(tmp);
    return out != NULL ? out : empty;
}

JNIEXPORT jboolean JNICALL
Java_ai_opencode_mobilepro_terminal_LocalPty_nativeClose(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)env; (void)thiz;
    struct pty_session *s = to_session(handle);
    if (s == NULL) return JNI_FALSE;
    reap_if_done(s);
    if (s->master_fd >= 0) {
        close(s->master_fd);
        s->master_fd = -1;
    }
    if (s->pid > 0 && !s->exited) {
        /* Closing the master SIGHUPs the session leader (the shell). Give
           it a moment, then escalate. */
        kill(s->pid, SIGHUP);
        int status = 0;
        int waited_ms;
        pid_t r = 0;
        for (waited_ms = 0; waited_ms < 200; waited_ms += 10) {
            r = waitpid(s->pid, &status, WNOHANG);
            if (r == s->pid || r == -1) break;
            usleep(10000);
        }
        if (r == 0) {
            kill(s->pid, SIGTERM);
            for (waited_ms = 0; waited_ms < 200; waited_ms += 10) {
                r = waitpid(s->pid, &status, WNOHANG);
                if (r == s->pid || r == -1) break;
                usleep(10000);
            }
        }
        if (r == 0) {
            kill(s->pid, SIGKILL);
            waitpid(s->pid, &status, 0);
            r = s->pid;
        }
        if (r == s->pid || r == -1) {
            s->exit_status = status;
            s->exited = 1;
        }
    }
    free(s);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_ai_opencode_mobilepro_terminal_LocalPty_nativeIsAlive(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)env; (void)thiz;
    struct pty_session *s = to_session(handle);
    if (s == NULL || s->pid <= 0) return JNI_FALSE;
    reap_if_done(s);
    return s->exited ? JNI_FALSE : JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_ai_opencode_mobilepro_terminal_LocalPty_nativePid(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)env; (void)thiz;
    struct pty_session *s = to_session(handle);
    if (s == NULL) return 0;
    return (jint)s->pid;
}

JNIEXPORT jint JNICALL
Java_ai_opencode_mobilepro_terminal_LocalPty_nativeWait(
    JNIEnv *env, jobject thiz, jlong handle) {
    (void)env; (void)thiz;
    struct pty_session *s = to_session(handle);
    if (s == NULL || s->pid <= 0) {
        throw_illegal_state(env, "nativeWait: invalid handle");
        return -1;
    }
    reap_if_done(s);
    if (!s->exited) {
        int status = 0;
        pid_t r;
        do {
            r = waitpid(s->pid, &status, 0);
        } while (r < 0 && errno == EINTR);
        if (r == s->pid) {
            s->exit_status = status;
            s->exited = 1;
        } else {
            return -1;
        }
    }
    return (jint)exit_code_from_status(s->exit_status);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)vm; (void)reserved;
    return JNI_VERSION_1_6;
}
