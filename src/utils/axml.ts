const TYPE_HEADER = 0x0003;
const TYPE_STRING_POOL = 0x0001;
const TYPE_RESOURCE_MAP = 0x0180;
const TYPE_XML_ELEMENT_START = 0x0102;

const FLAG_UTF8 = 0x100;

const RES_ID_EXTRACT_NATIVE_LIBS = 0x010104ea;
const ANDROID_NS_URI = 'http://schemas.android.com/apk/res/android';
const ATTR_NAME = 'extractNativeLibs';

const DATA_TYPE_BOOLEAN = 0x12;

const STRING_POOL_HEADER_SIZE = 28;
const RESOURCE_MAP_HEADER_SIZE = 8;
const ATTRIBUTE_ENTRY_SIZE = 20;

export class AxmlEditError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'AxmlEditError';
  }
}

interface StringPool {
  strings: string[];
  isUtf8: boolean;
  flags: number;
  chunkOffset: number;
  chunkSize: number;
  headerSize: number;
  stringsStart: number;
  stylesStart: number;
}

interface ResourceMap {
  ids: number[];
  chunkOffset: number;
  chunkSize: number;
  headerSize: number;
}

function readStringPool(buf: Buffer, offset: number): StringPool {
  const type = buf.readUInt16LE(offset);
  if (type !== TYPE_STRING_POOL) {
    throw new AxmlEditError(
      `Expected string pool at 0x${offset.toString(16)}, got type 0x${type.toString(16)}`,
    );
  }
  const headerSize = buf.readUInt16LE(offset + 2);
  const chunkSize = buf.readUInt32LE(offset + 4);
  const stringCount = buf.readUInt32LE(offset + 8);
  const flags = buf.readUInt32LE(offset + 16);
  const stringsStart = buf.readUInt32LE(offset + 20);
  const stylesStart = buf.readUInt32LE(offset + 24);
  const isUtf8 = (flags & FLAG_UTF8) !== 0;

  const strings: string[] = [];
  for (let i = 0; i < stringCount; i++) {
    const strRef = buf.readUInt32LE(offset + headerSize + i * 4);
    let p = offset + stringsStart + strRef;
    if (isUtf8) {
      let charLen = buf.readUInt8(p);
      p += 1;
      if (charLen & 0x80) {
        charLen = ((charLen & 0x7f) << 8) | buf.readUInt8(p);
        p += 1;
      }
      let byteLen = buf.readUInt8(p);
      p += 1;
      if (byteLen & 0x80) {
        byteLen = ((byteLen & 0x7f) << 8) | buf.readUInt8(p);
        p += 1;
      }
      strings.push(buf.subarray(p, p + byteLen).toString('utf8'));
    } else {
      let len = buf.readUInt16LE(p);
      p += 2;
      if (len & 0x8000) {
        len = ((len & 0x7fff) << 16) | buf.readUInt16LE(p);
        p += 2;
      }
      strings.push(buf.subarray(p, p + len * 2).toString('utf16le'));
    }
  }

  return {
    strings,
    isUtf8,
    flags,
    chunkOffset: offset,
    chunkSize,
    headerSize,
    stringsStart,
    stylesStart,
  };
}

function readResourceMap(buf: Buffer, offset: number): ResourceMap {
  const type = buf.readUInt16LE(offset);
  if (type !== TYPE_RESOURCE_MAP) {
    throw new AxmlEditError(
      `Expected resource map at 0x${offset.toString(16)}, got type 0x${type.toString(16)}`,
    );
  }
  const headerSize = buf.readUInt16LE(offset + 2);
  const chunkSize = buf.readUInt32LE(offset + 4);
  const idCount = (chunkSize - headerSize) / 4;
  const ids: number[] = [];
  for (let i = 0; i < idCount; i++) {
    ids.push(buf.readUInt32LE(offset + headerSize + i * 4));
  }
  return { ids, chunkOffset: offset, chunkSize, headerSize };
}

function encodeUtf16String(s: string): Buffer {
  const charLen = s.length;
  const chars = Buffer.from(s, 'utf16le');
  if (charLen >= 0x8000) {
    throw new AxmlEditError(`UTF-16 string too long: ${charLen}`);
  }
  const out = Buffer.alloc(2 + chars.length + 2);
  out.writeUInt16LE(charLen, 0);
  chars.copy(out, 2);
  out.writeUInt16LE(0, 2 + chars.length);
  return out;
}

