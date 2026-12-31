# Morphe Google Photos Patching Pipeline

[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](https://www.gnu.org/licenses/gpl-3.0)
[![Node: >=20.0.0](https://img.shields.io/badge/Node->=20.0.0-green.svg)](https://nodejs.org)
[![Java: >=17](<https://img.shields.io/badge/Java-%3E=17%20(64--bit)-orange.svg>)](https://www.oracle.com/java/)

Standalone build toolkit for patching **Google Photos** (`com.google.android.apps.photos`) using the **Morphe** ecosystem. Spoofs the Pixel XL (`marlin`) hardware fingerprint to enable unlimited original-quality cloud backup. The patched app signs in through [MicroG-RE](https://github.com/MorpheApp/MicroG-RE/releases/tag/7.6.2) **7.5.0 or newer from the 7.x series**, which must be installed on the phone (MicroG-RE 8 uses another package name and does not work with this build).

---

## What's New in This Fork

Everything below was added on top of the original pipeline, newest first. Each item links to its pull request; the technical details are in [docs/architecture.md](docs/architecture.md). Unless a line says otherwise, it was tried on a Samsung Galaxy A37 (Android 17) with MicroG-RE 7.5.0 and Google Photos 8.3.0.1035852144.

### New features

| Feature                                       | What you get                                                                                                                                                                                                                                                                                                                                                           | PR                                                           | Release                     |
| :-------------------------------------------- | :--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | :----------------------------------------------------------- | :-------------------------- |
| Pixel settings: links, albums and folders     | A **Pixel settings** row in Photos' Settings, right below Check for updates. Paste links to photos and videos, links to shared albums (Google Photos and iCloud: every photo and video in the album is saved), or pick a folder (sub-folders included). Files go to Photos' own "Upload to Photos" screen, so your account, backup quality and quota stay Photos' own. | [#7](https://github.com/caliboycoder/revanced-photos/pull/7) | v8.4.0.1038368332 and later |
| In-app updates                                | A **Check for updates** row near the end of Photos' Settings screen. It reads the latest release of this repository, offers **Update** when it is newer, downloads it, checks its size and SHA-256, and hands it to Android's installer, which asks you to confirm. Nothing runs in the background. See [Updating the app](#updating-the-app).                         | [#4](https://github.com/caliboycoder/revanced-photos/pull/4) | v8.4.0.1038368332 and later |
| Face touch-up, Auto Frame, Grain, Light leaks | Four more editor tools are switched on: Touch Up (Edit > Actions), Auto Frame (Crop), Grain and Light leaks (end of the Adjust row). 47 of the editor's 52 tools are now on. Auto Frame appears to run on Google's servers, so Google may limit free accounts.                                                                                                         | [#3](https://github.com/caliboycoder/revanced-photos/pull/3) | v8.3.0.1035852144 and later |
| Magic Eraser and Unblur                       | Both appear in Edit > Actions and open. A tap in Magic Eraser produces an edit.                                                                                                                                                                                                                                                                                        | [#2](https://github.com/caliboycoder/revanced-photos/pull/2) | v8.3.0.1035852144 and later |
| On-device model downloads                     | The models behind Magic Eraser, Unblur, Portrait blur and the editor effects register and download (about 470 MB over Wi-Fi). Without this, none of them ever downloaded on MicroG-RE.                                                                                                                                                                                 | [#2](https://github.com/caliboycoder/revanced-photos/pull/2) | v8.3.0.1035852144 and later |
| Setup guidance                                | Documents that MicroG-RE **7.5.0 or newer from the 7.x series** is required and why ReVanced GmsCore is not enough, and what People & pets can and cannot do ([Face Groups](#face-groups-people--pets)).                                                                                                                                                               | [#2](https://github.com/caliboycoder/revanced-photos/pull/2) | -                           |
| Telegram announcements                        | A new release is announced on Telegram with an Obtainium link. A merged change that rebuilds an existing release is announced as an "updated build" with its commit title; the weekly rebuild posts nothing.                                                                                                                                                           | [#1](https://github.com/caliboycoder/revanced-photos/pull/1) | -                           |

### Bug fixes

| Problem                                                         | Cause                                                                                                                                                                                                                                                  | Fix                                                                                                                                                                                                   | PR                                                           |
| :-------------------------------------------------------------- | :----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | :---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | :----------------------------------------------------------- |
| The Latest release stopped matching MicroG-RE 7.x (Dec 27)      | The weekly build takes the newest patch tools. De-Vanced 2.0.0 (Dec 26) wires Photos to MicroG-RE 8's package `app.morphe.android.gms`, so the APK no longer fit MicroG-RE 7.x and `phenotype-provider-trust` found nothing to patch.                  | Patch tools are pinned in `config.json` with their SHA-256, and the build stops if the APK is wired to another GmsCore package. `TOOLCHAIN_LATEST=true` tries newer tools on purpose.                 | [#6](https://github.com/caliboycoder/revanced-photos/pull/6) |
| Portrait blur asked to install its models again after every tap | Ten model groups that Photos ships defaults for never arrive from GmsCore, so their models were never registered.                                                                                                                                      | `mdd-model-groups` registers them from the defaults compiled into Photos.                                                                                                                             | [#2](https://github.com/caliboycoder/revanced-photos/pull/2) |
| Magic Eraser and Unblur missing from the editor                 | Their rollout switches never reach a GmsCore client.                                                                                                                                                                                                   | `editor-feature-gates` switches them on.                                                                                                                                                              | [#2](https://github.com/caliboycoder/revanced-photos/pull/2) |
| Models never downloaded (Magic Eraser, Unblur, editor effects)  | Three separate faults after the package rename: Photos read its model catalogue from the wrong configuration namespace, did not trust GmsCore's provider because GmsCore is not a system app, and dropped every group owned by the stock package name. | `mdd-config-namespace`, `phenotype-provider-trust` and `mdd-owner-package`, same-size edits that keep DEX offsets valid. The model registry went from empty to 21 groups, then 31 with the fix above. | [#2](https://github.com/caliboycoder/revanced-photos/pull/2) |
| Switching on Auto Frame also added two tools that do not work   | The Magic Editor switch adds Move (runs for about 90 seconds, then fails) and Tweak (has no screen).                                                                                                                                                   | `--drop-effects` removes them from the editor's set of supported effects again.                                                                                                                       | [#3](https://github.com/caliboycoder/revanced-photos/pull/3) |

### Under the hood

- A post-patch step runs between Morphe and signing (`src/core/postPatchFixes.ts`): five DEX fixes and the updater. Each finds its code by structure or stable names, not by obfuscated class names, and warns when it finds nothing in a future Photos version.
- New tools: dexlib2 rewrites (`src/java/MddModelDefaults.java`, `src/java/SettingsUpdateEntry.java`), a binary manifest editor, a resource-table editor and zip additions, all tested without a device.
- `release-meta.json` now records `versionCode`, `commitTime` and `commit`, which in-app updates compare. In GitHub Actions the build fails if the updater cannot be added; `--skip-updater` leaves it out of a local build.
- 198 automated tests. The 19 that need the Morphe CLI JAR or the downloaded Android tools skip themselves in CI's test step.

### Known limits

- Left off on purpose: Move and Tweak (see above), Zoom Enhance (its switch makes the editor close with an error), Best Take (in this version only offered on a Pixel 8 or newer in retail demo mode) and Ask Photos editing (depends on the account's opt-in).
- In-app updates trust TLS to GitHub, the SHA-256 in the release and whoever controls this repository's releases: release APKs are signed with a public debug key, so Android's signature check cannot vouch for them. A rebuild of the same commit with newer Morphe patches is not offered as an update; it arrives with the next commit or Photos version. The first release with the updater has to be installed by hand once.
- People & pets is unchanged: for most accounts Google groups faces on its servers, and no patch can add people to that list.
- Pixel settings: tried on the Samsung Galaxy A37 with Photos 8.3.0 (the row, links, shared albums, a folder with sub-folders, cancelling, retrying, same-name files). Photos' own upload screen was opened with the files and then cancelled, so the upload itself has not been run end to end. Links need to be http or https, and links to web pages (Google Drive, Dropbox) are refused for now. Shared albums work when anyone with the link can open them. iCloud Shared Albums (`icloud.com/sharedalbum`) give the smaller copies iCloud keeps (photos up to about 2,048 pixels, videos at 720p), and a Live Photo from an iCloud link is saved as its still image. The Google Photos and iCloud Shared Album readers were also run against the live services; the iCloud Link reader (`share.icloud.com/photos`) only against a mock, because no working iCloud Link was at hand.
- Not verified: result quality against Google's own app, other phones, and Photos versions other than 8.3.0.1035852144. A build for Photos 8.4.0 (`v8.4.0.1038368332`) applies every fix. It was run on an Android 16 emulator without an account (start-up with MicroG-RE 7.5.0, both Settings rows, an iCloud album download), not on a physical phone.

---

## Architecture

```mermaid
graph TD
    A["Google Photos (nodpi APK)"] --> B["Morphe CLI (-Xmx4g Heap)"]
    C["Morphe Patches .mpp"] --> B
    B --> D["Patched Intermediate (classes*.dex Spoofed)"]
    D --> H["Post-patch DEX fixes (dist/core/postPatchFixes.js)"]
    H --> E["uber-apk-signer (v1/v2/v3)"]
    E --> F["4-Byte ZipAlign + Cryptographic Signing"]
    F --> G["Output Signed APK"]
```

Key design decisions:

- **Monolithic `nodpi` APK only** — split bundles (`.apkm`, `.xapk`, `.apks`) cause launch crashes and are rejected at validation.
- **4GB JVM heap** (`-Xmx4g`, G1GC) — prevents OOM during multi-dex smali decompilation.
- **uber-apk-signer** — handles zipalign + v1/v2/v3 signing in one pass.
- **Pixel XL spoofing** — injects `NEXUS_PRELOAD` and `marlin` build props for zero-quota uploads.
- **GmsCore routing** — bypasses signature checks, routes auth to MicroG-RE (`app.revanced.android.gms`).
- **Post-patch DEX fixes** — repair Photos code that the package rename breaks and the patch bundle does not handle. Today that is the registration and download of Photos' on-device ML models (Portrait blur, Magic Eraser, Unblur, editor effects), the server configuration that model catalogue is read from, and the switches that show Magic Eraser, Unblur, Face touch-up, Auto Frame and the film effects (Grain, Light leaks) in the editor. See [docs/architecture.md](docs/architecture.md#post-patch-dex-fixes).

---

## Project Files

| File                                                       | Purpose                                                                                       |
| :--------------------------------------------------------- | :-------------------------------------------------------------------------------------------- |
| [`config.json`](config.json)                               | Pipeline config: target package, spoof properties, required GmsCore, JVM flags, API endpoints |
| [`options.json`](options.json)                             | Morphe CLI patch options for hardware spoofing and GmsCore auth                               |
| [`export-profile.json`](export-profile.json)               | Importable profile for on-device Morphe Manager                                               |
| [`build.ps1`](build.ps1)                                   | Windows PowerShell build script with pre-flight checks and transcript logging                 |
| [`build.mjs`](build.mjs)                                   | Cross-platform Node.js build runner (used by CI)                                              |
| [`src/core/photosDexFixes.ts`](src/core/photosDexFixes.ts) | The post-patch DEX fixes                                                                      |
| [`src/core/updater.ts`](src/core/updater.ts)               | Adds the in-app updater to the APK (see [Updating the app](#updating-the-app))                |
| [`src/android/`](src/android)                              | Java sources of the updater screen, compiled into the APK at build time                       |

---

## Prerequisites

- **Java**: 64-bit Java 17 or 21 on `PATH`. Use a JDK: two of the post-patch fixes run `src/java/MddModelDefaults.java` with the Java source launcher, and the in-app updater is compiled with `javac`. A JRE can do neither (the build then warns and skips them). The first build also downloads `android.jar` and R8 (about 50 MB) into `tools/`
- **OS**: Windows 10/11, macOS, or Linux
- **Node.js** v20+ and **pnpm** 9: runs `build.mjs` and the post-patch fixes (also used by `build.ps1` when present)
- **PowerShell** _(optional, for `build.ps1`)_: 5.1 or Core 7+

---

## Quick Start

### 1. Get the Input APK

> [!IMPORTANT]
> You need a monolithic `nodpi` universal APK. Do not use split bundles.

1. Go to [APKMirror — Google Photos](https://www.apkmirror.com/apk/google-inc/photos/).
2. Pick a recent version, download the variant with **universal** architecture and **nodpi** DPI.
3. Place it in `./input/`.

### 2. Build the post-patch fixes (once, and after pulling changes)

```bash
pnpm install
pnpm run build
```

### 3. Build (Node.js)

```bash
node build.mjs                                # standard build
node build.mjs --input ./input/photos.apk     # custom input
node build.mjs --clean                        # clean build
```

### 4. Build (PowerShell)

```powershell
.\build.ps1                                          # standard build
.\build.ps1 -InputApk "C:\Downloads\photos.apk"     # custom input
.\build.ps1 -Clean                                   # clean build
```

`build.ps1` runs the post-patch fixes through Node.js when Node and `dist/` are available, and warns and skips them otherwise. Both scripts run the Java-based fixes with the Morphe CLI JAR in `tools/`.

Output: `./output/com.google.android.apps.photos-morphe-signed.apk`

### 5. On-Device Patching (Morphe Manager)

1. Install [Morphe Manager](https://github.com/MorpheApp/morphe-manager/releases).
2. Import [`export-profile.json`](export-profile.json) via Settings > Import Profile.
3. Select a monolithic Google Photos APK and patch.

> [!NOTE]
> Morphe Manager applies only the patch bundle. The post-patch fixes are not part of it, so Photos never registers or downloads its on-device ML models, and Magic Eraser and Unblur stay hidden (Portrait blur keeps asking to install its models), in apps patched this way. Use the APKs from this repository's releases instead.

---

## Installation

### Install MicroG-RE (required)

Install [MicroG-RE](https://github.com/MorpheApp/MicroG-RE/releases/tag/7.6.2) **7.5.0 or newer from the 7.x series** and sign in to your Google account in it. MicroG-RE 8 and newer use the package name `app.morphe.android.gms`; this build is wired to `app.revanced.android.gms`, so MicroG-RE 8 does not work with it. MicroG-RE 8 can stay installed next to 7.x.

ReVanced GmsCore is not enough for this app. Google Photos reads hundreds of server-side feature flags (Phenotype) and the catalogue of its on-device ML models through Google Play services. ReVanced GmsCore answers every Phenotype request from Photos with an empty configuration, so Photos falls back to the defaults compiled into the APK: no on-device models are downloaded, and features Google enables from its servers never appear. MicroG-RE syncs that configuration from Google for patched apps since [PR #350](https://github.com/MorpheApp/MicroG-RE/pull/350); [7.5.0](https://github.com/MorpheApp/MicroG-RE/releases/tag/7.5.0) fixed the token refresh that sync depends on.

Switching from ReVanced GmsCore (both use the package name `app.revanced.android.gms`):

1. Uninstall ReVanced GmsCore. Android refuses to install MicroG-RE over it because the signatures differ.
2. Install MicroG-RE and add your Google account in its settings.
3. Install the patched Photos APK, open it and pick your account.
4. Open Photos once more after a few minutes so it picks up the synced configuration.

### Install the Patched APK

```bash
adb install -r output/com.google.android.apps.photos-morphe-signed.apk
```

### Updating the app

Open Google Photos > profile picture > **Photos settings** > **Check for updates**. If this repository has a newer release, the dialog shows **Update available**; **Update** downloads it and Android asks you to confirm. The first time, Android also asks you to allow the app to install other apps ("Allow from this source"); the dialog takes you to that setting and carries on when you come back.

- It only runs when you open that dialog. There are no background checks or notifications.
- It installs releases of the repository that built your APK (a fork updates from the fork), never anything else, and refuses a download whose SHA-256 differs from the one in the release's `release-meta.json`.
- Release APKs are signed with a debug key that is public, so Android's signature check cannot vouch for who built them; the trust is in GitHub and the account that publishes the releases. See [docs/architecture.md](docs/architecture.md#in-app-updater).
- A release is newer when Photos' version is higher, or the version is the same and the release was built from a later commit of this repository.
- Your current APK needs to have been built with the updater to show the row. The first such release has to be installed by hand.

### Battery Optimization

Set both **Google Photos** and **MicroG-RE** to **Unrestricted** battery mode. On Xiaomi/MIUI, also enable **Autostart**. Without this, background backup will be killed.

---

## Face Groups (People & pets)

1. Turn on Face Groups: Profile > Photos settings > Privacy > Face Groups (or Preferences > Group similar faces).
2. For most accounts Google groups faces on its servers. People & pets then shows exactly the list Google has built, the same one photos.google.com shows, and neither this patch nor any Photos client can add people to it. Google decides when a face is common enough to get a group and publishes no threshold. A person who appears in only a few photos may not get one, and grouping can lag behind uploads.
3. To get a missing person listed, open a photo of them, swipe up, tap their face under "People & pets" and add a name, or upload more clear photos of them. Do not switch Face Groups off and on; that deletes the groups, models and labels.
4. People & pets lives under Collections.

Some accounts are grouped on the phone instead. Photos then downloads its face-detection models and processes photos while the phone charges on Wi-Fi. That path needs MicroG-RE 7.5.0+ (7.x series) and an APK built with the post-patch fixes, and it has not been tested on a device with this build.

---

## Verifying Unlimited Backup

1. Open patched Google Photos > Profile > Settings > Backup.
2. Confirm the banner reads: **"This Pixel can back up unlimited photos & videos at no charge."**
3. Upload a large file, then check [one.google.com/storage](https://one.google.com/storage) — quota should not increase.

---

## Troubleshooting

| Symptom                                                           | Cause                                                                                                       | Fix                                                                                              |
| :---------------------------------------------------------------- | :---------------------------------------------------------------------------------------------------------- | :----------------------------------------------------------------------------------------------- |
| `CRITICAL INTEGRITY REJECTION: ... is a split bundle`             | Split APK downloaded                                                                                        | Use a monolithic `nodpi` APK from APKMirror                                                      |
| `java.lang.OutOfMemoryError: Java heap space`                     | Heap too small                                                                                              | Ensure 64-bit Java 17+; script sets `-Xmx4g` automatically                                       |
| `The post-patch fixes are not built`                              | `dist/` missing                                                                                             | Run `pnpm install && pnpm run build`                                                             |
| GmsCore not found / sign-in loops                                 | MicroG-RE missing or battery-killed                                                                         | Install MicroG-RE, set battery to Unrestricted                                                   |
| People & pets shows fewer people than expected                    | Google has not grouped them (check photos.google.com)                                                       | Name the faces or add more photos, see [Face Groups](#face-groups-people--pets)                  |
| Magic Eraser or editor effects unavailable, models never download | ReVanced GmsCore, an old MicroG-RE, or an APK without fixes                                                 | Install MicroG-RE 7.x (7.5.0+) and use a current release                                         |
| Portrait blur asks to install its models again and again          | An APK without the model-group fix                                                                          | Use a current release                                                                            |
| `dex-rewrite` or `mdd-model-groups: skipped` warning in the build | Java is a JRE or missing, or `tools/morphe-cli.jar` is absent                                               | Install a JDK 17+ and rerun; the APK still builds without those two fixes                        |
| `in-app-updater: skipped` warning (error in GitHub Actions)       | No JDK, no network for the first `android.jar` download, no git origin, or Photos changed its Settings code | Read the reason in the warning; `--skip-updater` builds without it                               |
| "Check for updates" says the latest release has no build info     | The release was built before the updater existed                                                            | Install a release built with the updater once, by hand                                           |
| New UI, editing tools or other features missing vs. stock Photos  | No server-side configuration (ReVanced GmsCore)                                                             | Install MicroG-RE 7.x (7.5.0+)                                                                   |
| Places / map views show a Play services error                     | No maps provider in GmsCore                                                                                 | MicroG-RE 7.0.0+: pick a maps provider in its Location settings (some providers need an API key) |
| Crash on launch (SIGSEGV / ClassNotFound)                         | Bad dex or ABI mismatch                                                                                     | Verify input was `nodpi`; rebuild with `--clean`                                                 |
| `INSTALL_PARSE_FAILED_NO_CERTIFICATES`                            | Broken signature                                                                                            | Rebuild with `--clean`; uber-apk-signer handles v1/v2/v3                                         |
| GitHub API 403                                                    | Rate limited                                                                                                | Set `GITHUB_TOKEN` environment variable                                                          |

---

## License

GPL-3.0. See [LICENSE](LICENSE).

_This project is not affiliated with Google LLC. Google Photos and Pixel are trademarks of Google LLC._
