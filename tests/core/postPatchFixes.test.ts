import { describe, it, expect, beforeAll, afterAll } from 'vitest';
import fs from 'fs';
import fsp from 'fs/promises';
import os from 'os';
import path from 'path';
import archiver from 'archiver';
import AdmZip from 'adm-zip';
import { spawnSync } from 'child_process';
import {
  applyPostPatchFixes,
  PostPatchError,
  UPDATER_FIX_ID,
} from '../../src/core/postPatchFixes.js';
import { readStringValues } from '../../src/utils/arsc.js';
import { photosLikeTable } from '../helpers/arscBuilder.js';
import { DEFAULT_MORPHE_CLI_JAR } from '../../src/core/dexRewrite.js';
import {
  fixMddConfigNamespace,
  fixMddOwnerPackage,
  fixPhenotypeProviderTrust,
  STOCK_PHOTOS_PACKAGE,
} from '../../src/core/photosDexFixes.js';

const FIXTURE = path.join(__dirname, '..', 'fixtures', 'mdd-populator.dex');
const OWNER_FIXTURE = path.join(__dirname, '..', 'fixtures', 'mdd-owner.dex');
const PROVIDER_FIXTURE = path.join(__dirname, '..', 'fixtures', 'phenotype-provider.dex');
const REWRITE_FIXTURE = path.join(__dirname, '..', 'fixtures', 'dex-rewrite.dex');
/** The in-place fixes are tested without the fixes that rewrite DEX files with dexlib2 and Java. */
const NO_REWRITE = { skipDexRewrite: true };
const canRunTool =
  spawnSync('javac', ['-version']).status === 0 && fs.existsSync(DEFAULT_MORPHE_CLI_JAR);
let tmpDir: string;

/** A DEX with the code the namespace fix targets. */
function fixtureDex(): Buffer {
  return Buffer.from(fs.readFileSync(FIXTURE));
}
function dexWithoutLiteral(): Buffer {
  const dex = Buffer.from(fs.readFileSync(FIXTURE));
  const at = dex.indexOf(Buffer.from(STOCK_PHOTOS_PACKAGE));
  dex.write('X', at + STOCK_PHOTOS_PACKAGE.length - 1, 'ascii');
  return dex;
}

async function buildApk(file: string, entries: Record<string, Buffer>): Promise<void> {
  await new Promise<void>((resolve, reject) => {
    const output = fs.createWriteStream(file);
    const archive = archiver('zip', { zlib: { level: 6 } });
    output.on('close', () => resolve());
    archive.on('error', reject);
    archive.pipe(output);
    for (const [name, data] of Object.entries(entries)) {
      archive.append(data, { name, store: name === 'resources.arsc' });
    }
    void archive.finalize();
  });
}

beforeAll(async () => {
  tmpDir = await fsp.mkdtemp(path.join(os.tmpdir(), 'post-patch-'));
});

afterAll(async () => {
  await fsp.rm(tmpDir, { recursive: true, force: true });
});

