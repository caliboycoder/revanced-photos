import { isValidDex, readUleb128 } from './dexPatch.js';

/**
 * Minimal read-only DEX (Dalvik Executable) reader used by the post-patch fixes.
 *
 * It covers the parts of the format the fixes need: the string, type, proto and method
 * tables, class data, code items, and instruction boundaries. Layout reference:
 * https://source.android.com/docs/core/runtime/dex-format
 */

export class DexFormatError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'DexFormatError';
  }
}

export interface DexHeader {
  version: string;
  stringIdsSize: number;
  stringIdsOff: number;
  typeIdsSize: number;
  typeIdsOff: number;
  protoIdsSize: number;
  protoIdsOff: number;
  methodIdsSize: number;
  methodIdsOff: number;
  classDefsSize: number;
  classDefsOff: number;
}

export interface DexMethodRef {
  classDescriptor: string;
  name: string;
  returnType: string;
  parameterTypes: string[];
}

export interface DexCodeItem {
  /** Index into method_ids. */
  methodIdx: number;
  /** Absolute offset of the code_item. */
  codeOff: number;
  /** Absolute offset of insns[0]. */
  insnsOff: number;
  /** Number of 16-bit code units in insns. */
  insnsSize: number;
}

export interface DexInstruction {
  /** Position in 16-bit code units from the start of insns. */
  pc: number;
  /** Low byte of the first code unit. Payload pseudo-instructions report 0x00. */
  opcode: number;
  /** Width in 16-bit code units, including payload data. */
  width: number;
}

/**
 * Width in code units of each opcode, from the instruction formats table.
 * 0 marks opcodes that are unused in DEX 035-040.
 */
const OPCODE_WIDTHS: Uint8Array = (() => {
  const w = new Uint8Array(256);
  const set = (from: number, to: number, width: number) => {
    for (let op = from; op <= to; op++) w[op] = width;
  };
  set(0x00, 0x00, 1); // nop (payloads handled separately)
  set(0x01, 0x01, 1); // move
  set(0x02, 0x02, 2); // move/from16
  set(0x03, 0x03, 3); // move/16
  set(0x04, 0x04, 1); // move-wide
  set(0x05, 0x05, 2); // move-wide/from16
  set(0x06, 0x06, 3); // move-wide/16
  set(0x07, 0x07, 1); // move-object
  set(0x08, 0x08, 2); // move-object/from16
  set(0x09, 0x09, 3); // move-object/16
  set(0x0a, 0x11, 1); // move-result*, move-exception, return*
  set(0x12, 0x12, 1); // const/4
  set(0x13, 0x13, 2); // const/16
  set(0x14, 0x14, 3); // const
  set(0x15, 0x15, 2); // const/high16
  set(0x16, 0x16, 2); // const-wide/16
  set(0x17, 0x17, 3); // const-wide/32
  set(0x18, 0x18, 5); // const-wide
  set(0x19, 0x19, 2); // const-wide/high16
  set(0x1a, 0x1a, 2); // const-string
  set(0x1b, 0x1b, 3); // const-string/jumbo
  set(0x1c, 0x1c, 2); // const-class
  set(0x1d, 0x1e, 1); // monitor-enter, monitor-exit
  set(0x1f, 0x1f, 2); // check-cast
  set(0x20, 0x20, 2); // instance-of
  set(0x21, 0x21, 1); // array-length
  set(0x22, 0x22, 2); // new-instance
  set(0x23, 0x23, 2); // new-array
  set(0x24, 0x24, 3); // filled-new-array
  set(0x25, 0x25, 3); // filled-new-array/range
  set(0x26, 0x26, 3); // fill-array-data
  set(0x27, 0x27, 1); // throw
  set(0x28, 0x28, 1); // goto
  set(0x29, 0x29, 2); // goto/16
  set(0x2a, 0x2a, 3); // goto/32
  set(0x2b, 0x2c, 3); // packed-switch, sparse-switch
  set(0x2d, 0x31, 2); // cmp*
  set(0x32, 0x37, 2); // if-test
  set(0x38, 0x3d, 2); // if-testz
  set(0x44, 0x51, 2); // array ops
  set(0x52, 0x5f, 2); // instance field ops
  set(0x60, 0x6d, 2); // static field ops
  set(0x6e, 0x72, 3); // invoke-kind
  set(0x74, 0x78, 3); // invoke-kind/range
  set(0x7b, 0x8f, 1); // unary ops
  set(0x90, 0xaf, 2); // binary ops
  set(0xb0, 0xcf, 1); // binary ops /2addr
  set(0xd0, 0xd7, 2); // binary ops /lit16
  set(0xd8, 0xe2, 2); // binary ops /lit8
  set(0xfa, 0xfa, 4); // invoke-polymorphic
  set(0xfb, 0xfb, 4); // invoke-polymorphic/range
  set(0xfc, 0xfc, 3); // invoke-custom
  set(0xfd, 0xfd, 3); // invoke-custom/range
  set(0xfe, 0xff, 2); // const-method-handle, const-method-type
  return w;
})();

