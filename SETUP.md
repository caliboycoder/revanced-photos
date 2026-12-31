# Setup Guide

Complete setup, build, and deployment instructions for the Morphe Google Photos pipeline.

---

## System Requirements

| Requirement             | Version              | Purpose                                                                          |
| :---------------------- | :------------------- | :------------------------------------------------------------------------------- |
| Java (JDK)              | 64-bit Java 17 or 21 | Runs Morphe CLI, uber-apk-signer, the dexlib2 fixes; compiles the in-app updater |
| Node.js + pnpm          | Node v20 LTS, pnpm 9 | Runs `build.mjs` and the post-patch DEX fixes                                    |
| PowerShell _(optional)_ | 5.1 / Core 7+        | Runs `build.ps1` on Windows                                                      |
| ADB                     | Platform Tools 34+   | Sideloads APKs to device                                                         |
| MicroG-RE (on device)   | 7.5.0 or newer, 7.x  | Google sign-in and server-side configuration for Photos                          |

> [!TIP]
> Download OpenJDK 21 LTS from [Adoptium Temurin](https://adoptium.net/temurin/releases/?version=21). Verify with `java -version`.

---

## Step 1: Obtain the Input APK

The input must be a monolithic universal APK. Split bundles cause launch crashes.

1. Go to [APKMirror — Google Photos](https://www.apkmirror.com/apk/google-inc/photos/).
2. Select a recent version.
3. Download the variant with **universal** architecture and **nodpi** DPI. Do not download bundles.
4. Place the `.apk` in `input/`:
   ```
   photos-revanced/
   └── input/
       └── com.google.android.apps.photos_7.xx.apk
   ```

---

## Step 2: Build the Patched APK

Both options apply the post-patch DEX fixes from `dist/`, so build the TypeScript once first (and again after pulling changes):

```bash
pnpm install
pnpm run build
```

`build.ps1` warns and skips the fixes when Node.js or `dist/` is missing. `build.mjs` stops with an error instead; pass `--skip-post-patch-fixes` only for troubleshooting. Two of the fixes (`mdd-model-groups`, `editor-feature-gates`) rewrite DEX files with dexlib2 from the Morphe CLI JAR through `src/java/MddModelDefaults.java`, so they need a JDK, not only a JRE. Without one the build warns and leaves them out; the APK still builds, but Magic Eraser and Unblur stay hidden and Portrait blur cannot install its models.

The in-app updater (the "Check for updates" row in Photos' Settings) is compiled with `javac` and D8. The first build downloads `android.jar` (SDK platform 35) and R8 from dl.google.com into `tools/` (about 50 MB, checked against pinned SHA-256 values; set `ANDROID_JAR` and `R8_JAR` to use your own copies). It needs a GitHub repository to update from and the commit time of the build: both come from the git checkout (`origin` and `HEAD`), from `GITHUB_REPOSITORY` in GitHub Actions, or from `UPDATER_REPOSITORY` and `UPDATER_COMMIT_TIME`. Without a JDK, network access for that first download or a repository, the build warns and leaves the updater out (in GitHub Actions it fails instead); `--skip-updater` leaves it out on purpose.

### Option A: PowerShell (Windows)

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1                              # standard
powershell -ExecutionPolicy Bypass -File .\build.ps1 -SkipDownload                # use cached tools
powershell -ExecutionPolicy Bypass -File .\build.ps1 -InputApk "C:\path\to.apk"  # custom input
powershell -ExecutionPolicy Bypass -File .\build.ps1 -Clean                       # clean build
```

### Option B: Node.js (cross-platform)

```bash
node build.mjs                            # standard
node build.mjs --skip-download            # use cached tools
node build.mjs --input ./input/photos.apk # custom input
node build.mjs --clean                    # clean build
```

---

## Step 3: Deploy to Device

### Install MicroG-RE

Install [MicroG-RE](https://github.com/MorpheApp/MicroG-RE/releases/tag/7.6.2) 7.5.0 or newer from the 7.x series and sign in to your Google account in it. MicroG-RE 8 and newer use the package name `app.morphe.android.gms`, which this build is not wired to, so they do not work with it (they can stay installed next to 7.x). ReVanced GmsCore returns an empty Phenotype configuration to Google Photos, which leaves on-device ML features (Magic Eraser, editor effects) and server-enabled features off; see [README: Install MicroG-RE](README.md#install-microg-re-required).

If ReVanced GmsCore is installed, uninstall it first. Both use the package name `app.revanced.android.gms`, and Android refuses to replace one with the other because their signatures differ:

```bash
adb uninstall app.revanced.android.gms
adb install microg-<version>.apk
```

### Sideload via ADB

```bash
adb install -r "output/com.google.android.apps.photos-morphe-signed.apk"
```

### Whitelist Battery Optimization

```bash
adb shell dumpsys deviceidle whitelist +app.revanced.android.gms
adb shell dumpsys deviceidle whitelist +app.morphe.android.apps.photos
adb shell dumpsys deviceidle whitelist +com.google.android.apps.photos
```

Or manually: Settings > Apps > MicroG-RE / Google Photos > Battery > Unrestricted.

### Face Groups

Turn on Face Groups (Profile > Photos settings > Privacy > Face Groups). For most accounts Google groups faces on its servers, so People & pets matches photos.google.com and nothing in the APK changes it. See [README: Face Groups](README.md#face-groups-people--pets).

---

## Step 4: Verify Unlimited Backup

1. Open Google Photos > Profile > Settings > Backup.
2. Confirm: **"This Pixel can back up unlimited photos & videos at no charge."**
3. Upload a test file. Verify at [one.google.com/storage](https://one.google.com/storage) that quota did not increase.

---

## Step 5: CI/CD (GitHub Actions)

The workflow at [`.github/workflows/build-and-release.yml`](.github/workflows/build-and-release.yml) triggers on:

- Push to `main`
- Weekly schedule (Sunday 02:00 UTC)
- Manual `workflow_dispatch`

### Keystore Secrets (optional)

For release signing in CI, set these repository secrets:

| Secret            | Value                                |
| :---------------- | :----------------------------------- |
| `KEYSTORE_BASE64` | Base64-encoded `.jks` or `.keystore` |
| `KEY_ALIAS`       | Keystore alias                       |
| `KEY_STORE_PASS`  | Keystore password                    |
| `KEY_PASS`        | Private key password                 |

If not set, uber-apk-signer generates a debug certificate automatically.