function encodeUtf8String(s: string): Buffer {
  const chars = [...s];
  const charLen = chars.length;
  const bytes = Buffer.from(s, 'utf8');
  if (charLen >= 0x8000 || bytes.length >= 0x8000) {
    throw new AxmlEditError(`UTF-8 string too long: chars=${charLen} bytes=${bytes.length}`);
  }
  const headerLen = (charLen >= 0x80 ? 2 : 1) + (bytes.length >= 0x80 ? 2 : 1);
  const out = Buffer.alloc(headerLen + bytes.length + 1);
  let p = 0;
  if (charLen >= 0x80) {
    out.writeUInt8(((charLen >> 8) & 0x7f) | 0x80, p++);
    out.writeUInt8(charLen & 0xff, p++);
  } else {
    out.writeUInt8(charLen, p++);
  }
  if (bytes.length >= 0x80) {
    out.writeUInt8(((bytes.length >> 8) & 0x7f) | 0x80, p++);
    out.writeUInt8(bytes.length & 0xff, p++);
  } else {
    out.writeUInt8(bytes.length, p++);
  }
  bytes.copy(out, p);
  out.writeUInt8(0, p + bytes.length);
  return out;
}

function rebuildStringPool(strings: string[], isUtf8: boolean, flags: number): Buffer {
  const offsets: number[] = [];
  const dataChunks: Buffer[] = [];
  let dataLen = 0;
  for (const s of strings) {
    offsets.push(dataLen);
    const enc = isUtf8 ? encodeUtf8String(s) : encodeUtf16String(s);
    dataChunks.push(enc);
    dataLen += enc.length;
  }
  const dataPaddedLen = (dataLen + 3) & ~3;
  const padding = dataPaddedLen - dataLen;
  const offsetsLen = offsets.length * 4;
  const stringsStart = STRING_POOL_HEADER_SIZE + offsetsLen;
  const chunkSize = stringsStart + dataPaddedLen;

  const out = Buffer.alloc(chunkSize);
  out.writeUInt16LE(TYPE_STRING_POOL, 0);
  out.writeUInt16LE(STRING_POOL_HEADER_SIZE, 2);
  out.writeUInt32LE(chunkSize, 4);
  out.writeUInt32LE(strings.length, 8);
  out.writeUInt32LE(0, 12);
  out.writeUInt32LE(flags, 16);
  out.writeUInt32LE(stringsStart, 20);
  out.writeUInt32LE(0, 24);
  for (let i = 0; i < offsets.length; i++) {
    out.writeUInt32LE(offsets[i]!, STRING_POOL_HEADER_SIZE + i * 4);
  }
  let p = stringsStart;
  for (const chunk of dataChunks) {
    chunk.copy(out, p);
    p += chunk.length;
  }
  for (let i = 0; i < padding; i++) {
    out.writeUInt8(0, p + i);
  }
  return out;
}

function rebuildResourceMap(ids: number[]): Buffer {
  const chunkSize = RESOURCE_MAP_HEADER_SIZE + ids.length * 4;
  const out = Buffer.alloc(chunkSize);
  out.writeUInt16LE(TYPE_RESOURCE_MAP, 0);
  out.writeUInt16LE(RESOURCE_MAP_HEADER_SIZE, 2);
  out.writeUInt32LE(chunkSize, 4);
  for (let i = 0; i < ids.length; i++) {
    out.writeUInt32LE(ids[i]!, RESOURCE_MAP_HEADER_SIZE + i * 4);
  }
  return out;
}

interface ElementChunk {
  offset: number;
  chunkSize: number;
  headerSize: number;
  namespaceRef: number;
  nameRef: number;
  attributeStart: number;
  attributeSize: number;
  attributeCount: number;
}

function readElementChunk(buf: Buffer, offset: number): ElementChunk {
  const type = buf.readUInt16LE(offset);
  if (type !== TYPE_XML_ELEMENT_START) {
    throw new AxmlEditError(
      `Expected element start at 0x${offset.toString(16)}, got 0x${type.toString(16)}`,
    );
  }
  return {
    offset,
    headerSize: buf.readUInt16LE(offset + 2),
    chunkSize: buf.readUInt32LE(offset + 4),
    namespaceRef: buf.readUInt32LE(offset + 16),
    nameRef: buf.readUInt32LE(offset + 20),
    attributeStart: buf.readUInt16LE(offset + 24),
    attributeSize: buf.readUInt16LE(offset + 26),
    attributeCount: buf.readUInt16LE(offset + 28),
  };
}