function ensureRange(buf: Buffer, offset: number, length: number, what: string): void {
  if (!Number.isInteger(offset) || offset < 0 || length < 0 || offset + length > buf.length) {
    throw new DexFormatError(`${what} out of bounds (offset ${offset}, length ${length})`);
  }
}

export function readDexHeader(buf: Buffer): DexHeader {
  if (!isValidDex(buf)) {
    throw new DexFormatError('Missing dex\\nNNN\\0 magic');
  }
  const version = buf.toString('ascii', 4, 7);
  const versionNumber = Number.parseInt(version, 10);
  if (versionNumber >= 41) {
    // DEX 041 introduced the multi-dex container layout, which this reader does not handle.
    throw new DexFormatError(`DEX version ${version} (container format) is not supported`);
  }
  const endianTag = buf.readUInt32LE(40);
  if (endianTag !== 0x12345678) {
    throw new DexFormatError(`Unsupported endian tag 0x${endianTag.toString(16)}`);
  }
  const fileSize = buf.readUInt32LE(32);
  if (fileSize !== buf.length) {
    throw new DexFormatError(
      `Header file_size ${fileSize} does not match buffer size ${buf.length}`,
    );
  }
  const header: DexHeader = {
    version,
    stringIdsSize: buf.readUInt32LE(56),
    stringIdsOff: buf.readUInt32LE(60),
    typeIdsSize: buf.readUInt32LE(64),
    typeIdsOff: buf.readUInt32LE(68),
    protoIdsSize: buf.readUInt32LE(72),
    protoIdsOff: buf.readUInt32LE(76),
    methodIdsSize: buf.readUInt32LE(88),
    methodIdsOff: buf.readUInt32LE(92),
    classDefsSize: buf.readUInt32LE(96),
    classDefsOff: buf.readUInt32LE(100),
  };
  ensureRange(buf, header.stringIdsOff, header.stringIdsSize * 4, 'string_ids');
  ensureRange(buf, header.typeIdsOff, header.typeIdsSize * 4, 'type_ids');
  ensureRange(buf, header.protoIdsOff, header.protoIdsSize * 12, 'proto_ids');
  ensureRange(buf, header.methodIdsOff, header.methodIdsSize * 8, 'method_ids');
  ensureRange(buf, header.classDefsOff, header.classDefsSize * 32, 'class_defs');
  return header;
}

/**
 * Returns the MUTF-8 bytes of a string (without the trailing NUL).
 */
export function readStringBytes(buf: Buffer, header: DexHeader, stringIdx: number): Buffer {
  if (stringIdx < 0 || stringIdx >= header.stringIdsSize) {
    throw new DexFormatError(`string index ${stringIdx} out of range`);
  }
  const dataOff = buf.readUInt32LE(header.stringIdsOff + stringIdx * 4);
  ensureRange(buf, dataOff, 1, 'string_data_item');
  const { bytesRead } = readUleb128(buf, dataOff);
  const start = dataOff + bytesRead;
  const end = buf.indexOf(0, start);
  if (end < 0) {
    throw new DexFormatError(`Unterminated string_data_item at ${dataOff}`);
  }
  return buf.subarray(start, end);
}

