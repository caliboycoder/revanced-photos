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
 * Photos downloads its on-device models (Magic Eraser, Unblur, editor effects and others)
 * through Mobile Data Download (MDD). Each MDD file-group
 * populator reads the list of model groups from a Phenotype flag (for example "3015") in
 * the configuration namespace returned by:
 *
 *     isDogfood ? "com.google.android.apps.photos" : context.getPackageName()
 *
 * The GmsCore support patch renames the app to app.morphe.android.apps.photos, so the
 * populators ask GmsCore for the namespace "app.morphe.android.apps.photos". Google does not
 * publish configuration for that name, the populators get nothing, and no models are ever
 * registered. This is one of three fixes the model downloader needs; see fixMddOwnerPackage
 * and fixPhenotypeProviderTrust.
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

/**
 * Message Mobile Data Download (MDD) logs when it rejects a file group whose owner package is
 * not the app's own package. It is a string literal of the library, so it survives
 * obfuscation and identifies the check in every Photos version.
 */
export const MDD_WRONG_OWNER_LOG =
  "%s: Added group = '%s' with wrong owner package: '%s' v.s. '%s' ";
const OP_AND_INT = 0x95;
const OP_AND_INT_2ADDR = 0xb5;
const OP_AND_INT_LIT16 = 0xd5;
const OP_AND_INT_LIT8 = 0xdd;
const OP_MOVE_RESULT = 0x0a;
const OP_IF_EQZ = 0x38;
const OP_IF_NEZ = 0x39;
const OP_GOTO_16 = 0x29;
/** How many instructions before the log message the `if-nez` of the owner test may sit. */
const OWNER_TEST_WINDOW = 16;
const BIT_TEST_OPCODES: ReadonlySet<number> = new Set([
  OP_AND_INT,
  OP_AND_INT_2ADDR,
  OP_AND_INT_LIT16,
  OP_AND_INT_LIT8,
]);
/**
 * Makes MDD accept Google's model groups under the renamed package.
 *
 * Every file group that Google delivers (editor models, effects, promo assets) declares
 * `owner_package = "com.google.android.apps.photos"`. MDD's addFileGroup compares that with
 * the app's own package and drops the group when they differ:
 *
 *     if (group.hasOwnerPackage()) {
 *         if (!context.getPackageName().equals(group.getOwnerPackage())) {
 *             log("Added group = '%s' with wrong owner package: '%s' v.s. '%s' ");
 *             return false;
 *         }
 *     } else {
 *         group = group.toBuilder().setOwnerPackage(context.getPackageName()).build();
 *     }
 *
 * The GmsCore support patch renames the app to app.morphe.android.apps.photos, so the check
 * rejects every group and the MDD registry stays empty. Google's own builds avoid this for
 * other package names through a per-populator transform that is switched off in release
 * builds. Treating the owner as unset takes the `else` arm, which rewrites the owner to
 * this app's package. MDD later looks groups up under `getPackageName()`, so the rewrite is
 * also what makes the stored groups findable.
 *
 * The fix turns the `if-eqz` of the "has an owner" bit test into an unconditional `goto/16`
 * with the same offset, so no instruction moves:
 *
 *     iget v3, v0, Lgroup;->bits:I
 *     and-int/2addr v3, v6
 *     if-eqz v3, :else          ->   goto/16 :else
 *     iget-object v2, ..., context
 *     invoke-virtual {v2}, Landroid/content/Context;->getPackageName()
 *     move-result-object v3
 *     iget-object v8, v0, Lgroup;->owner:Ljava/lang/String;
 *     invoke-virtual {v3, v8}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
 *     move-result v3
 *     if-nez v3, :join
 *     const-string v?, "...wrong owner package..."
 *
 * A method qualifies only when that whole shape is present, so unrelated code stays
 * untouched. The buffer is modified in place and checksums are recomputed on change.
 */
