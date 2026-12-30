import { addManifestEntries, AxmlEditError, ManifestActivity } from '../utils/axml.js';
import { ArscError, findResourceIds, replaceStringResource } from '../utils/arsc.js';
import { DexRewriteError, DexRewriteOptions } from './dexRewrite.js';
import { buildUpdaterDex, UpdaterBuildError, UpdaterBuildOptions } from './updaterBuild.js';
import { hookSettingsEntry } from './updaterHook.js';

/**
 * Adds "Check for updates" to the patched Photos. The user finds it as a row at the end of the
 * Settings screen. It opens a screen that reads the latest release of this project on GitHub,
 * offers the update when that release is newer, downloads it, and hands it to Android's installer.
 *
 * It takes five edits that only make sense together, so they are made together or not at all:
 *
 * 1. The updater's classes (src/android) are compiled to a new classesN.dex.
 * 2. The manifest declares the updater's activity and the permission to install packages.
 * 3. assets/photos-updater.json tells the updater which repository to ask and which commit this APK
 *    was built from. A newer commit with the same Photos version is what an update is.
 * 4. Settings: the row that Photos builds for its own developers and never shows is switched on, given
 *    another icon and pointed at the updater's activity (src/java/SettingsUpdateEntry.java).
 * 5. resources.arsc: the title of that row, which has the text "Internal", says "Check for updates".
 *
 * The same DEX file and manifest edit also carry the Pixel tools (src/android/dev/revancedphotos/pixeltools):
 * the screens that the "Pixel tools" button of the update dialogs opens. They reuse the updater's way in,
 * so they exist exactly when the updater does.
 */

/** The updater's activity, as the manifest and as a DEX type. */
export const UPDATE_ACTIVITY = 'dev.revancedphotos.updater.UpdateActivity';
export const UPDATE_ACTIVITY_TYPE = 'Ldev/revancedphotos/updater/UpdateActivity;';
/** The developer-only activity whose Settings row is reused. Declared in the manifest, so never obfuscated. */
export const INTERNAL_ACTIVITY_TYPE = 'Lcom/google/android/apps/photos/settings/InternalActivity;';
/** The Pixel tools' screens, in the order the manifest lists them. */
export const TOOLS_ACTIVITIES = [
  'dev.revancedphotos.pixeltools.ToolsActivity',
  'dev.revancedphotos.pixeltools.LinksActivity',
  'dev.revancedphotos.pixeltools.FolderActivity',
] as const;
export const UPDATER_ASSET = 'assets/photos-updater.json';
export const ROW_TITLE = 'Check for updates';
export const INSTALL_PERMISSION = 'android.permission.REQUEST_INSTALL_PACKAGES';

/** Resources of the reused row, by name; their ids change with every Photos build. */
const TITLE_RESOURCE = 'photos_settings_internal';
const OLD_ICON_RESOURCE = 'gs_pets_vd_theme_24';
const NEW_ICON_RESOURCE = 'gs_download_vd_theme_24';

/** @android:style/Theme.Translucent.NoTitleBar, so the updater's dialogs float over Settings. */
const THEME_TRANSLUCENT_NO_TITLE_BAR = 0x01030010;
/** The activity handles configuration changes itself, so its dialog survives rotation and theme changes. */
const CONFIG_CHANGES = 0x40007ff4;
/**
 * @android:style/Theme.DeviceDefault: the Pixel tools screens are ordinary full screens with an action
 * bar. Each one picks the light or dark variant in code (ToolActivity), so this only has to exist.
 */
const THEME_DEVICE_DEFAULT = 0x01030128;

const REPOSITORY = /^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})\/[A-Za-z0-9._-]{1,100}$/;
const TAG = /^[A-Za-z0-9][A-Za-z0-9._-]{0,100}$/;

export interface UpdaterConfig {
  /** GitHub repository, owner/name, whose releases the app updates from. */
  repository: string;
  /** Unix time in seconds of the commit this APK is built from. */
  commitTime: number;
  /** Short hash of that commit, for display. */
  commit?: string;
  /** Update from this release tag instead of the latest release. For test builds. */
  tag?: string;
}

export interface UpdaterInput {
  config: UpdaterConfig;
  /** AndroidManifest.xml and resources.arsc of the APK. */
  manifest: Buffer;
  arsc: Buffer;
  /** The APK's DEX files as earlier fixes left them. */
  dexFiles: ReadonlyMap<string, Buffer>;
  options?: DexRewriteOptions & UpdaterBuildOptions;
  /** Produces the updater's DEX file. Default: compile src/android (see updaterBuild.ts). For tests. */
  buildDex?: () => Promise<Buffer>;
}

export interface UpdaterEdits {
  /** Existing entries with new contents: manifest, resource table, rewritten DEX files. */
  replacements: Map<string, Buffer>;
  /** New entries: the updater's DEX file and its configuration. */
  additions: Map<string, Buffer>;
  /** Entries that have to be stored uncompressed. */
  stored: Set<string>;
}

export interface UpdaterOutcome {
  /** Present when the updater was added. */
  edits?: UpdaterEdits;
  /** Why it was not added. */
  skipped?: string;
  /** Methods that changed, for the build report. */
  methods: string[];
  dexEntries: string[];
  notes: string[];
}

