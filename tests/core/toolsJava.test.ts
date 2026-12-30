import { describe, it, expect } from 'vitest';
import fs from 'fs/promises';
import os from 'os';
import path from 'path';
import { spawnSync } from 'child_process';

/**
 * The parts of the Pixel tools that need no Android classes (file types and names, pasted links, batching
 * for the hand-off to Photos, the downloader and the batch runner) are tested on a plain JVM against a
 * local server by src/android/test/ToolsSelfTest.java. This runs that program.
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
  'Downloader',
  'Batch',
];
const canCompile = spawnSync('javac', ['-version']).status === 0;
describe('Pixel tools self-test (plain JVM)', () => {
  it.skipIf(!canCompile)(
    'passes every check',
    async () => {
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
            ...PURE_CLASSES.map((name) => path.join(tools, `${name}.java`)),
            path.join(SOURCES, 'test', 'ToolsSelfTest.java'),
          ],
          { encoding: 'utf8' },
        );
        expect(compile.stderr).toBe('');
        expect(compile.status).toBe(0);
        const run = spawnSync(
          'java',
          ['-Dfile.encoding=UTF-8', '-cp', out, 'dev.revancedphotos.pixeltools.ToolsSelfTest'],
          { encoding: 'utf8', timeout: 90_000 },
        );
        expect(run.stdout.trim()).toMatch(/^OK \d+$/);
        expect(run.status).toBe(0);
      } finally {
        await fs.rm(out, { recursive: true, force: true });
      }
    },
    180_000,
  );
});
