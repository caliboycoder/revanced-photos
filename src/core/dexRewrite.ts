import { spawn } from 'child_process';
import fs from 'fs/promises';
import os from 'os';
import path from 'path';
import { fileURLToPath } from 'url';
import { adler32, isValidDex } from '../utils/dexPatch.js';

/**
 * Photos code changes that need new methods and classes, which the same-size edits in
 * photosDexFixes.ts cannot make. They are done by src/java/MddModelDefaults.java with dexlib2
 * (the library bundled in the Morphe CLI JAR), so they need a JDK. See that file for the details.
 */

/** Source file of the dexlib2 tool, run with the Java source launcher. */
export const REWRITE_TOOL = fileURLToPath(
  new URL('../../src/java/MddModelDefaults.java', import.meta.url),
);

/** The Morphe CLI JAR the pipeline downloads into tools/. It bundles dexlib2 and smali. */
export const DEFAULT_MORPHE_CLI_JAR = fileURLToPath(
  new URL('../../tools/morphe-cli.jar', import.meta.url),
);

/**
 * On-device model groups that Photos ships a default for but that GmsCore never delivers: the
 * configuration Google serves to a patched app leaves them out. Without them Portrait blur asks to
 * install its models again and again and Magic Eraser cannot start.
 */
export const MODEL_GROUPS: readonly string[] = [
  'portrait_segmenter',
  'portrait_preprocessed_image',
  'landscape_preprocessed2_image',
  'sky_preprocessed3_image',
  'preprocessed6_image',
  'preprocessed7_image',
  'photos_landscape_enhance_video',
  'buttercup',
  'ninjask',
  'foreground_object_segmentation',
];

/**
 * Editor features that Google's servers switch on for every user but whose switches never reach a
 * GmsCore client. Each name is a `debug.photos.*` switch (or `debug.enable_*`) in Photos 8.3.0:
 * - Magic Eraser (`magic_eraser_on_3gb_devices`) and Unblur (`p_editr.unblur`, `p_editr.unblr_all`).
 * - Face touch-up (`enable_face_retouch`). Needs the `face_retouch` model group.
 * - Film effects Grain and Light leaks (`enable_enchilada_texture_effects_in_adjust_tab`), shown in the Adjust tab.
 * - Magic Editor for devices outside the Pixel line (`udon_expansion_metered`, the switch named for the
 *   Magic Editor expansion). It adds Auto Frame and also Move; see DROPPED_EFFECTS.
 */
export const FORCED_GATES: readonly string[] = [
  'debug.photos.magic_eraser_on_3gb_devices',
  'debug.photos.p_editr.unblur',
  'debug.photos.p_editr.unblr_all',
  'debug.photos.enable_face_retouch',
  'debug.enable_enchilada_texture_effects_in_adjust_tab',
  'debug.photos.udon_expansion_metered',
];
/**
 * Editor effects removed from the set of supported effects again. They share the Magic Editor switch with Auto
 * Frame but do not work on this client: Move runs for about 90 seconds on the CPU and then fails with an
 * exception, and Tweak has no screen of its own.
 */
export const DROPPED_EFFECTS: readonly string[] = ['MOVE', 'TWEAK'];
export interface DexRewriteChange {
  /** Feature switch that was forced on. */
  gate?: string;
  /** Editor effect that was removed from the supported set, for example `MOVE`. */
  dropEffect?: string;
  /** Method whose code changed, for example `Lfoo;-><clinit>`. */
  in?: string;
  /** Populator that now falls back to the compiled model-group defaults. */
  populator?: string;
  groups?: string[];
  flagIds?: string[];
  /** DEX file the change is in. */
  dex: string;
}

export interface DexRewriteResult {
  patched: boolean;
  changes: DexRewriteChange[];
  /** Why parts of the rewrite were skipped. */
  notes: string[];
  /** Rewritten DEX files by entry name. */
  entries: Map<string, Buffer>;
}

export interface DexRewriteOptions {
  /** JAR that provides dexlib2 and smali. Default: tools/morphe-cli.jar. */
  morpheCliJar?: string;
  /** Java launcher. Default: `java` from PATH. */
  javaBinary?: string;
  /** Default: all MODEL_GROUPS. */
  groups?: readonly string[];
  /** Default: all FORCED_GATES. */
  forceTrue?: readonly string[];
  /** Default: all DROPPED_EFFECTS. */
  dropEffects?: readonly string[];
  /** The tool normally takes 10 to 20 seconds. Default: 10 minutes. */
  timeoutMs?: number;
}

export class DexRewriteError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'DexRewriteError';
  }
}

export const EXIT_NOTHING_MATCHED = 3;
export const TAIL_CHARS = 2000;

interface ToolOutput<Change = DexRewriteChange> {
  patched: boolean;
  changes: Change[];
  notes: string[];
}

/**
 * Runs the dexlib2 tool over `dexFiles` (entry name to bytes) and returns the files it changed.
 * Throws DexRewriteError when Java or the JAR is missing, the tool fails, or it writes a file that
 * is not a valid DEX. Returns `patched: false` when the code it targets is not in this Photos build.
 */
