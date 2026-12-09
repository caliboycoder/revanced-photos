/**
 * Reads and edits the resource table (resources.arsc) of an APK, in the two ways the pipeline
 * needs: finding the id of a resource by its type and name, and changing the text a string resource
 * resolves to. Anything else in the table stays byte for byte as it was.
 *
 * Layout, from AOSP's ResourceTypes.h: the file is a RES_TABLE chunk that holds one global string
 * pool (the values of all string resources) and one RES_TABLE_PACKAGE chunk per package. A package
 * holds a pool of type names, a pool of resource names ("keys"), and for every type a TYPE_SPEC chunk
 * and one TYPE chunk per configuration (default, de, night, ...). A TYPE chunk lists its entries by
 * offset; an entry names its key and carries a typed value.
 */

const RES_STRING_POOL_TYPE = 0x0001;
const RES_TABLE_TYPE = 0x0002;
const RES_TABLE_PACKAGE_TYPE = 0x0200;
const RES_TABLE_TYPE_TYPE = 0x0201;

const POOL_SORTED_FLAG = 0x1;
const POOL_UTF8_FLAG = 0x100;

const TYPE_FLAG_SPARSE = 0x01;
const TYPE_FLAG_OFFSET16 = 0x02;
const ENTRY_FLAG_COMPLEX = 0x0001;
const ENTRY_FLAG_COMPACT = 0x0008;
const NO_ENTRY32 = 0xffffffff;
const NO_ENTRY16 = 0xffff;

const TYPE_STRING = 0x03;

export class ArscError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'ArscError';
  }
}

interface Chunk {
  type: number;
  headerSize: number;
  size: number;
  offset: number;
}

function chunkAt(buf: Buffer, offset: number, limit: number): Chunk {
  if (offset + 8 > limit)
    throw new ArscError(`Chunk header at 0x${offset.toString(16)} is cut off`);
  const chunk = {
    type: buf.readUInt16LE(offset),
    headerSize: buf.readUInt16LE(offset + 2),
    size: buf.readUInt32LE(offset + 4),
    offset,
  };
  if (chunk.size < chunk.headerSize || chunk.headerSize < 8 || offset + chunk.size > limit) {
    throw new ArscError(
      `Chunk 0x${chunk.type.toString(16)} at 0x${offset.toString(16)} has an invalid size ${chunk.size}`,
    );
  }
  return chunk;
}

/** Reads every string of a pool. Only meant for the small pools (type names, resource names). */
function readPoolStrings(buf: Buffer, pool: Chunk): string[] {
  if (pool.type !== RES_STRING_POOL_TYPE) throw new ArscError('Expected a string pool');
  const count = buf.readUInt32LE(pool.offset + 8);
  const flags = buf.readUInt32LE(pool.offset + 16);
  const stringsStart = pool.offset + buf.readUInt32LE(pool.offset + 20);
  const end = pool.offset + pool.size;
  const utf8 = (flags & POOL_UTF8_FLAG) !== 0;
  const strings: string[] = new Array<string>(count);
  for (let i = 0; i < count; i++) {
    let p = stringsStart + buf.readUInt32LE(pool.offset + pool.headerSize + i * 4);
    if (p >= end) throw new ArscError(`String ${i} is outside its pool`);
    if (utf8) {
      let charLength = buf.readUInt8(p++);
      if (charLength & 0x80) charLength = ((charLength & 0x7f) << 8) | buf.readUInt8(p++);
      let byteLength = buf.readUInt8(p++);
      if (byteLength & 0x80) byteLength = ((byteLength & 0x7f) << 8) | buf.readUInt8(p++);
      strings[i] = buf.toString('utf8', p, p + byteLength);
    } else {
      let length = buf.readUInt16LE(p);
      p += 2;
      if (length & 0x8000) {
        length = ((length & 0x7fff) << 16) | buf.readUInt16LE(p);
        p += 2;
      }
      strings[i] = buf.toString('utf16le', p, p + length * 2);
    }
  }
  return strings;
}

