# Launcher

The KRL launcher opens when the player presses Play in Steam. It lists their saves and the servers they host, lets
them continue one with its own mods in one click, pick mods for a new game, or play **vanilla** (exactly as Steam
would). After a modded session that didn't end cleanly it says what probably went wrong and offers a fix.

## Pieces

| File | Source | What it does |
|---|---|---|
| `KRLLauncher.exe` | `c/windows/krlLauncher.c` | Native stub (GUI subsystem, no console, no C runtime). Steam starts it. |
| `KRLLauncher.jar` | `java/launcher` (+ `java/core` and FlatLaf inside) | The launcher: home screen, mod picker, approvals, session file, crash dialog. Runs on the game's `jre64`. |
| `KRLZomBud.jar` | `java` (+ `java/core` inside) | The agent; reads the session file and runs `session.lua`. |

`java/core` (krl-core) is shared by both: mod.info parsing, version ordering, mods.txt / server .ini /
libraryfolders.vdf parsing, the mod scanner and the resolver, and the approvals file. It has no dependencies and
builds and tests without the game, like the launcher (CI runs both).

Keep the three files in one folder (later the installer puts them in `%LocalAppData%\KRLZomBud\`). The launcher
also finds `KRLZomBud.jar` in the game folder if it isn't next to the launcher.

## Look

Dark, drawn by [FlatLaf](https://www.formdev.com/flatlaf/), with five colors and nothing else (`Theme.java`):

| Color | Hex | Used for |
|---|---|---|
| Ink | `#0C0F0C` | backgrounds; panels, borders and hover states are lighter shades of it |
| Bone | `#ECE6D6` | text |
| Moss | `#7DC352` | primary actions, selection, focus, "ready" dots, the logo |
| Hazard | `#F2C230` | warnings, section headers, the hazard-tape stripe |
| Blood | `#EE5A5F` | errors, crashes, destructive actions |

Every other color is a blend of two of these. `ThemeTest` checks the text contrast (WCAG AA) and that every
FlatLaf key the theme sets exists. The window icon is a placeholder drawn in code (a Moss "K" over hazard tape)
until the project's own logo is made. If FlatLaf can't start, the launcher uses the system look.

`./gradlew :launcher:uiPreview` paints the screens to `java/launcher/build/ui-preview/*.png` without opening a
window (headless). Add `-PpreviewUserDir=<Zomboid user dir> -PpreviewGameDir=<game dir>` to see real saves and
mods; they are only read, and the mod caches go to a temp folder.

## How a launch works

1. Steam's launch option is `"<KRL folder>\KRLLauncher.exe" %command%`, so Steam runs
   `KRLLauncher.exe <game folder>\ProjectZomboid64.exe [args set in Steam]` in the game folder.
2. The stub starts `<game folder>\jre64\bin\javaw.exe -jar <KRL folder>\KRLLauncher.jar --status-file <temp file> --
   <original command>`, appending the original command text exactly as Steam passed it, and waits.
3. The home screen (below). The launcher writes `ui` to the status file as soon as its window is visible. The player
   picks something.
   - **Play vanilla** runs the original command with the launcher's environment (Steam's), nothing added.
   - Anything modded writes a session file and runs the same command (plus `+connect <address>` for a join) with three
     changes for the game process only: `JAVA_TOOL_OPTIONS=-javaagent:"<KRLZomBud.jar>"` (in front of any value
     already set), `KRL_SESSION=<session>` and `<game folder>\jre64\bin` first on `PATH` (without it another Java on
     the player's `PATH` can break `-javaagent`). See "Folder names outside the code page" below.
   - Just before a game process is started the launcher writes `starting`, then `started` once it runs.
   - Closing the window starts nothing (`cancelled`).
4. The window closes while the game runs. When the game exits, a modded session is checked (see Crash recovery); a
   clean end closes the launcher with the game's exit code, which the stub returns to Steam.

### Folder names outside the code page

The game's JVM reads `JAVA_TOOL_OPTIONS` in the Windows ANSI code page (Cp1252 on a Western system), not as Unicode.
Tested on 2026-11-29 with the game's runtime (Zulu 25.0.5) on a Cp1252 PC: a folder named `Тест-测试` arrives as
`????-??`; `-Dkrl.session` then points nowhere and `-javaagent` stops the JVM before the game starts. Latin-1
letters (`café`) arrive intact on Cp1252, but not on a PC with another code page. So:

- The session path goes in `KRL_SESSION` (environment variables reach the agent's `System.getenv` as Unicode).
- The agent jar path is used as is when the code page can hold it (the launcher checks with its own
  `sun.jnu.encoding`, the same code page). Otherwise the launcher uses `KRLZomBud.jar` in the game folder, else
  modded buttons are off with an explanation (`AgentPath.java`). The 8.3 short name is no way out: the JDK expands it
  to the long name before adding the jar to the class path, which fails the same way (tested, same day).

The game's arguments are passed through as the same list. Java's process API may quote them differently from Steam
(`"-cachedir=C:\x"` becomes `-cachedir=C:\x`), which the game parses the same way.

## Window

Laid out like a mod pack manager: a sidebar with **Home**, **Mod packs**, **Saves**, **Servers** and **Mods**, and
**Play modded...** (mod picker for a new game), **Join server...** (address, then the picker) and **Play vanilla**
(the Enter key) at the bottom. Cards, rows, sidebar entries, links and buttons all react to the mouse.

- **Home**: the **Continue** card (the save or hosted server of the last KRL session, else the game's latest save
  from `latestSave.ini`, with its mod count and status), the first mod packs and the most recent saves.
- **Mod packs**: one card per pack, with a collage of its mods' icons, a status dot and a Play button. Packs are
  the presets saved in the game's Mods screen (`Lua\pz_modlist_settings.cfg`), the launcher's mod sets
  (`KRL\modsets\`, plus "Last used") and the game's current list (`mods\default.txt`). **Play** starts a new game
  with the pack's mods; **Change mods...** opens the picker with them.
- **Saves**: every singleplayer save (`Saves\<Mode>\<save>\`), newest first, with its `thumb.png` as the card art.
  **Continue (modded)** is a session with the save's `mods.txt` list and intent `continue`, so the agent loads the
  save once the main menu is up; a save without mods offers **Continue (vanilla)** (the player loads it).
  **Remove selected mod...** rewrites the save's `mods.txt` after a warning, keeping the original as
  `mods.txt.krl-bak`; this is the only time the launcher writes a game file.
- **Servers**: every server the player hosts (`Server\<name>.ini`; last played from `Saves\Multiplayer\<name>`).
  **Host (modded)** is a session with the server's `Mods=`, intent `host`; the player starts hosting in the game.
  `Mods=` entries whose Workshop item is missing from `WorkshopItems=` are listed.
- **Mods**: every installed mod, searchable, with a filter for the mods starred as favorites in the game.

Status dots and chips: Moss ready, Hazard launches with warnings, Blood can't launch, Faint vanilla or not checked
yet. Opening a pack, save or server shows its mods (with the requirements the resolver added) as a list with icons;
the selected mod shows what the game's Mods panel shows: icon, name, author, version, category, description (the
game's `<LINE>` tags as line breaks), posters, then Status, Version, Author, Homepage, Path, Mod ID, Workshop ID,
Source, game version, dependencies (click to open one), incompatible mods and load order hints. KRL adds its Java
part (jars, KRL range, approval) and the resolver's problems for that mod. Icons come from mod.info `icon=` (else
the first `poster=`), looked up next to mod.info, then in `common`, as the game does; mods without one get a
lettered tile. Images load in the background.

Discovery and the mod scan run in the background; the window is up first. The user data folder is
`%UserProfile%\Zomboid`, or the `-cachedir=` folder from Steam's options.

Mods are found in `<user>\mods`, `<user>\Workshop\<item>\Contents\mods` and Workshop content of every Steam library
(`libraryfolders.vdf` next to the game's library and in Steam's install folder). Local mods win over Workshop ones
with the same id. For Build 42 mods the highest version folder not newer than the game build is used, else `common`.
mod.info texts are cached in `KRL\cache\mod-index.bin` (by path, size and time), jar hashes in
`KRL\cache\sha256.txt`, and the game build (read by the agent jar's own reader) in `KRL\cache\game-build.txt`.

## Mod picker, mod sets, resolver

The picker lists installed mods with their icons (search by name or id) and shows the selected mod's details,
starts from the last used set (else the game's own `mods\default.txt`), offers the game's presets ("In game: ...")
next to the launcher's sets, and shows live what the resolver adds and what's wrong. Sets are saved as
`KRL\modsets\<name>.txt` (one id per line); "Last used" is remembered automatically.

The resolver (krl-core) adds installed requirements (`require=`), orders mods by `require` / `loadModAfter` /
`loadModBefore` (otherwise the list order), and reports in plain words:

| Problem | Severity | Means |
|---|---|---|
| not installed / needs a mod that isn't installed | red | subscribe on the Workshop or remove it |
| incompatible with another mod in the set | red | `incompatible=` |
| needs a newer game build | red | mod.info `versionMin` above the game |
| not verified for this game build | amber | `versionMax` below the game, or no Build 42 folder |
| needs a newer KRL ZomBud / made for an older one | amber | no `javaJarFile` whose `KRLVersionMin/Max` fits; Java part off |
| made for ZombieBuddy | amber | `ZBVersionMin/Max` or `require=ZombieBuddy` without KRL keys; Java part off, Lua part loads |
| Java jar missing | amber | the jar named in mod.info isn't there |
| Java part needs your approval / blocked | amber | see Approvals |
| load order loop | amber | the list order is used |

Red blocks the launch with a list of what to fix. Versions order `dev < alpha < beta < pre < rc < release`.

## Approvals

Java mods are approved in the launcher, before the game starts, so the agent never prompts at startup. Jars without
a decision are listed with their file and hash; **Allow** / **Don't allow** is written to the loader's own
`%UserProfile%\.krl_zombud\mod_approvals.json` (same format, other entries kept). A denied jar is left out of the
session; its mod's Lua part still loads. If that file exists but can't be read, the launcher doesn't touch it and
says so in the status line.

## Crash recovery and Safe Mode

After a modded session the launcher looks at the agent's stage file (`premain`, `mods-loaded`, `main-menu`,
`in-game`, `quit`), the exit code and a new `hs_err_pid*.log` in the game folder. Clean = exit code 0, a `quit`
marker and no new hs_err file. Otherwise the crash dialog shows how far the game got and the likely cause:

1. a mod named by the stack trace in `console.txt`: a Java frame in a session jar's package, or the game's Lua trace
   line `| MOD: <name>` (the first trace if the game never got in game, else the last one);
2. otherwise, if it stopped before the main menu, the session's most recently changed Java mod.

Buttons: **Disable <mod> and retry** (this launch only), **Retry**, **Start in Safe Mode** (Lua mods, no Java mods,
no core fixes), **Copy report** (build, loader version, exit code, stage, mods with hashes, likely cause, first
trace; the Windows user name and home folder are replaced), **Close**. Two crashes before the main menu in a row
with the same mod set preselect Safe Mode (`KRL\crash-history.txt`).

If the launcher itself was closed while the game ran, the next start shows a banner for that session
("didn't finish normally", **What happened?**). A session the launcher has looked at gets an `<id>.result` file.

## Fail open

- The stub runs the original command itself when `jre64\bin\javaw.exe` or `KRLLauncher.jar` is missing, the JVM
  can't start, or the launcher exits without writing `starting`, `started` or `cancelled` to the status file.
- The launcher has 30 seconds to write its first status (normally `ui`, once its window is visible). If nothing
  arrives (JVM stall, UI deadlock), the stub ends `javaw` and runs the original command, so Steam doesn't show the
  game running forever. After the first status the stub waits as long as the launcher runs.
- `starting` counts as handled: if the launcher started the game but couldn't write `started`, the stub never starts
  it a second time. When the start fails, the launcher writes `ui` again, so the stub still falls back. A launcher
  that the stub ends at the very moment it writes `starting` may or may not have started the game; the stub then
  doesn't start another one.
- The launcher plays vanilla when anything fails before the player has chosen, and when a modded launch can't be
  prepared or started (unless a game already ran in this launcher).
- If saves or mods can't be read, Play modded falls back to the game's own mod list (session `modSource` game).
- Modded buttons are greyed out when `KRLZomBud.jar` can't be found.

## Files

Under the user data folder (`%UserProfile%\Zomboid` or `-cachedir=`), all in `KRL\`:

| Path | What |
|---|---|
| `launcher.log` | One line per event: start, choice, discovery time, session, game started, exit code, crash check. |
| `sessions\<id>.json` / `.stage` / `.result` | Session file, the agent's stage markers, the launcher's verdict. Ids sort by time (`yyyyMMdd-HHmmssSSS-<8 hex>`, UTC). The 10 newest are kept. |
| `sessions\patch-report.json` | The agent's report for the latest session. |
| `modsets\*.txt`, `cache\*`, `crash-history.txt` | Mod sets, scan caches, crash history. |

## Trying it

```
cd java
./gradlew shadowJar :launcher:jar          # KRLZomBud.jar, launcher/build/libs/KRLLauncher.jar
cd ../c/windows
mingw32-make                               # KRLLauncher.exe
```

Copy `KRLLauncher.exe`, `KRLLauncher.jar` and `KRLZomBud.jar` into one folder and set the game's Steam launch
options to `"<that folder>\KRLLauncher.exe" %command%`. Remove other agent hooks first (the installer's
`-agentlib:zbNative` in `ProjectZomboid64.json`), or a modded launch loads the agent twice.

## Not done yet

- Hosting isn't started automatically (intent `host` is recorded; the player clicks Host).
- Joining has no automatic mod list for the server (the player picks the mods).
- The Load screen's per-save mods button still opens the game's mod list in modded sessions.
- No installer support: the launch option is set by hand.
- Steam's Stop button ends the stub only; the launcher and the game keep running.
