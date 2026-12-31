import fs from 'fs/promises';
import { logger } from '../utils/logger.js';
import { DexFormatError } from '../utils/dex.js';
import { readManifestInfo } from '../utils/axml.js';
import {
  parseZip,
  readZipEntry,
  replaceZipEntries,
  writeParts,
  ZipFormatError,
} from '../utils/zip.js';
import {
  DexFixResult,
  fixMddConfigNamespace,
  fixMddOwnerPackage,
  fixPhenotypeProviderTrust,
} from './photosDexFixes.js';
import {
  DexRewriteChange,
  DexRewriteError,
  DexRewriteOptions,
  rewriteDexFiles,
} from './dexRewrite.js';
import { checkApkGmsCorePackage } from './gmsCorePackage.js';
import { prepareUpdater, UPDATER_ASSET, UpdaterConfig } from './updater.js';
import { UpdaterBuildOptions } from './updaterBuild.js';

/**
 * Fixes applied to the Morphe output before signing. Each one repairs something the GmsCore
 * package rename breaks and that the patch bundle does not handle.
 */
interface DexFix {
  id: string;
  title: string;
  apply: (dex: Buffer) => DexFixResult;
}

const DEX_FIXES: readonly DexFix[] = [
  {
    id: 'mdd-config-namespace',
    title:
      'On-device ML models (Magic Eraser, Unblur, editor effects): read the model ' +
      'catalogue from the com.google.android.apps.photos configuration',
    apply: fixMddConfigNamespace,
  },
  {
    id: 'mdd-owner-package',
    title:
      "On-device ML models: register Google's model catalogue under the renamed app package " +
      '(Mobile Data Download otherwise drops every group owned by com.google.android.apps.photos)',
    apply: fixMddOwnerPackage,
  },
  {
    id: 'phenotype-provider-trust',
    title:
      "Server-controlled configuration read through GmsCore's Phenotype provider (model " +
      'catalogue, on-device ML): trust GmsCore although it is not a system app',
    apply: fixPhenotypeProviderTrust,
  },
];

/**
 * Fixes that rewrite DEX files with dexlib2 (see dexRewrite.ts). They run after the in-place fixes,
 * on the DEX files those leave behind, and need Java.
 */
interface RewriteFix {
  id: string;
  title: string;
  /** The method this fix changed, when `change` belongs to it. */
  methodOf: (change: DexRewriteChange) => string | undefined;
}

const REWRITE_FIXES: readonly RewriteFix[] = [
  {
    id: 'mdd-model-groups',
    title:
      "On-device ML models: register the model groups Google's servers leave out of the " +
      'configuration GmsCore delivers (Portrait blur, Magic Eraser and Unblur need them)',
    methodOf: (change) => change.populator,
  },
  {
    id: 'editor-feature-gates',
    title:
      'Editor tools: switch on Magic Eraser, Unblur, Face touch-up, Auto Frame and the film ' +
      'effects (Grain, Light leaks), whose rollout switches never reach a GmsCore client, and ' +
      'keep Move off, which does not work there',
    methodOf: (change) => (change.gate || change.dropEffect ? change.in : undefined),
  },
];

export interface PostPatchFixReport {
  id: string;
  title: string;
  dexEntries: string[];
  methods: string[];
  /** Why the fix could not run at all, as opposed to finding nothing to change. */
  skipped?: string;
}

export interface PostPatchOptions extends DexRewriteOptions, UpdaterBuildOptions {
  /** Leave out the fixes that need Java, without a warning. */
  skipDexRewrite?: boolean;
  /**
   * Add the in-app updater (see updater.ts). Without it the APK has no "Check for updates" row; the
   * updater needs to know which repository publishes the updates and which commit this APK is.
   */
  updater?: UpdaterConfig;
  /** Fail instead of warning when the updater cannot be added. */
  requireUpdater?: boolean;
  /** Produces the updater's DEX file instead of compiling src/android. For tests. */
  buildUpdaterDex?: () => Promise<Buffer>;
  /**
   * The GmsCore package the APK has to be wired to (gmsCore.packageName in config.json). When set,
   * the run fails if the Morphe output refers to another one; see gmsCorePackage.ts for why.
   */
  expectGmsCorePackage?: string;
}

export const UPDATER_FIX_ID = 'in-app-updater';
const UPDATER_FIX_TITLE =
  'In-app updates and Pixel settings: a "Check for updates" row in Settings that installs new ' +
  'releases of this project from GitHub, and a "Pixel settings" row below it';

export interface PostPatchReport {
  fixes: PostPatchFixReport[];
  rewrittenEntries: string[];
  warnings: string[];
  /** Version code of the APK, when its manifest could be read. */
  versionCode?: number;
  /** The updater configuration that was asked for, and whether the updater was added. */
  updater?: UpdaterConfig & { applied: boolean };
}