describe('applyPostPatchFixes', () => {
  it('patches each DEX that holds code one of the fixes targets, nothing else', async () => {
    const input = path.join(tmpDir, 'in.apk');
    const output = path.join(tmpDir, 'out.apk');
    const populatorDex = fs.readFileSync(FIXTURE);
    const ownerDex = fs.readFileSync(OWNER_FIXTURE);
    const providerDex = fs.readFileSync(PROVIDER_FIXTURE);
    const otherDex = dexWithoutLiteral();
    const arsc = Buffer.alloc(2048, 9);
    await buildApk(input, {
      'AndroidManifest.xml': Buffer.from('<manifest/>'),
      'classes.dex': otherDex,
      'classes2.dex': populatorDex,
      'classes3.dex': ownerDex,
      'classes4.dex': providerDex,
      'resources.arsc': arsc,
    });
    const report = await applyPostPatchFixes(input, output, NO_REWRITE);
    expect(report.rewrittenEntries.sort()).toEqual([
      'classes2.dex',
      'classes3.dex',
      'classes4.dex',
    ]);
    expect(report.warnings).toEqual([]);
    const byId = (id: string) => report.fixes.find((f) => f.id === id)!;
    expect(byId('mdd-config-namespace').dexEntries).toEqual(['classes2.dex']);
    expect(byId('mdd-config-namespace').methods).toHaveLength(2);
    expect(byId('mdd-owner-package').dexEntries).toEqual(['classes3.dex']);
    expect(byId('mdd-owner-package').methods).toHaveLength(1);
    expect(byId('phenotype-provider-trust').dexEntries).toEqual(['classes4.dex']);
    expect(byId('phenotype-provider-trust').methods).toHaveLength(1);
    const expectedPopulators = Buffer.from(populatorDex);
    fixMddConfigNamespace(expectedPopulators);
    const expectedOwner = Buffer.from(ownerDex);
    fixMddOwnerPackage(expectedOwner);
    const expectedProvider = Buffer.from(providerDex);
    fixPhenotypeProviderTrust(expectedProvider);
    const zip = new AdmZip(output);
    expect(zip.readFile('classes2.dex')?.equals(expectedPopulators)).toBe(true);
    expect(zip.readFile('classes3.dex')?.equals(expectedOwner)).toBe(true);
    expect(zip.readFile('classes4.dex')?.equals(expectedProvider)).toBe(true);
    expect(zip.readFile('classes.dex')?.equals(otherDex)).toBe(true);
    expect(zip.readFile('resources.arsc')?.equals(arsc)).toBe(true);
    expect(zip.getEntry('resources.arsc')?.header.method).toBe(0);
  });
  it('warns once per fix that finds nothing while still applying the others', async () => {
    const input = path.join(tmpDir, 'partial.apk');
    const output = path.join(tmpDir, 'partial-out.apk');
    await buildApk(input, { 'classes.dex': fs.readFileSync(FIXTURE) });
    const report = await applyPostPatchFixes(input, output, NO_REWRITE);
    expect(report.rewrittenEntries).toEqual(['classes.dex']);
    expect(report.warnings).toHaveLength(2);
    expect(report.warnings.some((w) => w.startsWith('mdd-owner-package: no matching code'))).toBe(
      true,
    );
    expect(
      report.warnings.some((w) => w.startsWith('phenotype-provider-trust: no matching code')),
    ).toBe(true);
  });
  it('copies the APK unchanged and warns when no fix applies', async () => {
    const input = path.join(tmpDir, 'nomatch.apk');
    const output = path.join(tmpDir, 'nomatch-out.apk');
    await buildApk(input, { 'classes.dex': dexWithoutLiteral() });

    const report = await applyPostPatchFixes(input, output);

    expect(report.rewrittenEntries).toEqual([]);
    expect(report.warnings.some((w) => w.includes('no matching code found'))).toBe(true);
    expect((await fsp.readFile(output)).equals(await fsp.readFile(input))).toBe(true);
  }, 120_000);

  it('fails clearly on files that are not APKs', async () => {
    const input = path.join(tmpDir, 'bogus.apk');
    await fsp.writeFile(input, 'not an apk');
    await expect(
      applyPostPatchFixes(input, path.join(tmpDir, 'x.apk'), NO_REWRITE),
    ).rejects.toThrow(PostPatchError);
  });

  it('fails clearly on APKs without DEX files', async () => {
    const input = path.join(tmpDir, 'nodex.apk');
    await buildApk(input, { 'AndroidManifest.xml': Buffer.from('<manifest/>') });
    await expect(
      applyPostPatchFixes(input, path.join(tmpDir, 'y.apk'), NO_REWRITE),
    ).rejects.toThrow(/no classes\*\.dex/);
  });

  describe('expectGmsCorePackage', () => {
    const manifest = fs.readFileSync(
      path.join(__dirname, '..', 'fixtures', 'photos-AndroidManifest.xml'),
    );

    it('lets an APK wired to the expected package through and still applies the fixes', async () => {
      const input = path.join(tmpDir, 'gms-ok.apk');
      const output = path.join(tmpDir, 'gms-ok-out.apk');
      await buildApk(input, { 'AndroidManifest.xml': manifest, 'classes.dex': fixtureDex() });
      const report = await applyPostPatchFixes(input, output, {
        ...NO_REWRITE,
        expectGmsCorePackage: 'app.revanced.android.gms',
      });
      expect(report.rewrittenEntries).toEqual(['classes.dex']);
    });

    it('stops before changing anything when the APK is wired to another package', async () => {
      const input = path.join(tmpDir, 'gms-bad.apk');
      const output = path.join(tmpDir, 'gms-bad-out.apk');
      await buildApk(input, { 'AndroidManifest.xml': manifest, 'classes.dex': fixtureDex() });
      await expect(
        applyPostPatchFixes(input, output, {
          ...NO_REWRITE,
          expectGmsCorePackage: 'app.morphe.android.gms',
        }),
      ).rejects.toThrow(/wired to GmsCore package "app\.revanced\.android\.gms"/);
      expect(fs.existsSync(output)).toBe(false);
    });

    it('does not look at the manifest when no package is expected', async () => {
      const input = path.join(tmpDir, 'gms-none.apk');
      const output = path.join(tmpDir, 'gms-none-out.apk');
      await buildApk(input, {
        'AndroidManifest.xml': Buffer.from('<manifest/>'),
        'classes.dex': fixtureDex(),
      });
      await expect(applyPostPatchFixes(input, output, NO_REWRITE)).resolves.toBeDefined();
    });
  });

  it.skipIf(!canRunTool)(
    'rewrites DEX files with dexlib2 after the in-place fixes, which it keeps',
    async () => {
      const input = path.join(tmpDir, 'rewrite.apk');
      const output = path.join(tmpDir, 'rewrite-out.apk');
      const populatorDex = fs.readFileSync(FIXTURE);
      await buildApk(input, {
        'classes.dex': fs.readFileSync(REWRITE_FIXTURE),
        'classes2.dex': populatorDex,
        'resources.arsc': Buffer.alloc(64, 1),
      });
      const report = await applyPostPatchFixes(input, output);
      const byId = (id: string) => report.fixes.find((f) => f.id === id)!;
      expect(byId('mdd-model-groups')).toMatchObject({
        dexEntries: ['classes.dex'],
        methods: ['LPopulator;->register'],
      });
      expect(byId('editor-feature-gates')).toMatchObject({
        dexEntries: ['classes.dex'],
        methods: ['LGates;-><clinit>', 'LEffectSet;->build'],
      });
      expect(byId('mdd-config-namespace').dexEntries).toEqual(['classes2.dex']);
      expect(report.rewrittenEntries.sort()).toEqual(['classes.dex', 'classes2.dex']);
      const zip = new AdmZip(output);
      const expectedPopulators = Buffer.from(populatorDex);
      fixMddConfigNamespace(expectedPopulators);
      expect(zip.readFile('classes2.dex')?.equals(expectedPopulators)).toBe(true);
      expect(zip.readFile('classes.dex')?.includes(Buffer.from('LmorpheMddDefaults;'))).toBe(true);
    },
    120_000,
  );

  it('keeps the in-place fixes and warns when Java is unavailable', async () => {
    const input = path.join(tmpDir, 'nojava.apk');
    const output = path.join(tmpDir, 'nojava-out.apk');
    await buildApk(input, { 'classes.dex': fs.readFileSync(FIXTURE) });
    const report = await applyPostPatchFixes(input, output, {
      morpheCliJar: REWRITE_FIXTURE,
      javaBinary: path.join(__dirname, '..', 'fixtures', 'no-such-java'),
    });
    expect(report.rewrittenEntries).toEqual(['classes.dex']);
    for (const id of ['mdd-model-groups', 'editor-feature-gates']) {
      expect(report.fixes.find((f) => f.id === id)).toMatchObject({ methods: [] });
      expect(report.warnings.some((w) => w.startsWith(`${id}: skipped. Java was not found`))).toBe(
        true,
      );
    }
  });

  it.skipIf(!canRunTool)(
    'warns when the code the rewrite targets is not in the APK',
    async () => {
      const input = path.join(tmpDir, 'norewrite.apk');
      const output = path.join(tmpDir, 'norewrite-out.apk');
      await buildApk(input, { 'classes.dex': fs.readFileSync(FIXTURE) });
      const report = await applyPostPatchFixes(input, output);
      for (const id of ['mdd-model-groups', 'editor-feature-gates']) {
        expect(report.warnings.some((w) => w.startsWith(`${id}: no matching code found`))).toBe(
          true,
        );
      }
      expect(report.warnings.some((w) => w.startsWith('dex-rewrite: populator:'))).toBe(true);
    },
    120_000,
  );
});