export async function rewriteDexFiles(
  dexFiles: ReadonlyMap<string, Buffer>,
  options: DexRewriteOptions = {},
): Promise<DexRewriteResult> {
  const jar = options.morpheCliJar ?? DEFAULT_MORPHE_CLI_JAR;
  try {
    await fs.access(jar);
  } catch {
    throw new DexRewriteError(
      `${jar} not found. It provides dexlib2; run the build once to download it.`,
    );
  }
  const names = [...dexFiles.keys()];
  const badName = names.find((name) => !/^classes\d*\.dex$/.test(name));
  if (badName) throw new DexRewriteError(`Not a DEX entry name: ${badName}`);
  if (names.length === 0) throw new DexRewriteError('No DEX files to rewrite');

  const work = await fs.mkdtemp(path.join(os.tmpdir(), 'dex-rewrite-'));
  try {
    const inDir = path.join(work, 'in');
    const outDir = path.join(work, 'out');
    await fs.mkdir(inDir);
    const inputs: string[] = [];
    for (const [name, data] of dexFiles) {
      const file = path.join(inDir, name);
      await fs.writeFile(file, data);
      inputs.push(file);
    }
    const args = [
      '-cp',
      jar,
      REWRITE_TOOL,
      '--out',
      outDir,
      '--groups',
      (options.groups ?? MODEL_GROUPS).join(','),
      '--force-true',
      (options.forceTrue ?? FORCED_GATES).join(','),
      ...dropArgs(options.dropEffects ?? DROPPED_EFFECTS),
      ...inputs,
    ];
    const { code, stdout, stderr } = await run(
      options.javaBinary ?? 'java',
      args,
      options.timeoutMs ?? 10 * 60 * 1000,
    );
    if (code !== 0 && code !== EXIT_NOTHING_MATCHED) {
      throw new DexRewriteError(
        `${REWRITE_TOOL} exited with code ${code}. Does the Java installation include the compiler ` +
          `(a JDK, not only a JRE)?\n${stderr.slice(-TAIL_CHARS)}`,
      );
    }
    const output = parseToolOutput(stdout);
    if (code === EXIT_NOTHING_MATCHED || !output.patched) {
      return { patched: false, changes: [], notes: output.notes, entries: new Map() };
    }

    const entries = new Map<string, Buffer>();
    for (const name of await fs.readdir(outDir)) {
      if (!dexFiles.has(name)) throw new DexRewriteError(`Unexpected output file ${name}`);
      const data = await fs.readFile(path.join(outDir, name));
      assertValidDex(name, data);
      entries.set(name, data);
    }
    if (entries.size === 0)
      throw new DexRewriteError('The tool reported changes but wrote no files');
    return { patched: true, changes: output.changes, notes: output.notes, entries };
  } finally {
    await fs.rm(work, { recursive: true, force: true });
  }
}

function dropArgs(effects: readonly string[]): string[] {
  return effects.length > 0 ? ['--drop-effects', effects.join(',')] : [];
}

/** Runs a Java tool and collects its output. Used by every dexlib2 tool of the pipeline. */
export function run(
  command: string,
  args: readonly string[],
  timeoutMs: number,
): Promise<{ code: number; stdout: string; stderr: string }> {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { stdio: ['ignore', 'pipe', 'pipe'] });
    let stdout = '';
    let stderr = '';
    let timedOut = false;
    const timer = setTimeout(() => {
      timedOut = true;
      child.kill('SIGKILL');
    }, timeoutMs);
    child.stdout.on('data', (chunk: Buffer) => (stdout += chunk.toString('utf8')));
    child.stderr.on('data', (chunk: Buffer) => (stderr += chunk.toString('utf8')));
    child.on('error', (error: NodeJS.ErrnoException) => {
      clearTimeout(timer);
      reject(
        new DexRewriteError(
          error.code === 'ENOENT'
            ? `Java was not found (${command}). Install a JDK 17 or newer.`
            : `Could not start ${command}: ${error.message}`,
        ),
      );
    });
    child.on('close', (code) => {
      clearTimeout(timer);
      if (timedOut) {
        reject(new DexRewriteError(`${command} did not finish within ${timeoutMs / 1000} s`));
      } else {
        resolve({ code: code ?? -1, stdout, stderr });
      }
    });
  });
}

/** Reads the one-line JSON result a dexlib2 tool prints last. */
export function parseToolOutput<Change = DexRewriteChange>(stdout: string): ToolOutput<Change> {
  const line = stdout
    .split('\n')
    .map((l) => l.trim())
    .filter((l) => l.startsWith('{'))
    .pop();
  if (!line) throw new DexRewriteError(`The tool printed no result:\n${stdout.slice(-TAIL_CHARS)}`);
  let parsed: unknown;
  try {
    parsed = JSON.parse(line);
  } catch {
    throw new DexRewriteError(`The tool printed an unreadable result: ${line.slice(0, 500)}`);
  }
  const value = parsed as Partial<ToolOutput<Change>>;
  if (typeof value.patched !== 'boolean' || !Array.isArray(value.changes)) {
    throw new DexRewriteError(`The tool printed an unexpected result: ${line.slice(0, 500)}`);
  }
  return { patched: value.patched, changes: value.changes, notes: value.notes ?? [] };
}

/** Throws when a DEX file written by a tool does not parse or fails its checksum. */
export function assertValidDex(name: string, data: Buffer): void {
  if (!isValidDex(data) || data.readUInt32LE(8) !== adler32(data.subarray(12))) {
    throw new DexRewriteError(`${name} written by the tool is not a valid DEX file`);
  }
}
