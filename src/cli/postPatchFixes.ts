import fs from 'fs/promises';
import { applyPostPatchFixes, PostPatchOptions } from '../core/postPatchFixes.js';
import { logger } from '../utils/logger.js';

/**
 * Command-line entry point used by build.ps1:
 *
 *   node dist/cli/postPatchFixes.js <input.apk> <output.apk> [--report <report.json>]
 *       [--morphe-cli-jar <morphe-cli.jar>]
 */
async function main(argv: string[]): Promise<number> {
  const positional: string[] = [];
  let reportPath: string | undefined;
  const options: PostPatchOptions = {};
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
    } else {
      positional.push(arg);
    }
  }
  const [input, output] = positional;
  if (!input || !output || positional.length !== 2) {
    logger.error(
      'Usage: postPatchFixes <input.apk> <output.apk> [--report <report.json>] ' +
        '[--morphe-cli-jar <morphe-cli.jar>]',
    );
    return 2;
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