function findFirstElement(
  buf: Buffer,
  startOffset: number,
  fileEnd: number,
  name: string,
  strings: string[],
): ElementChunk | null {
  let p = startOffset;
  while (p < fileEnd) {
    const type = buf.readUInt16LE(p);
    const chunkSize = buf.readUInt32LE(p + 4);
    if (chunkSize <= 0 || p + chunkSize > fileEnd) {
      throw new AxmlEditError(`Invalid chunk size ${chunkSize} at 0x${p.toString(16)}`);
    }
    if (type === TYPE_XML_ELEMENT_START) {
      const el = readElementChunk(buf, p);
      if (el.nameRef < strings.length && strings[el.nameRef] === name) {
        return el;
      }
    }
    p += chunkSize;
  }
  return null;
}

export interface ApplicationAttributes {
  hasExtractNativeLibs: boolean;
  extractNativeLibsValue: boolean | null;
}

export function inspectExtractNativeLibs(buf: Buffer): ApplicationAttributes {
  if (buf.readUInt16LE(0) !== TYPE_HEADER) {
    throw new AxmlEditError('Not a binary AXML file');
  }
  const fileSize = buf.readUInt32LE(4);
  const sp = readStringPool(buf, 8);
  const rm = readResourceMap(buf, sp.chunkOffset + sp.chunkSize);
  const xmlStart = rm.chunkOffset + rm.chunkSize;

  const appEl = findFirstElement(buf, xmlStart, fileSize, 'application', sp.strings);
  if (!appEl) {
    return { hasExtractNativeLibs: false, extractNativeLibsValue: null };
  }
  const extractNativeLibsStringIdx = sp.strings.indexOf(ATTR_NAME);
  if (extractNativeLibsStringIdx < 0) {
    return { hasExtractNativeLibs: false, extractNativeLibsValue: null };
  }
  const attrsStart = appEl.offset + appEl.headerSize + appEl.attributeStart;
  for (let i = 0; i < appEl.attributeCount; i++) {
    const attrOff = attrsStart + i * appEl.attributeSize;
    const nameRef = buf.readUInt32LE(attrOff + 4);
    if (nameRef !== extractNativeLibsStringIdx) continue;
    if (nameRef < rm.ids.length && rm.ids[nameRef] !== RES_ID_EXTRACT_NATIVE_LIBS) continue;
    const data = buf.readUInt32LE(attrOff + 16);
    return { hasExtractNativeLibs: true, extractNativeLibsValue: data !== 0 };
  }
  return { hasExtractNativeLibs: false, extractNativeLibsValue: null };
}

