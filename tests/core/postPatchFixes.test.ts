import { describe, it, expect, beforeAll, afterAll } from 'vitest';
import fs from 'fs';
import fsp from 'fs/promises';
import os from 'os';
import path from 'path';
import archiver from 'archiver';
import AdmZip from 'adm-zip';
import { applyPostPatchFixes, PostPatchError } from '../../src/core/postPatchFixes.js';
import {
  fixMddConfigNamespace,
  fixMddOwnerPackage,
  fixPhenotypeProviderTrust,
  STOCK_PHOTOS_PACKAGE,
} from '../../src/core/photosDexFixes.js';

const FIXTURE = path.join(__dirname, '..', 'fixtures', 'mdd-populator.dex');
const OWNER_FIXTURE = path.join(__dirname, '..', 'fixtures', 'mdd-owner.dex');
const PROVIDER_FIXTURE = path.join(__dirname, '..', 'fixtures', 'phenotype-provider.dex');
let tmpDir: string;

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
    const report = await applyPostPatchFixes(input, output);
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
    const report = await applyPostPatchFixes(input, output);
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
  });

  it('fails clearly on files that are not APKs', async () => {
    const input = path.join(tmpDir, 'bogus.apk');
    await fsp.writeFile(input, 'not an apk');
    await expect(applyPostPatchFixes(input, path.join(tmpDir, 'x.apk'))).rejects.toThrow(
      PostPatchError,
    );
  });

  it('fails clearly on APKs without DEX files', async () => {
    const input = path.join(tmpDir, 'nodex.apk');
    await buildApk(input, { 'AndroidManifest.xml': Buffer.from('<manifest/>') });
    await expect(applyPostPatchFixes(input, path.join(tmpDir, 'y.apk'))).rejects.toThrow(
      /no classes\*\.dex/,
    );
  });
});