/**
 * Decodes a string as UTF-8. MUTF-8 differs from UTF-8 only for U+0000 and supplementary
 * characters, neither of which the fixes compare against.
 */
export function readString(buf: Buffer, header: DexHeader, stringIdx: number): string {
  return readStringBytes(buf, header, stringIdx).toString('utf8');
}

/**
 * Finds the index of an exact string in the string pool, or -1.
 */
export function findStringIndex(buf: Buffer, header: DexHeader, value: string): number {
  const wanted = Buffer.from(value, 'utf8');
  for (let i = 0; i < header.stringIdsSize; i++) {
    const dataOff = buf.readUInt32LE(header.stringIdsOff + i * 4);
    const { value: utf16Size, bytesRead } = readUleb128(buf, dataOff);
    if (utf16Size !== value.length) continue;
    const start = dataOff + bytesRead;
    if (
      start + wanted.length < buf.length &&
      buf[start + wanted.length] === 0 &&
      buf.compare(wanted, 0, wanted.length, start, start + wanted.length) === 0
    ) {
      return i;
    }
  }
  return -1;
}

export function readTypeDescriptor(buf: Buffer, header: DexHeader, typeIdx: number): string {
  if (typeIdx < 0 || typeIdx >= header.typeIdsSize) {
    throw new DexFormatError(`type index ${typeIdx} out of range`);
  }
  const descriptorIdx = buf.readUInt32LE(header.typeIdsOff + typeIdx * 4);
  return readString(buf, header, descriptorIdx);
}

export function readMethodRef(buf: Buffer, header: DexHeader, methodIdx: number): DexMethodRef {
  if (methodIdx < 0 || methodIdx >= header.methodIdsSize) {
    throw new DexFormatError(`method index ${methodIdx} out of range`);
  }
  const off = header.methodIdsOff + methodIdx * 8;
  const classIdx = buf.readUInt16LE(off);
  const protoIdx = buf.readUInt16LE(off + 2);
  const nameIdx = buf.readUInt32LE(off + 4);
  if (protoIdx >= header.protoIdsSize) {
    throw new DexFormatError(`proto index ${protoIdx} out of range`);
  }
  const protoOff = header.protoIdsOff + protoIdx * 12;
  const returnTypeIdx = buf.readUInt32LE(protoOff + 4);
  const parametersOff = buf.readUInt32LE(protoOff + 8);
  const parameterTypes: string[] = [];
  if (parametersOff !== 0) {
    ensureRange(buf, parametersOff, 4, 'type_list');
    const count = buf.readUInt32LE(parametersOff);
    ensureRange(buf, parametersOff + 4, count * 2, 'type_list entries');
    for (let i = 0; i < count; i++) {
      parameterTypes.push(
        readTypeDescriptor(buf, header, buf.readUInt16LE(parametersOff + 4 + i * 2)),
      );
    }
  }
  return {
    classDescriptor: readTypeDescriptor(buf, header, classIdx),
    name: readString(buf, header, nameIdx),
    returnType: readTypeDescriptor(buf, header, returnTypeIdx),
    parameterTypes,
  };
}

export function formatMethodRef(ref: DexMethodRef): string {
  return `${ref.classDescriptor}->${ref.name}(${ref.parameterTypes.join('')})${ref.returnType}`;
}

/**
 * Indices of method_ids named `name` whose prototype matches exactly.
 */
export function findMethodIds(
  buf: Buffer,
  header: DexHeader,
  name: string,
  returnType: string,
  parameterTypes: readonly string[],
): Set<number> {
  const result = new Set<number>();
  const nameIdx = findStringIndex(buf, header, name);
  if (nameIdx < 0) return result;
  for (let m = 0; m < header.methodIdsSize; m++) {
    if (buf.readUInt32LE(header.methodIdsOff + m * 8 + 4) !== nameIdx) continue;
    const ref = readMethodRef(buf, header, m);
    if (
      ref.returnType === returnType &&
      ref.parameterTypes.length === parameterTypes.length &&
      ref.parameterTypes.every((t, i) => t === parameterTypes[i])
    ) {
      result.add(m);
    }
  }
  return result;
}

