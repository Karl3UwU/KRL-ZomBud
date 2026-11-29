package io.github.karl3uwu.zombud.launcher;

import java.nio.file.Path;
import java.util.List;

/**
 * What a modded launch should do: the session's mods (already resolved and ordered), the intent and Safe Mode.
 * {@code gameModList == true} is the step-1 fallback: no mods in the session, the game's own list is used.
 *
 * @param extraArgs arguments appended to Steam's command for this launch only (e.g. {@code +connect host:port})
 * @param label     short text for logs and dialogs ("Sandbox/Riverside_1", "new game", ...)
 */
public record LaunchRequest(List<SessionMod> mods, Intent intent, boolean safeMode, boolean gameModList,
                            List<String> extraArgs, String label) {
    public LaunchRequest {
        mods = List.copyOf(mods);
        extraArgs = List.copyOf(extraArgs);
    }

    public enum IntentKind { NEW, CONTINUE, HOST, JOIN }

    /** {@code target}: the save ({@code Mode/Name}) for continue, the server name for host, the address for join. */
    public record Intent(IntentKind kind, String target) {
        public static final Intent NEW = new Intent(IntentKind.NEW, null);
    }

    public record Jar(Path path, String sha256, String pkg) {}

    public record SessionMod(String id, Long workshopId, Path dir, List<Jar> jars) {
        public SessionMod {
            jars = List.copyOf(jars);
        }
    }

    /** Step-1 behaviour: the game's own mod list, nothing chosen in the launcher. */
    public static LaunchRequest gameList() {
        return new LaunchRequest(List.of(), Intent.NEW, false, true, List.of(), "the game's own mod list");
    }

    public LaunchRequest withSafeMode(boolean on) {
        return new LaunchRequest(mods, intent, on, gameModList, extraArgs, label);
    }

    /** The same launch without mod {@code id} (crash dialog: disable and retry). */
    public LaunchRequest without(String id) {
        return new LaunchRequest(mods.stream().filter(m -> !m.id().equals(id)).toList(), intent, safeMode, gameModList,
            extraArgs, label);
    }

    public List<String> ids() {
        return mods.stream().map(SessionMod::id).toList();
    }
}
