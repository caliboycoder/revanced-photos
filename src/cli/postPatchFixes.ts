import fs from 'fs/promises';
import { applyPostPatchFixes, PostPatchOptions } from '../core/postPatchFixes.js';
import { resolveUpdaterConfig } from '../core/updaterConfig.js';
import { logger } from '../utils/logger.js';

/**
 * Command-line entry point used by build.ps1:
 *
 *   node dist/cli/postPatchFixes.js <input.apk> <output.apk> [--report <report.json>]
 *       [--morphe-cli-jar <morphe-cli.jar>] [--updater] [--updater-repository <owner/name>]
 *       [--updater-commit-time <unix-seconds>] [--updater-tag <tag>] [--require-updater]
 *       [--expect-gms-package <package>]
 *
 * --expect-gms-package fails the run when the Morphe output is wired to another GmsCore package
 * (see src/core/gmsCorePackage.ts); build.ps1 passes gmsCore.packageName from config.json.
 * --updater adds the in-app "Check for updates" (see src/core/updater.ts). The repository and commit
 * time default to the GitHub origin and the HEAD commit of the working directory.
 */
async function main(argv: string[]): Promise<number> {
  const positional: string[] = [];
  let reportPath: string | undefined;
  const options: PostPatchOptions = {};
  let withUpdater = false;
  let updaterRepository: string | undefined;
  let updaterCommitTime: string | undefined;
  let updaterTag: string | undefined;
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i]!;
    if (arg === '--report') {
      reportPath = argv[++i];
      if (!reportPath) {
        logger.error('--report needs a file path');
        return 2;
      }
    } else if (arg === '--morphe-cli-jar') {
      const jar = argv[++i];
      if (!jar) {
        logger.error('--morphe-cli-jar needs a file path');
        return 2;
      }
      options.morpheCliJar = jar;
    } else if (arg === '--expect-gms-package') {
      const value = argv[++i];
      if (!value) {
        logger.error('--expect-gms-package needs a package name');
        return 2;
      }
      options.expectGmsCorePackage = value;
    } else if (arg === '--updater') {
      withUpdater = true;
    } else if (arg === '--require-updater') {
      withUpdater = true;
      options.requireUpdater = true;
    } else if (
      arg === '--updater-repository' ||
      arg === '--updater-commit-time' ||
      arg === '--updater-tag'
    ) {
      const value = argv[++i];
      if (!value) {
        logger.error(`${arg} needs a value`);
        return 2;
      }
      withUpdater = true;
      if (arg === '--updater-repository') updaterRepository = value;
      else if (arg === '--updater-commit-time') updaterCommitTime = value;
      else updaterTag = value;
    } else {
      positional.push(arg);
    }
  }
  const [input, output] = positional;
  if (!input || !output || positional.length !== 2) {
    logger.error(
      'Usage: postPatchFixes <input.apk> <output.apk> [--report <report.json>] ' +
        '[--morphe-cli-jar <morphe-cli.jar>] [--updater] [--updater-repository <owner/name>] ' +
        '[--updater-commit-time <unix-seconds>] [--updater-tag <tag>] [--require-updater] ' +
        '[--expect-gms-package <package>]',
    );
    return 2;
  }
  if (withUpdater) {
    const resolved = await resolveUpdaterConfig({
      repository: updaterRepository,
      commitTime: updaterCommitTime,
      tag: updaterTag,
    });
    if (resolved.config) {
      options.updater = resolved.config;
    } else if (options.requireUpdater) {
      logger.error(`The in-app updater cannot be configured: ${resolved.reason}`);
      return 2;
    } else {
      logger.warn(`The in-app updater is not added: ${resolved.reason}.`);
    }
  }
  const report = await applyPostPatchFixes(input, output, options);
  if (reportPath) await fs.writeFile(reportPath, JSON.stringify(report, null, 2) + '\n');
  return 0;
}

main(process.argv.slice(2)).then(
  (code) => process.exit(code),
  (error: unknown) => {
    logger.error('[postPatchFixes] Failed', error);
    process.exit(1);
  },
);
