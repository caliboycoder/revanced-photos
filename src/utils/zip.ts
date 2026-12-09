import fs from 'fs/promises';
import zlib from 'zlib';

/**
 * Minimal ZIP reader/rewriter for replacing a few entries of an APK.
 *
 * Replacement data is appended after the existing local entries and the central directory is
 * rewritten to point at it. Every other entry keeps its bytes and its offset, so STORED
 * entries such as resources.arsc and native libraries keep their alignment. The superseded
 * local copies stay in the file as unreferenced bytes; zipalign (run by uber-apk-signer)
 * drops them when it rewrites the archive.
 *
 * ZIP64 and multi-disk archives are rejected. APKs are well below the 4 GiB / 65535-entry
 * limits that would require ZIP64.
 */

export class ZipFormatError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'ZipFormatError';
  }
}

const SIG_LOCAL_FILE_HEADER = 0x04034b50;
const SIG_CENTRAL_DIRECTORY = 0x02014b50;
const SIG_END_OF_CENTRAL_DIRECTORY = 0x06054b50;
const SIG_ZIP64_EOCD_LOCATOR = 0x07064b50;
const APK_SIGNING_BLOCK_MAGIC = Buffer.from('APK Sig Block 42', 'ascii');

const METHOD_STORED = 0;
const METHOD_DEFLATED = 8;
const FLAG_DATA_DESCRIPTOR = 0x0008;

export interface ZipEntry {
  name: string;
  flags: number;
  method: number;
  crc32: number;
  compressedSize: number;
  uncompressedSize: number;
  localHeaderOffset: number;
  /** Offset of the entry's record inside the central directory buffer. */
  centralRecordOffset: number;
  centralRecordLength: number;
}

export interface ZipArchive {
  entries: ZipEntry[];
  centralDirectoryOffset: number;
  centralDirectorySize: number;
  /** Where local entry data ends: the APK signing block if present, else the central directory. */
  entriesEnd: number;
  /** Raw end-of-central-directory record, including any archive comment. */
  endRecord: Buffer;
}

const CRC_TABLE: Uint32Array = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    table[n] = c >>> 0;
  }
  return table;
})();

export function crc32(data: Buffer): number {
  let crc = 0xffffffff;
  for (let i = 0; i < data.length; i++) {
    crc = CRC_TABLE[(crc ^ data[i]!) & 0xff]! ^ (crc >>> 8);
  }
  return (crc ^ 0xffffffff) >>> 0;
}

function findEndRecord(buf: Buffer): number {
  // The EOCD is 22 bytes plus a comment of at most 65535 bytes.
  const earliest = Math.max(0, buf.length - 22 - 0xffff);
  for (let off = buf.length - 22; off >= earliest; off--) {
    if (buf.readUInt32LE(off) !== SIG_END_OF_CENTRAL_DIRECTORY) continue;
    const commentLength = buf.readUInt16LE(off + 20);
    if (off + 22 + commentLength === buf.length) return off;
  }
  throw new ZipFormatError('End of central directory record not found');
}

