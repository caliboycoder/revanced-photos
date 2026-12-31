import { listManifestStrings } from '../utils/axml.js';
import { parseZip, readZipEntry, ZipFormatError } from '../utils/zip.js';

/**
 * Which GmsCore package a patched APK is wired to.
 *
 * The "GmsCore support" patch renames Photos' calls to Google Play services to one GmsCore package.
 * MicroG-RE 7.x answers as `app.revanced.android.gms`; MicroG-RE 8 answers as
 * `app.morphe.android.gms`. A patch bundle that moves to the new package produces an APK that cannot
 * talk to the MicroG-RE the install notes name, and the post-patch fixes (which look for the old
 * package's strings) silently stop applying. Publishing such an APK is a defect, so the build stops
 * when the APK is wired to a package other than the one config.json declares.
 */

/** `app.<vendor>.android.gms`, optionally followed by a suffix such as `.SPOOFED` or `.phenotype`. */
const GMS_CORE_PACKAGE = /^(app\.[a-z0-9_]+\.android\.gms)(?:\.[A-Za-z0-9_.]+)?$/;

export interface GmsCoreCheck {
  ok: boolean;
  /** The distinct GmsCore packages the manifest refers to, sorted. */
  found: string[];
  /** Why the check failed; empty when it passed. */
  message: string;
}

/** The distinct GmsCore packages that appear among `strings`, sorted. */
export function findGmsCorePackagesIn(strings: readonly string[]): string[] {
  const found = new Set<string>();
  for (const value of strings) {
    const match = GMS_CORE_PACKAGE.exec(value);
    if (match) found.add(match[1]!);
  }
  return [...found].sort();
}

/** The distinct GmsCore packages a binary AndroidManifest.xml refers to, sorted. */
export function findGmsCorePackages(manifest: Buffer): string[] {
  return findGmsCorePackagesIn(listManifestStrings(manifest));
}

/** Compares the packages found with the one the project is built for. */
export function checkGmsCorePackages(found: readonly string[], expected: string): GmsCoreCheck {
  const packages = [...found];
  if (packages.length === 0) {
    return {
      ok: false,
      found: packages,
      message:
        `The patched APK does not refer to any GmsCore package, but this project is built for ` +
        `"${expected}". The GmsCore support patch did not apply, so Photos could not sign in.`,
    };
  }
  if (packages.length === 1 && packages[0] === expected) {
    return { ok: true, found: packages, message: '' };
  }
  return {
    ok: false,
    found: packages,
    message:
      `The patched APK is wired to GmsCore package ${packages.map((p) => `"${p}"`).join(', ')}, ` +
      `but this project is built for "${expected}" (gmsCore.packageName in config.json). A newer ` +
      `patch bundle has probably moved to another MicroG-RE generation (MicroG-RE 8 uses ` +
      `"app.morphe.android.gms"); the install notes, the post-patch fixes and the MicroG-RE ` +
      `a user installs would no longer match this APK. Pin the toolchain (toolchain.*.tag in ` +
      `config.json), or move the project to the new package on purpose and test it on a phone.`,
  };
}

/** Checks the AndroidManifest.xml of an APK, given as bytes. */
export function checkApkGmsCorePackage(apk: Buffer, expected: string): GmsCoreCheck {
  let manifest: Buffer;
  try {
    const archive = parseZip(apk);
    const entry = archive.entries.find((e) => e.name === 'AndroidManifest.xml');
    if (!entry) {
      return {
        ok: false,
        found: [],
        message: 'The APK has no AndroidManifest.xml, so its GmsCore package cannot be checked.',
      };
    }
    manifest = readZipEntry(apk, entry);
  } catch (error) {
    if (error instanceof ZipFormatError) {
      return {
        ok: false,
        found: [],
        message: `The APK cannot be read, so its GmsCore package cannot be checked: ${error.message}`,
      };
    }
    throw error;
  }
  return checkGmsCorePackages(findGmsCorePackages(manifest), expected);
}
