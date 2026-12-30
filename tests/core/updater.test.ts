import { describe, it, expect } from 'vitest';
import fs from 'fs';
import path from 'path';
import { spawnSync } from 'child_process';
import {
  INSTALL_PERMISSION,
  nextDexName,
  prepareUpdater,
  ROW_TITLE,
  UPDATE_ACTIVITY,
  TOOLS_ACTIVITIES,
  UPDATER_ASSET,
  updaterAsset,
  UpdaterConfig,
} from '../../src/core/updater.js';
import { UpdaterBuildError } from '../../src/core/updaterBuild.js';
import { DEFAULT_MORPHE_CLI_JAR } from '../../src/core/dexRewrite.js';
import { readStringValues } from '../../src/utils/arsc.js';
import { readManifestInfo } from '../../src/utils/axml.js';
import { photosLikeTable, sample } from '../helpers/arscBuilder.js';

const FIXTURES = path.join(__dirname, '..', 'fixtures');
const MANIFEST = fs.readFileSync(path.join(FIXTURES, 'photos-AndroidManifest.xml'));
const HOOK_DEX = fs.readFileSync(path.join(FIXTURES, 'settings-hook.dex'));
const UNRELATED_DEX = fs.readFileSync(path.join(FIXTURES, 'mdd-populator.dex'));
const CONFIG: UpdaterConfig = {
  repository: 'caliboycoder/revanced-photos',
  commitTime: 1796771749,
  commit: 'bc102ea',
};
const FAKE_DEX = Buffer.from('dex\n035\0 pretend this is the updater');

/** The hook needs a JDK (it runs as a source file) and the JAR that bundles dexlib2. */
const canRunTool =
  spawnSync('javac', ['-version']).status === 0 && fs.existsSync(DEFAULT_MORPHE_CLI_JAR);

describe('nextDexName', () => {
  it('numbers the new DEX file after the highest existing one', () => {
    expect(nextDexName(['classes.dex'])).toBe('classes2.dex');
    expect(nextDexName(['classes.dex', 'classes2.dex', 'classes11.dex', 'classes3.dex'])).toBe(
      'classes12.dex',
    );
    expect(nextDexName([])).toBe('classes2.dex');
    expect(nextDexName(['classes.dex', 'notes.txt', 'classesX.dex'])).toBe('classes2.dex');
  });
});

describe('updaterAsset', () => {
  it('writes the repository, commit time and commit as JSON', () => {
    expect(JSON.parse(updaterAsset(CONFIG).toString())).toEqual({
      repository: 'caliboycoder/revanced-photos',
      commitTime: 1796771749,
      commit: 'bc102ea',
    });
  });
  it('adds the pinned release tag only when there is one', () => {
    expect(JSON.parse(updaterAsset({ ...CONFIG, tag: 'test-1' }).toString()).tag).toBe('test-1');
    expect('tag' in JSON.parse(updaterAsset(CONFIG).toString())).toBe(false);
  });
});

