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
    I --> P[Post-patch DEX fixes and in-app updater: dist/core/postPatchFixes.js]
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

### Pinned toolchain

`config.json` pins each tool to a release and a file (`toolchain.<tool>.tag` and `.sha256`): Morphe CLI 2.6.3, De-Vanced patches 1.6.6 and uber-apk-signer 1.3.0, the versions every tested APK was built with. `build.mjs` fetches that release by tag, checks the SHA-256 and only then moves the file into `tools/`; a file that does not match stops the build, and a cached copy is used only if it matches too.

The pin exists because the weekly build used to take the newest release of each tool. On Dec 27 that brought in De-Vanced 2.0.0 (Morphe Patcher 2.0), whose GmsCore patch is wired to MicroG-RE 8's package `app.morphe.android.gms`. The release then no longer matched the MicroG-RE 7.x in the install notes, and `phenotype-provider-trust` stopped finding its strings. To move to newer tools, try them with `TOOLCHAIN_LATEST=true`, test the result on a phone, then update `tag` and `sha256`. Moving to MicroG-RE 8 also changes `gmsCore.packageName` and the strings the fixes search for.

As a second line of defence, the post-patch step reads the manifest of the Morphe output (`src/core/gmsCorePackage.ts`) and fails when it is wired to a GmsCore package other than `gmsCore.packageName`. `build.ps1` passes the same value through `--expect-gms-package`.

### Patch Bundle (`patches.mpp`)

Source: `RookieEnough/De-Vanced` (pinned, see above) or official Morphe patch repository.

Applied patches:

1. **Spoof features** — enables `NEXUS_PRELOAD` and `nexus_preload`, masks post-2016 Pixel flags
2. **GmsCore support** — renames the app to `app.morphe.android.apps.photos` and redirects Play Services calls to MicroG-RE (`app.revanced.android.gms`)
3. **Fix selected account persistence** — prevents account clearing across app restarts

### Post-patch DEX fixes

`build.mjs` (and `build.ps1` when Node.js is available) runs [`src/core/postPatchFixes.ts`](../src/core/postPatchFixes.ts) on the Morphe output before signing. It decompresses each `classes*.dex`, applies the fixes below, appends the changed DEX files to the archive, and rewrites the central directory. Every other entry keeps its bytes and offset; zipalign in uber-apk-signer then drops the superseded copies. Each fix finds its code by structure, not by obfuscated class names, so it survives Photos updates; when it finds nothing, the build logs a warning (a GitHub Actions annotation in CI) and continues.

Two kinds of fix run, in this order:

1. **Same-size edits** (`mdd-config-namespace`, `phenotype-provider-trust`, `mdd-owner-package`) change bytes in place in [`photosDexFixes.ts`](../src/core/photosDexFixes.ts) and need only Node.js.
2. **dexlib2 rewrites** (`mdd-model-groups`, `editor-feature-gates`) add classes and methods, which an in-place edit cannot. [`dexRewrite.ts`](../src/core/dexRewrite.ts) runs [`src/java/MddModelDefaults.java`](../src/java/MddModelDefaults.java) with the Java source launcher and the Morphe CLI JAR (`tools/morphe-cli.jar` bundles dexlib2 and smali) over every DEX file the first stage leaves behind. It needs a JDK, not only a JRE. If Java or the JAR is missing or the tool fails, the build warns (`<fix id>: skipped. <reason>`), keeps the in-place fixes and goes on. The tool reloads each DEX it writes and decodes the instructions of every class it changed before it reports success, and `dexRewrite.ts` checks the DEX header and checksum again.

Photos downloads its on-device ML models (Magic Eraser, Unblur, editor effects and others) with Mobile Data Download (MDD). MDD keeps a registry of file groups in `shared_prefs/gms_icing_mdd_groups.xml`, and a group only downloads after it is registered. On a GmsCore build the registry stays empty because of three separate problems, which the three fixes below remove in order. The chain was traced on a device with a debugger attached to a debuggable copy of the build (6 of 7 populators run, none reached `addFileGroup`) and confirmed by the result: after all three fixes the registry holds 21 groups, all owned by `app.morphe.android.apps.photos`, and 93 model files (about 403 MB) download over Wi-Fi. Two further fixes, `mdd-model-groups` and `editor-feature-gates`, follow the three in-place ones.

