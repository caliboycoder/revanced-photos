import { describe, it, expect } from 'vitest';
import fs from 'fs';
import path from 'path';
import crypto from 'crypto';
import {
  constStringReplacement,
  fixMddConfigNamespace,
  fixMddOwnerPackage,
  fixPhenotypeProviderTrust,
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

const OWNER_FIXTURE = path.join(__dirname, '..', 'fixtures', 'mdd-owner.dex');
const loadOwnerFixture = () => Buffer.from(fs.readFileSync(OWNER_FIXTURE));
const OP_IF_EQZ = 0x38;
const OP_GOTO_16 = 0x29;

/** Opcode and first branch-offset unit of every if-eqz/goto/16 at the start of each method. */
function branchSummary(dex: Buffer): Map<string, { op: number; offset: number }[]> {
  const header = readDexHeader(dex);
  const out = new Map<string, { op: number; offset: number }[]>();
  for (const code of iterateCodeItems(dex, header)) {
    const branches: { op: number; offset: number }[] = [];
    for (const insn of decodeInstructions(dex, code)) {
      if (insn.opcode === OP_IF_EQZ || insn.opcode === OP_GOTO_16) {
        branches.push({ op: insn.opcode, offset: readCodeUnit(dex, code, insn.pc, 1) });
      }
    }
    out.set(formatMethodRef(readMethodRef(dex, header, code.methodIdx)), branches);
  }
  return out;
}

const PROVIDER_FIXTURE = path.join(__dirname, '..', 'fixtures', 'phenotype-provider.dex');
const loadProviderFixture = () => Buffer.from(fs.readFileSync(PROVIDER_FIXTURE));
const OP_AND_INT_LIT16 = 0xd5;
const OP_CONST_16 = 0x13;

/** Opcode, register byte and literal of every and-int/lit16 and const/16 in each method. */
function maskSummary(dex: Buffer): Map<string, { op: number; reg: number; literal: number }[]> {
  const header = readDexHeader(dex);
  const out = new Map<string, { op: number; reg: number; literal: number }[]>();
  for (const code of iterateCodeItems(dex, header)) {
    const items: { op: number; reg: number; literal: number }[] = [];
    for (const insn of decodeInstructions(dex, code)) {
      if (insn.opcode === OP_AND_INT_LIT16 || insn.opcode === OP_CONST_16) {
        items.push({
          op: insn.opcode,
          reg: readCodeUnit(dex, code, insn.pc) >> 8,
          literal: readCodeUnit(dex, code, insn.pc, 1),
        });
      }
    }
    out.set(formatMethodRef(readMethodRef(dex, header, code.methodIdx)), items);
  }
  return out;
}

describe('fixPhenotypeProviderTrust', () => {
  const TRUSTED = 'Lfixture/ProviderTrust;->isTrusted(Landroid/content/Context;)Z';

  it('replaces the system-app bit test with the constant 1', () => {
    const dex = loadProviderFixture();
    const before = maskSummary(dex).get(TRUSTED)!;
    const andInt = before.find((item) => item.op === OP_AND_INT_LIT16)!;
    expect(andInt.literal).toBe(0x81);
    const result = fixPhenotypeProviderTrust(dex);
    expect(result.patched).toBe(true);
    expect(result.skippedMethods).toEqual([]);
    expect(result.patchedMethods).toEqual([TRUSTED]);
    const after = maskSummary(dex).get(TRUSTED)!;
    expect(after.some((item) => item.op === OP_AND_INT_LIT16)).toBe(false);
    // const/16 v7, 1: the register that held the masked value now holds 1.
    expect(after.find((item) => item.op === OP_CONST_16)).toEqual({
      op: OP_CONST_16,
      reg: 0x07,
      literal: 1,
    });
  });

  it('leaves near misses untouched', () => {
    const dex = loadProviderFixture();
    const before = maskSummary(dex);
    fixPhenotypeProviderTrust(dex);
    const after = maskSummary(dex);
    for (const name of [
      'Lfixture/ProviderNegative;->noAuthority(Landroid/content/Context;)Z',
      'Lfixture/ProviderNegative;->otherMask(Landroid/content/Context;)Z',
      'Lfixture/ProviderNegative;->notFromApplicationInfo(Landroid/content/Context;Lfixture/Holder;)Z',
      'Lfixture/ProviderNegative;->noZeroTest(Landroid/content/Context;)Z',
    ]) {
      expect(before.has(name), name).toBe(true);
      expect(after.get(name), name).toEqual(before.get(name));
    }
  });

  it('changes only the patched instruction and keeps the DEX checksums valid', () => {
    const original = loadProviderFixture();
    const dex = Buffer.from(original);
    fixPhenotypeProviderTrust(dex);
    const body: number[] = [];
    for (let i = 32; i < original.length; i++) if (original[i] !== dex[i]) body.push(i);
    // Opcode, register and literal bytes of one 2-unit instruction (at most 4 bytes).
    expect(body.length).toBeGreaterThanOrEqual(1);
    expect(body.length).toBeLessThanOrEqual(4);
    expect(dex.readUInt32LE(8)).toBe(adler32(dex.subarray(12)));
    const sha1 = crypto.createHash('sha1').update(dex.subarray(32)).digest();
    expect(dex.subarray(12, 32).equals(sha1)).toBe(true);
  });

  it('is idempotent and ignores DEX files without the provider authority', () => {
    const dex = loadProviderFixture();
    fixPhenotypeProviderTrust(dex);
    const once = Buffer.from(dex);
    expect(fixPhenotypeProviderTrust(dex).patched).toBe(false);
    expect(dex.equals(once)).toBe(true);
    const other = loadFixture();
    const before = Buffer.from(other);
    expect(fixPhenotypeProviderTrust(other)).toEqual({
      patched: false,
      patchedMethods: [],
      skippedMethods: [],
    });
    expect(other.equals(before)).toBe(true);
  });
});

describe('fixMddOwnerPackage', () => {
  const ADD = 'Lfixture/OwnerCheck;->add(Lfixture/Manager;Lfixture/Group;)Ljava/lang/Object;';

  it('turns the owner-present test into an unconditional goto/16 with the same offset', () => {
    const dex = loadOwnerFixture();
    const before = branchSummary(dex).get(ADD)!;
    expect(before[0]!.op).toBe(OP_IF_EQZ);
    const result = fixMddOwnerPackage(dex);
    expect(result.patched).toBe(true);
    expect(result.skippedMethods).toEqual([]);
    expect(result.patchedMethods).toEqual([ADD]);
    const after = branchSummary(dex).get(ADD)!;
    expect(after[0]).toEqual({ op: OP_GOTO_16, offset: before[0]!.offset });
    expect(after.length).toBe(before.length);
  });

  it('leaves methods that only resemble the owner check untouched', () => {
    const dex = loadOwnerFixture();
    const before = branchSummary(dex);
    fixMddOwnerPackage(dex);
    const after = branchSummary(dex);
    for (const name of [
      'Lfixture/OwnerNegative;->noLogMessage(Lfixture/Manager;Lfixture/Group;)Ljava/lang/Object;',
      'Lfixture/OwnerNegative;->noBitTest(Lfixture/Manager;Lfixture/Group;I)Ljava/lang/Object;',
      'Lfixture/OwnerNegative;->notPackageName(Lfixture/Manager;Lfixture/Group;)Ljava/lang/Object;',
    ]) {
      expect(before.has(name), name).toBe(true);
      expect(after.get(name), name).toEqual(before.get(name));
    }
  });

  it('changes exactly one code unit and keeps the DEX checksums valid', () => {
    const original = loadOwnerFixture();
    const dex = Buffer.from(original);
    fixMddOwnerPackage(dex);
    const changed: number[] = [];
    for (let i = 0; i < original.length; i++) if (original[i] !== dex[i]) changed.push(i);
    // The patched unit (2 bytes at most, one if the high byte is already 0), plus the 4-byte
    // adler32 checksum and 20-byte SHA-1 signature in the header.
    const body = changed.filter((offset) => offset >= 32);
    expect(body.length).toBeGreaterThanOrEqual(1);
    expect(body.length).toBeLessThanOrEqual(2);
    expect(dex.readUInt32LE(8)).toBe(adler32(dex.subarray(12)));
    const sha1 = crypto.createHash('sha1').update(dex.subarray(32)).digest();
    expect(dex.subarray(12, 32).equals(sha1)).toBe(true);
  });

  it('is idempotent: a second run finds nothing left to change', () => {
    const dex = loadOwnerFixture();
    fixMddOwnerPackage(dex);
    const once = Buffer.from(dex);
    const second = fixMddOwnerPackage(dex);
    expect(second.patched).toBe(false);
    expect(second.patchedMethods).toEqual([]);
    expect(dex.equals(once)).toBe(true);
  });

  it('does nothing on a DEX that never mentions the wrong-owner message', () => {
    const dex = loadFixture();
    const before = Buffer.from(dex);
    const result = fixMddOwnerPackage(dex);
    expect(result).toEqual({ patched: false, patchedMethods: [], skippedMethods: [] });
    expect(dex.equals(before)).toBe(true);
  });
});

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