export class PostPatchError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'PostPatchError';
  }
}

const DEX_ENTRY = /^classes\d*\.dex$/;

/**
 * Applies DEX_FIXES to every classesN.dex of `inputApk` and writes the result to `outputApk`.
 * The output is unsigned; sign it afterwards. When nothing needs changing the input is copied.
 */
export async function applyPostPatchFixes(
  inputApk: string,
  outputApk: string,
  options: PostPatchOptions = {},
): Promise<PostPatchReport> {
  const input = await fs.readFile(inputApk);
  let archive;
  try {
    archive = parseZip(input);
  } catch (error) {
    if (error instanceof ZipFormatError) {
      throw new PostPatchError(`${inputApk} is not a readable APK: ${error.message}`);
    }
    throw error;
  }

  const dexEntries = archive.entries.filter((e) => DEX_ENTRY.test(e.name));
  if (dexEntries.length === 0) {
    throw new PostPatchError(`${inputApk} contains no classes*.dex entries`);
  }
  if (options.expectGmsCorePackage !== undefined) {
    const check = checkApkGmsCorePackage(input, options.expectGmsCorePackage);
    if (!check.ok) throw new PostPatchError(check.message);
  }

  const withUpdater = !options.skipDexRewrite && options.updater !== undefined;
  const report: PostPatchReport = {
    fixes: [
      ...[...DEX_FIXES, ...(options.skipDexRewrite ? [] : REWRITE_FIXES)].map((f) => ({
        id: f.id,
        title: f.title,
        dexEntries: [] as string[],
        methods: [] as string[],
      })),
      ...(withUpdater
        ? [{ id: UPDATER_FIX_ID, title: UPDATER_FIX_TITLE, dexEntries: [], methods: [] }]
        : []),
    ],
    rewrittenEntries: [],
    warnings: [],
  };
  const replacements = new Map<string, Buffer>();
  const additions = new Map<string, Buffer>();
  const stored = new Set<string>();

  for (const entry of dexEntries) {
    const dex = readZipEntry(input, entry);
    let changed = false;
    DEX_FIXES.forEach((fix, i) => {
      let result: DexFixResult;
      try {
        result = fix.apply(dex);
      } catch (error) {
        if (!(error instanceof DexFormatError)) throw error;
        report.warnings.push(`${fix.id}: skipped ${entry.name}: ${error.message}`);
        return;
      }
      for (const skipped of result.skippedMethods) {
        report.warnings.push(`${fix.id}: ${entry.name}: left ${skipped} unchanged`);
      }
      if (!result.patched) return;
      changed = true;
      const fixReport = report.fixes[i]!;
      fixReport.dexEntries.push(entry.name);
      fixReport.methods.push(...result.patchedMethods);
    });
    if (changed) replacements.set(entry.name, dex);
  }

  await applyRewriteFixes(
    options,
    new Map(dexEntries.map((e) => [e.name, replacements.get(e.name) ?? readZipEntry(input, e)])),
    report,
    replacements,
  );

  const versionCode = readVersionCode(input, archive);
  if (versionCode !== undefined) report.versionCode = versionCode;
  if (withUpdater) {
    await applyUpdaterFix(
      options,
      input,
      archive,
      new Map(dexEntries.map((e) => [e.name, replacements.get(e.name) ?? readZipEntry(input, e)])),
      report,
      { replacements, additions, stored },
    );
  }

  if (options.updater) {
    report.updater = { ...options.updater, applied: additions.has(UPDATER_ASSET) };
  }

  if (replacements.size === 0 && additions.size === 0) {
    await fs.copyFile(inputApk, outputApk);
  } else {
    await writeParts(
      outputApk,
      replaceZipEntries(input, archive, replacements, { additions, stored }),
    );
    await verifyRewrittenApk(outputApk, replacements, additions, stored);
    report.rewrittenEntries = [...replacements.keys(), ...additions.keys()];
  }

  for (const fix of report.fixes) {
    if (fix.skipped) {
      report.warnings.push(`${fix.id}: skipped. ${fix.skipped}`);
    } else if (fix.methods.length === 0) {
      report.warnings.push(
        `${fix.id}: no matching code found. The fix is not applied to this Google Photos ` +
          'version; its code may have changed.',
      );
    } else {
      logger.info(
        `[postPatchFixes] ${fix.id}: patched ${fix.methods.length} method(s) in ` +
          `${fix.dexEntries.join(', ')}`,
      );
      for (const method of fix.methods) logger.info(`[postPatchFixes]   ${method}`);
    }
  }
  for (const warning of report.warnings) logger.warn(`[postPatchFixes] ${warning}`);
  return report;
}