/** Reads one string of a pool of any size. */
function readPoolString(buf: Buffer, pool: Chunk, index: number): string {
  const count = buf.readUInt32LE(pool.offset + 8);
  if (index >= count) throw new ArscError(`String ${index} is not in the pool of ${count} strings`);
  const flags = buf.readUInt32LE(pool.offset + 16);
  let p =
    pool.offset +
    buf.readUInt32LE(pool.offset + 20) +
    buf.readUInt32LE(pool.offset + pool.headerSize + index * 4);
  if (flags & POOL_UTF8_FLAG) {
    let charLength = buf.readUInt8(p++);
    if (charLength & 0x80) charLength = ((charLength & 0x7f) << 8) | buf.readUInt8(p++);
    let byteLength = buf.readUInt8(p++);
    if (byteLength & 0x80) byteLength = ((byteLength & 0x7f) << 8) | buf.readUInt8(p++);
    return buf.toString('utf8', p, p + byteLength);
  }
  let length = buf.readUInt16LE(p);
  p += 2;
  if (length & 0x8000) {
    length = ((length & 0x7fff) << 16) | buf.readUInt16LE(p);
    p += 2;
  }
  return buf.toString('utf16le', p, p + length * 2);
}

interface PackageInfo {
  id: number;
  typeNames: string[];
  keyNames: string[];
  /** The TYPE chunks of the package, in file order. */
  typeChunks: Chunk[];
}

interface Table {
  header: Chunk;
  globalPool: Chunk;
  packages: PackageInfo[];
}

function parseTable(buf: Buffer): Table {
  const header = chunkAt(buf, 0, buf.length);
  if (header.type !== RES_TABLE_TYPE || header.size !== buf.length) {
    throw new ArscError('Not a resource table');
  }
  let p = header.headerSize;
  const first = chunkAt(buf, p, buf.length);
  if (first.type !== RES_STRING_POOL_TYPE) {
    throw new ArscError('The resource table does not start with its string pool');
  }
  const globalPool = first;
  p += first.size;

  const packages: PackageInfo[] = [];
  while (p < buf.length) {
    const chunk = chunkAt(buf, p, buf.length);
    p += chunk.size;
    if (chunk.type !== RES_TABLE_PACKAGE_TYPE) continue;
    const end = chunk.offset + chunk.size;
    const typeStringsAt = chunk.offset + buf.readUInt32LE(chunk.offset + 268);
    const keyStringsAt = chunk.offset + buf.readUInt32LE(chunk.offset + 276);
    const typeIdOffset = chunk.headerSize >= 288 ? buf.readUInt32LE(chunk.offset + 284) : 0;
    if (typeIdOffset !== 0) throw new ArscError('Packages with a type id offset are not supported');
    const info: PackageInfo = {
      id: buf.readUInt32LE(chunk.offset + 8),
      typeNames: readPoolStrings(buf, chunkAt(buf, typeStringsAt, end)),
      keyNames: readPoolStrings(buf, chunkAt(buf, keyStringsAt, end)),
      typeChunks: [],
    };
    let q = chunk.offset + chunk.headerSize;
    while (q < end) {
      const inner = chunkAt(buf, q, end);
      if (inner.type === RES_TABLE_TYPE_TYPE) info.typeChunks.push(inner);
      q += inner.size;
    }
    packages.push(info);
  }
  if (packages.length === 0) throw new ArscError('The resource table has no package');
  return { header, globalPool, packages };
}

interface EntryRef {
  /** Index of the entry within its type, the low 16 bits of the resource id. */
  index: number;
  /** Index into the package's resource names. */
  key: number;
  /** Offset in the file of the value's 32-bit data, or -1 when the entry has no simple value. */
  dataOffset: number;
  dataType: number;
}

