package dev.revancedphotos.pixeltools;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches one photo or video from an http or https link into a {@link Sink}. Redirects are followed by hand
 * (headers such as a password are never sent to another host), the file name comes from the server's
 * Content-Disposition or the link, a page that is not a photo or a video is refused with a clear reason,
 * and a failed attempt is retried a few times. No Android classes, so a plain JVM can test it.
 */
final class Downloader {
    private Downloader() {}

    static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36";
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int MAX_REDIRECTS = 8;
    private static final int MAX_ATTEMPTS = 3;
    private static final long MAX_RETRY_WAIT_MS = 30_000;

    /** What to fetch. `headers` are sent to the first host only. */
    static final class Request {
        final URL url;
        final Map<String, String> headers;
        /** A name to use when neither the server nor the link has one. */
        final String nameHint;
        /** The server percent-encodes the file name in Content-Disposition (Google Photos does). */
        final boolean percentEncodedNames;
        /** When the photo or video was taken, in milliseconds since 1970; 0 when that is not known. */
        final long takenMillis;
        /** How long to wait for the server's answer and between two reads; 0 for the default of 30 seconds. */
        final int readTimeoutMs;

        Request(URL url, Map<String, String> headers, String nameHint) {
            this(url, headers, nameHint, false, 0, 0);
        }

        Request(URL url, Map<String, String> headers, String nameHint, boolean percentEncodedNames, long takenMillis, int readTimeoutMs) {
            this.url = url;
            this.headers = headers == null ? Collections.<String, String>emptyMap() : new LinkedHashMap<String, String>(headers);
            this.nameHint = nameHint;
            this.percentEncodedNames = percentEncodedNames;
            this.takenMillis = takenMillis;
            this.readTimeoutMs = readTimeoutMs;
        }

        Request(URL url) {
            this(url, null, null);
        }
    }

    /** What was stored. */
    static final class Fetched {
        final String name;
        final String mime;
        final long bytes;
        /** The sink's identifier of the committed file. */
        final String result;

        Fetched(String name, String mime, long bytes, String result) {
            this.name = name;
            this.mime = mime;
            this.bytes = bytes;
            this.result = result;
        }
    }

    interface Progress {
        /** Bytes written since the last call; negative when an attempt that wrote some is thrown away. */
        void onBytes(long delta);
    }

    /** The link opens something that is not a photo or a video. Not retried. */
    static final class NotMediaException extends IOException {
        NotMediaException(String message) {
            super(message);
        }
    }

    /** The server answered with something other than 200. */
    static final class HttpStatusException extends IOException {
        final int code;
        final long retryAfterMs;

        HttpStatusException(int code, String host, long retryAfterMs) {
            super("HTTP " + code + " from " + host);
            this.code = code;
            this.retryAfterMs = retryAfterMs;
        }

        boolean retryable() {
            return code == 408 || code == 425 || code == 429 || code >= 500;
        }
    }

