import { describe, it, expect } from 'vitest';
import fs from 'fs';
import path from 'path';
import crypto from 'crypto';
import {
  constStringReplacement,
  fixMddConfigNamespace,
  STOCK_PHOTOS_PACKAGE,
} from '../../src/core/photosDexFixes.js';
import { adler32 } from '../../src/utils/dexPatch.js';
import {
  DexFormatError,
  decodeInstructions,
  findMethodIds,
  findStringIndex,
  formatMethodRef,
  iterateCodeItems,
  readCodeUnit,
  readDexHeader,
  readMethodRef,
} from '../../src/utils/dex.js';

const FIXTURE = path.join(__dirname, '..', 'fixtures', 'mdd-populator.dex');
const loadFixture = () => Buffer.from(fs.readFileSync(FIXTURE));

const OP_CONST_STRING = 0x1a;
const OP_INVOKE_VIRTUAL = 0x6e;
const OP_INVOKE_VIRTUAL_RANGE = 0x74;

/** Per method: how many getPackageName() calls and stock-literal loads it contains. */
function summarize(dex: Buffer): Map<string, { calls: number; literals: number }> {
  const header = readDexHeader(dex);
  const literal = findStringIndex(dex, header, STOCK_PHOTOS_PACKAGE);
  const getPackageName = findMethodIds(dex, header, 'getPackageName', 'Ljava/lang/String;', []);
  const out = new Map<string, { calls: number; literals: number }>();
  for (const code of iterateCodeItems(dex, header)) {
    let calls = 0;
    let literals = 0;
    for (const insn of decodeInstructions(dex, code)) {
      const target = readCodeUnit(dex, code, insn.pc, 1);
      if (insn.opcode === OP_CONST_STRING && target === literal) literals++;
      if (
        (insn.opcode === OP_INVOKE_VIRTUAL || insn.opcode === OP_INVOKE_VIRTUAL_RANGE) &&
        getPackageName.has(target)
      ) {
        calls++;
      }
    }
    out.set(formatMethodRef(readMethodRef(dex, header, code.methodIdx)), { calls, literals });
  }
  return out;
}