Each of these three fixes is a same-size edit, so instruction addresses do not move and branch targets, try ranges and debug info stay valid. The DEX checksum and signature are recomputed.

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

#### `mdd-model-groups`: register the model groups the server configuration leaves out

After the three fixes above, the configuration MicroG-RE delivers lists 28 of the 38 model groups that Photos 8.3.0 knows, and the registry holds 21 of them. The populator that reads the group list (flag `3015`) and then one flag per group passes no default, so these ten groups are never registered:

`portrait_segmenter`, `portrait_preprocessed_image`, `landscape_preprocessed2_image`, `sky_preprocessed3_image`, `preprocessed6_image`, `preprocessed7_image`, `photos_landscape_enhance_video`, `buttercup`, `ninjask`, `foreground_object_segmentation`.

The editor needs them. Portrait blur checks for `portrait_segmenter` and its preprocessing groups, finds them missing, and shows its "Install" dialog. Tapping Install runs the populators again, nothing registers, and the dialog comes back every time.

Photos does ship a default definition for each group (name, download URLs, sizes, checksums) as the compiled default of the group's flag: 60 `Factory.i("<flag id>", parser, "<base64>")` calls in one static initializer. Only the populator ignores them. The rewrite sends the populator's two flag reads and its list read through a generated class `LmorpheMddDefaults;`:

```java
// flag(factory, id, null, parser): used for every group flag and for the list
default = defaultFor(id);                 // base64 for the ten groups above, null for all others
return default == null ? factory.d(id, null, parser) : factory.i(id, parser, default);
// list(flag): the value of flag 3015
return mergeFrom(flag.value, extraGroupList); // the ten flag ids appended
```

Groups the server does deliver behave as before. The tool finds the populator as the one method that calls the no-default factory exactly twice, takes the compiled defaults from the factory that has at least ten numeric-id-plus-base64 calls, and checks that every class, method and field the helper touches is `public` or lives in the root package, as Photos' classes do after R8 repackaging. If any check fails, it leaves the populator alone and records why in its output.

On the test phone the registry grew from 21 to 31 groups, all owned by `app.morphe.android.apps.photos`, and the model files from 93 (403 MB) to 117 (468 MB).

#### `editor-feature-gates`: show the editor tools that Google's servers switch on

Editor tools appear only when their rollout switches are on. Photos declares each switch as a named flag with a `BooleanSupplier`:

```java
Flags.d("debug.photos.p_editr.unblur").i(supplier)
```

