/*
 * KRLLauncher.exe: the KRL launcher's native stub (GUI subsystem, no console, no CRT).
 *
 * Steam runs it as the launch option  "<KRL folder>\KRLLauncher.exe" %command%  so it is started as
 *     KRLLauncher.exe <game exe> [args...]
 * It starts the Java launcher on the game's own runtime and waits for it:
 *     <game dir>\jre64\bin\javaw.exe -jar <stub dir>\KRLLauncher.jar --status-file <tmp> -- <original command>
 * The original command is appended exactly as Steam passed it (raw command-line text, no re-quoting).
 * The launcher writes to the status file: "ui" once its window is visible, "starting" just before it starts the
 * game, "started" once the game runs, "cancelled" when the player closed the window. The stub returns the launcher's
 * exit code (the game's).
 *
 * Fail open: when the game folder, jre64 or KRLLauncher.jar is missing, the JVM can't start, the launcher wrote no
 * status within KRL_UI_TIMEOUT_MS (JVM stall, UI deadlock: the stub then ends it), or the launcher ended without
 * "starting", "started" or "cancelled", the stub runs the original command unchanged and waits on it.
 */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <shellapi.h>

#define KRL_TITLE L"KRL ZomBud launcher"

/* How long the launcher has to write its first status (normally "ui", once its window is up) before the stub ends it
 * and plays vanilla. After the first status the stub waits as long as the launcher runs. */
#define KRL_UI_TIMEOUT_MS 30000

/* ---- memory and string helpers (no CRT) ----------------------------------------------------------------------- */

#ifndef KRL_LAUNCHER_NO_MAIN /* the test probe links the CRT, which has its own */
/* The compiler may emit calls to these even without the CRT (struct copies, zeroing loops). */
void *memset(void *dst, int c, SIZE_T n) {
    volatile unsigned char *d = (volatile unsigned char *)dst;
    while (n--) *d++ = (unsigned char)c;
    return dst;
}

void *memcpy(void *dst, const void *src, SIZE_T n) {
    volatile unsigned char *d = (volatile unsigned char *)dst;
    const unsigned char *s = (const unsigned char *)src;
    while (n--) *d++ = *s++;
    return dst;
}
#endif

static WCHAR *krl_alloc(SIZE_T chars) {
    return (WCHAR *)HeapAlloc(GetProcessHeap(), HEAP_ZERO_MEMORY, chars * sizeof(WCHAR));
}

static void krl_free(void *p) {
    if (p) HeapFree(GetProcessHeap(), 0, p);
}

/* Appends src to dst (capacity cap chars incl. NUL). Returns 0 when it doesn't fit. */
static int krl_append(WCHAR *dst, SIZE_T cap, const WCHAR *src) {
    SIZE_T n = (SIZE_T)lstrlenW(dst), m = (SIZE_T)lstrlenW(src);
    if (n + m + 1 > cap) return 0;
    memcpy(dst + n, src, (m + 1) * sizeof(WCHAR));
    return 1;
}

/*
 * The text after argv[0] in a raw command line, leading blanks skipped. argv[0] follows the CRT rule for the
 * program name: up to the closing quote if it starts with one, else up to the first space or tab.
 */
static const WCHAR *krl_skip_argv0(const WCHAR *cmd) {
    const WCHAR *p = cmd;
    if (*p == L'"') {
        p++;
        while (*p && *p != L'"') p++;
        if (*p == L'"') p++;
    } else {
        while (*p && *p != L' ' && *p != L'\t') p++;
    }
    while (*p == L' ' || *p == L'\t') p++;
    return p;
}

/*
 * Appends arg quoted for CreateProcess / CommandLineToArgvW: unchanged when it has no blanks or quotes,
 * else in double quotes with backslashes before a quote (and at the end) doubled and quotes escaped.
 */
