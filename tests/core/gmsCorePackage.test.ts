import { describe, it, expect } from 'vitest';
import fs from 'fs';
import path from 'path';
import {
  checkApkGmsCorePackage,
  checkGmsCorePackages,
  findGmsCorePackages,
  findGmsCorePackagesIn,
} from '../../src/core/gmsCorePackage.js';
import { addManifestEntries } from '../../src/utils/axml.js';
import { buildZip } from '../helpers/zipBuilder.js';

/** A real Photos manifest after the GmsCore support patch: it refers to app.revanced.android.gms. */
const MANIFEST = fs.readFileSync(
  path.resolve(__dirname, '..', 'fixtures', 'photos-AndroidManifest.xml'),
);
const OLD = 'app.revanced.android.gms';
const NEW = 'app.morphe.android.gms';

/** The same manifest with one more string that belongs to the other GmsCore package. */
function manifestAlsoWiredTo(pkg: string): Buffer {
  return addManifestEntries(MANIFEST, { permissions: [`${pkg}.permission.EXAMPLE`] });
}

describe('findGmsCorePackagesIn', () => {
  it('reads the package out of plain names and out of names with a suffix', () => {
    expect(
      findGmsCorePackagesIn([
        'app.revanced.android.gms',
        'app.revanced.android.gms.SPOOFED',
        'app.morphe.android.gms.phenotype',
        'content://app.morphe.android.gms.phenotype/',
      ]),
    ).toEqual([NEW, OLD]);
  });

  it('ignores Google Play services and unrelated names', () => {
    expect(
      findGmsCorePackagesIn([
        'com.google.android.gms',
        'com.google.android.gms.phenotype',
        'app.revanced.android.apps.youtube.music',
        'app.revanced.android.gmsx',
        'android.gms',
        '',
      ]),
    ).toEqual([]);
  });
});

describe('findGmsCorePackages', () => {
  it('finds the package a real patched Photos manifest is wired to', () => {
    expect(findGmsCorePackages(MANIFEST)).toEqual([OLD]);
  });

  it('finds a second package that has been added next to it', () => {
    expect(findGmsCorePackages(manifestAlsoWiredTo(NEW))).toEqual([NEW, OLD]);
  });
});

describe('checkGmsCorePackages', () => {
  it('passes when the APK is wired to exactly the expected package', () => {
    expect(checkGmsCorePackages([OLD], OLD)).toEqual({ ok: true, found: [OLD], message: '' });
  });

  it('fails when the APK is wired to a newer MicroG-RE generation, and says which', () => {
    const check = checkGmsCorePackages([NEW], OLD);
    expect(check.ok).toBe(false);
    expect(check.found).toEqual([NEW]);
    expect(check.message).toContain(`"${NEW}"`);
    expect(check.message).toContain(`"${OLD}"`);
    expect(check.message).toContain('toolchain.*.tag');
  });

  it('fails when the expected package is there next to another one', () => {
    const check = checkGmsCorePackages([NEW, OLD], OLD);
    expect(check.ok).toBe(false);
    expect(check.message).toContain(`"${NEW}", "${OLD}"`);
  });

  it('fails when the APK refers to no GmsCore package at all', () => {
    const check = checkGmsCorePackages([], OLD);
    expect(check.ok).toBe(false);
    expect(check.message).toContain('did not apply');
  });
});

describe('checkApkGmsCorePackage', () => {
  it('accepts an APK whose manifest matches', async () => {
    const apk = await buildZip({ 'AndroidManifest.xml': MANIFEST, 'classes.dex': Buffer.alloc(8) });
    expect(checkApkGmsCorePackage(apk, OLD).ok).toBe(true);
  });

  it('rejects an APK that is wired to the other package', async () => {
    const apk = await buildZip({
      'AndroidManifest.xml': manifestAlsoWiredTo(NEW),
      'classes.dex': Buffer.alloc(8),
    });
    expect(checkApkGmsCorePackage(apk, OLD).ok).toBe(false);
    expect(checkApkGmsCorePackage(apk, NEW).ok).toBe(false);
  });

  it('reports an APK without a manifest instead of throwing', async () => {
    const apk = await buildZip({ 'classes.dex': Buffer.alloc(8) });
    const check = checkApkGmsCorePackage(apk, OLD);
    expect(check.ok).toBe(false);
    expect(check.message).toContain('no AndroidManifest.xml');
  });

  it('reports bytes that are not an APK instead of throwing', () => {
    const check = checkApkGmsCorePackage(Buffer.from('not a zip file at all'), OLD);
    expect(check.ok).toBe(false);
    expect(check.message).toContain('cannot be read');
  });
});
