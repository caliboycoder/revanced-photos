# Architecture

Data flow, component responsibilities, and security model for the Morphe Google Photos pipeline.

---

## Pipeline Flow

```mermaid
graph TD
    A[Trigger: CLI or GitHub Actions] --> B[Pre-flight: Java 21 64-bit + Node 20]
    B --> C[APK Discovery and Monolithic nodpi Validation]
    C --> D[Toolchain Resolution via GitHub API]
    D --> E[Download and Cache: morphe-cli, patches.mpp, uber-apk-signer]
    E --> F[Inject options.json: Spoof config + GmsCore auth]
    F --> G[Morphe CLI JVM Process with -Xmx4g Heap]
    G --> H[Smali Bytecode Modification and Resource Sanitization]
    H --> I[Compile Patched Multi-Dex and Modified Resources]
    I --> P[Post-patch DEX fixes: dist/core/postPatchFixes.js]
    P --> J[uber-apk-signer: ZipAlign + v1/v2/v3 Signing]
    J --> K[SHA-256 Digest Verification and Artifact Packaging]
    K --> L[Output: com.google.android.apps.photos-morphe-signed.apk]
```

---

## Components

### Morphe CLI

- Binary: `morphe-desktop-all.jar` from `MorpheApp/morphe-cli`
- Heap: `-Xmx4g -XX:+UseG1GC` to handle large (~200MB+) DEX files without OOM
- Injects runtime hooks into Dalvik/ART bytecode without breaking DEX structure

### Patch Bundle (`patches.mpp`)

Source: `RookieEnough/De-Vanced` or official Morphe patch repository.

Applied patches:

1. **Spoof features** — enables `NEXUS_PRELOAD` and `nexus_preload`, masks post-2016 Pixel flags
2. **GmsCore support** — renames the app to `app.morphe.android.apps.photos` and redirects Play Services calls to MicroG-RE (`app.revanced.android.gms`)
3. **Fix selected account persistence** — prevents account clearing across app restarts

### Post-patch DEX fixes

`build.mjs` (and `build.ps1` when Node.js is available) runs [`src/core/postPatchFixes.ts`](../src/core/postPatchFixes.ts) on the Morphe output before signing. It decompresses each `classes*.dex`, applies the fixes below, appends the changed DEX files to the archive, and rewrites the central directory. Every other entry keeps its bytes and offset; zipalign in uber-apk-signer then drops the superseded copies. Each fix finds its code by structure, not by obfuscated class names, so it survives Photos updates; when it finds nothing, the build logs a warning (a GitHub Actions annotation in CI) and continues.

Photos downloads its on-device ML models (Magic Eraser, Unblur, editor effects and others) with Mobile Data Download (MDD). MDD keeps a registry of file groups in `shared_prefs/gms_icing_mdd_groups.xml`, and a group only downloads after it is registered. On a GmsCore build the registry stays empty because of three separate problems, which the three fixes below remove in order. The chain was traced on a device with a debugger attached to a debuggable copy of the build (6 of 7 populators run, none reached `addFileGroup`) and confirmed by the result: after all three fixes the registry holds 21 groups, all owned by `app.morphe.android.apps.photos`, and 93 model files (about 403 MB) download over Wi-Fi.

Each fix is a same-size edit, so instruction addresses do not move and branch targets, try ranges and debug info stay valid. The DEX checksum and signature are recomputed.

#### `mdd-config-namespace`: read the stock configuration namespace

Each MDD file-group populator reads the list of model groups from a Phenotype flag in the namespace

```java
isDogfood ? "com.google.android.apps.photos" : context.getPackageName()
```

In 8.3.0.1035852144 six populator methods read seven such flags (`3015`, `45853708`, `45419289`, `45413976`, `45734901`, `45390976`, `45598536`). After the package rename, `getPackageName()` returns `app.morphe.android.apps.photos`, a namespace Google publishes nothing for. The fix rewrites the `getPackageName()` arm in place:

```smali
invoke-virtual {vX}, Landroid/content/Context;->getPackageName()Ljava/lang/String;   # 3 code units
move-result-object vY                                                               # 1 code unit
# becomes
const-string vY, "com.google.android.apps.photos"                                  # 2 code units
nop
nop
```

A method qualifies only if the `getPackageName()` result register also receives the `com.google.android.apps.photos` literal in the same method and the method loads a numeric Phenotype flag name.

#### `phenotype-provider-trust`: trust a GmsCore that is not a system app

Google's flag library reads a flag in one of two ways. Flags declared with a configuration namespace come from the app's own snapshot (`shared_prefs/<namespace>.xml`), which GmsCore fills through the Phenotype `commit` call; these already work with MicroG-RE. Flags declared with a content provider URI are read from the provider, and only after this test:

