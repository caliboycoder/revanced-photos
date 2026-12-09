import { describe, it, expect, beforeAll, afterAll } from 'vitest';
import fs from 'fs';
import fsp from 'fs/promises';
import os from 'os';
import path from 'path';
import archiver from 'archiver';
import AdmZip from 'adm-zip';
import {
  crc32,
  parseZip,
  readZipEntry,
  replaceZipEntries,
  writeParts,
  ZipFormatError,
} from '../../src/utils/zip.js';

let tmpDir: string;

const CONTENTS: Record<string, { data: Buffer; store: boolean }> = {
  'AndroidManifest.xml': { data: Buffer.from('manifest '.repeat(50)), store: false },
  'classes.dex': { data: Buffer.from('dex\n035\0'.repeat(300)), store: false },
  'resources.arsc': { data: Buffer.alloc(4096, 7), store: true },
  'lib/arm64-v8a/libfoo.so': { data: Buffer.alloc(8192, 3), store: true },
  'classes2.dex': { data: Buffer.from('second dex '.repeat(200)), store: false },
};

async function buildZip(file: string): Promise<void> {
  await new Promise<void>((resolve, reject) => {
    const output = fs.createWriteStream(file);
    const archive = archiver('zip', { zlib: { level: 9 } });
    output.on('close', () => resolve());
    archive.on('error', reject);
    archive.pipe(output);
    for (const [name, { data, store }] of Object.entries(CONTENTS)) {
      archive.append(data, { name, store, date: new Date('2024-01-02T03:04:06Z') });
    }
    void archive.finalize();
  });
}

/** Local header + data bytes of an entry, as stored in the archive. */
function rawEntry(buf: Buffer, name: string): { offset: number; bytes: Buffer } {
  const entry = parseZip(buf).entries.find((e) => e.name === name)!;
  const lho = entry.localHeaderOffset;
  const end =
    lho + 30 + buf.readUInt16LE(lho + 26) + buf.readUInt16LE(lho + 28) + entry.compressedSize;
  return { offset: lho, bytes: buf.subarray(lho, end) };
}

beforeAll(async () => {
  tmpDir = await fsp.mkdtemp(path.join(os.tmpdir(), 'zip-test-'));
});

afterAll(async () => {
  await fsp.rm(tmpDir, { recursive: true, force: true });
});

