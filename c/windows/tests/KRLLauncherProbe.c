/* KRLLauncher.exe helpers: argv[0] skipping, CreateProcess quoting, the launcher command line, the status file and
 * the wait for the launcher (first-status timeout). Builds one console executable that includes ../krlLauncher.c
 * (without its entry point):
 *     x86_64-w64-mingw32-gcc -municode -o KRLLauncherProbe.exe KRLLauncherProbe.c -lshell32
 * Exit 0 = pass; otherwise the number of the failed check.
 * The wait checks start this same executable as a fake launcher ("--fake <mode> <status file>"), with
 * CREATE_NO_WINDOW: no window, no JVM. */
#define KRL_LAUNCHER_NO_MAIN
#include "../krlLauncher.c"
#include <stdio.h>

static int failures;

static void check(int ok, int id, const char *what) {
    if (!ok) {
        printf("FAIL %d: %s\n", id, what);
        if (!failures) failures = id;
    }
}

/* krl_append_quoted(arg) must parse back to exactly arg. */
static void roundtrip(const WCHAR *arg, int id) {
    WCHAR line[1024] = L"prog.exe ";
    int argc = 0;
    LPWSTR *argv;
    krl_append_quoted(line, 1024, arg);
    argv = CommandLineToArgvW(line, &argc);
    check(argv && argc == 2 && lstrcmpW(argv[1], arg) == 0, id, "quoting round trip");
    if (argv) LocalFree(argv);
}

/* Writes text to path (replacing it), as Launcher.fileStatus does. */
static void write_file(const WCHAR *path, const char *text) {
    DWORD w;
    HANDLE h = CreateFileW(path, GENERIC_WRITE, FILE_SHARE_READ, NULL, CREATE_ALWAYS, 0, NULL);
    if (h == INVALID_HANDLE_VALUE) return;
    WriteFile(h, text, (DWORD)lstrlenA(text), &w, NULL);
    CloseHandle(h);
}

/* The fake launcher. hang: no status, its pid in <status>.pid, sleeps; ui-late: "ui", sleeps past the timeout,
 * "started", exit 7; silent-exit: no status, exit 3; starting: "starting", exit 5; ui-exit: "ui", exit 4. */
static int fake_launcher(const WCHAR *mode, const WCHAR *status) {
    if (lstrcmpW(mode, L"hang") == 0) {
        WCHAR pidFile[MAX_PATH + 8];
        char pid[16];
        lstrcpyW(pidFile, status);
        lstrcatW(pidFile, L".pid");
        wsprintfA(pid, "%lu", GetCurrentProcessId());
        write_file(pidFile, pid);
        Sleep(60000);
        return 9;
    }
    if (lstrcmpW(mode, L"ui-late") == 0) {
        write_file(status, "ui");
        Sleep(2500);
        write_file(status, "started");
        return 7;
    }
    if (lstrcmpW(mode, L"silent-exit") == 0) return 3;
    if (lstrcmpW(mode, L"starting") == 0) { write_file(status, "starting"); return 5; }
    if (lstrcmpW(mode, L"ui-exit") == 0) { write_file(status, "ui"); return 4; }
    return 99;
}

/* Runs the fake launcher through krl_wait_launcher with a 1 s timeout. */
static int wait_fake(const WCHAR *mode, const WCHAR *status, DWORD *code, ULONGLONG *ms) {
    WCHAR self[MAX_PATH + 1], cmd[3 * MAX_PATH] = L"";
    ULONGLONG t0;
    int handled;
    GetModuleFileNameW(NULL, self, MAX_PATH + 1);
    DeleteFileW(status);
    krl_append_quoted(cmd, 3 * MAX_PATH, self);
    krl_append(cmd, 3 * MAX_PATH, L" --fake ");
    krl_append(cmd, 3 * MAX_PATH, mode);
    krl_append(cmd, 3 * MAX_PATH, L" ");
    krl_append_quoted(cmd, 3 * MAX_PATH, status);
    *code = 12345;
    t0 = GetTickCount64();
    handled = krl_wait_launcher(self, cmd, status, 1000, CREATE_NO_WINDOW, code);
    *ms = GetTickCount64() - t0;
    return handled;
}