export function setExtractNativeLibsFalse(buf: Buffer): Buffer {
  if (buf.readUInt16LE(0) !== TYPE_HEADER) {
    throw new AxmlEditError('Not a binary AXML file');
  }
  const fileSize = buf.readUInt32LE(4);
  if (fileSize !== buf.length) {
    throw new AxmlEditError(`AXML header file size ${fileSize} != buffer length ${buf.length}`);
  }

  const sp = readStringPool(buf, 8);
  const rm = readResourceMap(buf, sp.chunkOffset + sp.chunkSize);
  const xmlStart = rm.chunkOffset + rm.chunkSize;

  const androidNsIdx = sp.strings.indexOf(ANDROID_NS_URI);
  if (androidNsIdx < 0) {
    throw new AxmlEditError(`Android namespace URI not found in string pool`);
  }

  const appEl = findFirstElement(buf, xmlStart, fileSize, 'application', sp.strings);
  if (!appEl) {
    throw new AxmlEditError('No <application> element found in manifest');
  }

  let attrNameIdx = sp.strings.indexOf(ATTR_NAME);
  let falseIdx = sp.strings.indexOf('false');

  const attrsStart = appEl.offset + appEl.headerSize + appEl.attributeStart;
  let existingAttrOffsetInChunk = -1;
  if (attrNameIdx >= 0) {
    for (let i = 0; i < appEl.attributeCount; i++) {
      const attrOff = attrsStart + i * appEl.attributeSize;
      const nameRef = buf.readUInt32LE(attrOff + 4);
      if (nameRef === attrNameIdx) {
        existingAttrOffsetInChunk = attrOff - appEl.offset;
        break;
      }
    }
  }

  const newStrings = sp.strings.slice();
  const newIds = rm.ids.slice();

  if (attrNameIdx < 0) {
    attrNameIdx = newStrings.length;
    newStrings.push(ATTR_NAME);
  }
  if (falseIdx < 0) {
    falseIdx = newStrings.length;
    newStrings.push('false');
  }
  while (newIds.length <= attrNameIdx) {
    newIds.push(0);
  }
  newIds[attrNameIdx] = RES_ID_EXTRACT_NATIVE_LIBS;

  const newStringPool = rebuildStringPool(newStrings, sp.isUtf8, sp.flags);
  const newResourceMap = rebuildResourceMap(newIds);

  let newAppChunk: Buffer;
  if (existingAttrOffsetInChunk >= 0) {
    newAppChunk = Buffer.from(buf.subarray(appEl.offset, appEl.offset + appEl.chunkSize));
    const attrOffInNew = existingAttrOffsetInChunk;
    newAppChunk.writeUInt32LE(0xffffffff, attrOffInNew);
    newAppChunk.writeUInt32LE(attrNameIdx, attrOffInNew + 4);
    newAppChunk.writeUInt32LE(falseIdx, attrOffInNew + 8);
    newAppChunk.writeUInt16LE(8, attrOffInNew + 12);
    newAppChunk.writeUInt8(0, attrOffInNew + 14);
    newAppChunk.writeUInt8(DATA_TYPE_BOOLEAN, attrOffInNew + 15);
    newAppChunk.writeUInt32LE(0, attrOffInNew + 16);
  } else {
    const newAttr = Buffer.alloc(ATTRIBUTE_ENTRY_SIZE);
    newAttr.writeUInt32LE(androidNsIdx, 0);
    newAttr.writeUInt32LE(attrNameIdx, 4);
    newAttr.writeUInt32LE(falseIdx, 8);
    newAttr.writeUInt16LE(8, 12);
    newAttr.writeUInt8(0, 14);
    newAttr.writeUInt8(DATA_TYPE_BOOLEAN, 15);
    newAttr.writeUInt32LE(0, 16);

    const existingAttrsEnd = attrsStart - appEl.offset + appEl.attributeCount * appEl.attributeSize;
    newAppChunk = Buffer.alloc(appEl.chunkSize + ATTRIBUTE_ENTRY_SIZE);
    buf.copy(newAppChunk, 0, appEl.offset, appEl.offset + existingAttrsEnd);
    newAttr.copy(newAppChunk, existingAttrsEnd);
    buf.copy(
      newAppChunk,
      existingAttrsEnd + ATTRIBUTE_ENTRY_SIZE,
      appEl.offset + existingAttrsEnd,
      appEl.offset + appEl.chunkSize,
    );

    newAppChunk.writeUInt32LE(appEl.chunkSize + ATTRIBUTE_ENTRY_SIZE, 4);
    newAppChunk.writeUInt16LE(appEl.attributeCount + 1, 28);
  }

  const headBeforeStringPool = buf.subarray(0, 8);
  const beforeApp = buf.subarray(xmlStart, appEl.offset);
  const afterApp = buf.subarray(appEl.offset + appEl.chunkSize, fileSize);

  const newFileSize =
    headBeforeStringPool.length +
    newStringPool.length +
    newResourceMap.length +
    beforeApp.length +
    newAppChunk.length +
    afterApp.length;

  const out = Buffer.alloc(newFileSize);
  let p = 0;
  headBeforeStringPool.copy(out, p);
  p += headBeforeStringPool.length;
  newStringPool.copy(out, p);
  p += newStringPool.length;
  newResourceMap.copy(out, p);
  p += newResourceMap.length;
  beforeApp.copy(out, p);
  p += beforeApp.length;
  newAppChunk.copy(out, p);
  p += newAppChunk.length;
  afterApp.copy(out, p);

  out.writeUInt16LE(TYPE_HEADER, 0);
  out.writeUInt16LE(8, 2);
  out.writeUInt32LE(newFileSize, 4);

  return out;
}

// ---- reading the manifest and adding elements to it ------------------------------------------------

