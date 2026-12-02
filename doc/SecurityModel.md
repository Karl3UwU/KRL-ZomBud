# Security Model

What KRL ZomBud does and does not protect you from when you use Java mods. This page describes what the code does
today; [ModSigning.md](ModSigning.md) has the details of `.zbs` signatures.

## Java mods are not sandboxed

Lua mods run inside the game's Lua VM. **Java mods do not.** A Java mod jar is loaded into the game's JVM with the same
rights as the game itself, which means the same rights as your user account: it can read and write your files, open
network connections, start programs and change other mods or KRL ZomBud itself. Nothing in KRL ZomBud limits what a
loaded jar can do.

Everything below is about deciding **which jars get loaded**. Once a jar is loaded, no check applies to it.

## Approval: you decide per exact jar

Before a Java mod jar is loaded, KRL ZomBud computes its SHA-256 and looks it up in your approvals. A decision is tied
to that exact hash, not to the mod name, folder or Workshop item. If a mod updates and the jar changes by one byte, it
counts as a new jar and you are asked again.

- **Where:** `~/.krl_zombud/mod_approvals.json` (`%USERPROFILE%\.krl_zombud\mod_approvals.json` on Windows). Each
  entry stores the mod id, Workshop id (if any), `jar_hash`, `decision` (`true` allow, `false` deny), a time and, for
  signed jars, the signer's SteamID64. Delete an entry to be asked again.
- **In the game:** with the default `policy=prompt`, unknown jars are listed in an approval dialog (Swing, ImGui,
  tinyfd or console, see `frontend=` in [CommandLine.md](CommandLine.md)). You can keep a decision for this session
  only or save it. Holding Shift while the game loads shows the dialog again for every jar.
- **In the launcher:** before launch, the launcher shows "Allow Java mods?" for jars that have no decision yet and saves
  your answer to the same file. In the game, the agent checks again that each jar's SHA-256 matches what the launcher
  saw, that its signature does not block it, and that it is approved. If any check fails, the jar is skipped.
- `policy=deny-new` loads only jars that are already approved and never asks. `policy=allow-all` loads every jar
  without asking and turns off signature checks, except one: a jar whose signature is genuinely invalid is still not
  loaded without an explicit "Load anyway as unsigned" (see below). The policy is fixed when the agent starts, before
  any mod jar is on the class path.

## What a `.zbs` signature proves

A `.zbs` file next to a jar says "SteamID64 X signed the jar with this SHA-256", using an Ed25519 key. When it
verifies, you know:

- the jar has not changed since that key signed it, and
- the key is the one that SteamID64 published on their Steam profile (see where keys come from below), and
- for a Workshop mod whose uploader is known, the signer is the Workshop uploader: a signature has to come from the
  account that uploaded the item, checked with Steam's Workshop API (in the game and in the launcher).

A signature proves **who signed the jar**. It does not prove the code is safe, reviewed or free of bugs. A malicious
author can sign malicious code, and a stolen private key can sign anything.

If you tick "trust this author" for a signed jar, later jars that verify against the same author's key are approved
automatically, for that session only. The trusted SteamID64s are kept in `~/.krl_zombud/config.json`. Trust is only
ever your own choice, and every jar still needs a valid signature.

### Where public keys come from

There is **no central author registry**. Upstream ZombieBuddy ships a hand-maintained, signed list of authors and
their keys; KRL ZomBud does not use it, because a listed author can still go rogue or have their account or key
stolen, so such a list only gives a false sense of safety. Keys come from two places, in this order:

1. **Keys that verified before.** A key that successfully verified one of the author's jars is remembered in
   `~/.krl_zombud/verified_author_keys.json` (the game and the launcher share it), so that author's signed mods can
   still be verified when Steam can't be reached. Like the other files in that folder, it is only as safe as your
   user account.
2. **The author's Steam profile.** KRL ZomBud loads the author's public Steam profile page and looks for
   `JavaModZBS:<64 hex key>`. This relies on Steam's HTTPS and on whoever controls that Steam account: someone who
   takes over the account can publish their own key. Responses are cached in memory for `http_cache_ttl` seconds
   (default 3600). A profile key that verifies a jar is added to the remembered keys.

If a remembered key doesn't match a jar, the profile is asked as well (the author may have a new key). If the profile
can't be loaded either, the signature counts as invalid (see below).

### When a signature check fails

- **A signature that doesn't match** (the jar was changed, the `.zbs` belongs to another jar, the key doesn't verify
  it, the signer isn't the Workshop uploader, or the `.zbs` is malformed) counts as **invalid**. So does a Steam
  profile that loads but has no `JavaModZBS:` key. What happens then depends on `block_invalid_signatures`:
  - **Off (default):** the jar is listed in the approval dialog in red, with the warning "SIGNATURE INVALID: this jar
    does not match its author's signature. It may have been modified or tampered with. Loading it runs its code with
    full access to your computer." It is denied by default; "trust this author" is unavailable; Swing and ImGui ask
    a second time before accepting, tinyfd asks twice, and the console frontend wants the word `LOAD-UNSIGNED` typed.
    Only an explicit "Load anyway as unsigned" loads it. That choice is tied to the exact SHA-256 and saved (when you
    save decisions) as `"load_as_unsigned": true` in `mod_approvals.json`. An ordinary approval of the same hash, made
    before the signature turned out invalid or by the launcher, does **not** count: you are asked again. Trusted
    authors never auto-approve it, `policy=allow-all` does not load it, `policy=deny-new` keeps it blocked. The jar
    is never marked as signed or verified and can't be registered for preload.
  - **On:** the jar is always blocked, as in earlier builds; the dialog shows it denied with no way to allow it. Turn
    this on if you worry about accepting one by mistake: launcher **Settings** > "Hard-block mods with an invalid
    signature", which writes `"block_invalid_signatures": true` to `~/.krl_zombud/config.json` (or start the game
    with `block_invalid_signatures=true`; either one being `true` blocks).
