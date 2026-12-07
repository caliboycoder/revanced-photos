import { updateDexChecksums } from '../utils/dexPatch.js';
import {
  DexCodeItem,
  DexFormatError,
  DexHeader,
  decodeInstructions,
  findMethodIds,
  findStringIndex,
  formatMethodRef,
  iterateCodeItems,
  readCodeUnit,
  readDexHeader,
  readMethodRef,
  readString,
  writeCodeUnit,
} from '../utils/dex.js';

/** Package name of stock Google Photos. Google's servers key Photos configuration by it. */
export const STOCK_PHOTOS_PACKAGE = 'com.google.android.apps.photos';

const OP_MOVE_RESULT_OBJECT = 0x0c;
const OP_CONST_STRING = 0x1a;
const OP_CONST_STRING_JUMBO = 0x1b;
const OP_INVOKE_VIRTUAL = 0x6e;
const OP_INVOKE_VIRTUAL_RANGE = 0x74;
const OP_NOP = 0x0000;

/** Phenotype flag names are decimal numbers, for example "3015" or "45853708". */
const PHENOTYPE_FLAG_NAME = /^\d{4,10}$/;

export interface DexFixResult {
  patched: boolean;
  /** Signatures of the methods that were changed. */
  patchedMethods: string[];
  /** Candidate methods left untouched because their bytecode did not decode cleanly. */
  skippedMethods: string[];
}

/**
 * Makes Photos read its on-device ML model catalogue from the stock package's configuration.
 *
 * Photos downloads its on-device models (face detection for face grouping, Magic Eraser,
 * editor effects and others) through Mobile Data Download (MDD). Each MDD file-group
 * populator reads the list of model groups from a Phenotype flag (for example "3015") in
 * the configuration namespace returned by:
 *
 *     isDogfood ? "com.google.android.apps.photos" : context.getPackageName()
 *
 * The GmsCore support patch renames the app to app.morphe.android.apps.photos, so the
 * populators ask GmsCore for the namespace "app.morphe.android.apps.photos". Google does not
 * publish configuration for that name, the populators get nothing, and no models are ever
 * downloaded. Face grouping then reports INELIGIBLE_FACE_DETECTOR_NOT_AVAILABLE.
 *
 * The fix replaces the `getPackageName()` call in that expression with the literal stock
 * package name, which the same method already references in its other branch:
 *
 *     invoke-virtual {vX}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
 *     move-result-object vY
 *   becomes
 *     const-string vY, "com.google.android.apps.photos"
 *     nop (one or two code units, so instruction addresses do not move)
 *
 * A method qualifies only when all of these hold, so unrelated getPackageName() calls stay
 * untouched:
 *   - the result register of getPackageName() is also loaded with the stock package literal
 *     elsewhere in the method (the two arms of the conditional);
 *   - the method loads at least one numeric string, the Phenotype flag that names the
 *     file-group list.
 *
 * The buffer is modified in place. Checksums are recomputed when anything changed.
 */
export function fixMddConfigNamespace(dex: Buffer): DexFixResult {
  const result: DexFixResult = { patched: false, patchedMethods: [], skippedMethods: [] };
  const header = readDexHeader(dex);

  const literalIdx = findStringIndex(dex, header, STOCK_PHOTOS_PACKAGE);
  if (literalIdx < 0) return result;
  const getPackageNameIds = findMethodIds(dex, header, 'getPackageName', 'Ljava/lang/String;', []);
  if (getPackageNameIds.size === 0) return result;

  const sites: { code: DexCodeItem; pc: number; register: number }[] = [];
  for (const code of iterateCandidateCodeItems(dex, header, literalIdx, getPackageNameIds)) {
    let found: { pc: number; register: number }[];
    try {
      found = findNamespaceSites(dex, header, code, literalIdx, getPackageNameIds);
    } catch (error) {
      if (!(error instanceof DexFormatError)) throw error;
      result.skippedMethods.push(
        `${describeMethod(dex, header, code.methodIdx)} (${error.message})`,
      );
      continue;
    }
    if (found.length === 0) continue;
    for (const site of found) sites.push({ code, ...site });
    result.patchedMethods.push(describeMethod(dex, header, code.methodIdx));
  }

  const replacement = constStringReplacement(literalIdx);
  for (const { code, pc, register } of sites) {
    replacement(register).forEach((unit, i) => writeCodeUnit(dex, code, pc + i, unit));
  }

  if (sites.length > 0) {
    updateDexChecksums(dex);
    result.patched = true;
  }
  return result;
}

/**
 * Code units that replace `invoke-virtual(/range) {…}, getPackageName()` (3 units) plus
 * `move-result-object vAA` (1 unit): `const-string vAA, literal` (2 units, or 3 for
 * const-string/jumbo when the string index needs 32 bits), then nops up to 4 units.
 */