static int krl_append_quoted(WCHAR *dst, SIZE_T cap, const WCHAR *arg) {
    const WCHAR *p;
    int needs = (*arg == 0);
    for (p = arg; *p; p++) {
        if (*p == L' ' || *p == L'\t' || *p == L'"' || *p == L'\n' || *p == L'\v') needs = 1;
    }
    if (!needs) return krl_append(dst, cap, arg);
    if (!krl_append(dst, cap, L"\"")) return 0;
    for (p = arg; ; p++) {
        SIZE_T slashes = 0, i;
        while (*p == L'\\') { p++; slashes++; }
        if (*p == 0) {
            for (i = 0; i < slashes * 2; i++) if (!krl_append(dst, cap, L"\\")) return 0;
            break;
        }
        if (*p == L'"') {
            for (i = 0; i < slashes * 2 + 1; i++) if (!krl_append(dst, cap, L"\\")) return 0;
        } else {
            for (i = 0; i < slashes; i++) if (!krl_append(dst, cap, L"\\")) return 0;
        }
        WCHAR one[2] = { *p, 0 };
        if (!krl_append(dst, cap, one)) return 0;
    }
    return krl_append(dst, cap, L"\"");
}

/* Cuts path at its last backslash or slash (keeps "C:\" for a drive root). Returns 0 when there is none. */
static int krl_dirname(WCHAR *path) {
    WCHAR *last = NULL, *p;
    for (p = path; *p; p++) if (*p == L'\\' || *p == L'/') last = p;
    if (!last) return 0;
    if (last == path + 2 && path[1] == L':') last[1] = 0;
    else *last = 0;
    return 1;
}

static int krl_is_file(const WCHAR *path) {
    DWORD a = GetFileAttributesW(path);
    return a != INVALID_FILE_ATTRIBUTES && !(a & FILE_ATTRIBUTE_DIRECTORY);
}

/*
 * The launcher command line. Returns a heap string or NULL (too long / out of memory).
 */
static WCHAR *krl_build_launcher_cmdline(const WCHAR *javaw, const WCHAR *jar, const WCHAR *status, const WCHAR *rest) {
    SIZE_T cap = (SIZE_T)(lstrlenW(javaw) + lstrlenW(jar) + lstrlenW(status)) * 2 + (SIZE_T)lstrlenW(rest) + 64;
    WCHAR *cmd;
    if (cap > 32767) return NULL; /* CreateProcess limit */
    cmd = krl_alloc(cap);
    if (!cmd) return NULL;
    if (krl_append_quoted(cmd, cap, javaw) && krl_append(cmd, cap, L" -jar ") && krl_append_quoted(cmd, cap, jar)
        && krl_append(cmd, cap, L" --status-file ") && krl_append_quoted(cmd, cap, status)
        && krl_append(cmd, cap, L" -- ") && krl_append(cmd, cap, rest)) {
        return cmd;
    }
    krl_free(cmd);
    return NULL;
}

/* What the status file says. */
#define KRL_STATUS_NONE 0    /* missing or empty: the launcher hasn't said anything (yet) */
#define KRL_STATUS_ALIVE 1   /* anything else, e.g. "ui": the launcher is up, but nothing is handled */
#define KRL_STATUS_HANDLED 2 /* "starting" / "started" / "cancelled": the launcher took care of the launch */

