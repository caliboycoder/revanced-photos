import { createHash } from 'crypto';
import { spawn } from 'child_process';
import fs from 'fs/promises';
import os from 'os';
import path from 'path';
import { fileURLToPath } from 'url';
import { parseZip, readZipEntry } from '../utils/zip.js';

/**
 * Builds the in-app updater (src/android/dev/revancedphotos/updater/*.java) into a DEX file that
 * the pipeline adds to the APK. Plain Java against the Android framework, compiled with javac and
 * converted with D8, so it needs a JDK and two files that are not part of it: android.jar (the
 * framework API to compile against) and R8's JAR (which contains D8). Both are downloaded once into
 * tools/ and checked against the hashes below, so every machine builds the DEX with the same tools.
 */

/** Directory of the updater's Java sources. */
export const UPDATER_SOURCE_DIR = fileURLToPath(new URL('../../src/android', import.meta.url));
export const DEFAULT_TOOLS_DIR = fileURLToPath(new URL('../../tools', import.meta.url));

/** Android SDK Platform 35: the framework API the updater is compiled against. */
export const ANDROID_PLATFORM = {
  url: 'https://dl.google.com/android/repository/platform-35_r02.zip',
  sha256: '0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0',
  entry: 'android-35/android.jar',
  cacheName: 'android-35.jar',
} as const;

/** R8 from Google's Maven repository; its JAR contains D8. */
export const R8 = {
  url: 'https://dl.google.com/dl/android/maven2/com/android/tools/r8/9.6.1/r8-9.6.1.jar',
  sha256: '1067d4bb884a065f7a73119e8adbfecfe260d5c53018a4cb4f2592061cbf62a2',
  cacheName: 'r8-9.6.1.jar',
} as const;

/** Lowest Android version the updater runs on, the minSdk of Google Photos. */
export const MIN_API = 24;

export class UpdaterBuildError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'UpdaterBuildError';
  }
}

export interface UpdaterBuildOptions {
  /** Where android.jar and the R8 JAR are cached. Default: tools/. */
  toolsDir?: string;
  /** Use this android.jar instead of the pinned platform. Also read from ANDROID_JAR. */
  androidJar?: string;
  /** Use this R8 JAR instead of the pinned one. Also read from R8_JAR. */
  r8Jar?: string;
  /** `javac` and `java` launchers. Default: from PATH. */
  javacBinary?: string;
  javaBinary?: string;
  /** Default: the repository's src/android. */
  sourceDir?: string;
  timeoutMs?: number;
  /** Downloads `url` to `destination`. Replaceable for tests. */
  download?: (url: string, destination: string) => Promise<void>;
}

/** The files a build needs, found in tools/ or downloaded into it. */
export async function resolveUpdaterToolchain(
  options: UpdaterBuildOptions = {},
): Promise<{ androidJar: string; r8Jar: string }> {
  const toolsDir = options.toolsDir ?? DEFAULT_TOOLS_DIR;
  const download = options.download ?? downloadFile;
  const override = (value: string | undefined): string | undefined => (value ? value : undefined);

  let androidJar = override(options.androidJar ?? process.env.ANDROID_JAR);
  if (!androidJar) {
    androidJar = path.join(toolsDir, ANDROID_PLATFORM.cacheName);
    if (!(await hasHash(androidJar, ANDROID_PLATFORM.sha256))) {
      const archive = path.join(toolsDir, 'platform-35_r02.zip');
      await fetchChecked(ANDROID_PLATFORM.url, archive, ANDROID_PLATFORM.sha256, download);
      try {
        const buf = await fs.readFile(archive);
        const zip = parseZip(buf);
        const entry = zip.entries.find((e) => e.name === ANDROID_PLATFORM.entry);
        if (!entry)
          throw new UpdaterBuildError(`${ANDROID_PLATFORM.entry} is not in the platform archive`);
        await fs.writeFile(androidJar, readZipEntry(buf, entry));
      } finally {
        await fs.rm(archive, { force: true });
      }
    }
  } else {
    await requireFile(androidJar, 'ANDROID_JAR');
  }

  let r8Jar = override(options.r8Jar ?? process.env.R8_JAR);
  if (!r8Jar) {
    r8Jar = path.join(toolsDir, R8.cacheName);
    if (!(await hasHash(r8Jar, R8.sha256))) await fetchChecked(R8.url, r8Jar, R8.sha256, download);
  } else {
    await requireFile(r8Jar, 'R8_JAR');
  }
  return { androidJar, r8Jar };
}