/**
 * Yields every method that has a code_item, across all class definitions.
 */
export function* iterateCodeItems(buf: Buffer, header: DexHeader): Generator<DexCodeItem> {
  for (let c = 0; c < header.classDefsSize; c++) {
    const classDefOff = header.classDefsOff + c * 32;
    const classDataOff = buf.readUInt32LE(classDefOff + 24);
    if (classDataOff === 0) continue;
    ensureRange(buf, classDataOff, 4, 'class_data_item');

    let cursor = classDataOff;
    const next = (): number => {
      const { value, bytesRead } = readUleb128(buf, cursor);
      cursor += bytesRead;
      return value;
    };
    const staticFields = next();
    const instanceFields = next();
    const directMethods = next();
    const virtualMethods = next();
    for (let f = 0; f < staticFields + instanceFields; f++) {
      next(); // field_idx_diff
      next(); // access_flags
    }
    for (const count of [directMethods, virtualMethods]) {
      // method_idx_diff restarts from the absolute index at the start of each list.
      let methodIdx = 0;
      for (let m = 0; m < count; m++) {
        methodIdx += next();
        next(); // access_flags
        const codeOff = next();
        if (codeOff === 0) continue;
        ensureRange(buf, codeOff, 16, 'code_item');
        const insnsSize = buf.readUInt32LE(codeOff + 12);
        ensureRange(buf, codeOff + 16, insnsSize * 2, 'code_item insns');
        yield { methodIdx, codeOff, insnsOff: codeOff + 16, insnsSize };
      }
    }
  }
}

/**
 * Decodes instruction boundaries of a method. Throws DexFormatError when the stream does not
 * decode cleanly to exactly insns_size code units, so callers never patch a misread method.
 */
export function decodeInstructions(buf: Buffer, code: DexCodeItem): DexInstruction[] {
  const unit = (pc: number): number => buf.readUInt16LE(code.insnsOff + pc * 2);
  const out: DexInstruction[] = [];
  let pc = 0;
  while (pc < code.insnsSize) {
    const first = unit(pc);
    const opcode = first & 0xff;
    let width: number;
    if (opcode === 0x00 && first !== 0x0000) {
      const ident = first >> 8;
      if (pc + 1 >= code.insnsSize) {
        throw new DexFormatError(`Truncated payload at pc ${pc}`);
      }
      const size = unit(pc + 1);
      if (ident === 0x01) {
        width = 4 + size * 2; // packed-switch-payload
      } else if (ident === 0x02) {
        width = 2 + size * 4; // sparse-switch-payload
      } else if (ident === 0x03) {
        if (pc + 3 >= code.insnsSize) {
          throw new DexFormatError(`Truncated fill-array-data-payload at pc ${pc}`);
        }
        const elementWidth = size;
        const elementCount = unit(pc + 2) + unit(pc + 3) * 0x10000;
        width = 4 + Math.ceil((elementWidth * elementCount) / 2); // fill-array-data-payload
      } else {
        throw new DexFormatError(`Unknown pseudo-instruction 0x${first.toString(16)} at pc ${pc}`);
      }
    } else {
      width = OPCODE_WIDTHS[opcode] ?? 0;
      if (width === 0) {
        throw new DexFormatError(`Unused opcode 0x${opcode.toString(16)} at pc ${pc}`);
      }
    }
    if (pc + width > code.insnsSize) {
      throw new DexFormatError(`Instruction at pc ${pc} overruns insns_size ${code.insnsSize}`);
    }
    out.push({ pc, opcode, width });
    pc += width;
  }
  return out;
}

/** Reads code unit `index` (0-based) of the instruction at `pc`. */
export function readCodeUnit(buf: Buffer, code: DexCodeItem, pc: number, index = 0): number {
  return buf.readUInt16LE(code.insnsOff + (pc + index) * 2);
}

export function writeCodeUnit(buf: Buffer, code: DexCodeItem, pc: number, value: number): void {
  buf.writeUInt16LE(value & 0xffff, code.insnsOff + pc * 2);
}
