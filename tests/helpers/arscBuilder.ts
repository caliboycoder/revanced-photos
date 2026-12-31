// Builders for small resource tables (resources.arsc) with the layouts aapt2 produces: a global string
// pool with styles, one package with a type pool and a key pool, and TYPE chunks per configuration in the
// plain, sparse, 16-bit offset and compact-entry forms.

export const TYPE_STRING = 0x03;
export const TYPE_INT_COLOR = 0x1c;
const NO_ENTRY32 = 0xffffffff;
const NO_ENTRY16 = 0xffff;

function u16(n: number): Buffer {
  const b = Buffer.alloc(2);
  b.writeUInt16LE(n);
  return b;
}
function u32(n: number): Buffer {
  const b = Buffer.alloc(4);
  b.writeUInt32LE(n >>> 0);
  return b;
}
function pad4(b: Buffer): Buffer {
  return Buffer.concat([b, Buffer.alloc((4 - (b.length % 4)) % 4)]);
}
function encodeUtf8(s: string): Buffer {
  const bytes = Buffer.from(s, 'utf8');
  return Buffer.concat([Buffer.from([[...s].length, bytes.length]), bytes, Buffer.from([0])]);
}
function encodeUtf16(s: string): Buffer {
  return Buffer.concat([u16(s.length), Buffer.from(s, 'utf16le'), u16(0)]);
}

export function stringPool(
  strings: string[],
  options: { utf8?: boolean; styles?: number } = {},
): Buffer {
  const utf8 = options.utf8 ?? true;
  const styles = options.styles ?? 0;
  const data: Buffer[] = [];
  const offsets: number[] = [];
  let at = 0;
  for (const s of strings) {
    offsets.push(at);
    const enc = utf8 ? encodeUtf8(s) : encodeUtf16(s);
    data.push(enc);
    at += enc.length;
  }
  const stringData = pad4(Buffer.concat(data));
  // Each style is one span (name, first char, last char) and an end marker; two end markers follow them all.
  const styleData: Buffer[] = [];
  const styleOffsets: number[] = [];
  for (let i = 0; i < styles; i++) {
    styleOffsets.push(i * 16);
    styleData.push(u32(0), u32(0), u32(1), u32(0xffffffff));
  }
  if (styles > 0) styleData.push(u32(0xffffffff), u32(0xffffffff));
  const styleBytes = Buffer.concat(styleData);
  const headerSize = 28;
  const stringsStart = headerSize + (strings.length + styles) * 4;
  const stylesStart = styles > 0 ? stringsStart + stringData.length : 0;
  const size = stringsStart + stringData.length + styleBytes.length;
  return Buffer.concat([
    u16(0x0001),
    u16(headerSize),
    u32(size),
    u32(strings.length),
    u32(styles),
    u32(utf8 ? 0x100 : 0),
    u32(stringsStart),
    u32(stylesStart),
    ...offsets.map(u32),
    ...styleOffsets.map(u32),
    stringData,
    styleBytes,
  ]);
}

export interface EntrySpec {
  key: number;
  type?: number;
  data: number;
  compact?: boolean;
}

/** A TYPE chunk. `language` tells configurations apart (two bytes of the locale). */
export function typeChunk(
  typeId: number,
  entries: Array<EntrySpec | null>,
  options: { layout?: 'plain' | 'sparse' | 'offset16'; language?: string } = {},
): Buffer {
  const layout = options.layout ?? 'plain';
  const bodies: Buffer[] = [];
  const relative: Array<number | null> = [];
  let at = 0;
  for (const e of entries) {
    if (!e) {
      relative.push(null);
      continue;
    }
    const type = e.type ?? TYPE_STRING;
    const body = e.compact
      ? Buffer.concat([u16(e.key), u16(0x0008 | (type << 8)), u32(e.data)])
      : Buffer.concat([u16(8), u16(0), u32(e.key), u16(8), Buffer.from([0, type]), u32(e.data)]);
    relative.push(at);
    bodies.push(body);
    at += body.length;
  }
  let table: Buffer;
  let flags = 0;
  let count = entries.length;
  if (layout === 'sparse') {
    flags = 0x01;
    const pairs: Buffer[] = [];
    relative.forEach((r, i) => {
      if (r !== null) pairs.push(u16(i), u16(r / 4));
    });
    count = pairs.length / 2;
    table = Buffer.concat(pairs);
  } else if (layout === 'offset16') {
    flags = 0x02;
    table = pad4(Buffer.concat(relative.map((r) => u16(r === null ? NO_ENTRY16 : r / 4))));
  } else {
    table = Buffer.concat(relative.map((r) => u32(r === null ? NO_ENTRY32 : r)));
  }
  const config = Buffer.alloc(28);
  config.writeUInt32LE(28, 0);
  Buffer.from(options.language ?? '\0\0', 'ascii').copy(config, 8);
  const headerSize = 20 + config.length;
  const entriesStart = headerSize + table.length;
  const size = entriesStart + at;
  return Buffer.concat([
    u16(0x0201),
    u16(headerSize),
    u32(size),
    Buffer.from([typeId, flags, 0, 0]),
    u32(count),
    u32(entriesStart),
    config,
    table,
    ...bodies,
  ]);
}