    static Fetched fetch(Request request, Sink sink, Progress progress, Cancel cancel) throws IOException {
        IOException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            cancel.check();
            try {
                return fetchOnce(request, sink, progress, cancel);
            } catch (Cancel.CancelledException e) {
                throw e;
            } catch (NotMediaException e) {
                throw e;
            } catch (HttpStatusException e) {
                if (!e.retryable() || attempt == MAX_ATTEMPTS) throw e;
                last = e;
                sleep(e.retryAfterMs > 0 ? Math.min(e.retryAfterMs, MAX_RETRY_WAIT_MS) : backoff(attempt), cancel);
            } catch (IOException e) {
                cancel.check();
                if (attempt == MAX_ATTEMPTS) throw e;
                last = e;
                sleep(backoff(attempt), cancel);
            }
        }
        throw last != null ? last : new IOException("Download failed");
    }

    private static long backoff(int attempt) {
        return attempt == 1 ? 1_000 : 3_000;
    }

    private static void sleep(long ms, Cancel cancel) throws IOException {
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

    private static Fetched fetchOnce(Request request, Sink sink, Progress progress, Cancel cancel) throws IOException {
        Opened opened = open(request, cancel);
        HttpURLConnection connection = opened.connection;
        Closeable closer = disconnecter(connection);
        long written = 0;
        Sink.Target target = null;
        try {
            String contentType = connection.getContentType();
            String name = chooseName(connection.getHeaderField("Content-Disposition"), opened.finalUrl, request.nameHint, contentType,
                    request.percentEncodedNames);
            if (!Media.isMedia(contentType, name)) throw new NotMediaException(describeNotMedia(contentType));
            String type = Media.baseType(contentType);
            String mime = type.startsWith("image/") || type.startsWith("video/") ? type : Media.mimeFor(name);
            long declared = connection.getContentLengthLong();
            target = sink.open(name, mime, request.takenMillis);
            try (InputStream in = connection.getInputStream()) {
                OutputStream out = target.stream();
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    cancel.check();
                    out.write(buffer, 0, n);
                    written += n;
                    if (progress != null) progress.onBytes(n);
                }
                out.flush();
            }
            if (declared >= 0 && written != declared) {
                throw new IOException("The download was cut short (" + written + " of " + declared + " bytes)");
            }
            if (written == 0) throw new IOException("The file is empty");
            String result = target.commit();
            target = null;
            return new Fetched(name, mime, written, result);
        } catch (IOException | RuntimeException e) {
            if (progress != null && written > 0) progress.onBytes(-written);
            throw e;
        } finally {
            if (target != null) target.abort();
            cancel.detach(closer);
            connection.disconnect();
        }
    }

    private static final class Opened {
        final HttpURLConnection connection;
        final URL finalUrl;

        Opened(HttpURLConnection connection, URL finalUrl) {
            this.connection = connection;
            this.finalUrl = finalUrl;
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

    private static Opened open(Request request, Cancel cancel) throws IOException {
        URL url = request.url;
        String firstHost = url.getHost();
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            cancel.check();
            String protocol = url.getProtocol();
            if (!"http".equals(protocol) && !"https".equals(protocol)) throw new IOException("Only http and https links are supported");
            // Tests send the connection to a local server; the checks and the name of the file use the real address.
            HttpURLConnection connection = (HttpURLConnection) Transport.target(url).openConnection();
            Closeable closer = disconnecter(connection);
            cancel.attach(closer);
            boolean keep = false;
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(request.readTimeoutMs > 0 ? request.readTimeoutMs : READ_TIMEOUT_MS);
                connection.setRequestProperty("User-Agent", USER_AGENT);
                connection.setRequestProperty("Accept", "*/*");
                connection.setRequestProperty("Accept-Encoding", "identity");
                if (url.getHost().equalsIgnoreCase(firstHost)) {
                    for (Map.Entry<String, String> h : request.headers.entrySet()) connection.setRequestProperty(h.getKey(), h.getValue());
                }
                int code;
                try {
                    code = connection.getResponseCode();
                } catch (IOException e) {
                    cancel.check();
                    throw e;
                }
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.isEmpty()) throw new IOException("Redirect without a location");
                    url = new URL(url, location);
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    throw new HttpStatusException(code, url.getHost(), retryAfter(connection.getHeaderField("Retry-After")));
                }
                keep = true;
                return new Opened(connection, url);
            } finally {
                if (!keep) {
                    cancel.detach(closer);
                    connection.disconnect();
                }
            }
        }
        throw new IOException("Too many redirects");
    }

    /** Retry-After as milliseconds when it is a number of seconds; 0 otherwise. */
    static long retryAfter(String header) {
        if (header == null) return 0;
        try {
            long seconds = Long.parseLong(header.trim());
            return seconds < 0 ? 0 : seconds * 1000;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ---- names ---------------------------------------------------------------------------------------

    private static final Pattern DISPOSITION_STAR = Pattern.compile("filename\\*\\s*=\\s*([^']*)'[^']*'([^;]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern DISPOSITION_QUOTED = Pattern.compile("filename\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern DISPOSITION_PLAIN = Pattern.compile("filename\\s*=\\s*([^;\"]+)", Pattern.CASE_INSENSITIVE);

    /** The file name in a Content-Disposition header, or null. */
    static String nameFromDisposition(String header) {
        if (header == null) return null;
        Matcher star = DISPOSITION_STAR.matcher(header);
        if (star.find()) {
            String charset = star.group(1).trim();
            String decoded = percentDecode(star.group(2).trim(), charset.isEmpty() ? "UTF-8" : charset);
            if (decoded != null && !decoded.isEmpty()) return decoded;
        }
        Matcher quoted = DISPOSITION_QUOTED.matcher(header);
        if (quoted.find()) return quoted.group(1).replace("\\\"", "\"").replace("\\\\", "\\");
        Matcher plain = DISPOSITION_PLAIN.matcher(header);
        if (plain.find()) return plain.group(1).trim();
        return null;
    }

    /** `value` with its %XX escapes decoded as UTF-8; null when a "%" is not an escape or the bytes are not UTF-8. */
    static String percentDecodeUtf8(String value) {
        if (value.indexOf('%') < 0) return value;
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '%') {
                byte[] plain = String.valueOf(c).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                // A surrogate pair is two chars; encode them together.
                if (Character.isHighSurrogate(c) && i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1))) {
                    plain = value.substring(i, i + 2).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    i++;
                }
                bytes.write(plain, 0, plain.length);
                continue;
            }
            if (i + 2 >= value.length()) return null;
            int hi = Character.digit(value.charAt(i + 1), 16);
            int lo = Character.digit(value.charAt(i + 2), 16);
            if (hi < 0 || lo < 0) return null;
            bytes.write(hi * 16 + lo);
            i += 2;
        }
        try {
            return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            return null;
        }
    }

    private static String percentDecode(String value, String charset) {
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), charset);
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return null;
        }
    }

    /** The last path segment of a link, decoded; empty when the path has none. */
    static String nameFromUrl(URL url) {
        String path = url.getPath();
        if (path == null) return "";
        int slash = path.lastIndexOf('/');
        String segment = slash >= 0 ? path.substring(slash + 1) : path;
        String decoded = percentDecode(segment, "UTF-8");
        return decoded == null ? segment : decoded;
    }

    /**
     * The name to store: the server's own, else the link's, else the hint; cleaned, and with an extension
     * taken from the content type when the name has none.
     */
    static String chooseName(String disposition, URL url, String hint, String contentType) {
        return chooseName(disposition, url, hint, contentType, false);
    }

    /**
     * As above. With `percentEncoded`, a name from the server that is percent-encoded UTF-8 is decoded (Google
     * Photos sends "%E7%84%A1%E9%A1%8C.jpg"); a name with a "%" that is not an escape is kept as it was sent.
     */
    static String chooseName(String disposition, URL url, String hint, String contentType, boolean percentEncoded) {
        String raw = nameFromDisposition(disposition);
        if (percentEncoded && raw != null) {
            String decoded = percentDecodeUtf8(raw);
            if (decoded != null && !decoded.isEmpty()) raw = decoded;
        }
        if (raw == null || raw.trim().isEmpty()) raw = nameFromUrl(url);
        if (raw == null || raw.trim().isEmpty()) raw = hint;
        if (raw == null || raw.trim().isEmpty()) raw = "download";
        String name = Media.cleanName(raw);
        if (Media.extensionOf(name).isEmpty() || (!Media.hasImageExtension(name) && !Media.hasVideoExtension(name))) {
            String ext = Media.extensionFor(contentType);
            if (!ext.isEmpty()) name = name + "." + ext;
        }
        return name;
    }

    private static String describeNotMedia(String contentType) {
        String type = Media.baseType(contentType);
        if (type.equals("text/html") || type.equals("application/xhtml+xml")) {
            return "This link opens a web page, not a photo or video";
        }
        if (type.isEmpty()) return "The link does not say what it is, and its name is not a photo or video";
        return "This link is not a photo or video (" + type.toLowerCase(Locale.ROOT) + ")";
    }
}
