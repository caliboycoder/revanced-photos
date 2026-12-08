import fs from 'fs/promises';
import { logger } from '../utils/logger.js';
import { DexFormatError } from '../utils/dex.js';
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

export interface PostPatchOptions extends DexRewriteOptions {
  /** Leave out the fixes that need Java, without a warning. */
  skipDexRewrite?: boolean;
}

export interface PostPatchReport {
  fixes: PostPatchFixReport[];
  rewrittenEntries: string[];
  warnings: string[];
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

  const report: PostPatchReport = {
    fixes: [...DEX_FIXES, ...(options.skipDexRewrite ? [] : REWRITE_FIXES)].map((f) => ({
      id: f.id,
      title: f.title,
      dexEntries: [],
      methods: [],
    })),
    rewrittenEntries: [],
    warnings: [],
  };
  const replacements = new Map<string, Buffer>();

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

  if (replacements.size === 0) {
    await fs.copyFile(inputApk, outputApk);
  } else {
    await writeParts(outputApk, replaceZipEntries(input, archive, replacements));
    await verifyRewrittenApk(outputApk, replacements);
    report.rewrittenEntries = [...replacements.keys()];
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

/** Re-reads the written APK and checks every replaced entry round-trips byte for byte. */
async function verifyRewrittenApk(
  apkPath: string,
  replacements: ReadonlyMap<string, Buffer>,
): Promise<void> {
  const output = await fs.readFile(apkPath);
  const archive = parseZip(output);
  for (const [name, expected] of replacements) {
    const entry = archive.entries.find((e) => e.name === name);
    if (!entry || !readZipEntry(output, entry).equals(expected)) {
      throw new PostPatchError(`Verification of ${name} in ${apkPath} failed`);
    }
  }
}
