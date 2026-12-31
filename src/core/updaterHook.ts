import fs from 'fs/promises';
import os from 'os';
import path from 'path';
import { fileURLToPath } from 'url';
import {
  assertValidDex,
  DEFAULT_MORPHE_CLI_JAR,
  DexRewriteError,
  DexRewriteOptions,
  EXIT_NOTHING_MATCHED,
  parseToolOutput,
  run,
  TAIL_CHARS,
} from './dexRewrite.js';

/**
 * Puts the "Check for updates" and "Pixel settings" rows into the Settings screen of Photos. The edit is
 * done by src/java/SettingsUpdateEntry.java with dexlib2; see that file for what it changes and how it
 * finds the code.
 */

/** Source file of the dexlib2 tool, run with the Java source launcher. */
export const HOOK_TOOL = fileURLToPath(
  new URL('../../src/java/SettingsUpdateEntry.java', import.meta.url),
);

export interface SettingsHookArgs {
  /** Type descriptor of the activity the first row opens, for example `Ldev/foo/Updater;`. */
  activityType: string;
  /** Type descriptor of the developer-only activity whose row is reused. */
  oldActivityType: string;
  /** Resource ids: the row's title, its current icon and the icon to use instead. */
  titleRes: number;
  iconRes: number;
  newIconRes: number;
  /** The row below it: the activity it opens, and the ids of its title string and its icon. */
  secondActivityType: string;
  secondTitleRes: number;
  secondIconRes: number;
}

export interface SettingsHookChange {
  /** Static initializer that builds the row. */
  row?: string;
  /** Method that starts the activity of the row. */
  handler?: string;
  /** Method that lists the row, where the null check in front of it was removed. */
  guard?: string;
  /** Method that adds both rows to the list. */
  listing?: string;
  /** Method that sends the destination of the second row to its activity. */
  dispatch?: string;
  dex: string;
}

export interface SettingsHookResult {
  patched: boolean;
  changes: SettingsHookChange[];
  notes: string[];
  /** Rewritten DEX files by entry name. */
  entries: Map<string, Buffer>;
}

/**
 * Runs the tool over `dexFiles` (entry name to bytes). Returns `patched: false` when the Settings code
 * of this Photos build does not look as expected; the tool then writes nothing. Throws DexRewriteError
 * when Java or the JAR is missing or the tool fails.
 */
export async function hookSettingsEntry(
  dexFiles: ReadonlyMap<string, Buffer>,
  args: SettingsHookArgs,
  options: DexRewriteOptions = {},
): Promise<SettingsHookResult> {
  const jar = options.morpheCliJar ?? DEFAULT_MORPHE_CLI_JAR;
  try {
    await fs.access(jar);
  } catch {
    throw new DexRewriteError(
      `${jar} not found. It provides dexlib2; run the build once to download it.`,
    );
  }
  const names = [...dexFiles.keys()];
  if (names.length === 0) throw new DexRewriteError('No DEX files to rewrite');
  const badName = names.find((name) => !/^classes\d*\.dex$/.test(name));
  if (badName) throw new DexRewriteError(`Not a DEX entry name: ${badName}`);

  const work = await fs.mkdtemp(path.join(os.tmpdir(), 'settings-hook-'));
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
    const result = await run(
      options.javaBinary ?? 'java',
      [
        '-cp',
        jar,
        HOOK_TOOL,
        '--out',
        outDir,
        '--activity',
        args.activityType,
        '--old-activity',
        args.oldActivityType,
        '--title-res',
        String(args.titleRes),
        '--icon-res',
        String(args.iconRes),
        '--new-icon-res',
        String(args.newIconRes),
        '--second-activity',
        args.secondActivityType,
        '--second-title-res',
        String(args.secondTitleRes),
        '--second-icon-res',
        String(args.secondIconRes),
        ...inputs,
      ],
      options.timeoutMs ?? 10 * 60 * 1000,
    );
    if (result.code !== 0 && result.code !== EXIT_NOTHING_MATCHED) {
      throw new DexRewriteError(
        `${HOOK_TOOL} exited with code ${result.code}. Does the Java installation include the compiler ` +
          `(a JDK, not only a JRE)?\n${result.stderr.slice(-TAIL_CHARS)}`,
      );
    }
    const output = parseToolOutput<SettingsHookChange>(result.stdout);
    if (result.code === EXIT_NOTHING_MATCHED || !output.patched) {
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
