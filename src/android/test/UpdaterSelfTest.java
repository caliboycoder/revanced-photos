package dev.revancedphotos.updater;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests of the parts of the updater that do not need Android: the ordering of builds, the URL rules and
 * the HTTP client, against a local server. Run by tests/updater.test.ts; it prints "OK n" when every
 * check passed and exits with 1 otherwise.
 */
public final class UpdaterSelfTest {
    private static int checks;
    private static HttpServer server;
    private static int port;
    private static final byte[] PAYLOAD = new byte[300_000];

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < PAYLOAD.length; i++) PAYLOAD[i] = (byte) (i * 31 + 7);
        try {
            logic();
            startServer();
            http();
            System.out.println("OK " + checks);
        } catch (Throwable t) {
            t.printStackTrace();
            System.out.println("FAILED after " + checks + " checks");
            System.exit(1);
        } finally {
            if (server != null) server.stop(0);
        }
    }

    // ---- UpdateLogic ----------------------------------------------------------------------------

    private static void logic() throws Exception {
        // A higher Photos version always wins, whatever the commit times say.
        isTrue(UpdateLogic.isNewer(200, 1, 100, 999));
        isTrue(!UpdateLogic.isNewer(100, 999, 200, 1));
        // The same Photos version: the newer commit wins, the same commit is not an update.
        isTrue(UpdateLogic.isNewer(100, 2000, 100, 1000));
        isTrue(!UpdateLogic.isNewer(100, 1000, 100, 1000));
        isTrue(!UpdateLogic.isNewer(100, 500, 100, 1000));
        // An installed build without a commit time (0) is older than any dated release of its version.
        isTrue(UpdateLogic.isNewer(100, 1, 100, 0));

        String[] allowed = {
            "https://github.com/o/r/releases/latest/download/release-meta.json",
            "https://release-assets.githubusercontent.com/github-production-release-asset/1?sig=x",
            "https://objects.githubusercontent.com/x",
            "https://GITHUB.com/o/r",
            "https://github.com:443/o/r",
        };
        for (String u : allowed) isTrue("allowed: " + u, UpdateLogic.isAllowedUrl(new URL(u)));
        String[] denied = {
            "http://github.com/o/r",
            "https://github.com.evil.example/o/r",
            "https://evilgithub.com/o/r",
            "https://evilgithubusercontent.com/x",
            "https://githubusercontent.com/x",
            "https://x.githubusercontent.com.evil.example/x",
            "https://user@github.com/o/r",
            "https://github.com:8443/o/r",
            "https://api.example.com/",
            "ftp://github.com/x",
        };
        for (String u : denied) isTrue("denied: " + u, !UpdateLogic.isAllowedUrl(new URL(u)));
        isTrue(!UpdateLogic.isAllowedUrl(null));

        eq("https://github.com/caliboycoder/revanced-photos/releases/latest/download/release-meta.json",
            UpdateLogic.metaUrl("caliboycoder/revanced-photos", "").toString());
        eq("https://github.com/o/r/releases/download/test-1/release-meta.json", UpdateLogic.metaUrl("o/r", "test-1").toString());
        eq("https://github.com/o/r/releases/download/v8.3.0.1/GooglePhotos-v8.3.0.1-PixelXL-unlimited.apk",
            UpdateLogic.assetUrl("o/r", "v8.3.0.1", "GooglePhotos-v8.3.0.1-PixelXL-unlimited.apk").toString());
        rejects(() -> UpdateLogic.metaUrl("not a repo", ""));
        rejects(() -> UpdateLogic.metaUrl("o/r/extra", ""));
        rejects(() -> UpdateLogic.metaUrl("../x", ""));
        rejects(() -> UpdateLogic.metaUrl("o/r", "../../x"));
        rejects(() -> UpdateLogic.metaUrl("o/r", "a b"));
        rejects(() -> UpdateLogic.assetUrl("o/r", "v1", "../evil.apk"));
        rejects(() -> UpdateLogic.assetUrl("o/r", "v1", "a/b.apk"));
        rejects(() -> UpdateLogic.assetUrl("o/r", "v1", "evil.sh"));
        rejects(() -> UpdateLogic.assetUrl("o/r", "v1", "a b.apk"));

        eq("0a0b", UpdateLogic.hex(new byte[] {10, 11}));
        eq("ff00", UpdateLogic.hex(new byte[] {(byte) 255, 0}));
        eq("512 B", UpdateLogic.formatSize(512));
        eq("227 MB", UpdateLogic.formatSize(227L * 1024 * 1024));
        eq("1.5 MB", UpdateLogic.formatSize(1_572_864));
    }

    // ---- Http ------------------------------------------------------------------------------------

    private static final Http.Policy LOCAL = new Http.Policy() {
        @Override
        public boolean allows(URL url) {
            return "http".equals(url.getProtocol()) && "127.0.0.1".equals(url.getHost());
        }
    };

    private static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        port = server.getAddress().getPort();
        route("/meta", 200, "{\"ok\":true}".getBytes(StandardCharsets.UTF_8), null, -1);
        route("/big", 200, new byte[2_000_000], null, -1);
        route("/file", 200, PAYLOAD, null, -1);
        route("/short", 200, java.util.Arrays.copyOf(PAYLOAD, 1000), null, PAYLOAD.length);
        route("/missing", 404, new byte[0], null, -1);
        route("/redirect", 302, new byte[0], "/file", -1);
        route("/redirect-meta", 302, new byte[0], "/meta", -1);
        route("/redirect-twice", 302, new byte[0], "/redirect", -1);
        route("/redirect-away", 302, new byte[0], "http://evil.example/x", -1);
        route("/redirect-loop", 302, new byte[0], "/redirect-loop", -1);
        route("/slow", 200, PAYLOAD, null, -1);
        server.start();
    }

    private static void route(String path, final int status, final byte[] body, final String location, final int declaredLength) {
        server.createContext(path, new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                if (location != null) exchange.getResponseHeaders().add("Location", location);
                boolean slow = exchange.getRequestURI().getPath().equals("/slow");
                long length = body.length == 0 ? -1 : (declaredLength >= 0 ? declaredLength : body.length);
                exchange.sendResponseHeaders(status, length == -1 ? -1 : length);
                if (length == -1) {
                    exchange.close();
                    return;
                }
                try (OutputStream out = exchange.getResponseBody()) {
                    if (slow) {
                        for (int i = 0; i < body.length; i += 10_000) {
                            out.write(body, i, Math.min(10_000, body.length - i));
                            out.flush();
                            sleep(40);
                        }
                    } else {
                        out.write(body);
                    }
                } catch (IOException ignored) {
                    // The client went away (cancel and truncation tests).
                }
            }
        });
    }

    private static URL url(String path) throws MalformedURLException {
        return new URL("http://127.0.0.1:" + port + path);
    }

    private static void http() throws Exception {
        Http.Cancel none = new Http.Cancel();
        eq("{\"ok\":true}", Http.readText(url("/meta"), LOCAL, 1000, none));
        eq("{\"ok\":true}", Http.readText(url("/redirect-meta"), LOCAL, 1000, none));
        fails("HTTP 404", () -> Http.readText(url("/missing"), LOCAL, 1000, new Http.Cancel()));
        fails("larger than", () -> Http.readText(url("/big"), LOCAL, 1000, new Http.Cancel()));

        // Redirects: followed within the policy, refused outside it, bounded.
        fails("Blocked request", () -> Http.readText(url("/redirect-away"), LOCAL, 1000, new Http.Cancel()));
        fails("Too many redirects", () -> Http.readText(url("/redirect-loop"), LOCAL, 1000, new Http.Cancel()));
        fails("Blocked request", () -> Http.readText(url("/meta"), new Http.Policy() {
            @Override
            public boolean allows(URL u) {
                return false;
            }
        }, 1000, new Http.Cancel()));

        File dir = Files.createTempDirectory("updater-test").toFile();
        String sha = sha256(PAYLOAD);

        // A good download appears under its final name and leaves no .part file.
        File ok = new File(dir, "ok.apk");
        final AtomicInteger lastDone = new AtomicInteger();
        Http.download(url("/file"), LOCAL, ok, PAYLOAD.length, sha, new Http.Progress() {
            @Override
            public void onProgress(long done, long total) {
                lastDone.set((int) done);
            }
        }, new Http.Cancel());
        isTrue(java.util.Arrays.equals(PAYLOAD, Files.readAllBytes(ok.toPath())));
        eq(PAYLOAD.length, lastDone.get());
        isTrue(!new File(ok.getPath() + ".part").exists());

        // The same through redirects.
        File viaRedirect = new File(dir, "redirect.apk");
        Http.download(url("/redirect-twice"), LOCAL, viaRedirect, PAYLOAD.length, sha.toUpperCase(), null, new Http.Cancel());
        isTrue(viaRedirect.length() == PAYLOAD.length);

        // A wrong checksum, a wrong size or a truncated body never produce the final file.
        File bad = new File(dir, "bad.apk");
        failsWith(Http.IntegrityException.class, () -> Http.download(url("/file"), LOCAL, bad, PAYLOAD.length, sha256(new byte[] {1}), null, new Http.Cancel()));
        isTrue(!bad.exists() && !new File(bad.getPath() + ".part").exists());
        failsWith(Http.IntegrityException.class, () -> Http.download(url("/file"), LOCAL, bad, PAYLOAD.length - 1, sha, null, new Http.Cancel()));
        failsWith(Http.IntegrityException.class, () -> Http.download(url("/file"), LOCAL, bad, PAYLOAD.length + 1, sha, null, new Http.Cancel()));
        isTrue(!bad.exists() && !new File(bad.getPath() + ".part").exists());
        final File truncated = new File(dir, "truncated.apk");
        fails("", () -> Http.download(url("/short"), LOCAL, truncated, PAYLOAD.length, sha, null, new Http.Cancel()));
        isTrue(!truncated.exists() && !new File(truncated.getPath() + ".part").exists());
        fails("HTTP 404", () -> Http.download(url("/missing"), LOCAL, new File(dir, "m.apk"), 10, sha, null, new Http.Cancel()));
        fails("Blocked request", () -> Http.download(url("/redirect-away"), LOCAL, new File(dir, "e.apk"), 10, sha, null, new Http.Cancel()));

        // A good file already in place is replaced only by a good download.
        Files.write(new File(dir, "keep.apk").toPath(), new byte[] {9});
        fails("", () -> Http.download(url("/file"), LOCAL, new File(dir, "keep.apk"), PAYLOAD.length, sha256(new byte[] {2}), null, new Http.Cancel()));
        isTrue(new File(dir, "keep.apk").length() == 1);

        // Cancelling stops a slow download and cleans up.
        final Http.Cancel cancel = new Http.Cancel();
        final File cancelled = new File(dir, "cancelled.apk");
        final Throwable[] error = new Throwable[1];
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Http.download(url("/slow"), LOCAL, cancelled, PAYLOAD.length, sha, null, cancel);
                } catch (Throwable e) {
                    error[0] = e;
                }
            }
        });
        t.start();
        sleep(250);
        cancel.cancel();
        t.join(10_000);
        isTrue(!t.isAlive());
        isTrue("cancel raises CancelledException, got " + error[0], error[0] instanceof Http.CancelledException);
        isTrue(!cancelled.exists() && !new File(cancelled.getPath() + ".part").exists());

        // A cancel that happened before the request prevents it.
        Http.Cancel already = new Http.Cancel();
        already.cancel();
        failsWith(Http.CancelledException.class, () -> Http.readText(url("/meta"), LOCAL, 1000, already));
    }

    // ---- helpers -------------------------------------------------------------------------------

    private interface Body {
        void run() throws Exception;
    }

    private static void rejects(Body body) {
        failsWith(MalformedURLException.class, body);
    }

    private static void fails(String messagePart, Body body) {
        try {
            body.run();
        } catch (Exception e) {
            checks++;
            if (!messagePart.isEmpty() && (e.getMessage() == null || !e.getMessage().contains(messagePart))) {
                throw new AssertionError("expected a failure containing '" + messagePart + "', got " + e);
            }
            return;
        }
        throw new AssertionError("expected a failure containing '" + messagePart + "'");
    }

    private static void failsWith(Class<? extends Exception> type, Body body) {
        try {
            body.run();
        } catch (Exception e) {
            checks++;
            if (!type.isInstance(e)) throw new AssertionError("expected " + type.getSimpleName() + ", got " + e);
            return;
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    private static void isTrue(boolean condition) {
        isTrue("check " + (checks + 1), condition);
    }

    private static void isTrue(String what, boolean condition) {
        checks++;
        if (!condition) throw new AssertionError("failed: " + what);
    }

    private static void eq(Object expected, Object actual) {
        checks++;
        if (!expected.equals(actual)) throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }

    private static String sha256(byte[] data) throws Exception {
        return UpdateLogic.hex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