/** Calls `visit` for every entry of a TYPE chunk. */
function forEachEntry(buf: Buffer, chunk: Chunk, visit: (entry: EntryRef) => void): void {
  const flags = buf.readUInt8(chunk.offset + 9);
  const count = buf.readUInt32LE(chunk.offset + 12);
  const entriesStart = chunk.offset + buf.readUInt32LE(chunk.offset + 16);
  const table = chunk.offset + chunk.headerSize;
  const end = chunk.offset + chunk.size;
  for (let i = 0; i < count; i++) {
    let index = i;
    let relative: number;
    if (flags & TYPE_FLAG_SPARSE) {
      index = buf.readUInt16LE(table + i * 4);
      relative = buf.readUInt16LE(table + i * 4 + 2) * 4;
    } else if (flags & TYPE_FLAG_OFFSET16) {
      const value = buf.readUInt16LE(table + i * 2);
      if (value === NO_ENTRY16) continue;
      relative = value * 4;
    } else {
      const value = buf.readUInt32LE(table + i * 4);
      if (value === NO_ENTRY32) continue;
      relative = value;
    }
    const at = entriesStart + relative;
    if (at + 8 > end) throw new ArscError(`Entry ${index} is outside its type chunk`);
    const size = buf.readUInt16LE(at);
    const entryFlags = buf.readUInt16LE(at + 2);
    if (entryFlags & ENTRY_FLAG_COMPACT) {
      // The key index sits where the size would be, the value type in the high byte of the flags and
      // the value itself where the key would be.
      visit({ index, key: size, dataOffset: at + 4, dataType: entryFlags >> 8 });
    } else if (entryFlags & ENTRY_FLAG_COMPLEX) {
      visit({ index, key: buf.readUInt32LE(at + 4), dataOffset: -1, dataType: -1 });
    } else {
      // ResTable_entry (8 bytes), then Res_value { u16 size, u8 res0, u8 dataType, u32 data }.
      if (at + size + 8 > end) throw new ArscError(`Entry ${index} is cut off`);
      visit({
        index,
        key: buf.readUInt32LE(at + 4),
        dataOffset: at + size + 4,
        dataType: buf.readUInt8(at + size + 3),
      });
    }
  }
}

export interface ResourceName {
  type: string;
  name: string;
}

/**
 * Finds resource ids by type and name in the first package that has them. A resource that exists
 * only in the table of some other package is not looked at. Returns a map keyed "type/name"; names
 * that do not exist are left out.
 */
export function findResourceIds(
  arsc: Buffer,
  wanted: readonly ResourceName[],
): Map<string, number> {
  const table = parseTable(arsc);
  const found = new Map<string, number>();
  for (const pkg of table.packages) {
    const keyIndex = new Map<string, number>();
    pkg.keyNames.forEach((name, i) => keyIndex.set(name, i));
    for (const chunk of pkg.typeChunks) {
      const typeId = arsc.readUInt8(chunk.offset + 8);
      const typeName = pkg.typeNames[typeId - 1];
      if (typeName === undefined) continue;
      const interesting = new Map<number, string>();
      for (const w of wanted) {
        const id = `${w.type}/${w.name}`;
        const key = keyIndex.get(w.name);
        if (w.type === typeName && key !== undefined && !found.has(id)) interesting.set(key, id);
      }
      if (interesting.size === 0) continue;
      forEachEntry(arsc, chunk, (entry) => {
        const id = interesting.get(entry.key);
        if (id !== undefined && !found.has(id)) {
          found.set(id, ((pkg.id << 24) | (typeId << 16) | entry.index) >>> 0);
        }
      });
    }
  }
  return found;
}

export interface StringReplacement {
  /** The new resource table. */
  arsc: Buffer;
  /** How many values (one per configuration that defines the resource) now point at the new text. */
  entriesChanged: number;
}

/**
 * The value of the string resource `name` in every configuration that defines it, in file order
 * (the default configuration comes first in a table built by aapt2).
 */
export function readStringValues(arsc: Buffer, name: string): string[] {
  const table = parseTable(arsc);
  const values: string[] = [];
  for (const pkg of table.packages) {
    const key = pkg.keyNames.indexOf(name);
    if (key < 0) continue;
    for (const chunk of pkg.typeChunks) {
      if (pkg.typeNames[arsc.readUInt8(chunk.offset + 8) - 1] !== 'string') continue;
      forEachEntry(arsc, chunk, (entry) => {
        if (entry.key !== key || entry.dataOffset < 0 || entry.dataType !== TYPE_STRING) return;
        values.push(readPoolString(arsc, table.globalPool, arsc.readUInt32LE(entry.dataOffset)));
      });
    }
  }
  return values;
}

/**
 * Makes the string resource `name` resolve to `text` in every configuration that defines it. The text
 * is appended to the global string pool and the resource's values are pointed at it; no other
 * string moves or changes, so every other resource keeps its value. The resource has to exist as a
 * plain string.
 */
