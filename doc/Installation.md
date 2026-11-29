# KRL ZomBud Installation Guide

This guide covers installing KRL ZomBud for players who want to use Java mods. KRL ZomBud is a fork of
[ZombieBuddy](https://github.com/zed-0xff/ZombieBuddy) by Zed (see [RENAME.md](RENAME.md)); it does not need
ZombieBuddy installed.

---

## Security Warning

> **⚠️ IMPORTANT**: Unlike Lua mods which run in a sandboxed environment, **Java mods are completely unrestricted** and can execute any code with full system permissions. By installing KRL ZomBud and enabling Java mods, you are granting them the ability to:
> - Access and modify any game files or data
> - Access your file system outside the game directory
> - Perform network operations
> - Execute any Java code without restrictions
>
> **Only install and enable Java mods from sources you trust completely.** Review the source code if available, and be aware that malicious Java mods could potentially harm your system or compromise your data. You install and use Java mods at your own risk.
>
> To mitigate this, KRL ZomBud will **prompt you before loading any new or changed Java mod JAR** (see [Java Mod Approval & Policy](#java-mod-approval--policy) below). No JAR is loaded until you explicitly approve it.
>
> What approvals, signatures and the Steam checks do and don't guarantee: [SecurityModel.md](SecurityModel.md).

---

## Java Mod Approval & Policy

**No JAR will sneak in.** When KRL ZomBud sees a Java mod JAR it hasn't seen before (or a previously-approved JAR whose contents changed), it shows a native dialog with:

- The mod id
- The full path to the JAR
- The file's last-modified date
- The JAR's SHA-256 fingerprint

Nothing is loaded until you click **Yes**. A second dialog asks whether the decision should be **persisted** across game runs or kept **session-only**. Negative answers (deny) can be persisted too, so a mod you explicitly rejected never re-prompts you.

### Where decisions are stored

- **Windows:** `%USERPROFILE%\.krl_zombud\mod_approvals.json`
- **macOS / Linux:** `~/.krl_zombud/mod_approvals.json` (copied from `~/.zombie_buddy` on first start if only that exists)

The file is JSON (with room for future top-level fields). Persisted allow/deny pairs live under `mods` as a nested object: each **mod id** maps to an object of **SHA-256 hex → JSON boolean** (`true` = allow, `false` = deny). To revoke a decision, edit or remove the matching mod/hash under `mods` and restart the game.

### Policy modes

Pass as a `policy=...` agent argument:

| Value        | Behavior                                                                                 |
|--------------|------------------------------------------------------------------------------------------|
| `prompt`     | (default) Ask via a native dialog for each unknown/changed JAR.                          |
| `deny-new`   | Silently skip any JAR that isn't already approved. No dialogs are shown.                 |
| `allow-all`  | Load every JAR without prompting. **Not recommended** - use only in controlled setups.   |

Example launch options:

- Windows: `-agentlib:zbNative=policy=deny-new --`
- macOS / Linux: `-javaagent:KRLZomBud.jar=policy=deny-new --`

The policy is locked during `premain`, before any Java mod is on the classpath, so a later-loading Java mod cannot change it at runtime.

For all available command-line parameters, see [CommandLine.md](CommandLine.md).

---

## Windows native loader requirement

The protected Windows loader requires `GetFileInformationByHandleEx(FileIdInfo)` support for its runtime DLL files. The operating system/filesystem must support the query, and access permissions must permit it. If identity cannot be inspected, including `ERROR_NOT_SUPPORTED`, the guard refuses agent initialization: a native-agent startup fails, or an attach attempt is rejected. There is no reduced-verification fallback or option to bypass this check.

Use Windows 10/11 x64 for the current Project Zomboid target. The native API floor is Windows 8 / Windows Server 2012 for [`FileIdInfo`](https://learn.microsoft.com/en-us/windows/win32/api/minwinbase/ne-minwinbase-file_info_by_handle_class); this is not a promise that the current game/JVM supports those older systems. The [`LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32`](https://learn.microsoft.com/en-us/windows/win32/api/libloaderapi/nf-libloaderapi-loadlibraryexw) flags are available there without a separate update. KB2533623 adds these search flags to some older Windows versions, but does not add `FileIdInfo` support to Windows 7. No `SetDefaultDllDirectories()` call is needed for flags supplied directly to `LoadLibraryExW`; the loader does not change the process-wide search path. Building requires Windows 8-or-newer SDK declarations, or corresponding MinGW-w64 headers, for these APIs.

Keep the complete `[ZB-NATIVE] JVM DLL guard` startup message, including its error code, when reporting a failure. `ZB_GUARD_MODULE_IDENTITY` can mean an unreadable/unsupported identity as well as a different DLL file; it alone is not evidence that a DLL should be deleted. Keep the active runtime DLLs intact.

The message distinguishes a confirmed different physical DLL from `CreateFileW` or `FileIdInfo` failures, and includes `[operation=...] [win32=...]` for Windows API errors. For an open failure, check file paths/read permissions and verify the game runtime. For a query failure, check filesystem support and access permissions; do not delete DLLs based on that failure. Only a confirmed mismatch recommends removing confirmed leftover copies outside the active runtime. Follow the message's link to this section.

Messages go to standard error, including redirected files/pipes. If that handle is unavailable or a write fails, the loader also sends the message to Windows debug output. Capture it with a debugger/debug-output collector before reproducing a start without working stderr. Debug output is not a persistent log and may have no receiver. This fallback does not create a log file or write to the Windows Event Log.

## Windows (Automated Installer)

The easiest way to install KRL ZomBud on Windows is using the automated installer:

1. **Download the latest `KRLZomBudInstaller.exe`** from the [GitHub Releases](https://github.com/Karl3UwU/KRL-ZomBud/releases) page.
2. **Put `zbNative.dll` and `KRLZomBud.jar` next to the installer** (the release download has them together), run it
   and choose **Install KRL ZomBud**.
3. **Choose what launch mode to patch**:
   - **Both**: patches `ProjectZomboid64.json` for Normal Launch and `ProjectZomboid64.bat` for Alternate Launch. It removes an existing ZombieBuddy or KRL ZomBud Steam launch option after showing that change in the confirmation preview, so Normal Launch requests the native agent only once.
   - **Normal Launch**: then choose `ProjectZomboid64.json`, Steam launch options, or both.
   - **Alternate Launch**: patches `ProjectZomboid64.bat`.
4. **Review the confirmation preview**. The installer lists every system change before applying it.
5. **Confirm the changes** if they look correct.

The installer will:

- Detect your Steam and Project Zomboid installation folders.
- Find `zbNative.dll` and `KRLZomBud.jar` next to the installer (or in its `libs\` folder, or in
  `%USERPROFILE%\Zomboid\mods\KRLZomBud\libs`). KRL ZomBud has no Workshop item yet; the upstream ZombieBuddy Workshop
  items are not used.
- Copy `zbNative.dll` and `KRLZomBud.jar` to your game directory, and delete upstream's `ZombieBuddy.jar` and
  `ZombieBuddy.jar.new` there if present.
- Replace an old upstream `-javaagent:ZombieBuddy.jar` hook with `-agentlib:zbNative`, so only one agent starts (see
  [RENAME.md](RENAME.md)).
- Patch the selected launcher locations:
  - `ProjectZomboid64.json` for Normal Launch.
  - Steam launch options with `-agentlib:zbNative --`, if selected.
  - `ProjectZomboid64.bat` for Alternate Launch.

If Steam launch options need to be changed, the installer asks you to close Steam at that point. It does not require Steam to be closed for launcher JSON/BAT edits or file copies.

KRL ZomBud's Java agent already ignores duplicate initialization. Using one injection point avoids a redundant native-agent load request; it does not fix duplicate Java patch application. Game updates or Steam file verification can overwrite JSON/BAT patches, so rerun the installer if they are lost. For Normal Launch that survives game updates, choose **Normal Launch → Steam launch options**.

The same installer can also uninstall KRL ZomBud later. Run it again and choose **Uninstall KRL ZomBud** (see
[Uninstall.md](Uninstall.md)).

The installer installs the loader only (`zbNative.dll` and `KRLZomBud.jar` in the game folder and the launch hook).
You still need the **mod folder** in `Zomboid\mods\KRLZomBud\` and the mod enabled in the game (steps 2 and 5 of
[Manual Installation](#manual-installation)) so that mods with `require=\KRLZomBud` can be enabled.

---

## macOS and Linux (Manual Installation)

The installer is Windows-only. On macOS and Linux, follow the **Manual Installation** steps below.

---

## Manual Installation

If you prefer to install manually on Windows, or are on macOS/Linux, follow these steps.

### Why two pieces?

KRL ZomBud has two parts, and you need both:

- **`KRLZomBud.jar` in the game folder** (plus `zbNative.dll` on Windows) is the loader itself. The launch option
  starts it as a Java agent before the game, and it is what loads and patches Java mods. The game never runs it from
  the mods folder.
- **The `KRLZomBud` mod folder in `Zomboid/mods/`** is a normal game mod with the id `KRLZomBud`. Java mods declare
  `require=\KRLZomBud` in their `mod.info`, and the game only lets you enable them when a mod with that id is
  installed and enabled. It also holds KRL ZomBud's Lua and UI files.

### 1. Download the mod

From the [GitHub releases](https://github.com/Karl3UwU/KRL-ZomBud/releases). KRL ZomBud has no Steam Workshop item
yet; upstream ZombieBuddy's Workshop items are a different mod and don't work with it.

### 2. Extract the mod

Extract the **whole mod folder** (the folder with `42/`, `common/` and `libs/` inside it), not only the jar, into your
Project Zomboid mods directory, so that the result looks like this:

- **Windows**: `%USERPROFILE%\Zomboid\mods\KRLZomBud\42\mod.info`
- **Linux/macOS**: `~/Zomboid/mods/KRLZomBud/42/mod.info`

The folder must be named `KRLZomBud`, and `libs/KRLZomBud.jar` must stay next to `42/` (`42/mod.info` points to
`../libs/KRLZomBud.jar`).

### 3. Copy files to the game directory

**macOS and Linux**:
- Copy `KRLZomBud.jar` from the mod's `libs/` directory to the folder that holds the game's `projectzomboid.jar`:
  - **macOS**: `~/Library/Application Support/Steam/steamapps/common/ProjectZomboid/Project Zomboid.app/Contents/Java/`
  - **Linux**: typically `~/.steam/steam/steamapps/common/ProjectZomboid/projectzomboid/`

  > **Not verified for KRL ZomBud:** these paths come from upstream's guide and haven't been tested with KRL ZomBud on
  > macOS or Linux yet. If `projectzomboid.jar` is somewhere else in your install, put `KRLZomBud.jar` next to it.
  > Reports are welcome in the [issue tracker](https://github.com/Karl3UwU/KRL-ZomBud/issues).

**Windows**:
- Copy **both** `KRLZomBud.jar` and `zbNative.dll` from the mod's `libs/` directory to the game directory:
  - Typically: `C:\Program Files (x86)\Steam\steamapps\common\ProjectZomboid\`
  - Or wherever your Steam installation is located

> **Note**: On Windows, `zbNative.dll` is required because the JRE hardcodes the path to `jre64\bin\instrument.dll`, which depends on `java.dll` and `jli.dll` that are not on the DLL load path. The native loader adds `jre64\bin` to the DLL load path and then proxies calls to `instrument.dll`. Source code for `zbNative.dll` is provided in the repository.

### Why is zbNative.dll needed on Windows?

On Windows, when using `-javaagent:KRLZomBud.jar`, the JRE attempts to load `jre64\bin\instrument.dll` (the path is hardcoded in the JRE). However, this DLL depends on `java.dll` and `jli.dll`, which are also located in `jre64\bin` but are not on the DLL load path. This causes the loading of `instrument.dll` to fail.

The solution is `zbNative.dll`, a native library that:
1. Adds `jre64\bin` to the DLL load path
2. Proxies calls to `instrument.dll`
3. Automatically loads `KRLZomBud.jar` as a Java agent

Self-updating is disabled in KRL ZomBud: neither the agent nor `zbNative.dll` ever replaces the jar. (Upstream swapped in a
`.jar.new` file signed by the upstream maintainer.) To update, run the installer again or copy the new files.

This is why Windows users must:
- Copy both `KRLZomBud.jar` and `zbNative.dll` to the game directory
- Use only `-agentlib:zbNative --` in launch options (it automatically loads `KRLZomBud.jar`)

On macOS and Linux, this workaround is not needed, so only `KRLZomBud.jar` is required and you use `-javaagent:KRLZomBud.jar --` directly.

### 4. Modify game launch options

Open Steam and go to Project Zomboid properties, then navigate to "Launch Options" or "Set Launch Options".

**macOS and Linux**:

```
-javaagent:KRLZomBud.jar --
```

Or with verbosity for debugging (shows patch transformations):

```
-javaagent:KRLZomBud.jar=verbosity=1 --
```

Or with maximum verbosity (shows all debug output):

```
-javaagent:KRLZomBud.jar=verbosity=2 --
```

> **Not verified for KRL ZomBud:** `-javaagent:KRLZomBud.jar` is resolved relative to the game's working directory,
> which upstream's guide assumes is the folder with `projectzomboid.jar`. This setup comes from upstream and hasn't been tested with KRL
> ZomBud on macOS or Linux yet. If the game doesn't show the KRL ZomBud watermark, try the jar's absolute path.

**Windows**:

```
-agentlib:zbNative --
```

Or with verbosity for debugging:

```
-agentlib:zbNative=verbosity=1 --
```

Or with maximum verbosity:

```
-agentlib:zbNative=verbosity=2 --
```

> **Note**: `zbNative.dll` automatically loads `KRLZomBud.jar` as a Java agent, so you don't need to specify `-javaagent:KRLZomBud.jar` separately.

**Important notes:**
- **⚠️ The `--` at the end is mandatory** - do not omit it!
- **Windows Normal Launch via Steam launch options**: Use `-agentlib:zbNative --` (it automatically loads `KRLZomBud.jar`).
- **Windows Alternate Launch**: Steam launch options are passed to `ProjectZomboid64.bat` as game arguments, so `-agentlib:zbNative --` there is not enough. Add `-agentlib:zbNative` to the `SET _JAVA_OPTIONS=` line in `ProjectZomboid64.bat`, or use the installer and choose Alternate Launch / Both.
- **Verbosity levels**:
  - `verbosity=0` (default): Errors only
  - `verbosity=1`: Shows patch transformations
  - `verbosity=2`: Shows all debug output

For a complete list of command-line parameters, see [CommandLine.md](CommandLine.md).

![Steam Launch Options](../cmdline.png)

### 5. Enable the mod

Enable **KRL ZomBud** in the Project Zomboid mod manager, together with the Java mods that require it.

### 6. Launch the game

KRL ZomBud loads automatically as a Java agent. The first time a Java mod jar is found, you are asked to approve it
(see [Java Mod Approval & Policy](#java-mod-approval--policy)).

---

## Verifying Installation

During game loading and in the main menu, the top left corner of the screen shows the KRL ZomBud icon and
"KRL ZomBud vX.Y.Z loaded".