/** The text of assets/photos-updater.json. */
export function updaterAsset(config: UpdaterConfig): Buffer {
  const json: Record<string, string | number> = {
    repository: config.repository,
    commitTime: config.commitTime,
  };
  if (config.commit) json.commit = config.commit;
  if (config.tag) json.tag = config.tag;
  return Buffer.from(`${JSON.stringify(json)}\n`, 'utf8');
}

/** The name for a DEX file added after the existing classes.dex, classes2.dex, ... */
export function nextDexName(existing: Iterable<string>): string {
  let highest = 1;
  for (const name of existing) {
    const match = /^classes(\d*)\.dex$/.exec(name);
    if (match) highest = Math.max(highest, match[1] ? Number(match[1]) : 1);
  }
  return `classes${highest + 1}.dex`;
}

function checkConfig(config: UpdaterConfig): string | undefined {
  if (!REPOSITORY.test(config.repository)) {
    return `"${config.repository}" is not a GitHub repository (owner/name)`;
  }
  if (!Number.isSafeInteger(config.commitTime) || config.commitTime <= 0) {
    return `the commit time ${config.commitTime} is not a Unix time`;
  }
  if (config.tag !== undefined && (!TAG.test(config.tag) || config.tag.includes('..'))) {
    return `"${config.tag}" is not a release tag`;
  }
  return undefined;
}

/**
 * Works out the edits that add the updater to an APK. Nothing is written; the caller applies the edits
 * to the archive. When any part cannot be done the result says why and carries no edits.
 */
export async function prepareUpdater(input: UpdaterInput): Promise<UpdaterOutcome> {
  const outcome: UpdaterOutcome = { methods: [], dexEntries: [], notes: [] };
  const skip = (reason: string): UpdaterOutcome => ({ ...outcome, skipped: reason });

  const invalid = checkConfig(input.config);
  if (invalid) return skip(invalid);
  const options = input.options ?? {};

  try {
    const ids = findResourceIds(input.arsc, [
      { type: 'string', name: TITLE_RESOURCE },
      { type: 'drawable', name: OLD_ICON_RESOURCE },
      { type: 'drawable', name: NEW_ICON_RESOURCE },
    ]);
    const titleRes = ids.get(`string/${TITLE_RESOURCE}`);
    const iconRes = ids.get(`drawable/${OLD_ICON_RESOURCE}`);
    const newIconRes = ids.get(`drawable/${NEW_ICON_RESOURCE}`);
    if (titleRes === undefined || iconRes === undefined || newIconRes === undefined) {
      return skip(
        `the resources of the Settings row (${TITLE_RESOURCE}, ${OLD_ICON_RESOURCE}, ` +
          `${NEW_ICON_RESOURCE}) are not in this Photos version`,
      );
    }

    // The Settings code first: it is quick, and everything else is pointless when it is not found.
    const hook = await hookSettingsEntry(
      input.dexFiles,
      {
        activityType: UPDATE_ACTIVITY_TYPE,
        oldActivityType: INTERNAL_ACTIVITY_TYPE,
        titleRes,
        iconRes,
        newIconRes,
      },
      options,
    );
    outcome.notes.push(...hook.notes);
    if (!hook.patched) {
      return skip(
        `the Settings screen code was not found; Photos may have changed it${
          hook.notes.length ? ` (${hook.notes.join('; ')})` : ''
        }`,
      );
    }

    const updaterDex = await (input.buildDex ?? (() => buildUpdaterDex(options)))();

    const activity: ManifestActivity = {
      name: UPDATE_ACTIVITY,
      exported: false,
      theme: THEME_TRANSLUCENT_NO_TITLE_BAR,
      configChanges: CONFIG_CHANGES,
    };
    const tools: ManifestActivity[] = TOOLS_ACTIVITIES.map((name) => ({
      name,
      exported: false,
      theme: THEME_DEVICE_DEFAULT,
      configChanges: CONFIG_CHANGES,
    }));
    const manifest = addManifestEntries(input.manifest, {
      permissions: [INSTALL_PERMISSION],
      activities: [activity, ...tools],
    });
    const arsc = replaceStringResource(input.arsc, TITLE_RESOURCE, ROW_TITLE).arsc;

    const dexName = nextDexName(input.dexFiles.keys());
    const edits: UpdaterEdits = {
      replacements: new Map([
        ['AndroidManifest.xml', manifest],
        ['resources.arsc', arsc],
        ...hook.entries,
      ]),
      additions: new Map([
        [dexName, updaterDex],
        [UPDATER_ASSET, updaterAsset(input.config)],
      ]),
      stored: new Set(['resources.arsc']),
    };
    const methods = new Set<string>();
    for (const change of hook.changes) {
      for (const where of [change.row, change.handler, change.guard]) if (where) methods.add(where);
    }
    return {
      ...outcome,
      edits,
      methods: [
        ...methods,
        `${UPDATE_ACTIVITY} (new)`,
        ...TOOLS_ACTIVITIES.map((name) => `${name} (new)`),
      ],
      dexEntries: [...new Set([...hook.entries.keys(), dexName])],
    };
  } catch (error) {
    if (
      error instanceof UpdaterBuildError ||
      error instanceof DexRewriteError ||
      error instanceof ArscError ||
      error instanceof AxmlEditError
    ) {
      return skip(error.message);
    }
    throw error;
  }
}
