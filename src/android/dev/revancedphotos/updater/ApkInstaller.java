package dev.revancedphotos.updater;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Checks a downloaded APK against the installed app and hands it to Android's package installer.
 * Android asks the user to confirm and replaces the app; this class never installs silently.
 */
final class ApkInstaller {
    private ApkInstaller() {}

    /** Broadcast action the installer reports its progress to. */
    static final String ACTION_RESULT = "dev.revancedphotos.updater.INSTALL_RESULT";

    /** The download cannot be installed; the message says why, in words for the user. */
    static final class VerifyException extends Exception {
        VerifyException(String message) {
            super(message);
        }
    }

    /**
     * The release checksum already proved the file is the one the release lists. These checks stop a
     * file that Android would refuse before the user is asked anything: another app, an older
     * version, or another signing key (which would force an uninstall first).
     */
    static void verify(Context context, File apk) throws VerifyException {
        PackageManager pm = context.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : signaturesFlag();
        PackageInfo archive = pm.getPackageArchiveInfo(apk.getPath(), flags);
        if (archive == null) throw new VerifyException("The downloaded file is not a valid app package.");
        if (!context.getPackageName().equals(archive.packageName)) {
            throw new VerifyException("The download belongs to another app (" + archive.packageName + ").");
        }
        PackageInfo installed;
        try {
            installed = pm.getPackageInfo(context.getPackageName(), flags);
        } catch (PackageManager.NameNotFoundException e) {
            throw new VerifyException("The installed app could not be read.");
        }
        if (BuildInfo.versionCodeOf(archive) < BuildInfo.versionCodeOf(installed)) {
            throw new VerifyException("The download is an older version than the installed one; Android would refuse it.");
        }
        Set<String> offered = signerDigests(archive);
        Set<String> current = signerDigests(installed);
        // An empty set means this device did not report signers for the archive. Android checks again
        // when it installs, so only a real mismatch is reported here.
        if (!offered.isEmpty() && !current.isEmpty() && Collections.disjoint(offered, current)) {
            throw new VerifyException("The download is signed with a different key than the installed app, "
                    + "so Android would refuse to update it.");
        }
    }

    @SuppressWarnings("deprecation")
    private static int signaturesFlag() {
        return PackageManager.GET_SIGNATURES;
    }

    @SuppressWarnings("deprecation")
    private static Set<String> signerDigests(PackageInfo info) {
        Signature[] signatures;
        if (Build.VERSION.SDK_INT >= 28) {
            SigningInfo signing = info.signingInfo;
            if (signing == null) return Collections.emptySet();
            signatures = signing.hasMultipleSigners() ? signing.getApkContentsSigners() : signing.getSigningCertificateHistory();
        } else {
            signatures = info.signatures;
        }
        Set<String> digests = new HashSet<>();
        if (signatures == null) return digests;
        try {
            for (Signature signature : signatures) {
                digests.add(UpdateLogic.hex(MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())));
            }
        } catch (NoSuchAlgorithmException e) {
            return Collections.emptySet();
        }
        return digests;
    }

    /** Copies the APK into a new installer session and returns the session id. Nothing is installed yet. */
    static int stage(Context context, File apk) throws IOException {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        params.setSize(apk.length());
        int id = installer.createSession(params);
        PackageInstaller.Session session = installer.openSession(id);
        try {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                session.fsync(out);
            }
            return id;
        } catch (IOException | RuntimeException e) {
            session.abandon();
            throw e;
        } finally {
            session.close();
        }
    }

    /**
     * Commits a staged session. Progress and the request for the user's confirmation arrive as
     * broadcasts with the action {@link #ACTION_RESULT}.
     */
    static void commit(Context context, int sessionId) throws IOException {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.Session session = installer.openSession(sessionId);
        try {
            Intent intent = new Intent(ACTION_RESULT).setPackage(context.getPackageName());
            // The installer adds the status to the intent, so the PendingIntent has to be mutable.
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent result = PendingIntent.getBroadcast(context, sessionId, intent, flags);
            session.commit(result.getIntentSender());
        } catch (RuntimeException e) {
            session.abandon();
            throw e;
        } finally {
            session.close();
        }
    }

    static void abandon(Context context, int sessionId) {
        try {
            context.getPackageManager().getPackageInstaller().abandonSession(sessionId);
        } catch (RuntimeException ignored) {
            // The session is already finished or gone.
        }
    }
}
