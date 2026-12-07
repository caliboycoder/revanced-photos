import { describe, it, expect } from 'vitest';
import fs from 'fs';
import path from 'path';
import {
  DexCodeItem,
  DexFormatError,
  decodeInstructions,
  findMethodIds,
  findStringIndex,
  iterateCodeItems,
  readDexHeader,
  readMethodRef,
  readString,
} from '../../src/utils/dex.js';

const FIXTURE = path.join(__dirname, '..', 'fixtures', 'mdd-populator.dex');
const loadFixture = () => Buffer.from(fs.readFileSync(FIXTURE));

function codeItemNamed(dex: Buffer, name: string): DexCodeItem {
  const header = readDexHeader(dex);
  const code = [...iterateCodeItems(dex, header)].find(
    (c) => readMethodRef(dex, header, c.methodIdx).name === name,
  );
  if (!code) throw new Error(`no method ${name}`);
  return code;
}

describe('dex reader', () => {
  it('reads the header, strings and method references of a smali-assembled DEX', () => {
    const dex = loadFixture();
    const header = readDexHeader(dex);
    expect(header.version).toBe('035');
    const idx = findStringIndex(dex, header, '3015');
    expect(idx).toBeGreaterThanOrEqual(0);
    expect(readString(dex, header, idx)).toBe('3015');
    expect(findStringIndex(dex, header, 'absent string')).toBe(-1);

    const ids = findMethodIds(dex, header, 'getPackageName', 'Ljava/lang/String;', []);
    expect(ids.size).toBe(1);
    const ref = readMethodRef(dex, header, [...ids][0]!);
    expect(ref.classDescriptor).toBe('Landroid/content/Context;');
  });

  it('lists every method with code', () => {
    const dex = loadFixture();
    const names = [...iterateCodeItems(dex, readDexHeader(dex))]
      .map((c) => readMethodRef(dex, readDexHeader(dex), c.methodIdx).name)
      .sort();
    expect(names).toEqual(['<init>', 'discarded', 'noFlagName', 'otherRegister', 'pair', 'single']);
  });

  it('decodes instruction boundaries, stepping over switch and array payloads', () => {
    const dex = loadFixture();
    const code = codeItemNamed(dex, 'pair');
    const insns = decodeInstructions(dex, code);
    const total = insns.reduce((sum, i) => sum + i.width, 0);
    expect(total).toBe(code.insnsSize);
    const payloads = insns.filter((i) => i.opcode === 0 && i.width > 1);
    expect(payloads).toHaveLength(3); // packed-switch, sparse-switch, fill-array-data
    // const-wide (51l) is five code units wide.
    expect(insns.some((i) => i.opcode === 0x18 && i.width === 5)).toBe(true);
  });

  it('throws when an instruction runs past insns_size', () => {
    const dex = loadFixture();
    const code = codeItemNamed(dex, 'single');
    const wide = decodeInstructions(dex, code).find((i) => i.width > 1)!;
    expect(() => decodeInstructions(dex, { ...code, insnsSize: wide.pc + 1 })).toThrow(
      DexFormatError,
    );
  });

  it('throws on unused opcodes', () => {
    const dex = loadFixture();
    const code = codeItemNamed(dex, 'single');
    dex.writeUInt16LE(0x003e, code.insnsOff); // 0x3e is unused
    expect(() => decodeInstructions(dex, code)).toThrow(/Unused opcode 0x3e/);
  });

  it('rejects a file_size that does not match the buffer', () => {
    const dex = loadFixture();
    expect(() => readDexHeader(dex.subarray(0, dex.length - 4))).toThrow(DexFormatError);
  });
});
