package io.github.karl3uwu.zombud.launcher;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.github.karl3uwu.zombud.core.Approvals;
import io.github.karl3uwu.zombud.core.InstalledMod;
import io.github.karl3uwu.zombud.core.LoaderConfig;
import io.github.karl3uwu.zombud.core.ModScanner;
import io.github.karl3uwu.zombud.core.Resolver;
import io.github.karl3uwu.zombud.core.VerifiedKeyCache;
import io.github.karl3uwu.zombud.core.ZbsVerifier;

/**
 * Installed mods, jar hashes, approvals and saved mod sets: everything the launcher needs to turn a mod list into a
 * {@link LaunchRequest}. Caches live in {@code <KRL>\cache\}; mod sets are {@code <KRL>\modsets\<name>.txt}, one id
 * per line.
 */
public final class ModCatalog {
    public static final String LAST_SET = "_last";

    private final Path krlDir;
    private final String gameBuild;
    private final String loaderVersion;
    private final Map<String, InstalledMod> installed;
    private final Map<String, String> shaCache = new ConcurrentHashMap<>();
    private volatile boolean shaDirty;
    private final Path approvalsFile;
    private Approvals approvals;
    private String approvalsProblem;
    private volatile JarSignatures signatures;

    private ModCatalog(Path krlDir, String gameBuild, String loaderVersion, Map<String, InstalledMod> installed, Path approvalsFile) {
        this.krlDir = krlDir;
        this.gameBuild = gameBuild;
        this.loaderVersion = loaderVersion;
        this.installed = installed;
        this.approvalsFile = approvalsFile;
        loadShaCache();
        reloadApprovals();
        // the loader's files live together in ~/.krl_zombud: approvals, config.json, verified_author_keys.json
        this.signatures = approvalsFile != null
            ? JarSignatures.standard(approvalsFile.resolveSibling(VerifiedKeyCache.FILE_NAME), null)
            : JarSignatures.offline(ZbsVerifier.KeyCache.NONE);
    }

    /** Replaces the signature checker (tests: no network). */
    void setSignatures(JarSignatures signatures) {
        this.signatures = signatures;
    }

