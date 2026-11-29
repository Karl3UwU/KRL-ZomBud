package io.github.karl3uwu.zombud;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * In-memory allow/deny decisions for Java mod JARs, keyed by SHA-256 hash.
 * Each JAR binary is uniquely identified by its hash; the decision is true for allow, false for deny.
 * An allow can additionally be marked "load anyway as unsigned": the user explicitly chose to load that exact jar
 * although its .zbs signature is invalid. Only such an allow lets a jar with an invalid signature load.
 * Hashes compare case-insensitively (kept in lower case), as in krl-core's {@code Approvals}.
 */
public final class JarDecisionTable {

    private final Map<String, Boolean> byHash = new HashMap<>();
    private final Set<String> loadAsUnsigned = new HashSet<>();

    private static String key(String sha256) {
        return sha256 == null ? null : sha256.toLowerCase(Locale.ROOT);
    }

    public Boolean get(String sha256) {
        return sha256 == null ? null : byHash.get(key(sha256));
    }

    /** Records a normal decision; it replaces (clears) an earlier "load anyway as unsigned" mark for the hash. */
    public void put(String sha256, Boolean decision) {
        if (sha256 != null && decision != null) {
            byHash.put(key(sha256), decision);
            loadAsUnsigned.remove(key(sha256));
        }
    }

    /** Records an explicit "load anyway as unsigned" allow for a jar whose signature is invalid. */
    public void putLoadAsUnsigned(String sha256) {
        if (sha256 != null) {
            byHash.put(key(sha256), Boolean.TRUE);
            loadAsUnsigned.add(key(sha256));
        }
    }

    /** True only when the current decision for the hash is an explicit "load anyway as unsigned" allow. */
    public boolean isLoadAsUnsigned(String sha256) {
        return sha256 != null && loadAsUnsigned.contains(key(sha256)) && Boolean.TRUE.equals(byHash.get(key(sha256)));
    }

    public boolean contains(String sha256) {
        return sha256 != null && byHash.containsKey(key(sha256));
    }

    public Set<String> hashes() {
        return byHash.keySet();
    }

    public boolean isEmpty() {
        return byHash.isEmpty();
    }

    public int size() {
        return byHash.size();
    }

    public JarDecisionTable copy() {
        JarDecisionTable c = new JarDecisionTable();
        c.byHash.putAll(this.byHash);
        c.loadAsUnsigned.addAll(this.loadAsUnsigned);
        return c;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof JarDecisionTable that)) return false;
        return byHash.equals(that.byHash) && loadAsUnsigned.equals(that.loadAsUnsigned);
    }

    @Override
    public int hashCode() {
        return Objects.hash(byHash, loadAsUnsigned);
    }
}
