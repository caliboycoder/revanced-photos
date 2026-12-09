package dev.revancedphotos.updater;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * What the updater needs from release-meta.json, which the build publishes with every release:
 * the tag, the APK and its size and SHA-256, and the two numbers that order builds
 * (Google's version code and the commit time of this repository). Everything is validated here;
 * the rest of the updater trusts a parsed object.
 */
final class ReleaseMeta {
    final String version;
    final String tag;
    final String apkName;
    final String sha256;
    final long apkSize;
    /** 0 when the release predates the updater and carries no build information. */
    final long versionCode;
    final long commitTime;

    private ReleaseMeta(String version, String tag, String apkName, String sha256, long apkSize,
                        long versionCode, long commitTime) {
        this.version = version;
        this.tag = tag;
        this.apkName = apkName;
        this.sha256 = sha256;
        this.apkSize = apkSize;
        this.versionCode = versionCode;
        this.commitTime = commitTime;
    }

    /** True when the release says which build it is, so it can be compared with the installed one. */
    boolean hasBuildInfo() {
        return versionCode > 0 && commitTime > 0;
    }

    static ReleaseMeta parse(String json) throws JSONException {
        JSONObject root = new JSONObject(json);
        String version = root.optString("version", "");
        String tag = root.getString("releaseTag");
        if (!UpdateLogic.TAG.matcher(tag).matches() || tag.contains("..")) {
            throw new JSONException("The release tag is not valid");
        }
        JSONObject apk = root.getJSONObject("assets").getJSONObject("primaryApk");
        String name = apk.getString("fileName");
        if (!UpdateLogic.APK_NAME.matcher(name).matches()) throw new JSONException("The APK name is not valid");
        String sha = apk.getString("sha256").toLowerCase(java.util.Locale.ROOT);
        if (!UpdateLogic.SHA256.matcher(sha).matches()) throw new JSONException("The APK checksum is not valid");
        long size = apk.getLong("sizeBytes");
        if (size <= 0 || size > 2_000_000_000L) throw new JSONException("The APK size is not valid");
        long versionCode = Math.max(0, root.optLong("versionCode", 0));
        long commitTime = Math.max(0, root.optLong("commitTime", 0));
        return new ReleaseMeta(version.isEmpty() ? tag : version, tag, name, sha, size, versionCode, commitTime);
    }
}
