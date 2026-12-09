import { describe, it, expect } from 'vitest';
import { parseGithubRemote, resolveUpdaterConfig } from '../../src/core/updaterConfig.js';

/** A fake `git` that answers from a table, so the tests need no repository. */
function fakeGit(answers: Record<string, string | undefined>) {
  return (args: string[]) => Promise.resolve(answers[args.join(' ')]);
}

const GIT = {
  'remote get-url origin': 'https://github.com/caliboycoder/revanced-photos.git',
  'log -1 --format=%ct': '1796771749',
  'rev-parse --short=7 HEAD': 'bc102ea',
};

describe('parseGithubRemote', () => {
  it('reads owner/name from the usual remote URL forms', () => {
    for (const url of [
      'https://github.com/caliboycoder/revanced-photos.git',
      'https://github.com/caliboycoder/revanced-photos',
      'https://github.com/caliboycoder/revanced-photos/',
      'https://user:token@github.com/caliboycoder/revanced-photos.git',
      'git@github.com:caliboycoder/revanced-photos.git',
      'ssh://git@github.com/caliboycoder/revanced-photos.git',
      'HTTPS://GitHub.com/caliboycoder/revanced-photos.git\n',
    ]) {
      expect(parseGithubRemote(url)).toBe('caliboycoder/revanced-photos');
    }
  });
  it('rejects anything else', () => {
    for (const url of [
      'https://gitlab.com/o/r.git',
      'https://github.com.evil.example/o/r.git',
      'https://github.com/only-owner',
      'file:///tmp/repo',
      '',
    ]) {
      expect(parseGithubRemote(url)).toBeUndefined();
    }
  });
});

describe('resolveUpdaterConfig', () => {
  it('uses the git checkout: origin, HEAD time and short hash', async () => {
    expect(await resolveUpdaterConfig({ env: {}, git: fakeGit(GIT) })).toEqual({
      config: {
        repository: 'caliboycoder/revanced-photos',
        commitTime: 1796771749,
        commit: 'bc102ea',
      },
    });
  });

  it('prefers arguments over the environment over git', async () => {
    const result = await resolveUpdaterConfig({
      repository: 'arg/repo',
      commitTime: '1800000000',
      tag: 'arg-tag',
      env: {
        UPDATER_REPOSITORY: 'env/repo',
        GITHUB_REPOSITORY: 'actions/repo',
        UPDATER_COMMIT_TIME: '1700000000',
        UPDATER_TAG: 'env-tag',
      },
      git: fakeGit(GIT),
    });
    expect(result.config).toEqual({
      repository: 'arg/repo',
      commitTime: 1800000000,
      commit: 'bc102ea',
      tag: 'arg-tag',
    });
    const fromEnv = await resolveUpdaterConfig({
      env: {
        UPDATER_REPOSITORY: 'env/repo',
        GITHUB_REPOSITORY: 'actions/repo',
        UPDATER_COMMIT_TIME: '1700000000',
      },
      git: fakeGit(GIT),
    });
    expect(fromEnv.config).toMatchObject({ repository: 'env/repo', commitTime: 1700000000 });
    const actions = await resolveUpdaterConfig({
      env: { GITHUB_REPOSITORY: 'actions/repo' },
      git: fakeGit(GIT),
    });
    expect(actions.config).toMatchObject({ repository: 'actions/repo', commitTime: 1796771749 });
  });

  it('leaves out the commit when git cannot name it, and the tag when none is set', async () => {
    const result = await resolveUpdaterConfig({
      env: {},
      git: fakeGit({ ...GIT, 'rev-parse --short=7 HEAD': undefined }),
    });
    expect(result.config).toEqual({
      repository: 'caliboycoder/revanced-photos',
      commitTime: 1796771749,
    });
  });

  it('explains why it cannot be configured', async () => {
    const noRepo = await resolveUpdaterConfig({
      env: {},
      git: fakeGit({ 'log -1 --format=%ct': '1796771749' }),
    });
    expect(noRepo.config).toBeUndefined();
    expect(noRepo.reason).toContain('no GitHub repository');
    const notGithub = await resolveUpdaterConfig({
      env: {},
      git: fakeGit({ ...GIT, 'remote get-url origin': 'https://gitlab.com/o/r.git' }),
    });
    expect(notGithub.reason).toContain('no GitHub repository');
    const noTime = await resolveUpdaterConfig({
      env: { GITHUB_REPOSITORY: 'o/r' },
      git: fakeGit({ 'remote get-url origin': undefined }),
    });
    expect(noTime.reason).toContain('commit time is unknown');
    const badTime = await resolveUpdaterConfig({
      env: { GITHUB_REPOSITORY: 'o/r', UPDATER_COMMIT_TIME: 'yesterday' },
      git: fakeGit({}),
    });
    expect(badTime.reason).toContain('commit time is unknown');
  });
});
