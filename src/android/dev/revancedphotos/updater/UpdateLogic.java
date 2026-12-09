package dev.revancedphotos.updater;

import java.net.MalformedURLException;
import java.net.URL;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The decisions of the updater that need no Android classes: which build is newer, which URLs may be
 * requested and how the release URLs are built. Kept free of Android imports so a plain JVM can run
 * its tests (src/android/test/UpdaterSelfTest.java).
 */
final class UpdateLogic {
    private UpdateLogic() {}

    /** owner/name of a GitHub repository. */
    static final Pattern REPOSITORY = Pattern.compile("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})/[A-Za-z0-9._-]{1,100}$");
    /** A release asset name: no path separators, no spaces, ends in .apk. */
    static final Pattern APK_NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,150}\\.apk$");
    /** A release tag as the build writes it, for example v8.3.0.1035852144. */
    static final Pattern TAG = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,100}$");
    static final Pattern SHA256 = Pattern.compile("^[0-9a-fA-F]{64}$");

    static final String META_NAME = "release-meta.json";
    private static final String GITHUB_HOST = "github.com";
    private static final String CDN_SUFFIX = ".githubusercontent.com";

    /**
     * True when the release is a newer build than the installed one. Google's version code decides first.
     * Builds of the same Photos version differ only by the commit of this repository they were built
     * from, so the commit time breaks the tie. Equal builds are not an update.
     */
    static boolean isNewer(long releaseVersionCode, long releaseCommitTime, long installedVersionCode, long installedCommitTime) {
        if (releaseVersionCode != installedVersionCode) return releaseVersionCode > installedVersionCode;
        return releaseCommitTime > installedCommitTime;
    }

    /**
     * The URLs the updater may request: HTTPS to github.com or one of its content hosts
     * (release-assets.githubusercontent.com and the like), on the default port, without credentials.
     * Every redirect hop is checked too, so a redirect cannot leave GitHub.
     */
    static boolean isAllowedUrl(URL url) {
        if (url == null || !"https".equals(url.getProtocol())) return false;
        if (url.getUserInfo() != null) return false;
        if (url.getPort() != -1 && url.getPort() != 443) return false;
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        if (host.equals(GITHUB_HOST)) return true;
        return host.endsWith(CDN_SUFFIX) && host.length() > CDN_SUFFIX.length();
    }

    /** URL of the release metadata. `tag` is empty for the latest release. */
    static URL metaUrl(String repository, String tag) throws MalformedURLException {
        requireRepository(repository);
        if (tag == null || tag.isEmpty()) {
            return new URL("https://github.com/" + repository + "/releases/latest/download/" + META_NAME);
        }
        requireTag(tag);
        return new URL("https://github.com/" + repository + "/releases/download/" + tag + "/" + META_NAME);
    }

    /** URL of a release asset of a given tag. */
    static URL assetUrl(String repository, String tag, String fileName) throws MalformedURLException {
        requireRepository(repository);
        requireTag(tag);
        if (!APK_NAME.matcher(fileName).matches()) throw new MalformedURLException("Bad file name: " + fileName);
        return new URL("https://github.com/" + repository + "/releases/download/" + tag + "/" + fileName);
    }

    private static void requireRepository(String repository) throws MalformedURLException {
        if (repository == null || !REPOSITORY.matcher(repository).matches()) {
            throw new MalformedURLException("Bad repository: " + repository);
        }
    }

    private static void requireTag(String tag) throws MalformedURLException {
        if (tag == null || !TAG.matcher(tag).matches() || tag.contains("..")) {
            throw new MalformedURLException("Bad release tag: " + tag);
        }
    }

    static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            out[i * 2] = digits[(bytes[i] >> 4) & 0xf];
            out[i * 2 + 1] = digits[bytes[i] & 0xf];
        }
        return new String(out);
    }

    static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double mb = bytes / (1024.0 * 1024.0);
        if (mb < 1) return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        if (mb < 1024) return String.format(Locale.US, mb < 10 ? "%.1f MB" : "%.0f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }
}
