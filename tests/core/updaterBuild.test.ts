import { describe, it, expect, afterEach, beforeEach } from 'vitest';
import fs from 'fs';
import fsp from 'fs/promises';
import os from 'os';
import path from 'path';
import { spawnSync } from 'child_process';
import {
  ANDROID_PLATFORM,
  buildUpdaterDex,
  DEFAULT_TOOLS_DIR,
  R8,
  resolveUpdaterToolchain,
  UpdaterBuildError,
} from '../../src/core/updaterBuild.js';
import { readDexHeader, findStringIndex } from '../../src/utils/dex.js';
import { adler32 } from '../../src/utils/dexPatch.js';

let dir: string;
beforeEach(async () => {
  dir = await fsp.mkdtemp(path.join(os.tmpdir(), 'updater-build-'));
});
afterEach(async () => {
  await fsp.rm(dir, { recursive: true, force: true });
});

describe('resolveUpdaterToolchain', () => {
  it('uses the files it is given and does not download', async () => {
    const androidJar = path.join(dir, 'a.jar');
    const r8Jar = path.join(dir, 'r.jar');
    await fsp.writeFile(androidJar, 'x');
    await fsp.writeFile(r8Jar, 'y');
    const result = await resolveUpdaterToolchain({
      androidJar,
      r8Jar,
      toolsDir: dir,
      download: () => Promise.reject(new Error('must not download')),
    });
    expect(result).toEqual({ androidJar, r8Jar });
  });

  it('names a given file that does not exist', async () => {
    await expect(
      resolveUpdaterToolchain({ androidJar: path.join(dir, 'missing.jar'), toolsDir: dir }),
    ).rejects.toThrow(/ANDROID_JAR points to .*missing\.jar/);
  });

  it('rejects a download that does not have the pinned SHA-256 and keeps nothing', async () => {
    const urls: string[] = [];
    await expect(
      resolveUpdaterToolchain({
        toolsDir: dir,
        download: async (url, destination) => {
          urls.push(url);
          await fsp.writeFile(destination, 'not the real file');
        },
      }),
    ).rejects.toThrow(UpdaterBuildError);
    expect(urls).toEqual([ANDROID_PLATFORM.url]);
    expect(await fsp.readdir(dir)).toEqual([]);
  });

  it('reports a failed download as a build error', async () => {
    await expect(
      resolveUpdaterToolchain({
        toolsDir: dir,
        download: () => Promise.reject(new Error('HTTP 503')),
      }),
    ).rejects.toThrow(/Could not download .*HTTP 503/);
  });

  it('pins both downloads to hashes', () => {
    expect(ANDROID_PLATFORM.sha256).toMatch(/^[0-9a-f]{64}$/);
    expect(R8.sha256).toMatch(/^[0-9a-f]{64}$/);
    expect(ANDROID_PLATFORM.url.startsWith('https://dl.google.com/')).toBe(true);
    expect(R8.url.startsWith('https://dl.google.com/')).toBe(true);
  });
});

/** The full build needs a JDK and the two downloads, which only a machine that has built before has. */
const toolchainReady =
  spawnSync('javac', ['-version']).status === 0 &&
  fs.existsSync(path.join(DEFAULT_TOOLS_DIR, ANDROID_PLATFORM.cacheName)) &&
  fs.existsSync(path.join(DEFAULT_TOOLS_DIR, R8.cacheName));

describe('buildUpdaterDex', () => {
  it.skipIf(!toolchainReady)(
    'compiles the updater into one valid DEX file that has its activity',
    async () => {
      const dex = await buildUpdaterDex();
      const header = readDexHeader(dex);
      expect(dex.readUInt32LE(8)).toBe(adler32(dex.subarray(12)));
      expect(
        findStringIndex(dex, header, 'Ldev/revancedphotos/updater/UpdateActivity;'),
      ).toBeGreaterThan(-1);
      expect(
        findStringIndex(dex, header, 'Ldev/revancedphotos/updater/UpdateLogic;'),
      ).toBeGreaterThan(-1);
      // Building the same sources twice gives the same bytes.
      expect((await buildUpdaterDex()).equals(dex)).toBe(true);
    },
    180_000,
  );

  it('reports a source directory without sources', async () => {
    await fsp.mkdir(path.join(dir, 'dev'));
    await expect(
      buildUpdaterDex({
        sourceDir: dir,
        androidJar: process.execPath,
        r8Jar: process.execPath,
      }),
    ).rejects.toThrow(/No updater sources/);
  });
});