On this client the switches are off, so tools that Google offers to every Photos user (for example Magic Eraser and Unblur, available to everyone since [May 2024](https://blog.google/products/photos/google-photos-editing-features-availability), on devices that meet its minimums) stay hidden even with every model installed. The server-side rollout switches do not reach a GmsCore client. The rewrite finds switches by their stable names and inserts a `new-instance` of a generated always-true `BooleanSupplier` (`LmorpheTrueSupplier;`) in front of the `i(BooleanSupplier)` call that follows each name. It forces these six:

| Switch                                                 | Effect                                                                               |
| :----------------------------------------------------- | :----------------------------------------------------------------------------------- |
| `debug.photos.magic_eraser_on_3gb_devices`             | Magic Eraser, part of its availability check                                         |
| `debug.photos.p_editr.unblur`                          | Unblur                                                                               |
| `debug.photos.p_editr.unblr_all`                       | Unblur on every device, not only recent Pixel generations                            |
| `debug.photos.enable_face_retouch`                     | Face touch-up ("Touch Up" in Actions); also needs OpenGL support                     |
| `debug.enable_enchilada_texture_effects_in_adjust_tab` | Light leaks and Grain in the Adjust tab                                              |
| `debug.photos.udon_expansion_metered`                  | Magic Editor for devices outside the Pixel line; adds Auto Frame (Crop tab) and Move |

The last switch also adds Move and an effect called Tweak, which do not work on this client. The set of supported effects is built by one method with a statement per effect. The tool's `--drop-effects MOVE,TWEAK` option removes those two statements. The enum constants are renamed by R8, but its static initializer still passes their names to the constructor, which is how the tool maps a name to its field. Another enum (the editor's tool list) has constants with the same names; the tool picks the enum whose constants are added, one statement each, to a set.

The names are the only thing this fix depends on. When Google renames a switch the build warns `gate <name> not found`; when it cannot find the set builder it warns `effects: ...`.

#### The 52 editor tools in Photos 8.3.0

Photos lists 52 editor tools. 41 were on after the model fixes; with this fix 47 are. These are the 11 that were off, and what happened when each was tried on the test phone:

| Tool               | Result | Why                                                                                                                                                                                                                                       |
| :----------------- | :----- | :---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Face touch-up      | on     | Switch above. On a selfie it finds the face and offers Smooth, Under eyes, Irises, Teeth, Eyebrows and Lips. Its model group was already registered.                                                                                      |
| Grain, Light leaks | on     | Switch above. Both open; Light leaks offers four patterns. The two film "looks" that use them (`LOOKS_GRAINY_FILM`, `LOOKS_LIGHT_LEAK`) are switched on too, but were not found in the interface.                                         |
| Auto Frame         | on     | Switch above. Generates reframed variants in 10 to 20 seconds and offers Regenerate. During one run the phone sent about 1.5 MB and received about 7 MB, against 0.01 MB when idle, so the generation appears to run on Google's servers. |
| Move               | off    | The same switch enables it, but on the test phone it runs for about 90 seconds on the CPU and then fails with an exception. Removed from the supported set.                                                                               |
| Tweak              | off    | No screen of its own. Removed with Move.                                                                                                                                                                                                  |
| Zoom Enhance       | off    | `debug.photos.kepler` makes the editor close with an error toast as soon as it opens. Its model group is about 330 MB (a 183 MB denoiser among the files); no download started in the two minutes after forcing the download jobs.        |
| Best Take          | off    | In 8.3.0 the editor entry is only offered on a Pixel 8 or newer in retail demo mode (`retaildemo.is_pixel_retail_mode`). The `fondue` switch is read but its value is ignored, so there is nothing to switch on.                          |
| Ask Photos editing | off    | The editor offers it after an Ask Photos opt-in, which depends on the account and region. No editor switch was found for it, and it does not appear in the tool search.                                                                   |

#### Verified on a device

Samsung SM-A376U, Android 17, MicroG-RE 7.5.0, Photos 8.3.0.1035852144 with all five fixes, installed as a normal (not debuggable) build:

- The Actions tab lists Magic Eraser, Unblur, Touch Up, Portrait blur, Pop, Sharpen and Denoise. The Crop tab lists Auto Frame. The Adjust tab ends with Light leaks, Grain, Halation and Noise.
- Portrait blur opens with its Blur and Depth controls and no Install dialog.
- Magic Eraser opens, and a tap on the photo produces an edit (Undo, Reset and Apply become active).
- Unblur opens with a strength slider at 100. The effect on the image was not compared with Google's app.
- Touch Up, Grain, Light leaks and Auto Frame open and work as described above. Edits were discarded and no photo was saved.

Not verified: result quality compared with Google's own app, other phones, other Photos versions.

#### Limits

- These fixes only help with a GmsCore that serves Phenotype configuration, which today means MicroG-RE 7.5.0 or newer from the 7.x series. ReVanced GmsCore returns an empty configuration for every Photos namespace.
- The registry holds the groups that Google's flags deliver plus the ten above (31 on the test phone). The Persephone populators, which deliver the face-detector groups for on-phone face grouping, call Google's API with the app's package name and certificate and are not covered. People & pets for server-grouped accounts does not depend on any model.
- Auto Frame appears to send the photo to Google's servers. Google may limit how often a free account can use it (the switch is named `udon_expansion_metered`); that was not tested.
- Google lists minimum devices for these tools (3 GB RAM and Android 11 for most; 4 GB RAM for the improved Unblur and Face touch-up). This build forces the rollout switches only. Whether Photos still enforces a memory check on top of them was not examined.
- `mdd-model-groups` and `editor-feature-gates` are tied to Photos' structure and to the switch names. A new Photos version can break either one; the build then warns and ships without it.

### In-app updater

The patched Photos can update itself: Profile > Photos settings > **Check for updates** (near the end of the list, with "Pixel settings" below it). The row opens a dialog that reads the latest release of the GitHub repository that built the APK, offers the update when that release is newer, downloads it, checks it and hands it to Android's installer. Android shows its own "Update this app?" screen; nothing is installed without that confirmation. The updater contacts GitHub only while that dialog is open: no background checks, no notifications, no analytics.

#### What an update is

An APK carries `assets/photos-updater.json` (`{"repository", "commitTime", "commit", "tag"?}`), written by the build. `release-meta.json`, published with every release, carries Photos' `versionCode` and the same `commitTime`, the commit time of the HEAD commit the build was made from. A release is an update when:

- its `versionCode` is higher than the installed one (a new Photos version), or
- the `versionCode` is equal and its `commitTime` is later (this repository changed, for example a new fix).

An equal build is not an update, and an older release is never offered, so a test build installed from a branch cannot be "downgraded" to the last release. The commit time rather than the build time keeps the weekly rebuild (cron) from offering a new 216 MB download every Sunday when nothing changed. The price: a rebuild of the same commit with newer Morphe patches is not offered; it arrives with the next commit or Photos version.

#### Flow

1. `GET https://github.com/<repository>/releases/latest/download/release-meta.json` (or `.../releases/download/<tag>/...` for a pinned test build). This is a plain download, not the GitHub API, so there is no rate limit and pre-releases and drafts are ignored.
2. Compare as above. Up to date, or "Update available" with the version, date and size.
3. On Android 8+ the app needs the user's "Install unknown apps" permission; if it is off the dialog opens that settings page and continues when the user returns.
4. Download `releases/download/<releaseTag>/<assets.primaryApk.fileName>` to the app's cache. Size and SHA-256 must equal the values in `release-meta.json`, or the file is deleted and the update stops.
5. Check the package: same package name, version code not lower, signing certificate shared with the installed app.
6. Copy the APK into a `PackageInstaller` session and commit it; Android asks the user to confirm and replaces the app. The cache copy is deleted.

Only HTTPS to `github.com` and `*.githubusercontent.com` (where GitHub redirects release downloads) is allowed, on every redirect hop, with at most five hops. Repository, tag and file names are validated against strict patterns before they go into a URL.

#### Security

Release APKs are signed with the debug key that uber-apk-signer embeds, unless the build is given a keystore (`KEYSTORE_BASE64`, see Keystore Management). That key is public, so the signature proves nothing about who built a file, and Android's own "same signer" rule is no protection against a malicious update. What the updater relies on instead is TLS to GitHub, the host allow-list, the SHA-256 from `release-meta.json`, and the security of the repository account that publishes the release. Signing releases with a private key would make the signature meaningful, but Android refuses to update an app signed with a different key, so everyone would have to uninstall once. That change is not made here.

#### How it is built into the APK

[`src/core/updater.ts`](../src/core/updater.ts) makes five edits as one step (`in-app-updater` in the build report); either all of them apply or none does. In CI a failure fails the build (`GITHUB_ACTIONS`), so a release can never ship without the updater by accident; locally it is a warning.

| Edit                         | What                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| :--------------------------- | :-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| New `classesN.dex`           | The Java sources in [`src/android`](../src/android) (framework classes only, no libraries) compiled with `javac --release 8` and D8. [`updaterBuild.ts`](../src/core/updaterBuild.ts) downloads `android.jar` (SDK platform 35) and R8 into `tools/` once and checks pinned SHA-256 values, so every machine builds the same DEX.                                                                                                                                                                                                                                     |
| Manifest                     | `<activity>` for the updater (translucent theme, handles configuration changes itself) and `REQUEST_INSTALL_PACKAGES`. Added to the binary manifest by [`axml.ts`](../src/utils/axml.ts); existing string indexes do not move.                                                                                                                                                                                                                                                                                                                                        |
| `assets/photos-updater.json` | Repository, commit time, short commit hash, optional pinned tag.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| Settings rows                | Photos builds a Settings row for its own developers ("Internal", a dog icon) and never lists it in a release build. [`SettingsUpdateEntry.java`](../src/java/SettingsUpdateEntry.java) removes the null check that hides it, swaps its icon for the download icon and points the click handler, which starts `InternalActivity`, at the updater. It then repeats the instructions that build that row for a second row ("Pixel settings", a gear icon), adds it to the list right after the first, and sends its destination to the Pixel settings screen. See below. |
| Row titles                   | The text of the first row, `photos_settings_internal`, becomes "Check for updates". The second row's title is `developer_title`, a string that only the manifest uses (as the label of a developer-only activity that is not exported); it becomes "Pixel settings". [`arsc.ts`](../src/utils/arsc.ts) appends each text to the resource table's global pool and points the one resource at it; no other string moves.                                                                                                                                                |

The Settings code is found through things R8 cannot rename: the manifest-declared class `InternalActivity`, and the ids of the row's string and icon, looked up by resource name in `resources.arsc`. If Photos changes that code, the step reports why and, outside CI, the APK is built without the updater.

##### The second row

A click on a Settings row passes the row's _destination_, a constant of an enum, to one handler that switches on it and starts an activity class. That enum has a constant that no row uses (`DogfoodFeedback` in 8.3.0 and 8.4.0), so the tool needs no enum of its own. It makes three more edits, in the class that builds the rows and in the handler:

- In the static initializer, right after the first row is built, the same instructions are copied with the second row's title and icon, the unused constant as destination, and a new static field of the same class to store the row. The copy is only made when the block is made of the few instruction kinds a row is built from and reads no register that it also sets later, so that running it a second time gives the same kind of row.
- Wherever the first row is added to the list (`sget-object ROW`, then `List.add`), the new row is added right after it, so it is always the line below "Check for updates".
- In the handler, between the cast of the destination to the enum and the read of its ordinal, a check sends the unused constant to the Pixel settings activity: `sget-object`, `if-ne`, `const-class`, and a `goto/32` to the tail that every other case jumps to, so the activity starts the way the others do.

The tool tries every edit on a copy first and writes nothing unless all of them apply. It refuses when code loads the second title string, when every constant of the enum is used, or when the handler has another shape. In CI that fails the build (see above), so a Photos version that changes this code is noticed.

`build.mjs` takes the repository from `GITHUB_REPOSITORY` (so a fork updates from its own releases), `UPDATER_REPOSITORY` or the git origin, and the commit time from HEAD. Overrides for test builds: `--updater-repository`, `--updater-commit-time`, `--updater-tag`; `--skip-updater` leaves the updater out.

#### Tests

- `src/android/test/UpdaterSelfTest.java` runs on a plain JVM against a local HTTP server: ordering of builds, URL allow-list, redirects, size and checksum checks, cancellation (run by `tests/core/updaterJava.test.ts`).
- The TypeScript parts have unit tests with hand-built manifests, resource tables and a smali fixture of the Settings code.
- On a phone (Samsung Galaxy A37, Android 17): the row appears with its title and icon; "Update available" appears for a release with a newer commit time; the download is installed through Android's confirmation screen and the installed APK is byte-identical to the release asset; afterwards the dialog says "up to date"; a missing release shows an error with "Try again"; a release whose checksum does not match is rejected before Android is asked anything.
- Not verified: Android versions before 14, devices with a security setting that blocks installs from outside a store (Android reports that as a failure and the dialog says so), and the download of a release over a slow or interrupted connection.

### Pixel settings

Screens in the patched Photos that bring photos and videos to Google Photos: `src/android/dev/revancedphotos/pixeltools`. They are compiled into the same DEX file as the updater and declared in the same manifest edit (`PIXEL_SETTINGS_ACTIVITIES` in `src/core/updater.ts`), so they exist exactly when the updater does. The way in is the "Pixel settings" row of Photos' Settings, right below "Check for updates". It opens `PixelSettingsActivity`, a page that lists the tools. The "Check for updates" row opens the updater directly, as before; its dialogs have no extra button.

- **No uploader of our own.** Every tool ends by opening Photos' own share target, `com.google.android.apps.photos.upload.intent.UploadContentActivity` (the screen Android's share sheet opens as "Upload to Photos"). It is declared in Photos' manifest for `SEND` and `SEND_MULTIPLE`, so its name does not change with the obfuscated code, and it reads `EXTRA_STREAM` URIs. Photos then uploads with its account and its backup quality. Its screen does not tell the caller whether the person pressed Upload or Cancel, so the tools only say that the screen was opened.
- **Upload from links** downloads (3 at a time, 3 attempts, no redirect leaves http or https) into `Pictures/Pixel imports` or `Movies/Pixel imports` through `MediaStore` as "pending" files that become visible only when complete. Names are made unique under a lock, because two simultaneous inserts of one name once lost a row; a published file is read back and its size checked.
- **Upload a folder** lists a folder tree from Android's folder picker (`ACTION_OPEN_DOCUMENT_TREE`) and passes the document URIs on without copying. Dot-files, `Thumbs.db`, empty files and non-media files are skipped and counted.
- A hand-off carries at most 500 files, because Photos asks for a confirmation per hand-off.
- Android 17 blocks connections to the home network until "Nearby devices" is allowed; the links tool asks once when a link points at a private address.
- The package is `pixeltools`, not `tools`: `.gitignore` ignores every folder named `tools` (the downloaded toolchain), which would silently leave the sources out of a commit.
- Tests: the logic that needs no Android classes runs on a plain JVM against a local server, started by `tests/core/toolsJava.test.ts`. `src/android/test/ToolsSelfTest.java` covers `Media`, `LinkList`, `Chunks`, `UploadPlan`, `Format`, `Cancel`, `Sink`, `Downloader` and `Batch`; `src/android/test/AlbumSelfTest.java` covers the shared albums (below). The screens were tried on a phone.

