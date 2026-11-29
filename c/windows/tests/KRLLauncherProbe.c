/* KRLLauncher.exe pure helpers: argv[0] skipping, CreateProcess quoting, the launcher command line and the
 * status file. Builds one console executable that includes ../krlLauncher.c (without its entry point):
 *     x86_64-w64-mingw32-gcc -municode -o KRLLauncherProbe.exe KRLLauncherProbe.c -lshell32
 * Exit 0 = pass; otherwise the number of the failed check. */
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

int wmain(void) {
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
        DeleteFileW(file);
        check(!krl_status_handled(file), 44, "missing");
    }

    printf(failures ? "KRLLauncherProbe: FAILED\n" : "KRLLauncherProbe: all checks passed\n");
    return failures;
}
