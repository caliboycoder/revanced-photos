import archiver from 'archiver';
import { Writable } from 'stream';

/** Builds a zip (an APK, for these tests) in memory from `name -> bytes`. */
export async function buildZip(entries: Record<string, Buffer>): Promise<Buffer> {
  const chunks: Buffer[] = [];
  const sink = new Writable({
    write(chunk: Buffer, _encoding, callback) {
      chunks.push(chunk);
      callback();
    },
  });
  await new Promise<void>((resolve, reject) => {
    const archive = archiver('zip', { zlib: { level: 6 } });
    sink.on('finish', () => resolve());
    archive.on('error', reject);
    archive.pipe(sink);
    for (const [name, data] of Object.entries(entries)) {
      archive.append(data, { name, store: name === 'resources.arsc' });
    }
    void archive.finalize();
  });
  return Buffer.concat(chunks);
}
