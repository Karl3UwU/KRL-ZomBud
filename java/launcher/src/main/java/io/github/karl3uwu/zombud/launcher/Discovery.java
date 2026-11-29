package io.github.karl3uwu.zombud.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import io.github.karl3uwu.zombud.core.ModListFile;
import io.github.karl3uwu.zombud.core.ModPresets;
import io.github.karl3uwu.zombud.core.ServerIni;

/**
 * What the player can continue, from files the game already keeps under the user data folder
 * ({@code %UserProfile%\Zomboid} or {@code -cachedir=}): singleplayer saves ({@code Saves\<Mode>\<save>\}, mod list
 * from its {@code mods.txt}), servers they host ({@code Server\<name>.ini}, last played from
 * {@code Saves\Multiplayer\<name>}), the last save ({@code latestSave.ini}), the game's own mod list
 * ({@code mods\default.txt}) and the mod presets and favorites saved in the game's Mods screen
 * ({@code Lua\pz_modlist_settings.cfg}, see {@link ModPresets}). Nothing is written.
 */
public final class Discovery {
    private Discovery() {}

    public static final String MULTIPLAYER = "Multiplayer";

    /**
     * A singleplayer save. {@code mods} is null when the save has no mods.txt (the game then uses its own list).
     * {@code key} is {@code Mode/Name}, as the session's intent and the game's continue call use it.
     */
    public record Save(String mode, String name, Path dir, Instant lastPlayed, Path thumb, List<String> mods) {
        public String key() {
            return mode + "/" + name;
        }
    }

    /** A server the player hosts. {@code lastPlayed} is null when its world doesn't exist yet. */
    public record HostedServer(String name, Path ini, ServerIni config, Instant lastPlayed) {}

    public record Result(List<Save> saves, List<HostedServer> servers, String latestSave, List<String> defaultMods,
                         ModPresets.Result presets) {
        public Save save(String key) {
            return saves.stream().filter(s -> s.key().equals(key)).findFirst().orElse(null);
        }

        public HostedServer server(String name) {
            return servers.stream().filter(s -> s.name().equals(name)).findFirst().orElse(null);
        }
    }

    public static Result scan(Path userRoot) {
        return new Result(saves(userRoot), servers(userRoot), latestSave(userRoot), defaultMods(userRoot),
            ModPresets.read(userRoot));
    }

    /** Newest first. */
    public static List<Save> saves(Path userRoot) {
        List<Save> out = new ArrayList<>();
        for (Path modeDir : dirs(userRoot.resolve("Saves"))) {
            String mode = modeDir.getFileName().toString();
            if (mode.equalsIgnoreCase(MULTIPLAYER)) continue;
            for (Path save : dirs(modeDir)) {
                List<String> mods = null;
                Path modsTxt = save.resolve("mods.txt");
                if (Files.isRegularFile(modsTxt)) {
                    try {
                        mods = ModListFile.read(modsTxt).mods();
                    } catch (IOException | RuntimeException e) {
                        mods = null;
                    }
                }
                Path thumb = save.resolve("thumb.png");
                out.add(new Save(mode, save.getFileName().toString(), save, lastPlayed(save),
                    Files.isRegularFile(thumb) ? thumb : null, mods));
            }
        }
        out.sort(Comparator.comparing(Save::lastPlayed).reversed());
        return out;
    }

    /** Newest first (never played last). */
    public static List<HostedServer> servers(Path userRoot) {
        List<HostedServer> out = new ArrayList<>();
        Path dir = userRoot.resolve("Server");
        if (!Files.isDirectory(dir)) return out;
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, "*.ini")) {
            for (Path ini : s) {
                if (!Files.isRegularFile(ini)) continue;
                try {
                    ServerIni cfg = ServerIni.read(ini);
                    Path world = userRoot.resolve("Saves").resolve(MULTIPLAYER).resolve(cfg.name());
                    out.add(new HostedServer(cfg.name(), ini, cfg, Files.isDirectory(world) ? lastPlayed(world) : null));
                } catch (IOException | RuntimeException ignored) {
                    // unreadable ini: skip
                }
            }
        } catch (IOException ignored) {
            // no servers
        }
        out.sort(Comparator.comparing((HostedServer h) -> h.lastPlayed() == null ? Instant.EPOCH : h.lastPlayed()).reversed()
            .thenComparing(HostedServer::name));
        return out;
    }

    /** {@code Mode/Name} from latestSave.ini (line 1 save name, line 2 mode), or null. */
    public static String latestSave(Path userRoot) {
        Path f = userRoot.resolve("latestSave.ini");
        try {
            List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
            if (lines.size() >= 2 && !lines.get(0).isBlank() && !lines.get(1).isBlank()) {
                return lines.get(1).trim() + "/" + lines.get(0).trim();
            }
        } catch (IOException | RuntimeException ignored) {
            // none
        }
        return null;
    }

    /** The game's own mod list (mods\default.txt), empty when there is none. */
    public static List<String> defaultMods(Path userRoot) {
        Path f = userRoot.resolve("mods").resolve("default.txt");
        try {
            return Files.isRegularFile(f) ? ModListFile.read(f).mods() : List.of();
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    /** The newest modification time of the folder and the files directly in it. */
    static Instant lastPlayed(Path dir) {
        long best = 0;
        try {
            best = Files.getLastModifiedTime(dir).toMillis();
            try (DirectoryStream<Path> s = Files.newDirectoryStream(dir)) {
                for (Path p : s) {
                    if (Files.isRegularFile(p)) best = Math.max(best, Files.getLastModifiedTime(p).toMillis());
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // what we have
        }
        return Instant.ofEpochMilli(best);
    }

    private static List<Path> dirs(Path dir) {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, Files::isDirectory)) {
            for (Path p : s) out.add(p);
        } catch (IOException | RuntimeException ignored) {
            // unreadable
        }
        out.sort(null);
        return out;
    }
}