describe('prepareUpdater', () => {
  const base = {
    manifest: MANIFEST,
    arsc: photosLikeTable(),
    dexFiles: new Map([['classes.dex', HOOK_DEX]]),
    buildDex: () => Promise.resolve(FAKE_DEX),
  };

  it('rejects a configuration the updater cannot use', async () => {
    for (const [config, reason] of [
      [{ ...CONFIG, repository: 'not a repo' }, 'is not a GitHub repository'],
      [{ ...CONFIG, repository: 'a/b/c' }, 'is not a GitHub repository'],
      [{ ...CONFIG, commitTime: 0 }, 'is not a Unix time'],
      [{ ...CONFIG, commitTime: 1.5 }, 'is not a Unix time'],
      [{ ...CONFIG, tag: '../x' }, 'is not a release tag'],
    ] as const) {
      const outcome = await prepareUpdater({ ...base, config });
      expect(outcome.edits).toBeUndefined();
      expect(outcome.skipped).toContain(reason);
    }
  });

  it('is skipped when Photos no longer has the resources of the Settings row', async () => {
    const outcome = await prepareUpdater({ ...base, config: CONFIG, arsc: sample() });
    expect(outcome.edits).toBeUndefined();
    expect(outcome.skipped).toContain('photos_settings_internal');
  });

  it.skipIf(!canRunTool)(
    'is skipped when the Settings code is not found, and changes nothing',
    async () => {
      const outcome = await prepareUpdater({
        ...base,
        config: CONFIG,
        dexFiles: new Map([['classes.dex', UNRELATED_DEX]]),
      });
      expect(outcome.edits).toBeUndefined();
      expect(outcome.skipped).toContain('Settings screen code was not found');
    },
    120_000,
  );

  it.skipIf(!canRunTool)(
    'is skipped, with the reason, when the updater cannot be compiled',
    async () => {
      const outcome = await prepareUpdater({
        ...base,
        config: CONFIG,
        buildDex: () => Promise.reject(new UpdaterBuildError('javac failed: boom')),
      });
      expect(outcome.edits).toBeUndefined();
      expect(outcome.skipped).toBe('javac failed: boom');
    },
    120_000,
  );

  it.skipIf(!canRunTool)(
    'makes all five edits together',
    async () => {
      const outcome = await prepareUpdater({ ...base, config: CONFIG });
      expect(outcome.skipped).toBeUndefined();
      const edits = outcome.edits!;

      expect([...edits.replacements.keys()].sort()).toEqual([
        'AndroidManifest.xml',
        'classes.dex',
        'resources.arsc',
      ]);
      expect([...edits.additions.keys()].sort()).toEqual([UPDATER_ASSET, 'classes2.dex']);
      expect(edits.additions.get('classes2.dex')).toBe(FAKE_DEX);
      expect([...edits.stored]).toEqual(['resources.arsc']);

      // The title of the reused row now says what the row does.
      const arsc = edits.replacements.get('resources.arsc')!;
      expect(readStringValues(arsc, 'photos_settings_internal')).toEqual([ROW_TITLE]);

      // The manifest declares the activity and asks for the permission to install packages.
      const manifest = edits.replacements.get('AndroidManifest.xml')!;
      expect(readManifestInfo(manifest)).toEqual(readManifestInfo(MANIFEST));
      // (The string pool of a manifest is UTF-8 or UTF-16, depending on the aapt that built it.)
      const holds = (text: string) =>
        manifest.includes(Buffer.from(text, 'utf8')) ||
        manifest.includes(Buffer.from(text, 'utf16le'));
      expect(holds(UPDATE_ACTIVITY)).toBe(true);
      expect(holds(INSTALL_PERMISSION)).toBe(true);
      expect(MANIFEST.includes(Buffer.from(UPDATE_ACTIVITY, 'utf16le'))).toBe(false);
      // The Pixel tools' screens are declared too, so the "Pixel tools" button has somewhere to go.
      expect(TOOLS_ACTIVITIES).toEqual([
        'dev.revancedphotos.pixeltools.ToolsActivity',
        'dev.revancedphotos.pixeltools.LinksActivity',
        'dev.revancedphotos.pixeltools.FolderActivity',
      ]);
      for (const name of TOOLS_ACTIVITIES) {
        expect(holds(name)).toBe(true);
        expect(MANIFEST.includes(Buffer.from(name, 'utf16le'))).toBe(false);
      }

      // The configuration says where to update from and which commit this is.
      expect(JSON.parse(edits.additions.get(UPDATER_ASSET)!.toString())).toEqual({
        repository: CONFIG.repository,
        commitTime: CONFIG.commitTime,
        commit: CONFIG.commit,
      });

      // The Settings code was rewritten and the report names what changed.
      expect(edits.replacements.get('classes.dex')!.equals(HOOK_DEX)).toBe(false);
      expect(outcome.methods).toEqual(
        expect.arrayContaining([
          'LSettingsModel;-><clinit>',
          'LSettingsModel;->rows',
          'LHandler;->open',
          `${UPDATE_ACTIVITY} (new)`,
          ...TOOLS_ACTIVITIES.map((name) => `${name} (new)`),
        ]),
      );
      expect(outcome.dexEntries.sort()).toEqual(['classes.dex', 'classes2.dex']);
    },
    120_000,
  );
});
