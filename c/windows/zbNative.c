#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include "runtime_guard.h"

HMODULE hOrig = NULL;

/* Must match MOD_ID in java/build.gradle and ModIdentity.JAR_NAME (see doc/RENAME.md). */
#define ZB_JAR "KRLZomBud.jar"
// Total payload capacity, including the JAR prefix and trailing NUL.
#define AGENT_OPTIONS_MAX 4096

// Minimal DllMain to prevent CRT initialization
BOOL WINAPI DllMain(HINSTANCE hinstDLL, DWORD fdwReason, LPVOID lpvReserved) {
    (void)hinstDLL;
    (void)fdwReason;
    (void)lpvReserved;
    return TRUE;
}

int  (*pAgent_OnAttach)(void*, char*, void*) = NULL;
int  (*pAgent_OnLoad)(void*, char*, void*)   = NULL;
void (*pAgent_OnUnload)(void*)               = NULL;

static void clear_agent_callbacks(void) {
    pAgent_OnAttach = NULL;
    pAgent_OnLoad = NULL;
    pAgent_OnUnload = NULL;
}

/* Through the guard's writer: stderr via WriteFile (a pipe or file works, not only a console), else the debugger. */
void write_msg(const char* msg) {
    guard_write(msg);
}

void init_instrument_dll() {
    union {
        FARPROC raw;
        int (*entry)(void*, char*, void*);
        void (*unload)(void*);
    } proc;
    if (hOrig) return; // already loaded

    /* A failed retry must never reuse callbacks from an earlier library load. */
    clear_agent_callbacks();
    hOrig = load_runtime_instrument();

    if (!hOrig) {
        write_msg("[zbNative] Failed to load instrument.dll\n");
        return;
    }

    proc.raw = GetProcAddress(hOrig, "Agent_OnAttach");
    pAgent_OnAttach = proc.entry;
    proc.raw = GetProcAddress(hOrig, "Agent_OnLoad");
    pAgent_OnLoad = proc.entry;
    proc.raw = GetProcAddress(hOrig, "Agent_OnUnload");
    pAgent_OnUnload = proc.unload;
    if (!pAgent_OnAttach || !pAgent_OnLoad || !pAgent_OnUnload) {
        guard_fail("ZB_GUARD_AGENT_EXPORTS", "Active runtime instrument.dll lacks agent exports.", runtimeInstrumentPath);
        FreeLibrary(hOrig);
        hOrig = NULL;
        clear_agent_callbacks();
    }
}

int build_agent_options(const char* tail, char* out, int outSize) {
    int jarLen = lstrlenA(ZB_JAR);
    int tailLen = tail == NULL ? 0 : lstrlenA(tail);
    int needsArgs = tailLen > 0;
    int totalLen = jarLen + (needsArgs ? 1 + tailLen : 0);

    if (totalLen + 1 > outSize) {
        write_msg("[zbNative] Error: agent options are too long\n");
        return 0;
    }

    lstrcpyA(out, ZB_JAR);
    if (needsArgs) {
        out[jarLen] = '=';
        lstrcpyA(out + jarLen + 1, tail);
    }
    return 1;
}

/* Keep the larger option buffer off the stack in this CRT-free loader. */
int invoke_agent(int (*entry)(void*, char*, void*), void* jvm, char* tail, void* reserved) {
    int result = -1;
    char* agentOptions = HeapAlloc(GetProcessHeap(), 0, AGENT_OPTIONS_MAX);
    if (!agentOptions) {
        write_msg("[zbNative] Error: cannot allocate agent options\n");
        return -1;
    }
    if (build_agent_options(tail, agentOptions, AGENT_OPTIONS_MAX))
        result = entry(jvm, agentOptions, reserved);
    HeapFree(GetProcessHeap(), 0, agentOptions);
    return result;
}

__declspec(dllexport) int Agent_OnLoad(void* jvm, char* tail, void* reserved) {
    if (hOrig == NULL) {
        init_instrument_dll();
    }
    if (!pAgent_OnLoad) {
        return -1;
    }

    /* Self-updating is disabled: the loader never swaps in a pending "<jar>.new" file
     * (see SelfUpdater.java). Updates are installed manually until KRL ZomBud has its own release signing. */

    return invoke_agent(pAgent_OnLoad, jvm, tail, reserved);
}

__declspec(dllexport) int Agent_OnAttach(void* jvm, char* args, void* reserved) {
    if (hOrig == NULL) {
        init_instrument_dll();
    }
    if (!pAgent_OnAttach) {
        return -1;
    }

    return invoke_agent(pAgent_OnAttach, jvm, args, reserved);
}

__declspec(dllexport) void Agent_OnUnload(void* jvm) {
    if (hOrig == NULL) {
        clear_agent_callbacks();
        return;
    }
    if (pAgent_OnUnload) {
        pAgent_OnUnload(jvm);
    }

    /* Release our instrumentation handle; runtimeJava stays held until process exit. */
    FreeLibrary(hOrig);
    hOrig = NULL;
    clear_agent_callbacks();
}