```java
(getApplicationInfo("app.revanced.android.gms", 0).flags & (FLAG_SYSTEM | FLAG_UPDATED_SYSTEM_APP)) != 0
```

MicroG-RE is a normal user app, so the test fails and every provider-backed flag returns its compiled default. The MDD populators are provider-backed, so they got an empty manifest list and registered nothing. The fix replaces the mask with the constant 1:

```smali
and-int/lit16 v7, v7, 0x81      # becomes:  const/16 v7, 0x1
```

A method qualifies only if it loads the `app.revanced.android.gms.phenotype` authority, the masked value is `ApplicationInfo.flags` from `getApplicationInfo(String, int)`, and the result is tested with `if-eqz`. In Photos 8.3.0 only three kinds of reader use the provider route: the model populators, MDD's own settings and Clearcut's public configuration. MicroG-RE's `ConfigurationProvider` answers those queries itself and refuses callers it does not know.

#### `mdd-owner-package`: accept Google's model groups under the renamed package

Every group Google delivers declares `owner_package = "com.google.android.apps.photos"`. MDD's `addFileGroup` drops a group whose owner differs from `getPackageName()`:

```java
if (group.hasOwnerPackage()) {
    if (!context.getPackageName().equals(group.getOwnerPackage())) {
        log("Added group = '%s' with wrong owner package: '%s' v.s. '%s' ");
        return false;
    }
} else {
    group = group.toBuilder().setOwnerPackage(context.getPackageName()).build();
}
```

Google's own builds avoid this for other package names with a per-populator transform that is off in release builds. The fix turns the `if-eqz` of the "has an owner" bit test into an unconditional `goto/16` with the same offset, so MDD takes the `else` arm and stamps the group with this app's package. MDD later looks groups up under `getPackageName()`, so the rewrite is also what makes stored groups findable.

```smali
and-int/2addr v3, v6
if-eqz v3, :else         # becomes:  goto/16 :else
```

A method qualifies only if it loads the `wrong owner package` log message, the `if-nez` before it tests `getPackageName().equals(owner)`, and the branch two instructions earlier is a bit test (`and-int*`) followed by `if-eqz` to a forward target that precedes the join point.

#### Limits

- These fixes only help with a GmsCore that serves Phenotype configuration, which today means MicroG-RE 7.5.0 or newer. ReVanced GmsCore returns an empty configuration for every Photos namespace.
- Only the groups that Google's flags deliver to the account register (21 on the test phone). The Persephone populators, which deliver the face-detector groups for on-phone face grouping, call Google's API with the app's package name and certificate and are not covered. People & pets for server-grouped accounts does not depend on any model.

### uber-apk-signer

- Binary: `uber-apk-signer.jar` from `patrickfav/uber-apk-signer`
- 4-byte zipalign for `mmap()`-optimized layouts
- Signs with v1 (JAR), v2 (APK Signature Scheme v2), and v3 (v3 scheme)

---

## Security Model

### Supply Chain

Toolchain assets are resolved from verified GitHub release repos over TLS. Downloaded to `./tools/` and validated before execution.

### Keystore Management

- CI: keystore supplied via encrypted repo secrets (`KEYSTORE_BASE64`, `KEY_STORE_PASS`, `KEY_ALIAS`, `KEY_PASS`), decoded into ephemeral runtime storage, never committed (enforced by `.gitignore`)
- Local: uber-apk-signer auto-generates a debug certificate if no keystore is provided

### Argument Injection Protection

All external process calls in `build.ps1` and `build.mjs` pass arguments via typed arrays (argv), not shell string interpolation. Prevents injection when handling arbitrary paths or env vars.

---

## Backup Spoofing Mechanism

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant App as Google Photos (Patched)
    participant Gms as MicroG-RE (GmsCore)
    participant Server as Google Photos Cloud API

    User->>App: Launch and sign in
    App->>Gms: Request OAuth 2.0 token
    Gms-->>App: Return auth token
    App->>App: Query device entitlements (Spoof features hook)
    Note over App: Injects NEXUS_PRELOAD + Pixel XL marlin model
    App->>Server: Upload media (original quality)
    Note over Server: Evaluates device fingerprint as Pixel XL (2016)
    Server-->>App: Upload succeeded (quota billed: 0 bytes)
```

1. Google Photos queries system feature flags via `PackageManager.hasSystemFeature()`.
2. The Spoof features patch intercepts these calls and asserts `com.google.android.apps.photos.NEXUS_PRELOAD` is present.
3. Google's upload endpoint applies the grandfathered 2016 Pixel XL policy: unlimited original-quality storage with zero quota deduction.