describe('fixMddConfigNamespace', () => {
  it('rewrites the getPackageName() arm of every populator namespace expression', () => {
    const dex = loadFixture();
    const result = fixMddConfigNamespace(dex);

    expect(result.patched).toBe(true);
    expect(result.skippedMethods).toEqual([]);
    expect(result.patchedMethods.sort()).toEqual([
      'Lfixture/Populator;->pair(I)[Ljava/lang/String;',
      'Lfixture/Populator;->single()[Ljava/lang/String;',
    ]);

    const after = summarize(dex);
    expect(after.get('Lfixture/Populator;->single()[Ljava/lang/String;')).toEqual({
      calls: 0,
      literals: 2,
    });
    expect(after.get('Lfixture/Populator;->pair(I)[Ljava/lang/String;')).toEqual({
      calls: 0,
      literals: 4,
    });
  });

  it('leaves methods that do not match the populator shape untouched', () => {
    const dex = loadFixture();
    const before = summarize(dex);
    fixMddConfigNamespace(dex);
    const after = summarize(dex);
    for (const name of [
      'Lfixture/Negative;->noFlagName(Landroid/content/Context;Z)Ljava/lang/String;',
      'Lfixture/Negative;->otherRegister(Landroid/content/Context;)Ljava/lang/String;',
      'Lfixture/Negative;->discarded(Landroid/content/Context;)Ljava/lang/String;',
    ]) {
      expect(after.get(name)).toEqual(before.get(name));
      expect(after.get(name)?.calls).toBe(1);
    }
  });

  it('writes const-string into the move-result register and pads with nops', () => {
    const original = loadFixture();
    const dex = Buffer.from(original);
    fixMddConfigNamespace(dex);
    const header = readDexHeader(dex);
    const literal = findStringIndex(dex, header, STOCK_PHOTOS_PACKAGE);

    const single = [...iterateCodeItems(original, readDexHeader(original))].find(
      (c) => readMethodRef(original, header, c.methodIdx).name === 'single',
    )!;
    const insns = decodeInstructions(original, single);
    const call = insns.findIndex((i) => i.opcode === OP_INVOKE_VIRTUAL);
    const moveResult = insns[call + 1]!;
    const register = readCodeUnit(original, single, moveResult.pc) >> 8;
    const pc = insns[call]!.pc;

    expect(readCodeUnit(dex, single, pc)).toBe(OP_CONST_STRING | (register << 8));
    expect(readCodeUnit(dex, single, pc, 1)).toBe(literal);
    expect(readCodeUnit(dex, single, pc, 2)).toBe(0);
    expect(readCodeUnit(dex, single, pc, 3)).toBe(0);
    // Every other code unit of the method is unchanged.
    for (let u = 0; u < single.insnsSize; u++) {
      if (u >= pc && u < pc + 4) continue;
      expect(readCodeUnit(dex, single, u)).toBe(readCodeUnit(original, single, u));
    }
  });

  it('recomputes the DEX signature and checksum', () => {
    const dex = loadFixture();
    fixMddConfigNamespace(dex);
    const sha1 = crypto.createHash('sha1').update(dex.subarray(32)).digest();
    expect(dex.subarray(12, 32).equals(sha1)).toBe(true);
    expect(dex.readUInt32LE(8)).toBe(adler32(dex.subarray(12)));
  });

  it('changes only the rewritten code units and the header checksum fields', () => {
    const original = loadFixture();
    const dex = Buffer.from(original);
    fixMddConfigNamespace(dex);
    const changed: number[] = [];
    for (let i = 32; i < dex.length; i++) if (dex[i] !== original[i]) changed.push(i);
    // Three expressions, at most 8 bytes each.
    expect(changed.length).toBeGreaterThan(0);
    expect(changed.length).toBeLessThanOrEqual(3 * 8);
  });

  it('is idempotent', () => {
    const dex = loadFixture();
    fixMddConfigNamespace(dex);
    const once = Buffer.from(dex);
    const second = fixMddConfigNamespace(dex);
    expect(second.patched).toBe(false);
    expect(second.patchedMethods).toEqual([]);
    expect(dex.equals(once)).toBe(true);
  });

  it('does nothing when the DEX lacks the stock package literal', () => {
    const dex = loadFixture();
    const at = dex.indexOf(Buffer.from(STOCK_PHOTOS_PACKAGE));
    expect(at).toBeGreaterThan(0);
    dex.write('X', at + STOCK_PHOTOS_PACKAGE.length - 1, 'ascii'); // same length, different text
    const copy = Buffer.from(dex);
    const result = fixMddConfigNamespace(dex);
    expect(result.patched).toBe(false);
    expect(dex.equals(copy)).toBe(true);
  });

  it('encodes const-string, or const-string/jumbo for 32-bit string indices, in 4 code units', () => {
    expect(constStringReplacement(0x1234)(5)).toEqual([0x051a, 0x1234, 0, 0]);
    expect(constStringReplacement(0xffff)(255)).toEqual([0xff1a, 0xffff, 0, 0]);
    expect(constStringReplacement(0x12345)(200)).toEqual([0xc81b, 0x2345, 0x0001, 0]);
    expect(() => constStringReplacement(1)(256)).toThrow(RangeError);
    expect(() => constStringReplacement(-1)).toThrow(RangeError);
  });

  it('rejects buffers that are not DEX files', () => {
    expect(() => fixMddConfigNamespace(Buffer.alloc(0x80))).toThrow(DexFormatError);
  });

  it('rejects the DEX 041 container format instead of misreading it', () => {
    const dex = loadFixture();
    dex.write('041', 4, 'ascii');
    expect(() => fixMddConfigNamespace(dex)).toThrow(/041/);
  });
});
