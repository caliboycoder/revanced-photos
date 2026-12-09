package dev.revancedphotos.updater;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * The few HTTP requests of the updater. Redirects are followed by hand so that every hop is checked
 * against a {@link Policy}; GitHub answers a release download with a redirect to its content host.
 * No Android classes, so a plain JVM can test it.
 */
final class Http {
    private Http() {}

    private static final String USER_AGENT = "revanced-photos-updater";
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int MAX_REDIRECTS = 5;
    private static final int PROGRESS_INTERVAL_MS = 100;

    /** Decides whether a URL may be requested. */
    interface Policy {
        boolean allows(URL url);
    }

    interface Progress {
        void onProgress(long done, long total);
    }

    /** Thrown when the user cancels a request. */
    static final class CancelledException extends IOException {
        CancelledException() {
            super("Cancelled");
        }
    }

    /** Thrown when a download does not match the checksum or size the release declares. */
    static final class IntegrityException extends IOException {
        IntegrityException(String message) {
            super(message);
        }
    }

    /** A cancel flag that also closes the connection that is blocked in a read. */
    static final class Cancel {
        private volatile boolean cancelled;
        private volatile HttpURLConnection current;

        void cancel() {
            cancelled = true;
            disconnectInBackground(current);
        }

        boolean isCancelled() {
            return cancelled;
        }

        void attach(HttpURLConnection connection) {
            current = connection;
            if (cancelled) disconnectInBackground(connection);
        }

        void check() throws CancelledException {
            if (cancelled) throw new CancelledException();
        }

        // disconnect() closes a socket, which Android forbids on the main thread.
        private static void disconnectInBackground(final HttpURLConnection connection) {
            if (connection == null) return;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        connection.disconnect();
                    } catch (RuntimeException ignored) {
                        // Already closed.
                    }
                }
            }, "updater-disconnect");
            t.setDaemon(true);
            t.start();
        }
    }

    /** Opens `start` and follows redirects until a 200 answer; every URL has to pass the policy. */
    static HttpURLConnection open(URL start, Policy policy, Cancel cancel) throws IOException {
        URL url = start;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            cancel.check();
            if (!policy.allows(url)) throw new IOException("Blocked request to " + url.getHost());
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            cancel.attach(connection);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept-Encoding", "identity");
            int code;
            try {
                code = connection.getResponseCode();
            } catch (IOException e) {
                connection.disconnect();
                cancel.check();
                throw e;
            }
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null || location.isEmpty()) throw new IOException("Redirect without a location");
                url = new URL(url, location);
                continue;
            }
            if (code != HttpURLConnection.HTTP_OK) {
                connection.disconnect();
                throw new IOException("HTTP " + code + " from " + url.getHost());
            }
            return connection;
        }
        throw new IOException("Too many redirects");
    }

    /** Reads a small text response. */
    static String readText(URL url, Policy policy, int maxBytes, Cancel cancel) throws IOException {
        HttpURLConnection connection = open(url, policy, cancel);
        try (InputStream in = connection.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) {
                cancel.check();
                out.write(buffer, 0, n);
                if (out.size() > maxBytes) throw new IOException("Response is larger than " + maxBytes + " bytes");
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            cancel.check();
            throw e;
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Downloads to `dest` through a `.part` file. The file only appears under its real name when its
     * size and SHA-256 equal the values from the release metadata, so a truncated or substituted
     * file never reaches the installer.
     */
    static void download(URL url, Policy policy, File dest, long expectedSize, String expectedSha256,
                         Progress progress, Cancel cancel) throws IOException {
        if (expectedSize <= 0) throw new IllegalArgumentException("expectedSize must be positive");
        File part = new File(dest.getPath() + ".part");
        File parent = dest.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create " + parent);
        }
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 is not available", e);
        }
        HttpURLConnection connection = open(url, policy, cancel);
        try {
            String declared = connection.getHeaderField("Content-Length");
            long total = expectedSize;
            if (declared != null) {
                try {
                    long length = Long.parseLong(declared.trim());
                    if (length != expectedSize) {
                        throw new IntegrityException("The server announced " + length + " bytes, the release lists " + expectedSize);
                    }
                } catch (NumberFormatException ignored) {
                    // Unusable header; the byte count is checked below.
                }
            }
            long done = 0;
            long lastReport = 0;
            try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    cancel.check();
                    done += n;
                    if (done > expectedSize) throw new IntegrityException("The download is larger than the release lists");
                    digest.update(buffer, 0, n);
                    out.write(buffer, 0, n);
                    long now = System.currentTimeMillis();
                    if (progress != null && (now - lastReport >= PROGRESS_INTERVAL_MS || done == total)) {
                        lastReport = now;
                        progress.onProgress(done, total);
                    }
                }
            }
            if (done != expectedSize) throw new IntegrityException("The download was cut short (" + done + " of " + expectedSize + " bytes)");
            String actual = UpdateLogic.hex(digest.digest());
            if (!actual.equalsIgnoreCase(expectedSha256)) throw new IntegrityException("The download does not match the release checksum");
            if (dest.exists() && !dest.delete()) throw new IOException("Cannot replace " + dest);
            if (!part.renameTo(dest)) throw new IOException("Cannot move the download into place");
            if (progress != null) progress.onProgress(done, total);
        } catch (IOException | RuntimeException e) {
            part.delete();
            if (e instanceof IOException && !(e instanceof CancelledException)) cancel.check();
            throw e;
        } finally {
            connection.disconnect();
        }
    }
}