export function constStringReplacement(stringIdx: number): (register: number) => number[] {
  if (!Number.isInteger(stringIdx) || stringIdx < 0 || stringIdx > 0xffffffff) {
    throw new RangeError(`Invalid string index ${stringIdx}`);
  }
  return (register) => {
    if (!Number.isInteger(register) || register < 0 || register > 0xff) {
      throw new RangeError(`Register v${register} does not fit const-string`);
    }
    return stringIdx <= 0xffff
      ? [OP_CONST_STRING | (register << 8), stringIdx, OP_NOP, OP_NOP]
      : [OP_CONST_STRING_JUMBO | (register << 8), stringIdx & 0xffff, stringIdx >>> 16, OP_NOP];
  };
}

/**
 * Cheap pre-filter over raw code units: yields only methods that appear to load the literal
 * and call getPackageName(). Every yielded method is fully decoded before anything is patched.
 */
function* iterateCandidateCodeItems(
  dex: Buffer,
  header: DexHeader,
  literalIdx: number,
  getPackageNameIds: Set<number>,
): Generator<DexCodeItem> {
  const lo = literalIdx & 0xffff;
  const hi = literalIdx >>> 16;
  for (const code of iterateCodeItems(dex, header)) {
    let hasLiteral = false;
    let hasCall = false;
    for (let pc = 0; pc + 1 < code.insnsSize && !(hasLiteral && hasCall); pc++) {
      const unit = readCodeUnit(dex, code, pc);
      const op = unit & 0xff;
      const next = readCodeUnit(dex, code, pc + 1);
      if (op === OP_CONST_STRING && hi === 0 && next === lo) hasLiteral = true;
      else if (
        op === OP_CONST_STRING_JUMBO &&
        next === lo &&
        pc + 2 < code.insnsSize &&
        readCodeUnit(dex, code, pc + 2) === hi
      ) {
        hasLiteral = true;
      } else if (
        (op === OP_INVOKE_VIRTUAL || op === OP_INVOKE_VIRTUAL_RANGE) &&
        getPackageNameIds.has(next)
      ) {
        hasCall = true;
      }
    }
    if (hasLiteral && hasCall) yield code;
  }
}

function findNamespaceSites(
  dex: Buffer,
  header: DexHeader,
  code: DexCodeItem,
  literalIdx: number,
  getPackageNameIds: Set<number>,
): { pc: number; register: number }[] {
  const instructions = decodeInstructions(dex, code);
  const literalRegisters = new Set<number>();
  const candidates: { pc: number; register: number }[] = [];
  let loadsFlagName = false;

  for (let i = 0; i < instructions.length; i++) {
    const insn = instructions[i]!;
    const first = readCodeUnit(dex, code, insn.pc);

    if (insn.opcode === OP_CONST_STRING || insn.opcode === OP_CONST_STRING_JUMBO) {
      const register = first >> 8;
      const stringIdx =
        insn.opcode === OP_CONST_STRING
          ? readCodeUnit(dex, code, insn.pc, 1)
          : (readCodeUnit(dex, code, insn.pc, 1) | (readCodeUnit(dex, code, insn.pc, 2) << 16)) >>>
            0;
      if (stringIdx === literalIdx) {
        literalRegisters.add(register);
      } else if (
        !loadsFlagName &&
        stringIdx < header.stringIdsSize &&
        PHENOTYPE_FLAG_NAME.test(readString(dex, header, stringIdx))
      ) {
        loadsFlagName = true;
      }
      continue;
    }

    if (insn.opcode !== OP_INVOKE_VIRTUAL && insn.opcode !== OP_INVOKE_VIRTUAL_RANGE) continue;
    if (!getPackageNameIds.has(readCodeUnit(dex, code, insn.pc, 1))) continue;
    // getPackageName() takes only the receiver. 35c keeps the argument count in the top
    // nibble; 3rc keeps it in the high byte.
    const argCount = insn.opcode === OP_INVOKE_VIRTUAL ? first >> 12 : first >> 8;
    if (argCount !== 1) continue;
    const next = instructions[i + 1];
    if (!next || next.opcode !== OP_MOVE_RESULT_OBJECT || insn.width !== 3) continue;
    candidates.push({ pc: insn.pc, register: readCodeUnit(dex, code, next.pc) >> 8 });
  }

  if (!loadsFlagName) return [];
  return candidates.filter((c) => literalRegisters.has(c.register));
}

function describeMethod(dex: Buffer, header: DexHeader, methodIdx: number): string {
  try {
    return formatMethodRef(readMethodRef(dex, header, methodIdx));
  } catch {
    return `method@${methodIdx}`;
  }
}