/**
 * Runs REWRITE_FIXES over `dexFiles`, the DEX files as the in-place fixes left them. Changed files
 * go into `replacements`. A tool failure is reported as a warning, like a fix that finds nothing.
 */
async function applyRewriteFixes(
  options: PostPatchOptions,
  dexFiles: ReadonlyMap<string, Buffer>,
  report: PostPatchReport,
  replacements: Map<string, Buffer>,
): Promise<void> {
  if (options.skipDexRewrite) return;
  const rewriteReports = report.fixes.filter((f) => REWRITE_FIXES.some((r) => r.id === f.id));
  const skip = (reason: string) => {
    for (const fix of rewriteReports) fix.skipped = reason;
  };
  let result;
  try {
    result = await rewriteDexFiles(dexFiles, options);
  } catch (error) {
    if (!(error instanceof DexRewriteError)) throw error;
    skip(error.message);
    return;
  }
  for (const note of result.notes) report.warnings.push(`dex-rewrite: ${note}`);
  for (const [name, data] of result.entries) replacements.set(name, data);
  for (const change of result.changes) {
    for (const rewrite of REWRITE_FIXES) {
      const method = rewrite.methodOf(change);
      if (!method) continue;
      const fixReport = report.fixes.find((f) => f.id === rewrite.id)!;
      if (!fixReport.methods.includes(method)) fixReport.methods.push(method);
      if (!fixReport.dexEntries.includes(change.dex)) fixReport.dexEntries.push(change.dex);
    }
  }
}

/** Re-reads the written APK and checks every replaced and added entry round-trips byte for byte. */
async function verifyRewrittenApk(
  apkPath: string,
  replacements: ReadonlyMap<string, Buffer>,
  additions: ReadonlyMap<string, Buffer> = new Map(),
  stored: ReadonlySet<string> = new Set(),
): Promise<void> {
  const output = await fs.readFile(apkPath);
  const archive = parseZip(output);
  for (const [name, expected] of [...replacements, ...additions]) {
    const entry = archive.entries.find((e) => e.name === name);
    if (!entry || !readZipEntry(output, entry).equals(expected)) {
      throw new PostPatchError(`Verification of ${name} in ${apkPath} failed`);
    }
    if (stored.has(name) && entry.method !== 0) {
      throw new PostPatchError(`${name} in ${apkPath} should be stored uncompressed`);
    }
  }
}

/** Adds the in-app updater (see updater.ts), or records why it was left out. */
async function applyUpdaterFix(
  options: PostPatchOptions,
  input: Buffer,
  archive: ReturnType<typeof parseZip>,
  dexFiles: ReadonlyMap<string, Buffer>,
  report: PostPatchReport,
  edits: {
    replacements: Map<string, Buffer>;
    additions: Map<string, Buffer>;
    stored: Set<string>;
  },
): Promise<void> {
  const fixReport = report.fixes.find((f) => f.id === UPDATER_FIX_ID)!;
  const read = (name: string): Buffer => {
    const entry = archive.entries.find((e) => e.name === name);
    if (!entry) throw new PostPatchError(`The APK has no ${name}`);
    return readZipEntry(input, entry);
  };
  const outcome = await prepareUpdater({
    config: options.updater!,
    manifest: edits.replacements.get('AndroidManifest.xml') ?? read('AndroidManifest.xml'),
    arsc: edits.replacements.get('resources.arsc') ?? read('resources.arsc'),
    dexFiles,
    options,
    ...(options.buildUpdaterDex ? { buildDex: options.buildUpdaterDex } : {}),
  });
  for (const note of outcome.notes) report.warnings.push(`${UPDATER_FIX_ID}: ${note}`);
  if (!outcome.edits) {
    const reason = outcome.skipped ?? 'unknown reason';
    if (options.requireUpdater) {
      throw new PostPatchError(`The in-app updater could not be added: ${reason}`);
    }
    fixReport.skipped = reason;
    return;
  }
  for (const [name, data] of outcome.edits.replacements) edits.replacements.set(name, data);
  for (const [name, data] of outcome.edits.additions) edits.additions.set(name, data);
  for (const name of outcome.edits.stored) edits.stored.add(name);
  fixReport.methods.push(...outcome.methods);
  fixReport.dexEntries.push(...outcome.dexEntries);
}

/** The version code in the APK's binary manifest, or undefined when it cannot be read. */
function readVersionCode(input: Buffer, archive: ReturnType<typeof parseZip>): number | undefined {
  const entry = archive.entries.find((e) => e.name === 'AndroidManifest.xml');
  if (!entry) return undefined;
  try {
    return readManifestInfo(readZipEntry(input, entry)).versionCode;
  } catch {
    return undefined;
  }
}