/** Compiles the updater and returns its classes.dex. */
export async function buildUpdaterDex(options: UpdaterBuildOptions = {}): Promise<Buffer> {
  const { androidJar, r8Jar } = await resolveUpdaterToolchain(options);
  const sourceDir = options.sourceDir ?? UPDATER_SOURCE_DIR;
  const timeoutMs = options.timeoutMs ?? 5 * 60 * 1000;
  const sources = (await listFiles(path.join(sourceDir, 'dev')))
    .filter((file) => file.endsWith('.java'))
    .sort();
  if (sources.length === 0) throw new UpdaterBuildError(`No updater sources found in ${sourceDir}`);

  const work = await fs.mkdtemp(path.join(os.tmpdir(), 'updater-dex-'));
  try {
    const classes = path.join(work, 'classes');
    const out = path.join(work, 'dex');
    await fs.mkdir(classes);
    await fs.mkdir(out);
    const javac = await exec(
      options.javacBinary ?? 'javac',
      [
        '--release',
        '8',
        '-Xlint:-options',
        '-encoding',
        'UTF-8',
        '-cp',
        androidJar,
        '-d',
        classes,
        ...sources,
      ],
      timeoutMs,
    );
    if (javac.code !== 0) {
      throw new UpdaterBuildError(`javac failed:\n${(javac.stderr || javac.stdout).slice(-3000)}`);
    }
    const classFiles = (await listFiles(classes)).filter((f) => f.endsWith('.class')).sort();
    const d8 = await exec(
      options.javaBinary ?? 'java',
      [
        '-cp',
        r8Jar,
        'com.android.tools.r8.D8',
        '--release',
        '--min-api',
        String(MIN_API),
        '--lib',
        androidJar,
        '--output',
        out,
        ...classFiles,
      ],
      timeoutMs,
    );
    if (d8.code !== 0) {
      throw new UpdaterBuildError(`D8 failed:\n${(d8.stderr || d8.stdout).slice(-3000)}`);
    }
    const dexFiles = (await fs.readdir(out)).filter((f) => f.endsWith('.dex'));
    if (dexFiles.length !== 1 || dexFiles[0] !== 'classes.dex') {
      throw new UpdaterBuildError(
        `D8 wrote ${dexFiles.join(', ') || 'no DEX file'}; expected classes.dex`,
      );
    }
    return await fs.readFile(path.join(out, 'classes.dex'));
  } finally {
    await fs.rm(work, { recursive: true, force: true });
  }
}

async function listFiles(dir: string): Promise<string[]> {
  const result: string[] = [];
  for (const entry of await fs.readdir(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) result.push(...(await listFiles(full)));
    else result.push(full);
  }
  return result;
}

async function requireFile(file: string, label: string): Promise<void> {
  try {
    await fs.access(file);
  } catch {
    throw new UpdaterBuildError(`${label} points to ${file}, which does not exist`);
  }
}

async function sha256Of(file: string): Promise<string | undefined> {
  try {
    return createHash('sha256')
      .update(await fs.readFile(file))
      .digest('hex');
  } catch {
    return undefined;
  }
}

async function hasHash(file: string, sha256: string): Promise<boolean> {
  return (await sha256Of(file)) === sha256;
}

/** Downloads to a temporary name, checks the hash, then moves the file into place. */
async function fetchChecked(
  url: string,
  destination: string,
  sha256: string,
  download: (url: string, destination: string) => Promise<void>,
): Promise<void> {
  await fs.mkdir(path.dirname(destination), { recursive: true });
  const part = `${destination}.part`;
  try {
    await download(url, part);
    const actual = await sha256Of(part);
    if (actual !== sha256) {
      throw new UpdaterBuildError(
        `${url} does not have the expected SHA-256 (expected ${sha256}, got ${actual ?? 'nothing'})`,
      );
    }
    await fs.rename(part, destination);
  } catch (error) {
    await fs.rm(part, { force: true });
    if (error instanceof UpdaterBuildError) throw error;
    throw new UpdaterBuildError(`Could not download ${url}: ${(error as Error).message}`);
  }
}

async function downloadFile(url: string, destination: string): Promise<void> {
  const response = await fetch(url);
  if (!response.ok || !response.body) throw new Error(`HTTP ${response.status}`);
  await fs.writeFile(destination, Buffer.from(await response.arrayBuffer()));
}

function exec(
  command: string,
  args: readonly string[],
  timeoutMs: number,
): Promise<{ code: number; stdout: string; stderr: string }> {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { stdio: ['ignore', 'pipe', 'pipe'] });
    let stdout = '';
    let stderr = '';
    const timer = setTimeout(() => child.kill('SIGKILL'), timeoutMs);
    child.stdout.on('data', (chunk: Buffer) => (stdout += chunk.toString('utf8')));
    child.stderr.on('data', (chunk: Buffer) => (stderr += chunk.toString('utf8')));
    child.on('error', (error: NodeJS.ErrnoException) => {
      clearTimeout(timer);
      reject(
        new UpdaterBuildError(
          error.code === 'ENOENT'
            ? `${command} was not found. Install a JDK 17 or newer (a JRE has no javac).`
            : `Could not start ${command}: ${error.message}`,
        ),
      );
    });
    child.on('close', (code) => {
      clearTimeout(timer);
      resolve({ code: code ?? -1, stdout, stderr });
    });
  });
}
