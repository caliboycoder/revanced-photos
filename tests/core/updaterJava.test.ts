import { describe, it, expect } from 'vitest';
import fs from 'fs/promises';
import os from 'os';
import path from 'path';
import { spawnSync } from 'child_process';

/**
 * The parts of the updater that need no Android classes (ordering of builds, URL rules, the HTTP
 * client with its redirect and checksum handling) are tested on a plain JVM against a local server by
 * src/android/test/UpdaterSelfTest.java. This runs that program.
 */
const SOURCES = path.join(__dirname, '..', '..', 'src', 'android');
const canCompile = spawnSync('javac', ['-version']).status === 0;

describe('updater self-test (plain JVM)', () => {
  it.skipIf(!canCompile)(
    'passes every check',
    async () => {
      const out = await fs.mkdtemp(path.join(os.tmpdir(), 'updater-selftest-'));
      try {
        const updater = path.join(SOURCES, 'dev', 'revancedphotos', 'updater');
        const compile = spawnSync(
          'javac',
          [
            '--release',
            '8',
            '-Xlint:-options',
            '-d',
            out,
            path.join(updater, 'UpdateLogic.java'),
            path.join(updater, 'Http.java'),
            path.join(SOURCES, 'test', 'UpdaterSelfTest.java'),
          ],
          { encoding: 'utf8' },
        );
        expect(compile.stderr).toBe('');
        expect(compile.status).toBe(0);
        const run = spawnSync('java', ['-cp', out, 'dev.revancedphotos.updater.UpdaterSelfTest'], {
          encoding: 'utf8',
          timeout: 60_000,
        });
        expect(run.stdout.trim()).toMatch(/^OK \d+$/);
        expect(run.status).toBe(0);
      } finally {
        await fs.rm(out, { recursive: true, force: true });
      }
    },
    120_000,
  );
});