export function fixMddOwnerPackage(dex: Buffer): DexFixResult {
  const result: DexFixResult = { patched: false, patchedMethods: [], skippedMethods: [] };
  const header = readDexHeader(dex);
  const logIdx = findStringIndex(dex, header, MDD_WRONG_OWNER_LOG);
  if (logIdx < 0) return result;
  const getPackageNameIds = findMethodIds(dex, header, 'getPackageName', 'Ljava/lang/String;', []);
  const equalsIds = new Set(
    [...findMethodIds(dex, header, 'equals', 'Z', ['Ljava/lang/Object;'])].filter(
      (id) => readMethodRef(dex, header, id).classDescriptor === 'Ljava/lang/String;',
    ),
  );
  if (getPackageNameIds.size === 0 || equalsIds.size === 0) return result;
  const sites: { code: DexCodeItem; pc: number }[] = [];
  for (const code of iterateMethodsLoadingString(dex, header, logIdx)) {
    let found: number[];
    try {
      found = findOwnerCheckSites(dex, code, logIdx, getPackageNameIds, equalsIds);
    } catch (error) {
      if (!(error instanceof DexFormatError)) throw error;
      result.skippedMethods.push(
        `${describeMethod(dex, header, code.methodIdx)} (${error.message})`,
      );
      continue;
    }
    if (found.length === 0) continue;
    for (const pc of found) sites.push({ code, pc });
    result.patchedMethods.push(describeMethod(dex, header, code.methodIdx));
  }
  for (const { code, pc } of sites) {
    // Same opcode slot, same branch offset: if-eqz vAA, +off  ->  goto/16 +off.
    writeCodeUnit(dex, code, pc, OP_GOTO_16);
  }
  if (sites.length > 0) {
    updateDexChecksums(dex);
    result.patched = true;
  }
  return result;
}
/** Authority of the GmsCore Phenotype content provider after the GmsCore support patch. */
export const GMS_PHENOTYPE_AUTHORITY = 'app.revanced.android.gms.phenotype';
const OP_CONST_16 = 0x13;
const OP_IGET = 0x52;
/** ApplicationInfo.FLAG_SYSTEM | FLAG_UPDATED_SYSTEM_APP. */
const SYSTEM_APP_FLAGS = 0x81;

/**
 * Lets Photos read provider-backed Phenotype flags from a GmsCore that is not a system app.
 *
 * Google's flag library reads a flag in one of two ways. Flags declared with a configuration
 * namespace come from the app's own snapshot (shared_prefs/<namespace>.xml), which GmsCore
 * fills through the Phenotype `commit` call, so they work. Flags declared with a content
 * provider URI come from the provider, and only after this check:
 *
 *     ApplicationInfo gms = pm.getApplicationInfo("app.revanced.android.gms", 0);
 *     boolean trusted = (gms.flags & (FLAG_SYSTEM | FLAG_UPDATED_SYSTEM_APP)) != 0;
 *
 * MicroG-RE is a normal user app, so `trusted` is false and every provider-backed flag
 * silently returns its compiled default. The Mobile Data Download populators are provider
 * backed: they read the list of model file groups (flags such as "3015" and "45853708")
 * from the provider, get the empty default, and register no groups.
 *
 * The fix replaces the bit test with a constant, so the provider is used:
 *
 *     and-int/lit16 v7, v7, 0x81        ->   const/16 v7, 0x1
 *     if-eqz v7, :untrusted                  if-eqz v7, :untrusted   (now never taken)
 *
 * MicroG-RE answers provider queries itself (ConfigurationProvider) and refuses callers it
 * does not know, so trusting it here only enables the data flow it already supports.
 *
 * A method qualifies only when it loads the provider authority, calls
 * `PackageManager.getApplicationInfo(String, int)`, and the 0x81 mask is applied to a field
 * read that is followed by a zero test of the same register.
 */