const TYPE_XML_ELEMENT_END = 0x0103;
const NO_INDEX = 0xffffffff;

const RES_ID_NAME = 0x01010003;
const RES_ID_THEME = 0x01010000;
const RES_ID_EXPORTED = 0x01010010;
const RES_ID_CONFIG_CHANGES = 0x0101001f;
const RES_ID_VERSION_CODE = 0x0101021b;
const RES_ID_VERSION_NAME = 0x0101021c;

const DATA_TYPE_REFERENCE = 0x01;
const DATA_TYPE_STRING = 0x03;
const DATA_TYPE_INT_HEX = 0x11;

interface XmlChunk {
  type: number;
  offset: number;
  size: number;
}

interface ParsedManifest {
  pool: StringPool;
  map: ResourceMap;
  xmlStart: number;
  fileSize: number;
  chunks: XmlChunk[];
}

function parseManifest(buf: Buffer): ParsedManifest {
  if (buf.length < 8 || buf.readUInt16LE(0) !== TYPE_HEADER) {
    throw new AxmlEditError('Not a binary AXML file');
  }
  const fileSize = buf.readUInt32LE(4);
  if (fileSize !== buf.length) {
    throw new AxmlEditError(`AXML header file size ${fileSize} != buffer length ${buf.length}`);
  }
  const pool = readStringPool(buf, 8);
  if (buf.readUInt32LE(8 + 12) !== 0) {
    throw new AxmlEditError('The manifest string pool has styles, which are not supported');
  }
  const map = readResourceMap(buf, pool.chunkOffset + pool.chunkSize);
  const xmlStart = map.chunkOffset + map.chunkSize;
  const chunks: XmlChunk[] = [];
  for (let p = xmlStart; p < fileSize; ) {
    const size = buf.readUInt32LE(p + 4);
    if (size < 8 || p + size > fileSize) {
      throw new AxmlEditError(`Invalid chunk size ${size} at 0x${p.toString(16)}`);
    }
    chunks.push({ type: buf.readUInt16LE(p), offset: p, size });
    p += size;
  }
  return { pool, map, xmlStart, fileSize, chunks };
}

interface RawAttribute {
  ns: number;
  name: number;
  raw: number;
  type: number;
  data: number;
}

function readAttributes(buf: Buffer, el: ElementChunk): RawAttribute[] {
  const out: RawAttribute[] = [];
  const start = el.offset + el.headerSize + el.attributeStart;
  for (let i = 0; i < el.attributeCount; i++) {
    const at = start + i * el.attributeSize;
    out.push({
      ns: buf.readUInt32LE(at),
      name: buf.readUInt32LE(at + 4),
      raw: buf.readUInt32LE(at + 8),
      type: buf.readUInt8(at + 15),
      data: buf.readUInt32LE(at + 16),
    });
  }
  return out;
}

/** The attribute with this resource id of an element, found through the resource map. */
function findAttribute(
  attrs: RawAttribute[],
  map: ResourceMap,
  resId: number,
): RawAttribute | undefined {
  return attrs.find((a) => a.name < map.ids.length && map.ids[a.name] === resId);
}

export interface ManifestInfo {
  packageName: string;
  versionCode: number;
  versionName: string;
}

/** Reads the package name, version code and version name of a binary manifest. */
export function readManifestInfo(buf: Buffer): ManifestInfo {
  const m = parseManifest(buf);
  const root = m.chunks.find((c) => c.type === TYPE_XML_ELEMENT_START);
  if (!root) throw new AxmlEditError('The manifest has no root element');
  const el = readElementChunk(buf, root.offset);
  if (m.pool.strings[el.nameRef] !== 'manifest') {
    throw new AxmlEditError('The first element of the manifest is not <manifest>');
  }
  const attrs = readAttributes(buf, el);
  const stringOf = (a: RawAttribute | undefined): string => {
    if (!a) return '';
    const index = a.raw !== NO_INDEX ? a.raw : a.type === DATA_TYPE_STRING ? a.data : NO_INDEX;
    return index === NO_INDEX ? '' : (m.pool.strings[index] ?? '');
  };
  const pkg = attrs.find((a) => m.pool.strings[a.name] === 'package' && a.ns === NO_INDEX);
  const code = findAttribute(attrs, m.map, RES_ID_VERSION_CODE);
  if (!pkg || !code) throw new AxmlEditError('The manifest has no package name or version code');
  return {
    packageName: stringOf(pkg),
    versionCode: code.data,
    versionName: stringOf(findAttribute(attrs, m.map, RES_ID_VERSION_NAME)),
  };
}