describe('applyPostPatchFixes with the in-app updater', () => {
  const MANIFEST = fs.readFileSync(
    path.join(__dirname, '..', 'fixtures', 'photos-AndroidManifest.xml'),
  );
  const HOOK_DEX = fs.readFileSync(path.join(__dirname, '..', 'fixtures', 'settings-hook.dex'));
  const UPDATER = {
    repository: 'caliboycoder/revanced-photos',
    commitTime: 1796771749,
    commit: 'bc102ea',
  };
  const FAKE_DEX = Buffer.from('dex\n035\0 pretend this is the updater');

  it.skipIf(!canRunTool)(
    'adds the updater: its DEX, its settings, the Settings row and the row title',
    async () => {
      const input = path.join(tmpDir, 'updater-in.apk');
      const output = path.join(tmpDir, 'updater-out.apk');
      await buildApk(input, {
        'AndroidManifest.xml': MANIFEST,
        'classes.dex': HOOK_DEX,
        'resources.arsc': photosLikeTable(),
      });
      const report = await applyPostPatchFixes(input, output, {
        updater: UPDATER,
        requireUpdater: true,
        buildUpdaterDex: () => Promise.resolve(FAKE_DEX),
      });
      const fix = report.fixes.find((f) => f.id === UPDATER_FIX_ID)!;
      expect(fix.skipped).toBeUndefined();
      expect(fix.methods).toEqual(
        expect.arrayContaining([
          'LSettingsModel;-><clinit>',
          'LSettingsModel;->rows',
          'LHandler;->open',
        ]),
      );
      expect(fix.dexEntries.sort()).toEqual(['classes.dex', 'classes2.dex']);
      expect(report.rewrittenEntries.sort()).toEqual([
        'AndroidManifest.xml',
        'assets/photos-updater.json',
        'classes.dex',
        'classes2.dex',
        'resources.arsc',
      ]);

      const apk = new AdmZip(output);
      expect(apk.readFile('classes2.dex')!.equals(FAKE_DEX)).toBe(true);
      expect(JSON.parse(apk.readFile('assets/photos-updater.json')!.toString())).toEqual(UPDATER);
      expect(apk.readFile('classes.dex')!.equals(HOOK_DEX)).toBe(false);
      expect(apk.readFile('AndroidManifest.xml')!.equals(MANIFEST)).toBe(false);
      const arsc = apk.readFile('resources.arsc')!;
      expect(readStringValues(arsc, 'photos_settings_internal')).toEqual(['Check for updates']);
      // Android needs the resource table stored uncompressed.
      expect(apk.getEntry('resources.arsc')!.header.method).toBe(0);
    },
    120_000,
  );

  it.skipIf(!canRunTool)(
    'fails when the updater is required and the Settings code is not there',
    async () => {
      const input = path.join(tmpDir, 'updater-missing-in.apk');
      await buildApk(input, {
        'AndroidManifest.xml': MANIFEST,
        'classes.dex': fs.readFileSync(FIXTURE),
        'resources.arsc': photosLikeTable(),
      });
      await expect(
        applyPostPatchFixes(input, path.join(tmpDir, 'updater-missing-out.apk'), {
          updater: UPDATER,
          requireUpdater: true,
          buildUpdaterDex: () => Promise.resolve(FAKE_DEX),
        }),
      ).rejects.toThrow(/in-app updater could not be added: .*Settings screen code was not found/);
    },
    120_000,
  );

  it.skipIf(!canRunTool)(
    'warns and leaves the updater out when it is not required',
    async () => {
      const input = path.join(tmpDir, 'updater-optional-in.apk');
      const output = path.join(tmpDir, 'updater-optional-out.apk');
      await buildApk(input, {
        'AndroidManifest.xml': MANIFEST,
        'classes.dex': fs.readFileSync(FIXTURE),
        'resources.arsc': photosLikeTable(),
      });
      const report = await applyPostPatchFixes(input, output, {
        updater: UPDATER,
        buildUpdaterDex: () => Promise.resolve(FAKE_DEX),
      });
      const fix = report.fixes.find((f) => f.id === UPDATER_FIX_ID)!;
      expect(fix.skipped).toContain('Settings screen code was not found');
      expect(report.warnings.some((w) => w.startsWith(`${UPDATER_FIX_ID}: skipped.`))).toBe(true);
      const apk = new AdmZip(output);
      expect(apk.getEntry('classes2.dex')).toBeNull();
      expect(apk.getEntry('assets/photos-updater.json')).toBeNull();
      expect(apk.readFile('AndroidManifest.xml')!.equals(MANIFEST)).toBe(true);
    },
    120_000,
  );

  it('does not report the updater unless it is configured', async () => {
    const input = path.join(tmpDir, 'no-updater-in.apk');
    await buildApk(input, {
      'AndroidManifest.xml': MANIFEST,
      'classes.dex': fs.readFileSync(FIXTURE),
    });
    const report = await applyPostPatchFixes(
      input,
      path.join(tmpDir, 'no-updater-out.apk'),
      NO_REWRITE,
    );
    expect(report.fixes.some((f) => f.id === UPDATER_FIX_ID)).toBe(false);
  });

  it('leaves the updater out together with the other Java fixes when those are skipped', async () => {
    const input = path.join(tmpDir, 'skip-java-in.apk');
    await buildApk(input, {
      'AndroidManifest.xml': MANIFEST,
      'classes.dex': fs.readFileSync(FIXTURE),
    });
    const report = await applyPostPatchFixes(input, path.join(tmpDir, 'skip-java-out.apk'), {
      ...NO_REWRITE,
      updater: UPDATER,
    });
    expect(report.fixes.some((f) => f.id === UPDATER_FIX_ID)).toBe(false);
  });
});