export function fixPhenotypeProviderTrust(dex: Buffer): DexFixResult {
  const result: DexFixResult = { patched: false, patchedMethods: [], skippedMethods: [] };
  const header = readDexHeader(dex);
  const authorityIdx = findStringIndex(dex, header, GMS_PHENOTYPE_AUTHORITY);
  if (authorityIdx < 0) return result;
  const getApplicationInfoIds = findMethodIds(
    dex,
    header,
    'getApplicationInfo',
    'Landroid/content/pm/ApplicationInfo;',
    ['Ljava/lang/String;', 'I'],
  );
  if (getApplicationInfoIds.size === 0) return result;
  const sites: { code: DexCodeItem; pc: number; register: number }[] = [];
  for (const code of iterateMethodsLoadingString(dex, header, authorityIdx)) {
    let found: { pc: number; register: number }[];
    try {
      found = findSystemAppTests(dex, code, getApplicationInfoIds);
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
  for (const { code, pc, register } of sites) {
    // and-int/lit16 vA, vB, #0x81  (22s, 2 units)  ->  const/16 vA, #1  (21s, 2 units)
    writeCodeUnit(dex, code, pc, OP_CONST_16 | (register << 8));
    writeCodeUnit(dex, code, pc + 1, 1);
  }
  if (sites.length > 0) {
    updateDexChecksums(dex);
    result.patched = true;
  }
  return result;
}

/** `and-int/lit16 vA, vB, 0x81` sites that test ApplicationInfo flags, see fixPhenotypeProviderTrust. */
function findSystemAppTests(
  dex: Buffer,
  code: DexCodeItem,
  getApplicationInfoIds: Set<number>,
): { pc: number; register: number }[] {
  const insns = decodeInstructions(dex, code);
  const sites: { pc: number; register: number }[] = [];
  for (let i = 1; i + 1 < insns.length; i++) {
    const insn = insns[i]!;
    if (insn.opcode !== OP_AND_INT_LIT16) continue;
    if (readCodeUnit(dex, code, insn.pc, 1) !== SYSTEM_APP_FLAGS) continue;
    // 22s: unit 0 is B|A|op, with A the destination and B the source register.
    const first = readCodeUnit(dex, code, insn.pc);
    const dest = (first >> 8) & 0xf;
    const source = (first >> 12) & 0xf;
    // The masked value is a field read (ApplicationInfo.flags) of the same register...
    const read = insns[i - 1]!;
    if (read.opcode !== OP_IGET || ((readCodeUnit(dex, code, read.pc) >> 8) & 0xf) !== source) {
      continue;
    }
    // ...that came from getApplicationInfo(String, int) a few instructions earlier...
    let fromApplicationInfo = false;
    for (let j = i - 2; j >= Math.max(0, i - 6); j--) {
      const call = insns[j]!;
      if (
        call.opcode === OP_INVOKE_VIRTUAL &&
        getApplicationInfoIds.has(readCodeUnit(dex, code, call.pc, 1))
      ) {
        fromApplicationInfo = true;
        break;
      }
    }
    if (!fromApplicationInfo) continue;
    // ...and the result is only compared with zero.
    const test = insns[i + 1]!;
    if (test.opcode !== OP_IF_EQZ || readCodeUnit(dex, code, test.pc) >> 8 !== dest) continue;
    sites.push({ pc: insn.pc, register: dest });
  }
  return sites;
}

/** Yields methods whose code loads the string at `stringIdx` (const-string or /jumbo). */
function* iterateMethodsLoadingString(
  dex: Buffer,
  header: DexHeader,
  stringIdx: number,
): Generator<DexCodeItem> {
  const lo = stringIdx & 0xffff;
  const hi = stringIdx >>> 16;
  for (const code of iterateCodeItems(dex, header)) {
    for (let pc = 0; pc + 1 < code.insnsSize; pc++) {
      const op = readCodeUnit(dex, code, pc) & 0xff;
      const next = readCodeUnit(dex, code, pc + 1);
      if (op === OP_CONST_STRING && hi === 0 && next === lo) {
        yield code;
        break;
      }
      if (
        op === OP_CONST_STRING_JUMBO &&
        next === lo &&
        pc + 2 < code.insnsSize &&
        readCodeUnit(dex, code, pc + 2) === hi
      ) {
        yield code;
        break;
      }
    }
  }
}
/** Code-unit offsets of `if-eqz` instructions that guard the owner test, see fixMddOwnerPackage. */
function findOwnerCheckSites(
  dex: Buffer,
  code: DexCodeItem,
  logIdx: number,
  getPackageNameIds: Set<number>,
  equalsIds: Set<number>,
): number[] {
  const insns = decodeInstructions(dex, code);
  const byPc = new Map(insns.map((insn, i) => [insn.pc, i]));
  const signed16 = (unit: number): number => (unit << 16) >> 16;
  const loadsLog = (i: number): boolean => {
    const insn = insns[i]!;
    if (insn.opcode === OP_CONST_STRING) return readCodeUnit(dex, code, insn.pc, 1) === logIdx;
    if (insn.opcode !== OP_CONST_STRING_JUMBO) return false;
    const idx =
      (readCodeUnit(dex, code, insn.pc, 1) | (readCodeUnit(dex, code, insn.pc, 2) << 16)) >>> 0;
    return idx === logIdx;
  };
  const sites: number[] = [];
  for (let k = 0; k < insns.length; k++) {
    if (!loadsLog(k)) continue;
    // The test sits just before the log call: ... equals(); move-result; if-nez :join; <log>.
    let n = -1;
    for (let i = k - 1; i >= Math.max(0, k - OWNER_TEST_WINDOW); i--) {
      if (insns[i]!.opcode === OP_IF_NEZ) {
        n = i;
        break;
      }
    }
    if (n < 2) continue;
    const equalsCall = insns[n - 2]!;
    const moveResult = insns[n - 1]!;
    if (moveResult.opcode !== OP_MOVE_RESULT) continue;
    if (equalsCall.opcode !== OP_INVOKE_VIRTUAL) continue;
    if (!equalsIds.has(readCodeUnit(dex, code, equalsCall.pc, 1))) continue;
    // 35c: registers C and D (receiver and argument) are the low two nibbles of unit 2.
    const equalsRegs = readCodeUnit(dex, code, equalsCall.pc, 2);
    const equalsOperands = [equalsRegs & 0xf, (equalsRegs >> 4) & 0xf];
    // getPackageName() and its result sit a few instructions before equals().
    let g = -1;
    for (let i = n - 3; i >= Math.max(0, n - 7); i--) {
      const insn = insns[i]!;
      if (
        insn.opcode === OP_INVOKE_VIRTUAL &&
        getPackageNameIds.has(readCodeUnit(dex, code, insn.pc, 1))
      ) {
        g = i;
        break;
      }
    }
    if (g < 1) continue;
    const pkgMove = insns[g + 1];
    if (!pkgMove || pkgMove.opcode !== OP_MOVE_RESULT_OBJECT) continue;
    if (!equalsOperands.includes(readCodeUnit(dex, code, pkgMove.pc) >> 8)) continue;
    // The "has an owner" test: and-int ...; if-eqz :else, within a few instructions before.
    let e = -1;
    for (let i = g - 1; i >= Math.max(1, g - 4); i--) {
      if (insns[i]!.opcode === OP_IF_EQZ) {
        e = i;
        break;
      }
    }
    if (e < 1) continue;
    const ifEqz = insns[e]!;
    if (!BIT_TEST_OPCODES.has(insns[e - 1]!.opcode)) continue;
    // Both branches must be forward, with the else arm ahead of the join point.
    const elsePc = ifEqz.pc + signed16(readCodeUnit(dex, code, ifEqz.pc, 1));
    const joinPc = insns[n]!.pc + signed16(readCodeUnit(dex, code, insns[n]!.pc, 1));
    if (elsePc <= insns[k]!.pc || joinPc < elsePc || !byPc.has(elsePc) || !byPc.has(joinPc)) {
      continue;
    }
    sites.push(ifEqz.pc);
  }
  return sites;
}
function describeMethod(dex: Buffer, header: DexHeader, methodIdx: number): string {
  try {
    return formatMethodRef(readMethodRef(dex, header, methodIdx));
  } catch {
    return `method@${methodIdx}`;
  }
}
