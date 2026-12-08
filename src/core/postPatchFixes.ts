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

export interface PostPatchFixReport {
  id: string;
  title: string;
  dexEntries: string[];
  methods: string[];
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
    fixes: DEX_FIXES.map((f) => ({ id: f.id, title: f.title, dexEntries: [], methods: [] })),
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

  if (replacements.size === 0) {
    await fs.copyFile(inputApk, outputApk);
  } else {
    await writeParts(outputApk, replaceZipEntries(input, archive, replacements));
    await verifyRewrittenApk(outputApk, replacements);
    report.rewrittenEntries = [...replacements.keys()];
  }

  for (const fix of report.fixes) {
    if (fix.methods.length === 0) {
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
