package io.github.karl3uwu.zombud.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Turns a requested mod list (a save's mods.txt, a server's Mods=, a picked set) into what a launch loads: missing
 * requirements that are installed are added, the order honours {@code require}, {@code loadModAfter} and
 * {@code loadModBefore} (otherwise the requested order is kept), and every problem is described in plain words.
 *
 * <p>Errors (red) mean the set can't be launched as it is; warnings (amber) mean it launches but something is off
 * (usually a mod's Java part stays off). A jar that needs approval is still listed: the launcher asks before launch.
 */
public final class Resolver {
    public enum Severity { ERROR, WARNING }

    public enum Kind {
        MISSING("not installed"),
        MISSING_DEPENDENCY("needs a mod that isn't installed"),
        INCOMPATIBLE("incompatible with another mod in the set"),
        NEEDS_NEWER_GAME("needs a newer game build"),
        NOT_VERIFIED_FOR_BUILD("not verified for this game build"),
        NEEDS_NEWER_LOADER("needs a newer KRL ZomBud"),
        LOADER_TOO_NEW("made for an older KRL ZomBud"),
        MADE_FOR_ZOMBIEBUDDY("made for ZombieBuddy"),
        JAR_MISSING("Java jar missing"),
        NEEDS_APPROVAL("Java part needs your approval"),
        BLOCKED("Java part blocked"),
        SIGNATURE_INVALID("signature invalid"),
        SIGNATURE_BLOCKED("Java part blocked: invalid signature"),
        LOAD_ORDER("load order conflict");

        public final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    public record Problem(String modId, Kind kind, Severity severity, String message) {}

    /** What the launcher found out about a jar's {@code .zbs} signature before launch. */
    public enum SigState {
        /** Not looked at (no signature check configured). */
        NOT_CHECKED,
        /** No {@code .zbs} next to the jar. */
        UNSIGNED,
        VALID,
        /** Signed, but the author's key couldn't be fetched (offline, Steam rate limit): normal approval rules. */
        UNVERIFIED,
        /** Signed, and the signature is genuinely invalid: loads only after an explicit "Load anyway as unsigned". */
        INVALID
    }

    /** @param detail why (for INVALID / UNVERIFIED), or the signer; may be empty */
    public record SigInfo(SigState state, String detail) {
        public static final SigInfo NOT_CHECKED = new SigInfo(SigState.NOT_CHECKED, "");

        public SigInfo {
            state = state != null ? state : SigState.NOT_CHECKED;
            detail = detail != null ? detail : "";
        }
    }

    /**
     * Signature input for {@link #resolve}.
     *
     * @param lookup         (jar path, sha256) -> what its signature check found
     * @param loadAsUnsigned sha256 -> the approvals file has an explicit "Load anyway as unsigned" allow for it
     * @param blockInvalid   {@code block_invalid_signatures}: an invalid signature blocks the jar outright
     */
    public record Signatures(BiFunction<Path, String, SigInfo> lookup, Predicate<String> loadAsUnsigned, boolean blockInvalid) {
        public static final Signatures NONE = new Signatures((p, s) -> SigInfo.NOT_CHECKED, s -> false, false);
    }

    /**
     * A Java jar the session should load (approval may still be needed). For a jar whose signature is invalid,
     * {@code approved} is TRUE only for an explicit "Load anyway as unsigned" allow of that exact hash.
     */
    public record Jar(Path path, String sha256, String pkg, Boolean approved, SigInfo sig) {
        public Jar {
            sig = sig != null ? sig : SigInfo.NOT_CHECKED;
        }

        public Jar(Path path, String sha256, String pkg, Boolean approved) {
            this(path, sha256, pkg, approved, SigInfo.NOT_CHECKED);
        }

        public boolean signatureInvalid() {
            return sig.state() == SigState.INVALID;
        }
    }

    /**
     * @param mod      null when not installed
     * @param addedFor id of the mod that pulled this one in as a requirement, or null when it was requested
     */
    public record Entry(String id, InstalledMod mod, String addedFor, List<Jar> jars, List<Problem> problems) {
        public Severity worst() {
            return Resolver.worst(problems);
        }
    }

    public record Resolution(List<Entry> entries, List<Problem> problems) {
        public Severity worst() {
            return Resolver.worst(problems);
        }

        public boolean launchable() {
            return worst() != Severity.ERROR;
        }

        public List<String> ids() {
            return entries.stream().filter(e -> e.mod() != null).map(Entry::id).toList();
        }

        public List<Jar> jarsNeedingApproval() {
            return entries.stream().flatMap(e -> e.jars().stream()).filter(j -> j.approved() == null).toList();
        }

        public Entry entry(String id) {
            return entries.stream().filter(e -> e.id().equals(id)).findFirst().orElse(null);
        }
    }

    /** Java packages that are never loaded as mods: KRL ZomBud itself and upstream ZombieBuddy. */
    public static final String OWN_PKG = "io.github.karl3uwu.zombud";
    public static final String UPSTREAM_PKG = "me.zed_0xff.zombie_buddy";

    private final Map<String, InstalledMod> installed;
    private final String gameBuild;
    private final String loaderVersion;
    private final Function<Path, String> sha256;
    private final Function<String, Boolean> approval;
    private final Signatures signatures;

    /**
     * @param sha256   jar path -> SHA-256 hex (callers cache it)
     * @param approval SHA-256 -> TRUE approved, FALSE denied, null undecided
     */
    public Resolver(Map<String, InstalledMod> installed, String gameBuild, String loaderVersion,
                    Function<Path, String> sha256, Function<String, Boolean> approval) {
        this(installed, gameBuild, loaderVersion, sha256, approval, Signatures.NONE);
    }

    /** As above, with what the signature checks found ({@link Signatures}). */
    public Resolver(Map<String, InstalledMod> installed, String gameBuild, String loaderVersion,
                    Function<Path, String> sha256, Function<String, Boolean> approval, Signatures signatures) {
        this.installed = installed;
        this.gameBuild = gameBuild;
        this.loaderVersion = loaderVersion;
        this.sha256 = sha256;
        this.approval = approval;
        this.signatures = signatures != null ? signatures : Signatures.NONE;
    }

    public Resolution resolve(List<String> requested) {
        // 1. requested ids plus installed requirements, depth first, requested order kept
        Map<String, String> addedFor = new LinkedHashMap<>();
        for (String raw : requested) {
            String id = ModInfo.normalizeId(raw);
            if (id != null) addWithRequirements(id, null, addedFor, new LinkedHashSet<>());
        }
        for (String raw : requested) { // requested mods count as requested even when pulled in earlier
            String id = ModInfo.normalizeId(raw);
            if (id != null && addedFor.containsKey(id)) addedFor.put(id, null);
        }
        List<String> ids = new ArrayList<>(addedFor.keySet());
        Set<String> inSet = new LinkedHashSet<>(ids);

        // 2. problems per mod
        Map<String, List<Problem>> problems = new HashMap<>();
        Map<String, List<Jar>> jars = new HashMap<>();
        for (String id : ids) {
            List<Problem> ps = new ArrayList<>();
            List<Jar> js = new ArrayList<>();
            InstalledMod m = installed.get(id);
            if (m == null) {
                String by = addedFor.get(id);
                ps.add(by == null
                    ? new Problem(id, Kind.MISSING, Severity.ERROR, id + " is not installed. Subscribe to it on the Workshop or remove it from the list.")
                    : new Problem(id, Kind.MISSING_DEPENDENCY, Severity.ERROR, by + " needs " + id + ", which is not installed. Subscribe to it on the Workshop."));
            } else {
                check(m, inSet, ps, js);
            }
            problems.put(id, ps);
            jars.put(id, js);
        }

        // 3. order
        List<String> ordered = order(ids, inSet, problems);
        List<Entry> entries = new ArrayList<>();
        List<Problem> all = new ArrayList<>();
        for (String id : ordered) {
            Entry e = new Entry(id, installed.get(id), addedFor.get(id), List.copyOf(jars.get(id)), List.copyOf(problems.get(id)));
            entries.add(e);
            all.addAll(e.problems());
        }
        return new Resolution(List.copyOf(entries), List.copyOf(all));
    }

    private void addWithRequirements(String id, String by, Map<String, String> out, Set<String> path) {
        if (out.containsKey(id) || !path.add(id)) return;
        InstalledMod m = installed.get(id);
        if (m != null) {
            for (String req : m.info().require()) {
                if (!installedOrListed(req, out)) continue; // missing ones are added below, after their dependent
                addWithRequirements(req, id, out, path);
            }
        }
        out.putIfAbsent(id, by);
        if (m != null) {
            for (String req : m.info().require()) {
                if (!out.containsKey(req)) out.put(req, id); // not installed: listed so the problem shows
            }
        }
        path.remove(id);
    }

    private boolean installedOrListed(String id, Map<String, String> out) {
        return installed.containsKey(id) || out.containsKey(id);
    }

    private void check(InstalledMod m, Set<String> inSet, List<Problem> ps, List<Jar> js) {
        ModInfo info = m.info();
        String name = m.displayName();
        for (String other : info.incompatible()) {
            if (inSet.contains(other)) {
                ps.add(new Problem(m.id(), Kind.INCOMPATIBLE, Severity.ERROR, name + " is incompatible with " + other + ". Remove one of them."));
            }
        }
        if (!Version.isUnknown(gameBuild)) {
            if (info.versionMin() != null && Version.compareCore(gameBuild, info.versionMin()) < 0) {
                ps.add(new Problem(m.id(), Kind.NEEDS_NEWER_GAME, Severity.ERROR,
                    name + " needs game build " + info.versionMin() + " or newer (you have " + gameBuild + ")."));
            }
            if (info.versionMax() != null && Version.compareCore(gameBuild, info.versionMax()) > 0) {
                ps.add(new Problem(m.id(), Kind.NOT_VERIFIED_FOR_BUILD, Severity.WARNING,
                    name + " was made for game build " + info.versionMax() + " or older; it may not work on " + gameBuild + "."));
            } else if (!m.isBuild42Layout() && Version.compareCore(gameBuild, "42") >= 0) {
                ps.add(new Problem(m.id(), Kind.NOT_VERIFIED_FOR_BUILD, Severity.WARNING,
                    name + " has no Build 42 folder; it was made for an older game build and may not work."));
            }
        }
        if (info.jars().isEmpty()) return;
        if (info.madeForZombieBuddy()) {
            ps.add(new Problem(m.id(), Kind.MADE_FOR_ZOMBIEBUDDY, Severity.WARNING,
                name + " was made for ZombieBuddy, not KRL ZomBud: its Java part won't load (its Lua part still does). The mod's author needs to update it."));
            return;
        }
        // the launcher starts the client: like the agent there, server-only jars (media/java/server/) don't count
        if (!info.hasJarFor(false)) return;
        ModInfo.JarEntry jar = info.jarFor(loaderVersion, false);
        if (jar == null) {
            ModInfo.JarEntry first = info.jars().stream().filter(j -> j.runsOn(false)).findFirst().orElseThrow();
            boolean tooOld = first.krlMin() != null && Version.compare(loaderVersion, first.krlMin()) < 0;
            ps.add(tooOld
                ? new Problem(m.id(), Kind.NEEDS_NEWER_LOADER, Severity.WARNING,
                    name + " needs KRL ZomBud " + first.krlMin() + " or newer (you have " + loaderVersion + "): its Java part won't load.")
                : new Problem(m.id(), Kind.LOADER_TOO_NEW, Severity.WARNING,
                    name + " was made for KRL ZomBud up to " + first.krlMax() + " (you have " + loaderVersion + "): its Java part won't load."));
            return;
        }
        String pkg = info.javaPkgName();
        // Only KRL ZomBud's own package (exactly) is skipped: subpackages such as the KRL DevTools mod
        // (io.github.karl3uwu.zombud.devtools) are real mods. Same rule as the agent's ModIdentity.isNeverLoadedAsMod.
        if (pkg != null && (pkg.equals(OWN_PKG) || pkg.equals(UPSTREAM_PKG) || pkg.startsWith(UPSTREAM_PKG + "."))) {
            if (pkg.startsWith(UPSTREAM_PKG)) {
                ps.add(new Problem(m.id(), Kind.MADE_FOR_ZOMBIEBUDDY, Severity.WARNING,
                    name + " is upstream ZombieBuddy, which isn't meant to run together with KRL ZomBud: its Java part never"
                        + " loads here, and its Lua part may show errors or an install notice in game. Keep it if you also"
                        + " play with ZombieBuddy."));
            }
            return; // KRL ZomBud's own mod: the agent is already running
        }
        Path path = m.jarPath(jar);
        if (!Files.isRegularFile(path) || pkg == null) {
            ps.add(new Problem(m.id(), Kind.JAR_MISSING, Severity.WARNING, pkg == null
                ? name + "'s mod.info names a Java jar but no javaPkgName: its Java part won't load."
                : name + "'s Java jar " + jar.path() + " is missing: its Java part won't load."));
            return;
        }
        String sha = sha256.apply(path);
        if (sha == null) {
            ps.add(new Problem(m.id(), Kind.JAR_MISSING, Severity.WARNING, name + "'s Java jar can't be read: its Java part won't load."));
            return;
        }
        Path abs = path.toAbsolutePath().normalize();
        SigInfo sig = signatures.lookup().apply(abs, sha);
        if (sig == null) sig = SigInfo.NOT_CHECKED;
        Boolean ok = approval.apply(sha);
        if (sig.state() == SigState.INVALID) {
            // Same rules as the agent (doc/SecurityModel.md): with block_invalid_signatures it never loads; otherwise
            // only an explicit "Load anyway as unsigned" for this exact hash counts, never a plain earlier allow.
            if (signatures.blockInvalid()) {
                ps.add(new Problem(m.id(), Kind.SIGNATURE_BLOCKED, Severity.WARNING, name + "'s Java part is blocked: its signature is"
                    + " INVALID and \"Hard-block mods with an invalid signature\" is on. Its Lua part still loads."));
                return;
            }
            if (Boolean.FALSE.equals(ok)) {
                ps.add(new Problem(m.id(), Kind.BLOCKED, Severity.WARNING, name + "'s Java part is blocked (you denied this jar). Its Lua part still loads."));
                return;
            }
            ok = signatures.loadAsUnsigned().test(sha) ? Boolean.TRUE : null;
            ps.add(new Problem(m.id(), Kind.SIGNATURE_INVALID, Severity.WARNING, ok == null
                ? name + "'s Java jar has an INVALID signature: it may have been modified or tampered with. It loads only if you"
                    + " choose \"" + InvalidSignatureText.LOAD_ANYWAY + "\" before launch."
                : name + "'s Java jar has an INVALID signature; it loads as unsigned because you chose \""
                    + InvalidSignatureText.LOAD_ANYWAY + "\" for this exact jar."));
            js.add(new Jar(abs, sha, pkg, ok, sig));
            return;
        }
        if (Boolean.FALSE.equals(ok)) {
            ps.add(new Problem(m.id(), Kind.BLOCKED, Severity.WARNING, name + "'s Java part is blocked (you denied this jar). Its Lua part still loads."));
            return;
        }
        if (ok == null) {
            ps.add(new Problem(m.id(), Kind.NEEDS_APPROVAL, Severity.WARNING, name + " has a Java part that needs your approval before launch."));
        }
        js.add(new Jar(abs, sha, pkg, ok, sig));
    }

    /**
     * Stable topological order: a mod comes after the mods it requires or loads after, and before the mods it
     * loads before; otherwise the given order. A cycle keeps the given order for the mods involved.
     */
    private List<String> order(List<String> ids, Set<String> inSet, Map<String, List<Problem>> problems) {
        Map<String, Set<String>> before = new HashMap<>(); // id -> ids that must come before it
        for (String id : ids) before.put(id, new LinkedHashSet<>());
        for (String id : ids) {
            InstalledMod m = installed.get(id);
            if (m == null) continue;
            for (String r : m.info().require()) if (inSet.contains(r) && !r.equals(id)) before.get(id).add(r);
            for (String a : m.info().loadModAfter()) if (inSet.contains(a) && !a.equals(id)) before.get(id).add(a);
            for (String b : m.info().loadModBefore()) if (inSet.contains(b) && !b.equals(id)) before.get(b).add(id);
        }
        Map<String, Integer> pos = new HashMap<>();
        for (int i = 0; i < ids.size(); i++) pos.put(ids.get(i), i);
        List<String> out = new ArrayList<>();
        Set<String> done = new LinkedHashSet<>();
        List<String> pending = new ArrayList<>(ids);
        while (!pending.isEmpty()) {
            String next = null;
            for (String id : pending) {
                if (done.containsAll(before.get(id))) { next = id; break; }
            }
            if (next == null) { // cycle: take the earliest remaining one
                next = pending.stream().min(Comparator.comparing(pos::get)).orElseThrow();
                problems.get(next).add(new Problem(next, Kind.LOAD_ORDER, Severity.WARNING,
                    next + " is part of a load order loop (require / loadModAfter / loadModBefore); the list order is used."));
            }
            out.add(next);
            done.add(next);
            pending.remove(next);
        }
        return out;
    }

    public static Severity worst(List<Problem> ps) {
        Severity w = null;
        for (Problem p : ps) {
            if (p.severity() == Severity.ERROR) return Severity.ERROR;
            w = Severity.WARNING;
        }
        return w;
    }
}