/** Every string of a binary manifest's string pool (names, values and attribute names), in pool order. */
export function listManifestStrings(buf: Buffer): string[] {
  return parseManifest(buf).pool.strings.slice();
}
export interface ManifestActivity {
  /** Fully qualified class name. */
  name: string;
  exported: boolean;
  /** Resource id of the theme, for example 0x01030010 for @android:style/Theme.Translucent.NoTitleBar. */
  theme?: number;
  /** Bit set of android:configChanges. */
  configChanges?: number;
}

export interface ManifestAdditions {
  /** Names of <uses-permission> elements to add. Permissions the manifest already requests are skipped. */
  permissions?: readonly string[];
  activities?: readonly ManifestActivity[];
}

/**
 * Returns the manifest with <uses-permission> and <activity> elements added: permissions go in front
 * of <application>, activities at its end. Every attribute name used must already exist in the
 * manifest (they do in any real one); new strings are appended to the string pool, so the indexes of
 * existing strings stay put.
 */
export function addManifestEntries(buf: Buffer, additions: ManifestAdditions): Buffer {
  const m = parseManifest(buf);
  const strings = m.pool.strings.slice();
  const androidNs = strings.indexOf(ANDROID_NS_URI);
  if (androidNs < 0) throw new AxmlEditError('Android namespace URI not found in string pool');

  const indexOf = (value: string): number => {
    const found = strings.indexOf(value);
    if (found >= 0) return found;
    strings.push(value);
    return strings.length - 1;
  };
  const existing = (value: string, what: string): number => {
    const found = strings.indexOf(value);
    if (found < 0) throw new AxmlEditError(`The manifest has no ${what} "${value}"`);
    return found;
  };
  const attributeName = (name: string, resId: number): number => {
    const found = strings.findIndex((s, i) => s === name && m.map.ids[i] === resId);
    if (found < 0) throw new AxmlEditError(`The manifest does not use the attribute ${name}`);
    return found;
  };

  // Walk the elements: find <application> and what the manifest already declares.
  let depth = 0;
  let applicationStart: XmlChunk | undefined;
  let applicationEnd: XmlChunk | undefined;
  const requested = new Set<string>();
  const declared = new Set<string>();
  const nameAttr = attributeName('name', RES_ID_NAME);
  for (const chunk of m.chunks) {
    if (chunk.type === TYPE_XML_ELEMENT_START) {
      const el = readElementChunk(buf, chunk.offset);
      const tag = m.pool.strings[el.nameRef];
      if (depth === 1 && (tag === 'uses-permission' || tag === 'uses-permission-sdk-23')) {
        const a = readAttributes(buf, el).find((x) => x.name === nameAttr);
        if (a && a.raw !== NO_INDEX) requested.add(m.pool.strings[a.raw] ?? '');
      } else if (depth === 1 && tag === 'application' && !applicationStart) {
        applicationStart = chunk;
      } else if (depth === 2 && tag === 'activity' && applicationStart && !applicationEnd) {
        const a = readAttributes(buf, el).find((x) => x.name === nameAttr);
        if (a && a.raw !== NO_INDEX) declared.add(m.pool.strings[a.raw] ?? '');
      }
      depth++;
    } else if (chunk.type === TYPE_XML_ELEMENT_END) {
      depth--;
      if (depth === 1 && applicationStart && !applicationEnd) applicationEnd = chunk;
    }
  }
  if (!applicationStart || !applicationEnd)
    throw new AxmlEditError('No <application> element found');

  const lineAt = (chunk: XmlChunk): number => buf.readUInt32LE(chunk.offset + 8);
  const startElement = (
    line: number,
    tag: number,
    attrs: RawAttribute[],
    ids: number[],
  ): Buffer => {
    const order = attrs.map((a, i) => ({ a, id: ids[i]! })).sort((x, y) => x.id - y.id);
    const size = 36 + order.length * ATTRIBUTE_ENTRY_SIZE;
    const out = Buffer.alloc(size);
    out.writeUInt16LE(TYPE_XML_ELEMENT_START, 0);
    out.writeUInt16LE(16, 2);
    out.writeUInt32LE(size, 4);
    out.writeUInt32LE(line, 8);
    out.writeUInt32LE(NO_INDEX, 12);
    out.writeUInt32LE(NO_INDEX, 16);
    out.writeUInt32LE(tag, 20);
    out.writeUInt16LE(20, 24);
    out.writeUInt16LE(ATTRIBUTE_ENTRY_SIZE, 26);
    out.writeUInt16LE(order.length, 28);
    order.forEach(({ a }, i) => {
      const at = 36 + i * ATTRIBUTE_ENTRY_SIZE;
      out.writeUInt32LE(a.ns, at);
      out.writeUInt32LE(a.name, at + 4);
      out.writeUInt32LE(a.raw, at + 8);
      out.writeUInt16LE(8, at + 12);
      out.writeUInt8(0, at + 14);
      out.writeUInt8(a.type, at + 15);
      out.writeUInt32LE(a.data >>> 0, at + 16);
    });
    return out;
  };
  const endElement = (line: number, tag: number): Buffer => {
    const out = Buffer.alloc(24);
    out.writeUInt16LE(TYPE_XML_ELEMENT_END, 0);
    out.writeUInt16LE(16, 2);
    out.writeUInt32LE(24, 4);
    out.writeUInt32LE(line, 8);
    out.writeUInt32LE(NO_INDEX, 12);
    out.writeUInt32LE(NO_INDEX, 16);
    out.writeUInt32LE(tag, 20);
    return out;
  };
  const stringAttr = (nameIdx: number, value: string): RawAttribute => {
    const v = indexOf(value);
    return { ns: androidNs, name: nameIdx, raw: v, type: DATA_TYPE_STRING, data: v };
  };

  const permissionChunks: Buffer[] = [];
  const permissionLine = lineAt(applicationStart);
  for (const permission of additions.permissions ?? []) {
    if (requested.has(permission)) continue;
    const tag = existing('uses-permission', 'element');
    permissionChunks.push(
      startElement(permissionLine, tag, [stringAttr(nameAttr, permission)], [RES_ID_NAME]),
      endElement(permissionLine, tag),
    );
  }

  const activityChunks: Buffer[] = [];
  const activityLine = lineAt(applicationEnd);
  for (const activity of additions.activities ?? []) {
    if (declared.has(activity.name)) {
      throw new AxmlEditError(`The manifest already declares ${activity.name}`);
    }
    const tag = existing('activity', 'element');
    const attrs: RawAttribute[] = [stringAttr(nameAttr, activity.name)];
    const ids = [RES_ID_NAME];
    attrs.push({
      ns: androidNs,
      name: attributeName('exported', RES_ID_EXPORTED),
      raw: NO_INDEX,
      type: DATA_TYPE_BOOLEAN,
      data: activity.exported ? 0xffffffff : 0,
    });
    ids.push(RES_ID_EXPORTED);
    if (activity.theme !== undefined) {
      attrs.push({
        ns: androidNs,
        name: attributeName('theme', RES_ID_THEME),
        raw: NO_INDEX,
        type: DATA_TYPE_REFERENCE,
        data: activity.theme,
      });
      ids.push(RES_ID_THEME);
    }
    if (activity.configChanges !== undefined) {
      attrs.push({
        ns: androidNs,
        name: attributeName('configChanges', RES_ID_CONFIG_CHANGES),
        raw: NO_INDEX,
        type: DATA_TYPE_INT_HEX,
        data: activity.configChanges,
      });
      ids.push(RES_ID_CONFIG_CHANGES);
    }
    activityChunks.push(startElement(activityLine, tag, attrs, ids), endElement(activityLine, tag));
  }

  if (permissionChunks.length === 0 && activityChunks.length === 0) return buf;

  const pool = rebuildStringPool(strings, m.pool.isUtf8, m.pool.flags);
  const map = rebuildResourceMap(m.map.ids);
  const body = Buffer.concat([
    buf.subarray(m.xmlStart, applicationStart.offset),
    ...permissionChunks,
    buf.subarray(applicationStart.offset, applicationEnd.offset),
    ...activityChunks,
    buf.subarray(applicationEnd.offset, m.fileSize),
  ]);
  const head = Buffer.from(buf.subarray(0, 8));
  const out = Buffer.concat([head, pool, map, body]);
  out.writeUInt32LE(out.length, 4);
  return out;
}