describe('zip', () => {
  it('computes CRC-32 like zlib', () => {
    expect(crc32(Buffer.from('123456789'))).toBe(0xcbf43926);
    expect(crc32(Buffer.alloc(0))).toBe(0);
  });

  it('reads every entry of an archive', async () => {
    const file = path.join(tmpDir, 'read.zip');
    await buildZip(file);
    const buf = await fsp.readFile(file);
    const archive = parseZip(buf);
    expect(archive.entries.map((e) => e.name)).toEqual(Object.keys(CONTENTS));
    for (const entry of archive.entries) {
      expect(readZipEntry(buf, entry).equals(CONTENTS[entry.name]!.data)).toBe(true);
      expect(entry.method).toBe(CONTENTS[entry.name]!.store ? 0 : 8);
    }
  });

  it('replaces an entry and keeps every other entry byte-for-byte at the same offset', async () => {
    const file = path.join(tmpDir, 'in.zip');
    const out = path.join(tmpDir, 'out.zip');
    await buildZip(file);
    const buf = await fsp.readFile(file);
    const archive = parseZip(buf);
    const replacement = Buffer.from('patched dex '.repeat(500));

    await writeParts(out, replaceZipEntries(buf, archive, new Map([['classes.dex', replacement]])));
    const result = await fsp.readFile(out);

    const rewritten = parseZip(result);
    expect(rewritten.entries.map((e) => e.name)).toEqual(Object.keys(CONTENTS));
    const dexEntry = rewritten.entries.find((e) => e.name === 'classes.dex')!;
    expect(readZipEntry(result, dexEntry).equals(replacement)).toBe(true);
    expect(dexEntry.localHeaderOffset).toBeGreaterThanOrEqual(archive.centralDirectoryOffset);

    for (const name of Object.keys(CONTENTS).filter((n) => n !== 'classes.dex')) {
      const before = rawEntry(buf, name);
      const after = rawEntry(result, name);
      expect(after.offset).toBe(before.offset);
      expect(after.bytes.equals(before.bytes)).toBe(true);
    }

    // An independent reader agrees, including CRCs.
    const adm = new AdmZip(result);
    expect(adm.readFile('classes.dex')?.equals(replacement)).toBe(true);
    expect(adm.readFile('resources.arsc')?.equals(CONTENTS['resources.arsc']!.data)).toBe(true);
    expect(adm.readFile('classes2.dex')?.equals(CONTENTS['classes2.dex']!.data)).toBe(true);
  });

  it('keeps a replaced entry uncompressed when asked to, like resources.arsc', async () => {
    const file = path.join(tmpDir, 'stored.zip');
    await buildZip(file);
    const buf = await fsp.readFile(file);
    const arsc = Buffer.alloc(6000, 9);
    const dex = Buffer.from('another dex '.repeat(400));
    const result = Buffer.concat(
      replaceZipEntries(
        buf,
        parseZip(buf),
        new Map([
          ['resources.arsc', arsc],
          ['classes.dex', dex],
        ]),
        { stored: new Set(['resources.arsc']) },
      ),
    );
    const entries = parseZip(result).entries;
    const stored = entries.find((e) => e.name === 'resources.arsc')!;
    expect(stored.method).toBe(0);
    expect(stored.compressedSize).toBe(arsc.length);
    expect(readZipEntry(result, stored).equals(arsc)).toBe(true);
    expect(entries.find((e) => e.name === 'classes.dex')!.method).toBe(8);
    expect(new AdmZip(result).readFile('resources.arsc')?.equals(arsc)).toBe(true);
  });
  it('adds new entries after the existing ones, stored or deflated', async () => {
    const file = path.join(tmpDir, 'add.zip');
    await buildZip(file);
    const buf = await fsp.readFile(file);
    const archive = parseZip(buf);
    const newDex = Buffer.from('third dex '.repeat(300));
    const asset = Buffer.from('{"repository":"o/r"}\n');
    const result = Buffer.concat(
      replaceZipEntries(buf, archive, new Map(), {
        additions: new Map([
          ['classes3.dex', newDex],
          ['assets/photos-updater.json', asset],
        ]),
        stored: new Set(['assets/photos-updater.json']),
      }),
    );
    const rewritten = parseZip(result);
    expect(rewritten.entries.map((e) => e.name)).toEqual([
      ...Object.keys(CONTENTS),
      'classes3.dex',
      'assets/photos-updater.json',
    ]);
    const dexEntry = rewritten.entries.find((e) => e.name === 'classes3.dex')!;
    expect(dexEntry.method).toBe(8);
    expect(readZipEntry(result, dexEntry).equals(newDex)).toBe(true);
    const assetEntry = rewritten.entries.find((e) => e.name === 'assets/photos-updater.json')!;
    expect(assetEntry.method).toBe(0);
    expect(readZipEntry(result, assetEntry).equals(asset)).toBe(true);
    // Existing entries keep their bytes and offsets, and an independent reader sees all of them.
    for (const name of Object.keys(CONTENTS)) {
      expect(rawEntry(result, name).offset).toBe(rawEntry(buf, name).offset);
      expect(rawEntry(result, name).bytes.equals(rawEntry(buf, name).bytes)).toBe(true);
    }
    const adm = new AdmZip(result);
    expect(adm.getEntries()).toHaveLength(Object.keys(CONTENTS).length + 2);
    expect(adm.readFile('classes3.dex')?.equals(newDex)).toBe(true);
    expect(adm.readFile('assets/photos-updater.json')?.equals(asset)).toBe(true);
  });
  it('replaces and adds in the same pass', async () => {
    const file = path.join(tmpDir, 'both.zip');
    await buildZip(file);
    const buf = await fsp.readFile(file);
    const result = Buffer.concat(
      replaceZipEntries(buf, parseZip(buf), new Map([['classes.dex', Buffer.from('new')]]), {
        additions: new Map([['classes4.dex', Buffer.from('four')]]),
      }),
    );
    const adm = new AdmZip(result);
    expect(adm.readFile('classes.dex')?.toString()).toBe('new');
    expect(adm.readFile('classes4.dex')?.toString()).toBe('four');
    expect(adm.getEntries()).toHaveLength(Object.keys(CONTENTS).length + 1);
  });
  it('refuses to add an entry that exists or has a name it cannot encode', async () => {
    const file = path.join(tmpDir, 'bad-add.zip');
    await buildZip(file);
    const buf = await fsp.readFile(file);
    const archive = parseZip(buf);
    expect(() =>
      replaceZipEntries(buf, archive, new Map(), {
        additions: new Map([['classes.dex', Buffer.alloc(1)]]),
      }),
    ).toThrow(/exists already/);
    expect(() =>
      replaceZipEntries(buf, archive, new Map(), {
        additions: new Map([['assets/\u00e9.json', Buffer.alloc(1)]]),
      }),
    ).toThrow(/not ASCII/);
  });
  it('drops an APK signing block that sits before the central directory', async () => {
    const file = path.join(tmpDir, 'signed.zip');
    await buildZip(file);
    const plain = await fsp.readFile(file);
    const { centralDirectoryOffset } = parseZip(plain);

    // size field (excludes itself) | one empty id-value pair | size field | magic
    const pairs = Buffer.alloc(12);
    pairs.writeBigUInt64LE(4n, 0);
    pairs.writeUInt32LE(0x7109871a, 8);
    const blockSize = BigInt(pairs.length + 8 + 16);
    const block = Buffer.alloc(8 + pairs.length + 8 + 16);
    block.writeBigUInt64LE(blockSize, 0);
    pairs.copy(block, 8);
    block.writeBigUInt64LE(blockSize, 8 + pairs.length);
    block.write('APK Sig Block 42', 8 + pairs.length + 8, 'ascii');

    const signed = Buffer.concat([
      plain.subarray(0, centralDirectoryOffset),
      block,
      plain.subarray(centralDirectoryOffset),
    ]);
    const eocd = signed.length - 22;
    signed.writeUInt32LE(centralDirectoryOffset + block.length, eocd + 16);

    const archive = parseZip(signed);
    expect(archive.entriesEnd).toBe(centralDirectoryOffset);
    const parts = replaceZipEntries(signed, archive, new Map([['classes2.dex', Buffer.from('x')]]));
    const result = Buffer.concat(parts);
    expect(result.includes(Buffer.from('APK Sig Block 42'))).toBe(false);
    expect(new AdmZip(result).readFile('classes2.dex')?.toString()).toBe('x');
  });

  it('rejects ZIP64 archives and unknown entry names', async () => {
    const file = path.join(tmpDir, 'z64.zip');
    await buildZip(file);
    const buf = await fsp.readFile(file);
    expect(() =>
      replaceZipEntries(buf, parseZip(buf), new Map([['nope', Buffer.alloc(1)]])),
    ).toThrow(ZipFormatError);
    const z64 = Buffer.from(buf);
    z64.writeUInt16LE(0xffff, z64.length - 22 + 8);
    z64.writeUInt16LE(0xffff, z64.length - 22 + 10);
    expect(() => parseZip(z64)).toThrow(/ZIP64/);
  });

  it('rejects data that is not a ZIP archive', () => {
    expect(() => parseZip(Buffer.from('definitely not a zip file at all'))).toThrow(ZipFormatError);
  });

  it('detects corrupted entry data through the CRC', async () => {
    const file = path.join(tmpDir, 'crc.zip');
    await buildZip(file);
    const buf = await fsp.readFile(file);
    const archive = parseZip(buf);
    const arsc = archive.entries.find((e) => e.name === 'resources.arsc')!;
    const { offset, bytes } = rawEntry(buf, 'resources.arsc');
    buf[offset + bytes.length - 1] ^= 0xff;
    expect(() => readZipEntry(buf, arsc)).toThrow(/CRC/);
  });
});