export function parseZip(buf: Buffer): ZipArchive {
  if (buf.length < 22) throw new ZipFormatError('File too small to be a ZIP archive');
  const eocd = findEndRecord(buf);
  if (eocd >= 20 && buf.readUInt32LE(eocd - 20) === SIG_ZIP64_EOCD_LOCATOR) {
    throw new ZipFormatError('ZIP64 archives are not supported');
  }
  const diskNumber = buf.readUInt16LE(eocd + 4);
  const centralDisk = buf.readUInt16LE(eocd + 6);
  const entriesOnDisk = buf.readUInt16LE(eocd + 8);
  const totalEntries = buf.readUInt16LE(eocd + 10);
  const centralDirectorySize = buf.readUInt32LE(eocd + 12);
  const centralDirectoryOffset = buf.readUInt32LE(eocd + 16);
  if (diskNumber !== 0 || centralDisk !== 0 || entriesOnDisk !== totalEntries) {
    throw new ZipFormatError('Multi-disk archives are not supported');
  }
  if (
    totalEntries === 0xffff ||
    centralDirectorySize === 0xffffffff ||
    centralDirectoryOffset === 0xffffffff
  ) {
    throw new ZipFormatError('ZIP64 archives are not supported');
  }
  if (centralDirectoryOffset + centralDirectorySize !== eocd) {
    throw new ZipFormatError('Central directory does not end at the end record');
  }

  let entriesEnd = centralDirectoryOffset;
  if (
    centralDirectoryOffset >= 24 &&
    buf.compare(
      APK_SIGNING_BLOCK_MAGIC,
      0,
      16,
      centralDirectoryOffset - 16,
      centralDirectoryOffset,
    ) === 0
  ) {
    // APK Signing Block: uint64 size, pairs, uint64 size, magic. size excludes the first field.
    const blockSize = Number(buf.readBigUInt64LE(centralDirectoryOffset - 24));
    const start = centralDirectoryOffset - blockSize - 8;
    if (start < 0 || Number(buf.readBigUInt64LE(start)) !== blockSize) {
      throw new ZipFormatError('Malformed APK signing block');
    }
    entriesEnd = start;
  }

  const entries: ZipEntry[] = [];
  let off = centralDirectoryOffset;
  for (let i = 0; i < totalEntries; i++) {
    if (off + 46 > eocd || buf.readUInt32LE(off) !== SIG_CENTRAL_DIRECTORY) {
      throw new ZipFormatError(`Bad central directory record #${i}`);
    }
    const nameLength = buf.readUInt16LE(off + 28);
    const extraLength = buf.readUInt16LE(off + 30);
    const commentLength = buf.readUInt16LE(off + 32);
    const recordLength = 46 + nameLength + extraLength + commentLength;
    if (off + recordLength > eocd) {
      throw new ZipFormatError(`Central directory record #${i} overruns the directory`);
    }
    const entry: ZipEntry = {
      name: buf.toString('utf8', off + 46, off + 46 + nameLength),
      flags: buf.readUInt16LE(off + 8),
      method: buf.readUInt16LE(off + 10),
      crc32: buf.readUInt32LE(off + 16),
      compressedSize: buf.readUInt32LE(off + 20),
      uncompressedSize: buf.readUInt32LE(off + 24),
      localHeaderOffset: buf.readUInt32LE(off + 42),
      centralRecordOffset: off - centralDirectoryOffset,
      centralRecordLength: recordLength,
    };
    if (entry.localHeaderOffset + 30 > entriesEnd) {
      throw new ZipFormatError(`Local header of ${entry.name} is outside the entry area`);
    }
    entries.push(entry);
    off += recordLength;
  }
  if (off !== eocd) throw new ZipFormatError('Central directory size mismatch');

  return {
    entries,
    centralDirectoryOffset,
    centralDirectorySize,
    entriesEnd,
    endRecord: buf.subarray(eocd),
  };
}

function dataOffset(buf: Buffer, entry: ZipEntry): number {
  const lho = entry.localHeaderOffset;
  if (buf.readUInt32LE(lho) !== SIG_LOCAL_FILE_HEADER) {
    throw new ZipFormatError(`Missing local file header for ${entry.name}`);
  }
  return lho + 30 + buf.readUInt16LE(lho + 26) + buf.readUInt16LE(lho + 28);
}

/** Returns the uncompressed bytes of an entry and checks its CRC-32. */
export function readZipEntry(buf: Buffer, entry: ZipEntry): Buffer {
  const start = dataOffset(buf, entry);
  const raw = buf.subarray(start, start + entry.compressedSize);
  if (raw.length !== entry.compressedSize) {
    throw new ZipFormatError(`Truncated data for ${entry.name}`);
  }
  let data: Buffer;
  if (entry.method === METHOD_STORED) data = Buffer.from(raw);
  else if (entry.method === METHOD_DEFLATED) data = zlib.inflateRawSync(raw);
  else throw new ZipFormatError(`Unsupported compression method ${entry.method} for ${entry.name}`);
  if (data.length !== entry.uncompressedSize || crc32(data) !== entry.crc32) {
    throw new ZipFormatError(`CRC or size mismatch for ${entry.name}`);
  }
  return data;
}

export interface ZipRewriteOptions {
  /** Entries that do not exist yet, by name. They are placed after the existing ones. */
  additions?: ReadonlyMap<string, Buffer>;
  /**
   * Names of replaced or added entries to store uncompressed. resources.arsc has to stay stored for
   * an app that targets Android 11 or newer. Stored data is not aligned here; zipalign does that.
   */
  stored?: ReadonlySet<string>;
}

// 1980-01-01 00:00, the date aapt2 gives the entries it writes.
const DOS_TIME_DATE = Buffer.from([0x00, 0x00, 0x21, 0x00]);

/**
 * Builds a new archive in which each named entry has the given uncompressed contents, and in which
 * the entries of `options.additions` exist. Replaced entries are deflated unless they are listed in
 * `options.stored`. Returns the archive as a list of buffers to write in order (the first one is a
 * view of the input, not a copy).
 */
