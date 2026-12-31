import { describe, it, expect } from 'vitest';
import fs from 'fs/promises';
import os from 'os';
import path from 'path';
import { spawnSync } from 'child_process';

/**
 * The parts of the Pixel settings tools that need no Android classes are tested on a plain JVM by two
 * programs in src/android/test. ToolsSelfTest covers file types and names, pasted links, batching for the
 * hand-off to Photos, the downloader and the batch runner, against a local server. AlbumSelfTest covers
 * shared albums: the JSON reader, which links are albums, and how Google Photos and iCloud are read and
 * fetched, against a local server that answers for any host. This runs them.
 */
const SOURCES = path.join(__dirname, '..', '..', 'src', 'android');
const PURE_CLASSES = [
  'Media',
  'LinkList',
  'Chunks',
  'UploadPlan',
  'Format',
  'Cancel',
  'Sink',
  'Transport',
  'Downloader',
  'Batch',
];
const ALBUM_CLASSES = [
  'Json',
  'AlbumException',
  'AlbumHttp',
  'Albums',
  'GoogleAlbums',
  'SharedStreams',
  'CloudKitAlbums',
];
const canCompile = spawnSync('javac', ['-version']).status === 0;

/** Compiles the pure classes and one test program, runs it, and expects "OK n" on its last line. */
async function runSelfTest(testName: string, classes: string[]): Promise<void> {
  const out = await fs.mkdtemp(path.join(os.tmpdir(), 'tools-selftest-'));
  try {
    const tools = path.join(SOURCES, 'dev', 'revancedphotos', 'pixeltools');
    const compile = spawnSync(
      'javac',
      [
        '--release',
        '8',
        '-Xlint:-options',
        '-encoding',
        'UTF-8',
        '-d',
        out,
        ...classes.map((name) => path.join(tools, `${name}.java`)),
        path.join(SOURCES, 'test', `${testName}.java`),
      ],
      { encoding: 'utf8' },
    );
    expect(compile.stderr).toBe('');
    expect(compile.status).toBe(0);
    const run = spawnSync(
      'java',
      ['-Dfile.encoding=UTF-8', '-cp', out, `dev.revancedphotos.pixeltools.${testName}`],
      { encoding: 'utf8', timeout: 150_000 },
    );
    expect(run.stdout.trim()).toMatch(/^OK \d+$/);
    expect(run.status).toBe(0);
  } finally {
    await fs.rm(out, { recursive: true, force: true });
  }
}

describe('Pixel settings self-tests (plain JVM)', () => {
  it.skipIf(!canCompile)(
    'tools: file types, links, downloads and batches pass every check',
    () => runSelfTest('ToolsSelfTest', PURE_CLASSES),
    180_000,
  );

  it.skipIf(!canCompile)(
    'shared albums: Google Photos and iCloud pass every check',
    () => runSelfTest('AlbumSelfTest', [...PURE_CLASSES, ...ALBUM_CLASSES]),
    240_000,
  );
});
