import { execFile } from 'child_process';
import { UpdaterConfig } from './updater.js';

/**
 * Works out which repository the in-app updater asks for releases and which commit the APK is built
 * from. Both come from the build environment, so a fork that runs the same workflow updates from its
 * own releases without any setting:
 *
 *  - repository: UPDATER_REPOSITORY, else GITHUB_REPOSITORY (set in GitHub Actions), else the `origin`
 *    remote of the git checkout.
 *  - commit time: UPDATER_COMMIT_TIME (Unix seconds), else the time of HEAD. The commit time rather
 *    than the build time, so building the same commit twice gives the same APK.
 *  - tag: UPDATER_TAG pins the update source to one release instead of the latest (test builds).
 */

export interface UpdaterConfigSources {
  /** Command-line overrides; they win over the environment. */
  repository?: string | undefined;
  commitTime?: string | number | undefined;
  tag?: string | undefined;
  env?: NodeJS.ProcessEnv;
  /** Directory of the git checkout. Default: the working directory. */
  cwd?: string | undefined;
  /** Runs git; undefined when git fails or is missing. Replaceable for tests. */
  git?: (args: string[], cwd?: string) => Promise<string | undefined>;
}

export interface UpdaterConfigResult {
  config?: UpdaterConfig;
  /** Why no configuration could be made. */
  reason?: string;
}

/** `owner/name` of a GitHub remote URL, or undefined for anything else. */
export function parseGithubRemote(url: string): string | undefined {
  const match =
    /^(?:https?:\/\/(?:[^@/]+@)?github\.com\/|git@github\.com:|ssh:\/\/git@github\.com\/)([^/\s]+)\/([^/\s]+?)(?:\.git)?\/?$/i.exec(
      url.trim(),
    );
  return match ? `${match[1]}/${match[2]}` : undefined;
}

function defaultGit(args: string[], cwd?: string): Promise<string | undefined> {
  return new Promise((resolve) => {
    execFile('git', args, { cwd, timeout: 15000 }, (error, stdout) => {
      resolve(error ? undefined : stdout.trim() || undefined);
    });
  });
}

export async function resolveUpdaterConfig(
  sources: UpdaterConfigSources = {},
): Promise<UpdaterConfigResult> {
  const env = sources.env ?? process.env;
  const git = sources.git ?? defaultGit;
  const cwd = sources.cwd;

  let repository = sources.repository || env.UPDATER_REPOSITORY || env.GITHUB_REPOSITORY;
  if (!repository) {
    const remote = await git(['remote', 'get-url', 'origin'], cwd);
    repository = remote ? parseGithubRemote(remote) : undefined;
  }
  if (!repository) {
    return {
      reason:
        'no GitHub repository to update from; set UPDATER_REPOSITORY=owner/name or build in a checkout ' +
        'whose origin is on GitHub',
    };
  }

  const timeText =
    String(sources.commitTime ?? env.UPDATER_COMMIT_TIME ?? '') ||
    (await git(['log', '-1', '--format=%ct'], cwd));
  const commitTime = timeText && /^\d+$/.test(timeText) ? Number(timeText) : NaN;
  if (!Number.isSafeInteger(commitTime) || commitTime <= 0) {
    return {
      reason:
        'the commit time is unknown; set UPDATER_COMMIT_TIME (Unix seconds) or build in a git checkout',
    };
  }

  const commit = await git(['rev-parse', '--short=7', 'HEAD'], cwd);
  const tag = sources.tag || env.UPDATER_TAG || undefined;
  const config: UpdaterConfig = { repository, commitTime };
  if (commit && /^[0-9a-f]{7,40}$/i.test(commit)) config.commit = commit;
  if (tag) config.tag = tag;
  return { config };
}
