package dev.revancedphotos.updater;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * The installed build: Google's version and the information the build wrote into the APK
 * (assets/photos-updater.json): the GitHub repository that publishes updates, the commit time of
 * the source the APK was built from, and optionally a pinned release tag (used for test builds).
 */
final class BuildInfo {
    static final String ASSET = "photos-updater.json";

    final String repository;
    final String tag;
    final String commit;
    final long commitTime;
    final String versionName;
    final long versionCode;

    private BuildInfo(String repository, String tag, String commit, long commitTime, String versionName, long versionCode) {
        this.repository = repository;
        this.tag = tag;
        this.commit = commit;
        this.commitTime = commitTime;
        this.versionName = versionName;
        this.versionCode = versionCode;
    }

    static BuildInfo load(Context context) throws IOException, JSONException, PackageManager.NameNotFoundException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (InputStream in = context.getAssets().open(ASSET)) {
            byte[] buffer = new byte[2048];
            int n;
            while ((n = in.read(buffer)) != -1) bytes.write(buffer, 0, n);
        }
        JSONObject json = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        String repository = json.getString("repository");
        if (!UpdateLogic.REPOSITORY.matcher(repository).matches()) throw new JSONException("The update repository is not valid");
        String tag = json.optString("tag", "");
        PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
        return new BuildInfo(repository, tag, json.optString("commit", ""), json.optLong("commitTime", 0),
                info.versionName == null ? "" : info.versionName, versionCodeOf(info));
    }

    @SuppressWarnings("deprecation")
    static long versionCodeOf(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }
}