- **Launcher sessions** have no in-game dialog, so the launcher checks `.zbs` signatures itself before launch, with
  the same code as the game (remembered keys, the Steam profile and, for Workshop mods, the uploader from Steam's
  Workshop API). Its "Allow Java mods?" prompt shows an invalid jar in red and offers "Load anyway as unsigned",
  saved as `"load_as_unsigned": true` for that exact SHA-256; a plain "Allow" is not enough. In the game, the agent
  checks again. When the launcher can't reach Steam's Workshop API, it skips the uploader check (as the game does),
  the signature note says "uploader not checked (offline)", and it asks again on the next launch.
- **Preloaded mods** are loaded before any dialog, so an invalid (or unverifiable) signature always blocks them.
- **A temporary network problem** (no connection, timeout, an HTTP error page, Steam rate limit) while fetching the
  author's key **does not block the jar as if it had been tampered with.** The signature counts as "could not be verified": the jar is not
  marked as verified, trusted-author auto-approval doesn't apply, and the normal approval rules decide (a saved
  approval for that exact SHA-256 still applies; an unknown jar is still asked about, or skipped with
  `policy=deny-new`). On a rate limit, KRL ZomBud retries once. The exception: if a remembered key for that author
  exists and the signature doesn't match it, the signature counts as invalid (see above) even while Steam is
  unreachable. Preloaded mods (loaded before the approval step) are not loaded at all when their signature can't be
  verified. If only the Workshop uploader can't be looked up, the uploader check is skipped and the signature is
  checked as usual.

## Unsigned mods

Unsigned jars (no `.zbs` file) are allowed by default and go through the normal approval prompt, like any other
unknown jar. Start the game with `allow_unsigned_mods=false` to block every jar without a `.zbs` file (unless
`policy=allow-all`).

## Steam Workshop ban check

For Workshop mods, KRL ZomBud asks the Steam Web API (`GetPublishedFileDetails`, the same request that gives the
uploader) whether the item is banned. A banned
item's jar is not loaded even if you approved it, and if its uploader was a trusted author, that trust is removed. If
Steam can't be reached the ban status is unknown and the jar is not blocked for that reason. Mods that aren't from the
Workshop have no ban check. The ban check applies when the game loads its own mod list. Preloaded mods and launcher
sessions (see [SessionFile.md](SessionFile.md)) check hash, signature and approval but not the ban status.

## Developer access (DevAccess)

Some loader internals are kept off the public surface: the agent's `Instrumentation` (which can rewrite any loaded
class), the live agent-argument map and the config directory. `Instrumentation` and the argument getters are not
public; the config directory (`config_dir`, where approvals, trusted authors and author keys are read) is fixed when
the agent starts, so changing the arguments later can't point the loader at another approvals file.

The KRL DevTools mod needs `Instrumentation` and the arguments, so there is exactly one documented way in:
`io.github.karl3uwu.zombud.api.DevAccess`. It answers only when both hold:

1. **You turned it on**: `devtools=true` as an agent argument, `"devtools": true` in `~/.krl_zombud/config.json`, or
   the launcher's Settings toggle. Off by default; read once at game start.
2. **The caller is KRL DevTools**: the calling class (found with a `StackWalker`) was defined from the jar of the
   loaded mod with id `KRLDevTools`. The loader records which jar each mod class came from when it defines it; a jar
   whose Java side was turned off doesn't count.

Every other call gets a `SecurityException`, and each grant is logged once per calling class. The KRL DevTools jar is
still approved by its SHA-256 like any other jar; the mod id comes from its `mod.info`, so a jar that claims the id
`KRLDevTools` and that you approve gets the same access.

This is **defence in depth, not a sandbox.** It stops mods from getting these handles by a plain method call or by
accident. A loaded Java mod can still use reflection on loader internals, edit `config.json` or
`mod_approvals.json` on disk, or attach its own agent; see below.

## What is not guaranteed

- **No sandbox, no code review.** KRL ZomBud never inspects what a jar does. Approval and signatures only decide whether
  it is loaded.
- **Loaded code can undo the checks.** A Java mod runs in the same JVM as the loader and with your user rights. It can
  edit `mod_approvals.json` or `config.json`, change the loader through reflection, or replace files in the game
  folder. Protection holds only until the first malicious jar is loaded. (Keeping `Instrumentation` and the agent
  arguments behind `DevAccess` only raises the bar; it doesn't change this.)
- **Trust in identity, not intent.** A valid signature, or an author you chose to trust, says nothing about whether
  the author is honest or their key is still safe.
- **Steam is trusted.** The profile key, the uploader check and the ban check all depend on Steam's answers.
- **Lua mods and other files** (Lua scripts, textures, maps) are not covered by approvals or signatures.
- **The installer, launcher and `KRLZomBud.jar` itself** are not verified by KRL ZomBud at runtime. Get them from the
  [GitHub releases](https://github.com/Karl3UwU/KRL-ZomBud/releases) or build them yourself.