/** A TYPE_SPEC chunk, which readers have to skip. */
export function typeSpec(typeId: number, entryCount: number): Buffer {
  return Buffer.concat([
    u16(0x0202),
    u16(16),
    u32(16 + entryCount * 4),
    Buffer.from([typeId, 0, 0, 0]),
    u32(entryCount),
    ...Array.from({ length: entryCount }, () => u32(0)),
  ]);
}

export function packageChunk(
  id: number,
  typeNames: string[],
  keyNames: string[],
  chunks: Buffer[],
): Buffer {
  const typePool = stringPool(typeNames);
  const keyPool = stringPool(keyNames);
  const headerSize = 288;
  const name = Buffer.alloc(256);
  Buffer.from('app', 'utf16le').copy(name);
  const body = Buffer.concat([typePool, keyPool, ...chunks]);
  return Buffer.concat([
    u16(0x0200),
    u16(headerSize),
    u32(headerSize + body.length),
    u32(id),
    name,
    u32(headerSize),
    u32(0),
    u32(headerSize + typePool.length),
    u32(0),
    u32(0),
    body,
  ]);
}

export function table(globalPool: Buffer, packages: Buffer[]): Buffer {
  const size = 12 + globalPool.length + packages.reduce((n, p) => n + p.length, 0);
  return Buffer.concat([
    u16(0x0002),
    u16(12),
    u32(size),
    u32(packages.length),
    globalPool,
    ...packages,
  ]);
}

export const VALUES = [
  'res/gs_pets.xml',
  'res/gs_download.xml',
  'Internal',
  'Other text',
  'Intern',
  'Interne',
  'Interno',
];
export const KEYS = ['gs_pets', 'gs_download', 'label_internal', 'other_text', 'some_color'];

/**
 * drawable (type 1): gs_pets = entry 0, gs_download = entry 1.
 * string (type 2): label_internal = entry 0, other_text = entry 1, some_color = entry 2 (an int, not a string).
 * label_internal has four configurations, each in another layout.
 */
export function sample(options: { utf8?: boolean; styles?: number } = {}): Buffer {
  const global = stringPool(VALUES, options);
  const chunks = [
    typeSpec(1, 2),
    typeChunk(1, [
      { key: 0, data: 0 },
      { key: 1, data: 1 },
    ]),
    typeSpec(2, 3),
    typeChunk(2, [
      { key: 2, data: 2 },
      { key: 3, data: 3 },
      { key: 4, type: TYPE_INT_COLOR, data: 0xff000000 },
    ]),
    typeChunk(2, [{ key: 2, data: 4 }, null, null], { language: 'de' }),
    typeChunk(2, [{ key: 2, data: 5 }, { key: 3, data: 3 }, null], {
      layout: 'sparse',
      language: 'fr',
    }),
    typeChunk(2, [{ key: 2, data: 6, compact: true }, null, null], { language: 'it' }),
    typeChunk(2, [{ key: 2, data: 5 }, null, null], { layout: 'offset16', language: 'es' }),
  ];
  return table(global, [packageChunk(0x7f, ['drawable', 'string'], KEYS, chunks)]);
}

/**
 * A table that has the resources the in-app updater looks up, at the ids Photos 8.3.0 gives them (and the
 * settings-hook.dex fixture uses): string photos_settings_internal 0x7f1421c8, drawables
 * gs_pets_vd_theme_24 0x7f080398 and gs_download_vd_theme_24 0x7f0802da, and for the second Settings row
 * string developer_title 0x7f140108 and drawable gs_settings_vd_theme_24 0x7f0803d9.
 */
export function photosLikeTable(): Buffer {
  const global = stringPool([
    'res/gs_pets.xml',
    'res/gs_download.xml',
    'Internal',
    'res/gs_settings.xml',
    'Developer',
  ]);
  const typeNames = Array.from({ length: 20 }, (_, i) => `type${i + 1}`);
  typeNames[7] = 'drawable';
  typeNames[19] = 'string';
  const drawables: Array<EntrySpec | null> = Array.from({ length: 0x3da }, () => null);
  drawables[0x398] = { key: 0, data: 0 };
  drawables[0x2da] = { key: 1, data: 1 };
  drawables[0x3d9] = { key: 3, data: 3 };
  const strings: Array<EntrySpec | null> = Array.from({ length: 0x21c9 }, () => null);
  strings[0x21c8] = { key: 2, data: 2 };
  strings[0x108] = { key: 4, data: 4 };
  const chunks = [
    typeSpec(8, drawables.length),
    typeChunk(8, drawables),
    typeSpec(20, strings.length),
    typeChunk(20, strings),
  ];
  return table(global, [
    packageChunk(
      0x7f,
      typeNames,
      [
        'gs_pets_vd_theme_24',
        'gs_download_vd_theme_24',
        'photos_settings_internal',
        'gs_settings_vd_theme_24',
        'developer_title',
      ],
      chunks,
    ),
  ]);
}