#### Shared albums in "Upload from links"

A link to a shared album stands for every photo and video in it. `LinksActivity` first reads each album link on a worker thread (the screen says "Reading album 1 of 2" and how many items were found, and Cancel stops it before anything is downloaded), then turns every item into one more download job for the same batch runner, with the same retries, cancelling and hand-off to Photos. Failed items can be retried one by one. Only albums that anyone with the link can open work: the services are called the way their own web pages call them for a visitor who is not signed in, and an album shared with particular people is reported as such.

| Service                                                                                                                       | Links                                                                                                                    | How it is read                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| :---------------------------------------------------------------------------------------------------------------------------- | :----------------------------------------------------------------------------------------------------------------------- | :---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Google Photos ([`GoogleAlbums`](../src/android/dev/revancedphotos/pixeltools/GoogleAlbums.java))                              | `photos.app.goo.gl/...`, `photos.google.com/share/<album>?key=...`, and one photo of an album (`.../photo/<id>?key=...`) | A short link is followed to the share address (asked once for the page, and again with `_imcp=1` for the redirect itself). The pages come from photos.google.com's `batchexecute` call `snAcKc`, which lists up to 300 items at a time with a token for the next page. An item's address is the base address of a photo on `googleusercontent.com`; `=d` after it is the original photo and `=dv` the original video. If an address stops working, the album is listed again (at most every ten minutes) for a new one. |
| iCloud Shared Album ([`SharedStreams`](../src/android/dev/revancedphotos/pixeltools/SharedStreams.java))                      | `www.icloud.com/sharedalbum/#TOKEN`                                                                                      | `webstream` lists the items with the copies iCloud keeps of each, and the biggest copy is taken (never a video's poster frame). The server partition comes from the token and is corrected by the server's own answer 330. `webasseturls` gives a fresh download address for each item. iCloud keeps smaller copies in these albums (photos up to about 2,048 pixels, videos at 720p), and the screen says so.                                                                                                          |
| iCloud Link and the newer Shared Album ([`CloudKitAlbums`](../src/android/dev/revancedphotos/pixeltools/CloudKitAlbums.java)) | `share.icloud.com/photos/GUID`, `www.icloud.com/photos/#GUID`, `photos.icloud.com/shared/album/GUID`                     | The GUID is resolved to a zone and a token that lasts about 20 minutes (renewed when a call is refused, which a large album needs). The items come from `query` calls of 100 photos with their master records, and each item is fetched with a `lookup` and the original file. A Live Photo is saved as its still image: Google Photos on Android has no Live Photo, and a separate clip would be one more item in the library for every photo.                                                                         |

- **What is trusted.** Every address that comes out of a service's answer is checked before it is called: https only, no user name, the default port, and a host on the service's own domain (`googleusercontent.com`, `icloud-content.com`, `icloud.com`, a `pNN-sharedstreams.icloud.com` or `pNN-ckdatabasews.icloud.com` partition). A short link that redirects anywhere else is refused. The reference to a Google photo that the app keeps is checked again before it is fetched.
- **No libraries.** [`Json`](../src/android/dev/revancedphotos/pixeltools/Json.java) is a small JSON reader and writer, so the code runs the same on a phone and on the JVM that tests it. [`AlbumHttp`](../src/android/dev/revancedphotos/pixeltools/AlbumHttp.java) does the calls: no redirects, a 32 MB cap on an answer, and three tries for a busy server or a lost connection.
- **Names and dates.** Google percent-encodes the file name it sends (`filename="%E7%84%A1%E9%A1%8C.jpg"`), which is decoded when it is valid UTF-8. The capture date of an item is set as the modified time of its file, after the bytes are written and before the file is published. That is the date Android keeps for a file that has no capture date of its own (a PNG, a screenshot); photos and videos that carry one (the originals from Google Photos and the copies from iCloud do) keep it. An app cannot change the "date taken" of a published file, so there is no other time to do it.
- **Where it came from.** The services and the checks follow the iOS app's `internal/remote` package ([`caliboycoder/Google-photos-ios`](https://github.com/caliboycoder/Google-photos-ios)), which is why the test fixtures there (Google album "Trip to Rome", iCloud "Family", iCloud Link "Beach day", a Shared Album with names that hold `+` and `/`) are also the fixtures of `AlbumSelfTest`.
- **Not done.** Dropbox and Google Drive links (single files and folders) and private albums.
- **Verified against the live services** (read only; the bytes of one photo or video were fetched and thrown away): a Google Photos album with a video, an iCloud Shared Album of 137 items, the newer iCloud Shared Album, and the "not found" answers of removed ones. The iCloud Link path was only run against a mock, because no working iCloud Link was at hand; it shares its code with the newer Shared Album.

### uber-apk-signer

- Binary: `uber-apk-signer.jar` from `patrickfav/uber-apk-signer`
- 4-byte zipalign for `mmap()`-optimized layouts
- Signs with v1 (JAR), v2 (APK Signature Scheme v2), and v3 (v3 scheme)

---

## Security Model

### Supply Chain

Toolchain assets are fetched from their GitHub release repos over TLS at the release pinned in `config.json`, downloaded next to `./tools/` and moved into place only when their SHA-256 matches the pin.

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