    /**
     * {@code block_invalid_signatures} from the loader's {@code config.json} next to the approvals file. False when
     * missing or unreadable (the agent then uses its own default too, and still re-checks every jar in the game).
     */
    public boolean blockInvalidSignatures() {
        if (approvalsFile == null) return false;
        try {
            return LoaderConfig.load(approvalsFile.resolveSibling(LoaderConfig.FILE_NAME)).blockInvalidSignatures();
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Checks the {@code .zbs} signatures of the resolution's Java jars (for Workshop mods, also that the signer is the
     * item's uploader), so the next {@link #resolve} knows which are invalid. May use the network (bounded by a hard
     * deadline): call it off the EDT.
     */
    public void verifySignatures(Resolver.Resolution res) {
        List<JarSignatures.Target> jars = new ArrayList<>();
        for (Resolver.Entry e : res.entries()) {
            Long workshopId = e.mod() != null ? e.mod().workshopId() : null;
            for (Resolver.Jar j : e.jars()) jars.add(new JarSignatures.Target(j, workshopId));
        }
        signatures.verifyAll(jars);
    }

    /** Scans the mod folders (mod.info texts cached in {@code <KRL>\cache\mod-index.bin}). */
    public static ModCatalog load(Path userRoot, Path krlDir, List<Path> steamLibraries, String gameBuild,
                                  String loaderVersion, Path approvalsFile) {
        Path indexFile = krlDir.resolve("cache").resolve("mod-index.bin");
        ModScanner.Index index = ModScanner.Index.load(indexFile);
        Map<String, InstalledMod> mods = ModScanner.scan(ModScanner.roots(userRoot, steamLibraries), gameBuild, index);
        try {
            index.save(indexFile);
        } catch (IOException ignored) {
            // next scan reads the files again
        }
        return new ModCatalog(krlDir, gameBuild, loaderVersion, mods, approvalsFile);
    }

    /** For tests: an already scanned set. */
    static ModCatalog of(Path krlDir, String gameBuild, String loaderVersion, Map<String, InstalledMod> installed, Path approvalsFile) {
        return new ModCatalog(krlDir, gameBuild, loaderVersion, installed, approvalsFile);
    }

    public Map<String, InstalledMod> installed() {
        return installed;
    }

    public String gameBuild() {
        return gameBuild;
    }

    public String loaderVersion() {
        return loaderVersion;
    }

    /** Why approvals can't be changed (the file exists but couldn't be read), or null. */
    public String approvalsProblem() {
        return approvalsProblem;
    }

    public void reloadApprovals() {
        try {
            approvals = Approvals.load(approvalsFile);
            approvalsProblem = null;
        } catch (IOException e) {
            approvals = null;
            approvalsProblem = e.getMessage();
        }
    }

    public Resolver.Resolution resolve(List<String> ids) {
        Approvals a = approvals;
        JarSignatures sigs = signatures;
        Resolver r = new Resolver(installed, gameBuild, loaderVersion, this::sha256,
            sha -> a == null ? null : a.decision(sha),
            new Resolver.Signatures(sigs::lookup, sha -> a != null && a.loadAsUnsigned(sha), blockInvalidSignatures()));
        try {
            return r.resolve(ids);
        } finally {
            flushShaCache(); // once per batch of new hashes, not once per jar
        }
    }

    /** Records approve/deny for jars (keyed by the resolver's jar) and writes the approvals file. */
    public void decide(Resolver.Resolution res, List<Resolver.Jar> jars, boolean allow) throws IOException {
        if (approvals == null) throw new IOException("approvals file can't be changed: " + approvalsProblem);
        for (Resolver.Jar j : jars) {
            Resolver.Entry owner = res.entries().stream().filter(e -> e.jars().contains(j)).findFirst().orElse(null);
            String id = owner != null ? owner.id() : j.pkg();
            Long ws = owner != null && owner.mod() != null ? owner.mod().workshopId() : null;
            approvals.decide(id, ws, j.sha256(), allow);
        }
        approvals.save();
    }

    /**
     * Writes what the approval prompt decided: plain allows and denies, and the explicit "Load anyway as unsigned"
     * allows ({@code load_as_unsigned: true}) for jars whose signature is invalid. Nothing to write: no file change.
     */
    public void apply(Resolver.Resolution res, ApprovalPrompt.Outcome outcome) throws IOException {
        if (outcome.isEmpty()) return;
        if (approvals == null) throw new IOException("approvals file can't be changed: " + approvalsProblem);
        for (Resolver.Jar j : outcome.allow()) approvals.decide(ownerId(res, j), ownerWorkshopId(res, j), j.sha256(), true);
        for (Resolver.Jar j : outcome.deny()) approvals.decide(ownerId(res, j), ownerWorkshopId(res, j), j.sha256(), false);
        for (Resolver.Jar j : outcome.loadAsUnsigned()) {
            approvals.decideLoadAsUnsigned(ownerId(res, j), ownerWorkshopId(res, j), j.sha256());
        }
        approvals.save();
    }

    private static Resolver.Entry owner(Resolver.Resolution res, Resolver.Jar j) {
        return res.entries().stream().filter(e -> e.jars().contains(j)).findFirst().orElse(null);
    }

    private static String ownerId(Resolver.Resolution res, Resolver.Jar j) {
        Resolver.Entry o = owner(res, j);
        return o != null ? o.id() : j.pkg();
    }

    private static Long ownerWorkshopId(Resolver.Resolution res, Resolver.Jar j) {
        Resolver.Entry o = owner(res, j);
        return o != null && o.mod() != null ? o.mod().workshopId() : null;
    }

    /** The launch for a resolved list: installed mods only, approved jars only. */
    public static LaunchRequest request(Resolver.Resolution res, LaunchRequest.Intent intent, String label, List<String> extraArgs) {
        List<LaunchRequest.SessionMod> mods = new ArrayList<>();
        for (Resolver.Entry e : res.entries()) {
            if (e.mod() == null) continue;
            List<LaunchRequest.Jar> jars = new ArrayList<>();
            for (Resolver.Jar j : e.jars()) {
                if (Boolean.TRUE.equals(j.approved())) jars.add(new LaunchRequest.Jar(j.path(), j.sha256(), j.pkg()));
            }
            mods.add(new LaunchRequest.SessionMod(e.id(), e.mod().workshopId(), e.mod().dir(), jars));
        }
        return new LaunchRequest(mods, intent, false, false, extraArgs, label);
    }

    // ---- jar hashes ------------------------------------------------------------------------------------------------

    /**
     * SHA-256 hex of a file, cached by path, size and time; null when unreadable. New hashes reach the disk cache on
     * {@link #flushShaCache} (after each {@link #resolve}); losing them only means hashing those jars again.
     */
    public String sha256(Path file) {
        String key;
        try {
            BasicFileAttributes a = Files.readAttributes(file, BasicFileAttributes.class);
            key = file.toAbsolutePath().normalize() + "|" + a.size() + "|" + a.lastModifiedTime().toMillis();
        } catch (IOException e) {
            return null;
        }
        String hit = shaCache.get(key);
        if (hit != null) return hit;
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) > 0; ) md.update(buf, 0, n);
            String sha = HexFormat.of().formatHex(md.digest());
            shaCache.put(key, sha);
            shaDirty = true;
            return sha;
        } catch (Exception e) {
            return null;
        }
    }

    private Path shaFile() {
        return krlDir.resolve("cache").resolve("sha256.txt");
    }

    private void loadShaCache() {
        try {
            for (String line : Files.readAllLines(shaFile(), StandardCharsets.UTF_8)) {
                int tab = line.lastIndexOf('\t');
                if (tab > 0) shaCache.put(line.substring(0, tab), line.substring(tab + 1));
            }
        } catch (IOException | RuntimeException ignored) {
            // empty cache
        }
    }

    /**
     * Writes the hash cache when hashes were added since the last write, dropping entries whose jar is gone or has
     * changed (size or time no longer match the key). Written to a temporary file first, then moved over.
     */
    synchronized void flushShaCache() {
        if (!shaDirty) return;
        shaDirty = false;
        shaCache.keySet().removeIf(k -> !stillCurrent(k));
        try {
            Files.createDirectories(shaFile().getParent());
            StringBuilder sb = new StringBuilder();
            shaCache.forEach((k, v) -> sb.append(k).append('\t').append(v).append('\n'));
            Path tmp = shaFile().resolveSibling("sha256.txt.tmp");
            Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
            Files.move(tmp, shaFile(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException ignored) {
            // no cache
        }
    }

    /** A cache key ({@code path|size|millis}) whose file still exists with that size and time. */
    private static boolean stillCurrent(String key) {
        int t = key.lastIndexOf('|'), s = t > 0 ? key.lastIndexOf('|', t - 1) : -1;
        if (s <= 0) return false;
        try {
            BasicFileAttributes a = Files.readAttributes(Path.of(key.substring(0, s)), BasicFileAttributes.class);
            return a.isRegularFile() && Long.parseLong(key.substring(s + 1, t)) == a.size()
                && Long.parseLong(key.substring(t + 1)) == a.lastModifiedTime().toMillis();
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    // ---- mod sets --------------------------------------------------------------------------------------------------

    public Path modSetsDir() {
        return krlDir.resolve("modsets");
    }

    /** Saved set names, sorted ({@link #LAST_SET} excluded). */
    public List<String> modSets() {
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(modSetsDir())) return out;
        try (DirectoryStream<Path> s = Files.newDirectoryStream(modSetsDir(), "*.txt")) {
            for (Path p : s) {
                String n = p.getFileName().toString();
                n = n.substring(0, n.length() - 4);
                if (!n.equals(LAST_SET)) out.add(n);
            }
        } catch (IOException ignored) {
            // none
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    /** The set's ids, or null when it doesn't exist. */
    public List<String> loadModSet(String name) {
        Path f = modSetsDir().resolve(safeName(name) + ".txt");
        try {
            List<String> ids = new ArrayList<>();
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                String t = line.trim();
                if (!t.isEmpty() && !t.startsWith("#") && !ids.contains(t)) ids.add(t);
            }
            return ids;
        } catch (IOException e) {
            return null;
        }
    }

    public void saveModSet(String name, List<String> ids) throws IOException {
        Files.createDirectories(modSetsDir());
        Files.writeString(modSetsDir().resolve(safeName(name) + ".txt"), String.join("\n", ids) + "\n", StandardCharsets.UTF_8);
    }

    private static final java.util.regex.Pattern RESERVED =
        java.util.regex.Pattern.compile("(?i)(con|prn|aux|nul|com[1-9¹²³]|lpt[1-9¹²³])(\\..*)?");

    /**
     * File-name-safe set name: letters and digits of any script, space, dash, underscore, dot. Names Windows reserves
     * for devices ({@code con}, {@code nul}, {@code com1}, also with an extension) and names starting with a dot get
     * a leading underscore.
     */
    static String safeName(String name) {
        String s = name == null ? "" : name.trim().replaceAll("[^\\p{L}\\p{N} ._-]", "_");
        return s.isEmpty() || s.startsWith(".") || RESERVED.matcher(s.strip()).matches() ? "_" + s : s;
    }

    /** Mods by display name, for the picker. */
    public Map<String, InstalledMod> sortedByName() {
        Map<String, InstalledMod> out = new LinkedHashMap<>();
        installed.values().stream()
            .sorted((a, b) -> a.displayName().compareToIgnoreCase(b.displayName()))
            .forEach(m -> out.put(m.id(), m));
        return out;
    }
}
