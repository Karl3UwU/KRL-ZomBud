# Mod Signing

Mod signing is KRL ZomBud's way (inherited from ZombieBuddy) to verify that a Java mod JAR was approved by the author key it claims to come from.

It is not a safety guarantee. It is an identity and integrity check. For the full picture of what KRL ZomBud does and
does not protect against, see [SecurityModel.md](SecurityModel.md).

---

## The Short Version

A signed Java mod has two files:

- `YourMod.jar` - the Java code that will be loaded.
- `YourMod.jar.zbs` - a small signature file next to the JAR.

KRL ZomBud checks that:

1. The `.zbs` file names a Steam author ID.
2. If the mod is installed from Steam Workshop, the signer is the account that uploaded the Workshop item (asked from
   Steam's Workshop API, both in the game and in the launcher).
3. The JAR's SHA-256 hash matches the signed payload.
4. The signature was made by the public key that Steam account publishes on its profile as `JavaModZBS:<key>` (or a
   key from that profile that verified one of the author's JARs before and is remembered locally).

If all checks pass, KRL ZomBud knows: this exact JAR was signed by the key that Steam account published, and for a
Workshop mod, that account is the uploader.

There is no central list of authors. Upstream ZombieBuddy ships a hand-maintained, signed author registry; KRL ZomBud
does not use it.

---

## What Signing Proves

Signing proves file integrity:

- The JAR has not changed since it was signed.
- A copied `.zbs` file cannot validate a different JAR.
- If someone edits, repacks, or injects code into the JAR, the signature stops matching.

Signing also proves key identity:

- The signature was made by the private key corresponding to an accepted public key.
- The public key is associated with the signer SteamID64 through `JavaModZBS:<public key>` on the author's Steam
  profile. A key that verified before is remembered in `~/.krl_zombud/verified_author_keys.json`, so the check also
  works while Steam can't be reached.

Signing can support author trust:

- A user can approve one signed mod and choose to trust that author.
- Later JARs signed by the same trusted author key can be allowed without asking again.

---

## What Signing Does Not Prove

Signing does not prove that the mod is safe.

A malicious author can sign malicious code. A signature only says who signed the file, not whether the code is good.

Signing does not prove that the code was reviewed.

KRL ZomBud does not inspect source code, decompile JARs, or judge behavior.

Signing does not protect users if the author's private key is stolen.

If a private key leaks, someone else may be able to sign files as that author until the key is removed or replaced.

Signing does not automatically make unsigned mods bad.

Unsigned mods may be legitimate, especially during development or before an author has set up signing. KRL ZomBud can still ask users to approve unsigned mods depending on policy.

---

## Why Steam Identity Is Used

The public key alone is hard for users to understand. A SteamID64 gives KRL ZomBud a stable author identity to show and store trust against.

Steam identity is used for:

- displaying an author in the approval UI
- storing trusted-author decisions
- finding the author's public signing key
- checking that a signed Workshop mod was signed by the Workshop uploader, when that information is available

This prevents trust from being attached to a vague "some key". Instead, the trust decision is "trust signed Java mods from this Steam author".

Important: Steam identity is not magic security. It answers "is this the same author identity?" It does not answer "is this author trustworthy?"

---

## No Central Author Registry

KRL ZomBud has no list of "known" or "trusted" authors built in. Upstream ZombieBuddy ships one (a signed
`authors.json` that maps SteamID64s to names and keys); KRL ZomBud dropped it on purpose. Being on such a list says
nothing about the next JAR: a listed author can go rogue, or their account or key can be stolen, and the list would
keep vouching for them. Trust stays per exact JAR (approvals are stored by SHA-256) and per author only when the user
ticks "trust this author" themselves.

What replaces the list:

- **The key comes from the author's Steam profile** (`JavaModZBS:<64 hex public key>` anywhere in the profile, usually
  the summary). Authors who used to rely on the registry instead of their profile need to publish their key there.
- **The signature must come from the Workshop uploader.** For a Workshop mod, the signer SteamID64 in the `.zbs` must
  be the item's uploader. Sign with the same Steam account that uploads the mod.
- **Keys that verified before are cached** in `~/.krl_zombud/verified_author_keys.json`, so a signed mod keeps
  verifying when Steam is down or rate-limits the profile request.

### Why not just use the Steam profile name?

Steam display names are not reliable author identities.

They can change at any time, may contain formatting or confusing impersonation text, and may be unavailable due to privacy settings, network failures, rate limits, or Steam pages returning different content. A live profile name is therefore not a good thing to store as a trust label.

The stable identity is the SteamID64, and that is what KRL ZomBud shows ("Signed by Steam user 7656119...") and
stores trust against.

---

## What Is Signed

KRL ZomBud signs a canonical payload based on:

```text
ZBS:<SteamID64>:<JAR_SHA256>
```

The same author may need to use the same signed JAR in local installs, test uploads, mirrors, or multiple Workshop items. When a Workshop uploader ID is available, KRL ZomBud checks it separately against the signer SteamID64.

---

## The `.zbs` File

A `.zbs` file is stored next to the JAR:

```text
YourMod.jar
YourMod.jar.zbs
```

The sidecar contains:

```text
ZBS
SteamID64:<author steam id>
Signature:<ed25519 signature hex>
```

Users and mod packs should distribute the `.zbs` file together with the JAR. If the `.zbs` file is missing, the mod is treated as unsigned.

---

## Public And Private Keys

The author keeps a private key locally. This key should not be shared or committed to a repository.

The public key is published so KRL ZomBud can verify signatures. KRL ZomBud reads it from the author's Steam profile
summary as `JavaModZBS:<64 hex public key>`, and remembers a key once it has verified a JAR.

The private key signs mod JARs. The public key verifies them.

---

## Trust Author

When KRL ZomBud shows a signed mod, the user may choose to trust the author.

If the user trusts the author:

- KRL ZomBud records trust for that author's SteamID64.
- Future JARs signed by that author can be allowed automatically.
- The JAR still has to verify cryptographically.

Trust does not mean "allow any file with this SteamID64 written in it". The signature must still match the JAR and the author's public key.

---

## Failure Cases

Common signature failure cases:

- `YourMod.jar.zbs` is missing.
- The JAR was rebuilt after signing, but the `.zbs` file was not regenerated.
- The `.zbs` file belongs to another JAR.
- The public key is missing from the Steam profile.
- The Steam profile key is malformed.
- The JAR doesn't match the author's remembered key and the Steam profile can't be loaded to check for a new one.
- The signer SteamID64 does not match the Workshop item uploader.
- The author's private key or configured SteamID64 is wrong.

All of these block the jar. A Steam profile that can't be loaded because of a network error or a Steam rate limit is
different: the jar is not blocked, it just isn't treated as verified and goes through normal approval. See
[SecurityModel.md](SecurityModel.md#when-a-signature-check-fails).

---

## Advice For Mod Authors

- Keep your private key private.
- Sign the final JAR you distribute.
- Regenerate the `.zbs` file after every JAR rebuild.
- Distribute `YourMod.jar.zbs` alongside `YourMod.jar`.
- Publish your public key once by putting `JavaModZBS:<key>` on your Steam profile. There is no registry to submit it to.
- Sign with the Steam account that uploads the mod to the Workshop: a signature from any other account is invalid.
- Do not promise that signing means your mod is "safe". Say that signing lets users verify the JAR came from your author key and was not changed after signing.

For setup commands and Gradle configuration, see [Modding Guide](ModdingGuide.md#signing-your-mod-optional).