static int krl_status_read(const WCHAR *statusFile) {
    char buf[16] = {0};
    DWORD got = 0;
    HANDLE h = CreateFileW(statusFile, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, NULL,
                           OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
    if (h == INVALID_HANDLE_VALUE) return KRL_STATUS_NONE;
    if (!ReadFile(h, buf, sizeof(buf) - 1, &got, NULL)) got = 0;
    CloseHandle(h);
    if (got == 0) return KRL_STATUS_NONE;
    buf[got] = 0;
    if (lstrcmpA(buf, "started") == 0 || lstrcmpA(buf, "cancelled") == 0 || lstrcmpA(buf, "starting") == 0) {
        return KRL_STATUS_HANDLED;
    }
    return KRL_STATUS_ALIVE;
}

/* "starting" / "started" / "cancelled" (the launcher took care of it) => 1; empty, missing or anything else => 0.
 * "starting" counts: the launcher may have started the game even if writing "started" failed, and the stub must
 * never start it a second time. */
static int krl_status_handled(const WCHAR *statusFile) {
    return krl_status_read(statusFile) == KRL_STATUS_HANDLED;
}

/* ---- processes ------------------------------------------------------------------------------------------------ */

/* Starts cmdline (modifiable copy made here). Returns 0 when it couldn't start; then *startError (may be NULL)
 * holds the Windows error, read before anything else can change it. */
static int krl_spawn(const WCHAR *app, const WCHAR *cmdline, DWORD flags, PROCESS_INFORMATION *pi, DWORD *startError) {
    STARTUPINFOW si;
    WCHAR *copy = krl_alloc((SIZE_T)lstrlenW(cmdline) + 1);
    BOOL ok;
    DWORD err;
    if (!copy) {
        if (startError) *startError = ERROR_NOT_ENOUGH_MEMORY;
        return 0;
    }
    lstrcpyW(copy, cmdline);
    memset(&si, 0, sizeof(si));
    si.cb = sizeof(si);
    memset(pi, 0, sizeof(*pi));
    ok = CreateProcessW(app, copy, NULL, NULL, FALSE, flags, NULL, NULL, &si, pi);
    err = ok ? 0 : GetLastError();
    krl_free(copy);
    if (!ok) {
        if (startError) *startError = err;
        return 0;
    }
    CloseHandle(pi->hThread);
    return 1;
}

/* Runs cmdline, waits, stores the exit code. Returns 0 when it couldn't start (see krl_spawn). */
static int krl_run_wait(const WCHAR *app, const WCHAR *cmdline, DWORD *exitCode, DWORD *startError) {
    PROCESS_INFORMATION pi;
    if (!krl_spawn(app, cmdline, 0, &pi, startError)) return 0;
    WaitForSingleObject(pi.hProcess, INFINITE);
    if (!GetExitCodeProcess(pi.hProcess, exitCode)) *exitCode = 1;
    CloseHandle(pi.hProcess);
    return 1;
}

/*
 * Runs the launcher and waits for it. Returns 1 and its exit code when it handled the launch; 0 means: run vanilla.
 * The launcher must write some status within timeoutMs; if it doesn't (hung before its window showed), it is ended.
 * Once any status is there the stub waits as long as the launcher runs. After ending it the status is read once more:
 * a launcher that wrote "starting" at the last moment may have started the game, which must not start twice.
 */
static int krl_wait_launcher(const WCHAR *app, const WCHAR *cmdline, const WCHAR *statusFile, DWORD timeoutMs,
                             DWORD flags, DWORD *exitCode) {
    PROCESS_INFORMATION pi;
    ULONGLONG begin;
    int handled;
    if (!krl_spawn(app, cmdline, flags, &pi, NULL)) return 0;
    begin = GetTickCount64();
    for (;;) {
        ULONGLONG elapsed;
        DWORD slice;
        if (krl_status_read(statusFile) != KRL_STATUS_NONE) {
            WaitForSingleObject(pi.hProcess, INFINITE);
            break;
        }
        elapsed = GetTickCount64() - begin;
        if (elapsed >= timeoutMs) {
            TerminateProcess(pi.hProcess, 1);
            WaitForSingleObject(pi.hProcess, 10000);
            CloseHandle(pi.hProcess);
            handled = krl_status_handled(statusFile);
            if (handled) *exitCode = 0;
            return handled;
        }
        slice = timeoutMs - elapsed < 200 ? (DWORD)(timeoutMs - elapsed) : 200;
        if (WaitForSingleObject(pi.hProcess, slice) == WAIT_OBJECT_0) break; /* ended without a status */
    }
    if (!GetExitCodeProcess(pi.hProcess, exitCode)) *exitCode = 1;
    CloseHandle(pi.hProcess);
    return krl_status_handled(statusFile);
}

/*
 * The original command, unchanged. gameExe (argv[1]) is also passed as the program to run when it names an existing
 * file, so an unquoted path with spaces ("C:\Program Files (x86)\...") can't resolve to C:\Program.exe; otherwise
 * Windows resolves the command line itself, as before.
 */
static DWORD krl_run_vanilla(const WCHAR *gameExe, const WCHAR *rest) {
    DWORD code = 1, err = 0;
    WCHAR *app = krl_alloc(MAX_PATH * 4);
    int started;
    if (app && gameExe) {
        DWORD n = GetFullPathNameW(gameExe, MAX_PATH * 4, app, NULL);
        if (n == 0 || n >= MAX_PATH * 4 || !krl_is_file(app)) app[0] = 0;
    }
    started = krl_run_wait(app && app[0] ? app : NULL, rest, &code, &err);
    krl_free(app);
    if (!started) {
        WCHAR msg[512];
        wsprintfW(msg, L"Could not start the game (Windows error %lu).\n\n%.400ls", err, rest);
        MessageBoxW(NULL, msg, KRL_TITLE, MB_OK | MB_ICONERROR);
        return 1;
    }
    return code;
}

/* Returns 1 and the exit code when the launcher ran and handled the launch; 0 means: run vanilla. */
static int krl_run_launcher(const WCHAR *gameExe, const WCHAR *rest, DWORD *exitCode) {
    WCHAR *javaw = krl_alloc(MAX_PATH * 4), *jar = krl_alloc(MAX_PATH * 4), *status = krl_alloc(MAX_PATH + 1);
    WCHAR tmpDir[MAX_PATH + 1];
    WCHAR *cmd = NULL;
    int handled = 0;
    const SIZE_T cap = MAX_PATH * 4;

    if (!javaw || !jar || !status) goto done;

    /* <game dir>\jre64\bin\javaw.exe */
    {
        DWORD n = GetFullPathNameW(gameExe, (DWORD)cap, javaw, NULL);
        if (n == 0 || n >= cap || !krl_dirname(javaw)) goto done;
    }
    if (!krl_append(javaw, cap, L"\\jre64\\bin\\javaw.exe") || !krl_is_file(javaw)) goto done;

    /* <stub dir>\KRLLauncher.jar */
    {
        DWORD n = GetModuleFileNameW(NULL, jar, (DWORD)cap);
        if (n == 0 || n >= cap) goto done;
    }
    if (!krl_dirname(jar) || !krl_append(jar, cap, L"\\KRLLauncher.jar") || !krl_is_file(jar)) goto done;

    {
        DWORD n = GetTempPathW(MAX_PATH + 1, tmpDir);
        if (n == 0 || n >= MAX_PATH + 1 || !GetTempFileNameW(tmpDir, L"krl", 0, status)) goto done;
    }

    cmd = krl_build_launcher_cmdline(javaw, jar, status, rest);
    if (cmd) handled = krl_wait_launcher(javaw, cmd, status, KRL_UI_TIMEOUT_MS, 0, exitCode);
    DeleteFileW(status);

done:
    krl_free(cmd);
    krl_free(javaw);
    krl_free(jar);
    krl_free(status);
    return handled;
}

#ifndef KRL_LAUNCHER_NO_MAIN
static DWORD krl_main(void) {
    const WCHAR *raw = GetCommandLineW();
    const WCHAR *rest = krl_skip_argv0(raw);
    int argc = 0;
    LPWSTR *argv = CommandLineToArgvW(raw, &argc);
    DWORD code = 1;

    if (!argv || argc < 2 || *rest == 0) {
        MessageBoxW(NULL,
            L"KRLLauncher.exe is started by Steam. Set the game's launch options to:\n\n"
            L"\"<path to>\\KRLLauncher.exe\" %command%",
            KRL_TITLE, MB_OK | MB_ICONINFORMATION);
        if (argv) LocalFree(argv);
        return 2;
    }
    if (!krl_run_launcher(argv[1], rest, &code)) {
        code = krl_run_vanilla(argv[1], rest);
    }
    LocalFree(argv);
    return code;
}

/* Entry point without the CRT (linked with --entry=krl_start). */
void __stdcall krl_start(void) {
    ExitProcess(krl_main());
}
#endif