export function replaceZipEntries(
  buf: Buffer,
  archive: ZipArchive,
  replacements: ReadonlyMap<string, Buffer>,
  options: ZipRewriteOptions = {},
): Buffer[] {
  const byName = new Map(archive.entries.map((e) => [e.name, e]));
  for (const name of replacements.keys()) {
    if (!byName.has(name)) throw new ZipFormatError(`No entry named ${name}`);
  }
  const additions = options.additions ?? new Map<string, Buffer>();
  for (const name of additions.keys()) {
    if (byName.has(name)) throw new ZipFormatError(`Entry ${name} exists already`);
    if (!/^[\x20-\x7e]+$/.test(name)) throw new ZipFormatError(`Entry name ${name} is not ASCII`);
  }
  const stored = options.stored ?? new Set<string>();

  const parts: Buffer[] = [buf.subarray(0, archive.entriesEnd)];
  let writeOffset = archive.entriesEnd;
  interface Written {
    offset: number;
    crc: number;
    compressedSize: number;
    size: number;
    method: number;
  }
  const relocated = new Map<string, Written>();

  const append = (name: string, data: Buffer, flags: number, timeDate: Buffer): Written => {
    const method = stored.has(name) ? METHOD_STORED : METHOD_DEFLATED;
    const body = method === METHOD_STORED ? data : zlib.deflateRawSync(data, { level: 9 });
    const crc = crc32(data);
    const nameBytes = Buffer.from(name, 'utf8');

    const local = Buffer.alloc(30 + nameBytes.length);
    local.writeUInt32LE(SIG_LOCAL_FILE_HEADER, 0);
    local.writeUInt16LE(20, 4); // version needed: 2.0 (deflate)
    local.writeUInt16LE(flags & ~FLAG_DATA_DESCRIPTOR, 6);
    local.writeUInt16LE(method, 8);
    timeDate.copy(local, 10, 0, 4); // modification time and date
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(body.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(nameBytes.length, 26);
    local.writeUInt16LE(0, 28); // no extra field
    nameBytes.copy(local, 30);

    if (writeOffset > 0xffffffff - local.length - body.length) {
      throw new ZipFormatError('Rewritten archive would need ZIP64');
    }
    const written = {
      offset: writeOffset,
      crc,
      compressedSize: body.length,
      size: data.length,
      method,
    };
    parts.push(local, body);
    writeOffset += local.length + body.length;
    return written;
  };

  for (const entry of archive.entries) {
    const data = replacements.get(entry.name);
    if (!data) continue;
    const centralRecord = archive.centralDirectoryOffset + entry.centralRecordOffset;
    relocated.set(
      entry.name,
      append(entry.name, data, entry.flags, buf.subarray(centralRecord + 12, centralRecord + 16)),
    );
  }
  const added: { name: string; written: Written }[] = [];
  for (const [name, data] of additions) {
    added.push({ name, written: append(name, data, 0, DOS_TIME_DATE) });
  }

  const central = Buffer.from(
    buf.subarray(
      archive.centralDirectoryOffset,
      archive.centralDirectoryOffset + archive.centralDirectorySize,
    ),
  );
  for (const entry of archive.entries) {
    const moved = relocated.get(entry.name);
    if (!moved) continue;
    const rec = entry.centralRecordOffset;
    central.writeUInt16LE(Math.max(20, central.readUInt16LE(rec + 6)), rec + 6);
    central.writeUInt16LE(entry.flags & ~FLAG_DATA_DESCRIPTOR, rec + 8);
    central.writeUInt16LE(moved.method, rec + 10);
    central.writeUInt32LE(moved.crc, rec + 16);
    central.writeUInt32LE(moved.compressedSize, rec + 20);
    central.writeUInt32LE(moved.size, rec + 24);
    central.writeUInt32LE(moved.offset, rec + 42);
  }
  const records = added.map(({ name, written }) => {
    const nameBytes = Buffer.from(name, 'utf8');
    const rec = Buffer.alloc(46 + nameBytes.length);
    rec.writeUInt32LE(SIG_CENTRAL_DIRECTORY, 0);
    rec.writeUInt16LE(20, 4); // version made by
    rec.writeUInt16LE(20, 6); // version needed
    rec.writeUInt16LE(0, 8); // flags
    rec.writeUInt16LE(written.method, 10);
    DOS_TIME_DATE.copy(rec, 12, 0, 4);
    rec.writeUInt32LE(written.crc, 16);
    rec.writeUInt32LE(written.compressedSize, 20);
    rec.writeUInt32LE(written.size, 24);
    rec.writeUInt16LE(nameBytes.length, 28);
    rec.writeUInt32LE(written.offset, 42);
    nameBytes.copy(rec, 46);
    return rec;
  });
  const centralAll = Buffer.concat([central, ...records]);

  const end = Buffer.from(archive.endRecord);
  const total = archive.entries.length + added.length;
  if (total >= 0xffff) throw new ZipFormatError('Rewritten archive would need ZIP64');
  end.writeUInt16LE(total, 8);
  end.writeUInt16LE(total, 10);
  end.writeUInt32LE(centralAll.length, 12);
  end.writeUInt32LE(writeOffset, 16);
  parts.push(centralAll, end);
  return parts;
}

export async function writeParts(filePath: string, parts: readonly Buffer[]): Promise<void> {
  const handle = await fs.open(filePath, 'w');
  try {
    for (const part of parts) {
      let written = 0;
      while (written < part.length) {
        const { bytesWritten } = await handle.write(part, written, part.length - written);
        written += bytesWritten;
      }
    }
  } finally {
    await handle.close();
  }
}
