package dev.revancedphotos.pixeltools;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The calls to the JSON endpoints of the photo services. Redirects are not followed (each service's own
 * redirects are handled where they are expected), a reply is cut off at 32 MB, and a call that fails for a
 * reason that can pass (no connection, a busy server) is tried again a couple of times. No Android
 * classes, so a plain JVM can test it.
 */
final class AlbumHttp {
    private AlbumHttp() {}

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 40_000;
    private static final int MAX_ATTEMPTS = 3;
    /** An iCloud Shared Album of 5,000 items is about 5 MB of JSON. */
    static final int MAX_REPLY_BYTES = 32 << 20;

    static final class Reply {
        final int status;
        private final Map<String, List<String>> headers;
        final byte[] body;

        Reply(int status, Map<String, List<String>> headers, byte[] body) {
            this.status = status;
            this.headers = headers;
            this.body = body;
        }

        /** The first value of a header, or null. */
        String header(String name) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name) && !e.getValue().isEmpty()) return e.getValue().get(0);
            }
            return null;
        }

        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    /** One call. `body` is null for a call without one. */
    static Reply call(String method, URL url, String contentType, byte[] body, Map<String, String> headers, Cancel cancel)
            throws IOException {
        IOException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            cancel.check();
            try {
                Reply reply = once(method, url, contentType, body, headers, cancel);
                boolean passing = reply.status == 408 || reply.status == 425 || reply.status == 429 || reply.status >= 500;
                if (!passing || attempt == MAX_ATTEMPTS) return reply;
            } catch (Cancel.CancelledException e) {
                throw e;
            } catch (IOException e) {
                cancel.check();
                if (attempt == MAX_ATTEMPTS) throw e;
                last = e;
            }
            pause(attempt == 1 ? 1_000 : 3_000, cancel);
        }
        throw last != null ? last : new IOException("The call failed");
    }

    private static void pause(long ms, Cancel cancel) throws IOException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            cancel.check();
            try {
                Thread.sleep(Math.min(200, Math.max(1, end - System.currentTimeMillis())));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Cancel.CancelledException();
            }
        }
    }

    private static Reply once(String method, URL url, String contentType, byte[] body, Map<String, String> headers, Cancel cancel)
            throws IOException {
        URL target = Transport.target(url);
        HttpURLConnection connection = (HttpURLConnection) target.openConnection();
        Closeable closer = disconnecter(connection);
        cancel.attach(closer);
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Accept", "*/*");
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (contentType != null) connection.setRequestProperty("Content-Type", contentType);
            for (Map.Entry<String, String> h : (headers == null ? Collections.<String, String>emptyMap() : headers).entrySet()) {
                connection.setRequestProperty(h.getKey(), h.getValue());
            }
            if (body != null) {
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(body);
                }
            }
            int status;
            try {
                status = connection.getResponseCode();
            } catch (IOException e) {
                cancel.check();
                throw e;
            }
            InputStream in = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            byte[] data = in == null ? new byte[0] : readLimited(in);
            return new Reply(status, connection.getHeaderFields(), data);
        } catch (IOException e) {
            cancel.check();
            throw e;
        } finally {
            cancel.detach(closer);
            connection.disconnect();
        }
    }

    private static byte[] readLimited(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (out.size() + n > MAX_REPLY_BYTES) throw new AlbumException(AlbumException.Reason.SERVER, "The service's answer is too large.");
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static Closeable disconnecter(final HttpURLConnection connection) {
        return new Closeable() {
            @Override
            public void close() {
                connection.disconnect();
            }
        };
    }

    // ---- shared by the services -----------------------------------------------------------------------------

    /**
     * True when `url` is https on `domain` or one of its subdomains, on the default port, without a user
     * name. Every address that comes out of a service's answer has to pass this before it is called.
     */
    static boolean trustedHost(URL url, String... domains) {
        if (url == null || !"https".equals(url.getProtocol()) || url.getUserInfo() != null) return false;
        if (url.getPort() != -1 && url.getPort() != 443) return false;
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        for (String d : domains) {
            if (host.equals(d) || host.endsWith("." + d)) return true;
        }
        return false;
    }

    /** `value` parsed as an address, or null when it is not one. */
    static URL parseUrl(String value) {
        try {
            return new URL(value);
        } catch (MalformedURLException e) {
            return null;
        }
    }

    /** An address that was built from parts this class has checked; a malformed one is the caller's bug. */
    static URL url(String value) throws AlbumException {
        URL url = parseUrl(value);
        if (url == null) throw new AlbumException(AlbumException.Reason.SERVER);
        return url;
    }

    /** JSON text posted as the body of a call. */
    static byte[] jsonBody(Object value) {
        return Json.write(value).getBytes(StandardCharsets.UTF_8);
    }

    /** The reply of a call as JSON, or an AlbumException for a status other than 200 or text that is not JSON. */
    static Object jsonReply(Reply reply) throws AlbumException {
        if (reply.status != 200) throw AlbumException.forStatus(reply.status);
        try {
            return Json.parse(reply.text());
        } catch (Json.ParseException e) {
            throw new AlbumException(AlbumException.Reason.SERVER);
        }
    }
}