export function replaceStringResource(arsc: Buffer, name: string, text: string): StringReplacement {
  const table = parseTable(arsc);
  const targets: number[] = [];
  for (const pkg of table.packages) {
    const key = pkg.keyNames.indexOf(name);
    if (key < 0) continue;
    for (const chunk of pkg.typeChunks) {
      if (pkg.typeNames[arsc.readUInt8(chunk.offset + 8) - 1] !== 'string') continue;
      forEachEntry(arsc, chunk, (entry) => {
        if (entry.key !== key) return;
        if (entry.dataOffset < 0 || entry.dataType !== TYPE_STRING) {
          throw new ArscError(`${name} is not a plain string in every configuration`);
        }
        targets.push(entry.dataOffset);
      });
    }
  }
  if (targets.length === 0) throw new ArscError(`String resource ${name} not found`);

  const pool = appendToPool(arsc, table.globalPool, text);
  // The pool grew by `delta` bytes in front of every package, so the offsets found above move too.
  for (const at of targets) pool.arsc.writeUInt32LE(pool.index, at + pool.delta);
  const values = readStringValues(pool.arsc, name);
  if (values.length !== targets.length || values.some((v) => v !== text)) {
    throw new ArscError(`${name} does not read back as "${text}" after the edit`);
  }
  return { arsc: pool.arsc, entriesChanged: targets.length };
}

function encodeUtf8(text: string): Buffer {
  const bytes = Buffer.from(text, 'utf8');
  const chars = [...text].length;
  if (chars >= 0x8000 || bytes.length >= 0x8000) throw new ArscError('String is too long');
  const head: number[] = [];
  head.push(...(chars >= 0x80 ? [0x80 | (chars >> 8), chars & 0xff] : [chars]));
  head.push(
    ...(bytes.length >= 0x80 ? [0x80 | (bytes.length >> 8), bytes.length & 0xff] : [bytes.length]),
  );
  return Buffer.concat([Buffer.from(head), bytes, Buffer.from([0])]);
}

function encodeUtf16(text: string): Buffer {
  const length = text.length;
  if (length >= 0x8000) throw new ArscError('String is too long');
  const head = Buffer.alloc(2);
  head.writeUInt16LE(length, 0);
  return Buffer.concat([head, Buffer.from(text, 'utf16le'), Buffer.alloc(2)]);
}

interface AppendResult {
  arsc: Buffer;
  /** Index of the new string in the pool. */
  index: number;
  /** How many bytes the pool grew. */
  delta: number;
}

/** Appends a string to the global pool without touching any string already in it. */
function appendToPool(arsc: Buffer, poolChunk: Chunk, text: string): AppendResult {
  const at = poolChunk.offset;
  const headerSize = poolChunk.headerSize;
  const stringCount = arsc.readUInt32LE(at + 8);
  const styleCount = arsc.readUInt32LE(at + 12);
  const flags = arsc.readUInt32LE(at + 16);
  const stringsStart = arsc.readUInt32LE(at + 20);
  const stylesStart = arsc.readUInt32LE(at + 24);

  let encoded = flags & POOL_UTF8_FLAG ? encodeUtf8(text) : encodeUtf16(text);
  const padded = (encoded.length + 3) & ~3;
  encoded = Buffer.concat([encoded, Buffer.alloc(padded - encoded.length)]);

  // The string data ends where the style data begins, or where the chunk ends when there are no styles.
  const stringsEnd = styleCount > 0 ? stylesStart : poolChunk.size;
  const newOffset = stringsEnd - stringsStart;
  const offsetsEnd = headerSize + stringCount * 4;
  const delta = 4 + padded;

  const header = Buffer.from(arsc.subarray(at, at + headerSize));
  header.writeUInt32LE(poolChunk.size + delta, 4);
  header.writeUInt32LE(stringCount + 1, 8);
  // Appended at the end, so the pool is no longer sorted.
  header.writeUInt32LE(flags & ~POOL_SORTED_FLAG, 16);
  header.writeUInt32LE(stringsStart + 4, 20);
  if (styleCount > 0) header.writeUInt32LE(stylesStart + delta, 24);

  const newOffsetBytes = Buffer.alloc(4);
  newOffsetBytes.writeUInt32LE(newOffset, 0);

  const pool = Buffer.concat([
    header,
    arsc.subarray(at + headerSize, at + offsetsEnd),
    newOffsetBytes,
    arsc.subarray(at + offsetsEnd, at + stringsEnd),
    encoded,
    arsc.subarray(at + stringsEnd, at + poolChunk.size),
  ]);
  const out = Buffer.concat([arsc.subarray(0, at), pool, arsc.subarray(at + poolChunk.size)]);
  out.writeUInt32LE(out.length, 4);
  return { arsc: out, index: stringCount, delta };
}