int wmain(int argc, WCHAR **argv) {
    if (argc == 4 && lstrcmpW(argv[1], L"--fake") == 0) return fake_launcher(argv[2], argv[3]);
    /* argv[0] skipping: the raw rest is passed on untouched */
    check(lstrcmpW(krl_skip_argv0(L"\"C:\\K R L\\KRLLauncher.exe\" \"D:\\P Z\\PZ64.exe\" -debug"),
                   L"\"D:\\P Z\\PZ64.exe\" -debug") == 0, 1, "quoted argv0");
    check(lstrcmpW(krl_skip_argv0(L"C:\\KRL\\KRLLauncher.exe   D:\\PZ\\PZ64.exe"), L"D:\\PZ\\PZ64.exe") == 0, 2,
          "unquoted argv0, extra blanks");
    check(*krl_skip_argv0(L"KRLLauncher.exe") == 0, 3, "no arguments");
    check(lstrcmpW(krl_skip_argv0(L"\"a\\\"b c"), L"b c") == 0, 4, "argv0 ends at the first closing quote");

    /* quoting */
    roundtrip(L"plain", 10);
    roundtrip(L"C:\\Program Files (x86)\\Steam\\steamapps\\common\\ProjectZomboid\\jre64\\bin\\javaw.exe", 11);
    roundtrip(L"C:\\dir with space\\", 12);
    roundtrip(L"say \"hi\"", 13);
    roundtrip(L"a\\\\\"b", 14);
    roundtrip(L"", 15);
    roundtrip(L"tab\there", 16);
    {
        WCHAR out[64] = L"";
        krl_append_quoted(out, 64, L"C:\\nospace\\x.jar");
        check(lstrcmpW(out, L"C:\\nospace\\x.jar") == 0, 17, "no quotes when not needed");
        out[0] = 0;
        check(!krl_append_quoted(out, 4, L"too long"), 18, "capacity respected");
    }

    /* launcher command line: our parts quoted, Steam's rest appended verbatim after -- */
    {
        const WCHAR *rest = L"\"D:\\Steam\\steamapps\\common\\ProjectZomboid\\ProjectZomboid64.exe\" -cachedir=\"E:\\pz data\" -debug";
        WCHAR *cmd = krl_build_launcher_cmdline(L"D:\\P Z\\jre64\\bin\\javaw.exe", L"C:\\KRL\\KRLLauncher.jar",
                                                L"C:\\Temp\\krl1.tmp", rest);
        int argc = 0;
        LPWSTR *argv = cmd ? CommandLineToArgvW(cmd, &argc) : NULL;
        check(cmd != NULL, 20, "built");
        check(argv && argc == 9, 21, "argument count");
        if (argv && argc == 9) {
            check(lstrcmpW(argv[0], L"D:\\P Z\\jre64\\bin\\javaw.exe") == 0, 22, "javaw");
            check(lstrcmpW(argv[1], L"-jar") == 0 && lstrcmpW(argv[2], L"C:\\KRL\\KRLLauncher.jar") == 0, 23, "jar");
            check(lstrcmpW(argv[3], L"--status-file") == 0 && lstrcmpW(argv[4], L"C:\\Temp\\krl1.tmp") == 0, 24, "status");
            check(lstrcmpW(argv[5], L"--") == 0, 25, "separator");
            check(lstrcmpW(argv[6], L"D:\\Steam\\steamapps\\common\\ProjectZomboid\\ProjectZomboid64.exe") == 0, 26, "game exe");
            check(lstrcmpW(argv[7], L"-cachedir=E:\\pz data") == 0 && lstrcmpW(argv[8], L"-debug") == 0, 27, "game args");
        }
        if (cmd) {
            SIZE_T n = (SIZE_T)lstrlenW(cmd), m = (SIZE_T)lstrlenW(rest);
            check(n > m && lstrcmpW(cmd + n - m, rest) == 0, 28, "rest appended byte for byte");
        }
        if (argv) LocalFree(argv);
        krl_free(cmd);
    }
    {
        static WCHAR huge[33000];
        int i;
        for (i = 0; i < 32990; i++) huge[i] = L'x';
        check(krl_build_launcher_cmdline(L"a", L"b", L"c", huge) == NULL, 29, "over the CreateProcess limit");
    }

    /* dirname */
    {
        WCHAR a[64] = L"D:\\Steam\\PZ\\ProjectZomboid64.exe", b[16] = L"C:\\x.exe", c[16] = L"x.exe";
        check(krl_dirname(a) && lstrcmpW(a, L"D:\\Steam\\PZ") == 0, 30, "dirname");
        check(krl_dirname(b) && lstrcmpW(b, L"C:\\") == 0, 31, "dirname keeps drive root");
        check(!krl_dirname(c), 32, "no folder");
    }

    /* status file */
    {
        WCHAR dir[MAX_PATH + 1], file[MAX_PATH + 1];
        HANDLE h;
        DWORD w;
        GetTempPathW(MAX_PATH + 1, dir);
        GetTempFileNameW(dir, L"krp", 0, file);
        check(!krl_status_handled(file), 40, "empty = launcher failed");
        h = CreateFileW(file, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS, 0, NULL);
        WriteFile(h, "started", 7, &w, NULL);
        CloseHandle(h);
        check(krl_status_handled(file), 41, "started");
        h = CreateFileW(file, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS, 0, NULL);
        WriteFile(h, "cancelled", 9, &w, NULL);
        CloseHandle(h);
        check(krl_status_handled(file), 42, "cancelled");
        h = CreateFileW(file, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS, 0, NULL);
        WriteFile(h, "start", 5, &w, NULL);
        CloseHandle(h);
        check(!krl_status_handled(file), 43, "anything else");
        write_file(file, "starting");
        check(krl_status_handled(file), 45, "starting counts as handled (never start the game twice)");
        write_file(file, "ui");
        check(!krl_status_handled(file) && krl_status_read(file) == KRL_STATUS_ALIVE, 46, "ui = alive, not handled");
        write_file(file, "");
        check(krl_status_read(file) == KRL_STATUS_NONE, 47, "empty = no status yet");
        DeleteFileW(file);
        check(!krl_status_handled(file), 44, "missing");
        check(krl_status_read(file) == KRL_STATUS_NONE, 48, "missing = no status yet");
    }

    /* waiting for the launcher: a fake launcher (this exe), timeout 1 s */
    {
        WCHAR dir[MAX_PATH + 1], status[MAX_PATH + 1], pidFile[MAX_PATH + 8];
        DWORD code;
        ULONGLONG ms;
        int handled;
        GetTempPathW(MAX_PATH + 1, dir);
        GetTempFileNameW(dir, L"krw", 0, status);
        lstrcpyW(pidFile, status);
        lstrcatW(pidFile, L".pid");

        /* no status within the timeout: ended, not handled (=> the stub plays vanilla) */
        handled = wait_fake(L"hang", status, &code, &ms);
        check(!handled, 50, "hung launcher: not handled");
        check(ms >= 900 && ms < 15000, 51, "hung launcher: ended after about the timeout");
        {
            char buf[16] = {0};
            DWORD got = 0, pid;
            HANDLE h = CreateFileW(pidFile, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING, 0, NULL);
            if (h != INVALID_HANDLE_VALUE) { ReadFile(h, buf, 15, &got, NULL); CloseHandle(h); }
            pid = 0;
            for (DWORD i = 0; i < got && buf[i] >= '0' && buf[i] <= '9'; i++) pid = pid * 10 + (DWORD)(buf[i] - '0');
            check(pid != 0, 52, "hung launcher wrote its pid");
            if (pid) {
                HANDLE p = OpenProcess(SYNCHRONIZE, FALSE, pid);
                check(p == NULL || WaitForSingleObject(p, 0) == WAIT_OBJECT_0, 53, "hung launcher was terminated");
                if (p) CloseHandle(p);
            }
            DeleteFileW(pidFile);
        }

        /* "ui" in time, "started" after the timeout: waited for, handled, its exit code */
        handled = wait_fake(L"ui-late", status, &code, &ms);
        check(handled && code == 7, 54, "status in time: waits past the timeout, handled, exit code kept");
        check(ms >= 2000, 55, "status in time: not ended at the timeout");

        /* ended without a status: not handled, right away */
        handled = wait_fake(L"silent-exit", status, &code, &ms);
        check(!handled && ms < 900, 56, "launcher ended without status: not handled, no timeout wait");

        /* "starting": handled even without "started" */
        handled = wait_fake(L"starting", status, &code, &ms);
        check(handled && code == 5, 57, "starting is handled");

        /* only "ui", then ended: not handled */
        handled = wait_fake(L"ui-exit", status, &code, &ms);
        check(!handled, 58, "ui only: not handled");

        /* a launcher that can't start */
        check(!krl_wait_launcher(L"C:\\nonexistent\\krl-no.exe", L"krl-no.exe", status, 1000, CREATE_NO_WINDOW, &code),
              59, "launcher that can't start: not handled");
        DeleteFileW(status);
    }

    printf(failures ? "KRLLauncherProbe: FAILED\n" : "KRLLauncherProbe: all checks passed\n");
    return failures;
}
