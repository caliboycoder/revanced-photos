package dev.revancedphotos.pixeltools;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests of the shared-album code that need no Android classes: reading the answers of Google Photos and
 * iCloud, listing albums, fetching their items, and what happens when a service says no. The services are
 * a local server that answers for any host (the address of every call is sent to it with the real host as
 * the first part of the path), with the answers of the iOS app's own tests as the fixtures. Run by
 * tests/core/toolsJava.test.ts; it prints "OK n" when every check passed and exits with 1 otherwise.
 */
public final class AlbumSelfTest {
    private static final AtomicInteger CHECKS = new AtomicInteger();
    private static HttpServer server;
    private static java.util.concurrent.ExecutorService executor;
    private static int port;
    private static File work;
    private static final byte[] JPEG = {(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0, ' ', 'a', ' ', 'p', 'h', 'o', 't', 'o'};

    // ---- the services ------------------------------------------------------------------------------------

    private interface Route {
        void handle(HttpExchange e, String path, String query, String body) throws IOException;
    }

    private static final Map<String, Route> ROUTES = new ConcurrentHashMap<String, Route>();
    private static final List<String> REQUESTS = Collections.synchronizedList(new ArrayList<String>());

    private static void host(String host, Route route) {
        ROUTES.put(host, route);
    }

    private static int requestsTo(String prefix) {
        int n = 0;
        synchronized (REQUESTS) {
            for (String r : REQUESTS) if (r.startsWith(prefix)) n++;
        }
        return n;
    }

    private static void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        port = server.getAddress().getPort();
        executor = java.util.concurrent.Executors.newFixedThreadPool(8);
        server.setExecutor(executor);
        server.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                String raw = e.getRequestURI().getRawPath();
                int slash = raw.indexOf('/', 1);
                String host = raw.substring(1, slash);
                String path;
                try {
                    path = new java.net.URI(raw.substring(slash)).getPath();
                } catch (java.net.URISyntaxException ex) {
                    path = raw.substring(slash);
                }
                String query = e.getRequestURI().getRawQuery() == null ? "" : e.getRequestURI().getRawQuery();
                String body = new String(readAll(e.getRequestBody()), StandardCharsets.UTF_8);
                REQUESTS.add(host + " " + path);
                Route route = ROUTES.get(host);
                if (route == null) {
                    send(e, 502, "text/plain", "no such host".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                route.handle(e, path, query, body);
            }
        });
        server.start();
        Transport.rewrite = new Transport.Rewrite() {
            @Override
            public URL apply(URL url) throws java.net.MalformedURLException {
                return new URL("http", "127.0.0.1", port, "/" + url.getHost() + url.getFile());
            }
        };
    }

    private static void resetServices() {
        ROUTES.clear();
        REQUESTS.clear();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        return out.toByteArray();
    }

    private static void send(HttpExchange e, int status, String type, byte[] body, String... headers) throws IOException {
        if (type != null) e.getResponseHeaders().set("Content-Type", type);
        for (int i = 0; i + 1 < headers.length; i += 2) e.getResponseHeaders().set(headers[i], headers[i + 1]);
        e.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            OutputStream out = e.getResponseBody();
            out.write(body);
            out.close();
        }
        e.close();
    }

    private static void sendJson(HttpExchange e, Object json) throws IOException {
        send(e, 200, "application/json", Json.write(json).getBytes(StandardCharsets.UTF_8));
    }

    private static void sendText(HttpExchange e, int status, String text) throws IOException {
        send(e, status, "text/plain", text.getBytes(StandardCharsets.UTF_8));
    }

    private static Object requestJson(String body) throws Exception {
        return Json.parse(body);
    }

    // ---- a sink that writes into a directory ----------------------------------------------------------------

    private static final class DirSink implements Sink {
        final File dir;
        final List<Long> taken = Collections.synchronizedList(new ArrayList<Long>());

        DirSink(File dir) {
            this.dir = dir;
            dir.mkdirs();
        }

        @Override
        public Target open(final String name, String mime, long takenMillis) throws IOException {
            taken.add(takenMillis);
            final File file = new File(dir, onDisk(name));
            final FileOutputStream out = new FileOutputStream(file);
            return new Target() {
                @Override
                public OutputStream stream() {
                    return out;
                }

                @Override
                public String commit() throws IOException {
                    out.close();
                    return name;
                }

                @Override
                public void abort() {
                    try {
                        out.close();
                    } catch (IOException ignored) {
                        // Deleted next.
                    }
                    file.delete();
                }
            };
        }

        /** File names are kept ASCII on disk, so the test does not depend on the locale of the machine. */
        private static String onDisk(String name) throws IOException {
            return URLDecoderFree.encode(name);
        }

        /** The bytes of a stored file as one char each, so a binary file compares equal to its Latin-1 text. */
        String read(String name) throws IOException {
            FileInputStream in = new FileInputStream(new File(dir, onDisk(name)));
            try {
                return new String(readAll(in), StandardCharsets.ISO_8859_1);
            } finally {
                in.close();
            }
        }

        List<String> names() throws IOException {
            String[] list = dir.list();
            List<String> names = new ArrayList<String>();
            if (list != null) for (String f : list) names.add(URLDecoder.decode(f, "UTF-8"));
            Collections.sort(names);
            return names;
        }
    }

    /** URL-encoding with "+" and "*" escaped, which is what a file name needs to be plain ASCII. */
    private static final class URLDecoderFree {
        static String encode(String name) throws IOException {
            return java.net.URLEncoder.encode(name, "UTF-8").replace("*", "%2A");
        }
    }

    private static File newDir(String name) {
        File dir = new File(work, name);
        dir.mkdirs();
        return dir;
    }

    private static final Albums.Found NO_PROGRESS = new Albums.Found() {
        @Override
        public void onFound(int count) {}
    };

    private static Albums.Album expand(String link) throws IOException {
        return source(link).expand(NO_PROGRESS, new Cancel());
    }

    private static Albums.Source source(String link) {
        Albums.Source source = Albums.sourceFor(link);
        isTrue("not an album link: " + link, source != null);
        return source;
    }

    private static Downloader.Fetched fetch(String link, String ref, DirSink sink) throws IOException {
        return fetch(source(link), item(ref), sink);
    }

    private static Downloader.Fetched fetch(Albums.Source source, Albums.Item item, DirSink sink) throws IOException {
        return source.fetch(item, sink, null, new Cancel());
    }

    private static Albums.Item item(String ref) {
        return new Albums.Item(ref, "", false, 0, 0);
    }

    /** Runs `action`, which has to fail with an AlbumException of the given reason. */
    private interface Action {
        void run() throws Exception;
    }

    private static void fails(AlbumException.Reason reason, Action action) throws Exception {
        try {
            action.run();
        } catch (AlbumException e) {
            eq(reason, e.reason);
            return;
        }
        throw new AssertionError("expected an AlbumException (" + reason + ") and got none, after " + CHECKS.get() + " checks");
    }

    // ---- main ------------------------------------------------------------------------------------------------

    public static void main(String[] args) throws Exception {
        // The JDK's HttpURLConnection drops "Origin", which the services want; Android's does not. Has to be set
        // before the class is first used.
        System.setProperty("sun.net.http.allowRestrictedHeaders", "true");
        work = File.createTempFile("pixel-albums-test", "");
        work.delete();
        work.mkdirs();
        try {
            json();
            kinds();
            names();
            startServer();
            google();
            sharedStreams();
            cloudKit();
            sharedCollection();
            http();
            timeouts();
            large();
            batches();
            System.out.println("OK " + CHECKS.get());
        } catch (Throwable t) {
            t.printStackTrace();
            System.out.println("FAILED after " + CHECKS.get() + " checks");
            System.exit(1);
        } finally {
            if (server != null) server.stop(0);
            if (executor != null) executor.shutdownNow();
            deleteTree(work);
        }
    }

    // ---- Json ---------------------------------------------------------------------------------------------------

    private static void json() throws Exception {
        Object v = Json.parse(" {\"a\": [1, -2, 3.5, 1e3, true, false, null, \"x\\u00e9\\n\\\"\\ud83d\\ude00\"], \"b\": {}, \"c\": []} ");
        List<Object> a = Json.list(Json.get(v, "a"));
        eq(8, a.size());
        eq(Long.valueOf(1), a.get(0));
        eq(Long.valueOf(-2), a.get(1));
        eq(Double.valueOf(3.5), a.get(2));
        eq(Double.valueOf(1000), a.get(3));
        eq(Boolean.TRUE, a.get(4));
        eq(Boolean.FALSE, a.get(5));
        isTrue(a.get(6) == null);
        eq("x\u00e9\n\"\ud83d\ude00", a.get(7));
        isTrue(Json.map(Json.get(v, "b")).isEmpty());
        isTrue(Json.list(Json.get(v, "c")).isEmpty());
        eq(1700000000000L, Json.number(Json.parse("1700000000000"), 0));
        eq(7L, Json.number(Json.parse("7.9"), 0));
        eq(9L, Json.number("x", 9));
        eq(Double.valueOf(1.0E30), Json.parse("1e30"));
        isTrue(Json.parse("123456789012345678901234567890") instanceof Double);

        // The writer's output is read back to the same value, with every character that needs an escape.
        Map<String, Object> out = Json.object("s", "q\"\\\n\t\u0001\u00e9", "n", null, "i", 42, "l", 1700000000123L, "t", Json.array(true, "x", Json.array()));
        eq("{\"s\":\"q\\\"\\\\\\n\\t\\u0001\u00e9\",\"n\":null,\"i\":42,\"l\":1700000000123,\"t\":[true,\"x\",[]]}", Json.write(out));
        Object back = Json.parse(Json.write(out));
        eq("q\"\\\n\t\u0001\u00e9", Json.get(back, "s"));
        eq(42L, Json.number(Json.get(back, "i"), 0));

        // Accessors never throw.
        isTrue(Json.at(null, 0) == null);
        isTrue(Json.at(Json.array(1), 5) == null);
        isTrue(Json.at(Json.array(1), -1) == null);
        isTrue(Json.get("x", "k") == null);
        isTrue(Json.string(5) == null);
        eq("d", Json.stringOr(null, "d"));
        isTrue(!Json.bool("true"));

        // The first value only, or the whole text.
        eq(Long.valueOf(1), Json.parseFirst("1 [2] garbage"));
        for (String bad : new String[] {"", "{", "[1,]", "{\"a\" 1}", "{a:1}", "\"open", "[1 2]", "nul", "-", "1.", "1e", "\"\\x\"", "\"\\u12\"",
                "[1] x", "\"tab\there\""}) {
            expectParseError(bad);
        }
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 150; i++) deep.append('[');
        for (int i = 0; i < 150; i++) deep.append(']');
        expectParseError(deep.toString());
        StringBuilder fine = new StringBuilder();
        for (int i = 0; i < 90; i++) fine.append('[');
        for (int i = 0; i < 90; i++) fine.append(']');
        isTrue(Json.parse(fine.toString()) != null);
    }

    private static void expectParseError(String text) {
        try {
            Json.parse(text);
        } catch (Json.ParseException e) {
            CHECKS.incrementAndGet();
            return;
        }
        throw new AssertionError("parsed: " + text);
    }

    // ---- which links are albums -----------------------------------------------------------------------------------

    private static String kindOf(String link) throws Exception {
        return Albums.kindOf(new URL(link));
    }

    private static void kinds() throws Exception {
        eq("google_photos", kindOf("https://photos.app.goo.gl/AbCdEf123"));
        eq("google_photos", kindOf("https://goo.gl/photos/AbCdEf123"));
        eq("google_photos", kindOf("https://photos.google.com/share/AF1QipAbcdefghij?key=Zm9vYmFyYmF6cXV4"));
        eq("google_photos", kindOf("https://photos.google.com/u/1/share/AF1QipAbcdefghij?key=Zm9vYmFyYmF6cXV4"));
        eq("google_photos", kindOf("https://photos.google.com/share/AF1QipAbcdefghij/photo/AF1QipZyxwvutsrq?key=Zm9vYmFyYmF6cXV4"));
        // Private albums need a sign-in.
        isTrue(kindOf("https://photos.google.com/album/AF1QipAbcdefghij") == null);
        isTrue(kindOf("https://photos.google.com/share/AF1QipAbcdefghij") == null);
        isTrue(kindOf("https://photos.google.com/share/short?key=Zm9vYmFyYmF6cXV4") == null);
        eq("icloud_shared_album", kindOf("https://www.icloud.com/sharedalbum/#B1e5ZhN2vMlt0Z"));
        eq("icloud_shared_album", kindOf("https://www.icloud.com/sharedalbum/en-us/#B1e5ZhN2vMlt0Z"));
        eq("icloud_link", kindOf("https://share.icloud.com/photos/0AziOmDe1WNzvXgu_t4uOStgg"));
        eq("icloud_link", kindOf("https://www.icloud.com/photos/#0AziOmDe1WNzvXgu_t4uOStgg"));
        eq("icloud_link", kindOf("https://photos.icloud.com/shared/album/0bdZYPjRYBpqLBb8g0O5jkHOw"));
        isTrue(kindOf("https://photos.icloud.com/photos") == null);
        isTrue(kindOf("https://www.icloud.com/iclouddrive/0abc#file") == null);
        isTrue(kindOf("https://www.dropbox.com/s/abc/IMG_1.JPG") == null);
        isTrue(kindOf("https://example.com/photo.jpg") == null);
        isTrue(kindOf("https://photos.app.goo.gl.example.com/x") == null);
        isTrue(kindOf("https://notphotos.google.com/share/AF1QipAbcdefghij?key=Zm9vYmFyYmF6cXV4") == null);

        isTrue(Albums.sourceFor("https://example.com/photo.jpg") == null);
        isTrue(Albums.sourceFor("not a link") == null);
        isTrue(Albums.sourceFor("ftp://photos.app.goo.gl/x") == null);
        isTrue(Albums.sourceFor("https://user:pw@photos.app.goo.gl/x") == null);
        isTrue(Albums.sourceFor(null) == null);
        isTrue(Albums.sourceFor("https://photos.app.goo.gl/" + repeat("a", 5000)) == null);
        isTrue(Albums.sourceFor("https://photos.app.goo.gl/short") instanceof GoogleAlbums);
        isTrue(Albums.sourceFor("http://photos.app.goo.gl/short") instanceof GoogleAlbums);
        isTrue(Albums.sourceFor("https://www.icloud.com/sharedalbum/#B1e5ZhN2vMlt0Z") instanceof SharedStreams);
        isTrue(Albums.sourceFor("https://share.icloud.com/photos/0AziOmDe1WNzvXgu_t4uOStgg") instanceof CloudKitAlbums);

        eq(102, SharedStreams.partition("B1e5ZhN2vMlt0Z"));
        eq(2, SharedStreams.partition("A2bcdefghijk"));
        eq(23, SharedStreams.partition("A0bcdefghijk"));
        eq("https://p102-sharedstreams.icloud.com/B1e5ZhN2vMlt0Z/sharedstreams", SharedStreams.baseFor("B1e5ZhN2vMlt0Z"));
        eq("https://p02-sharedstreams.icloud.com/A2bcdefghijk/sharedstreams", SharedStreams.baseFor("A2bcdefghijk"));

        eq("B1e5ZhN2vMlt0Z", SharedStreams.token(new URL("https://www.icloud.com/sharedalbum/#B1e5ZhN2vMlt0Z")));
        eq("B1e5ZhN2vMlt0Z", SharedStreams.token(new URL("https://www.icloud.com/sharedalbum/#/B1e5ZhN2vMlt0Z;extra")));
        eq("B1e5ZhN2vMlt0Z", SharedStreams.token(new URL("https://www.icloud.com/sharedalbum/#B1e5ZhN2vMlt0Z/more")));
        for (String bad : new String[] {"https://www.icloud.com/sharedalbum/", "https://www.icloud.com/sharedalbum/#bad!", "https://www.icloud.com/sharedalbum/#short"}) {
            final URL u = new URL(bad);
            fails(AlbumException.Reason.UNSUPPORTED, new Action() {
                @Override
                public void run() throws Exception {
                    SharedStreams.token(u);
                }
            });
        }
        eq("0AziOmDe1WNzvXgu_t4uOStgg", CloudKitAlbums.guid(new URL("https://share.icloud.com/photos/0AziOmDe1WNzvXgu_t4uOStgg")));
        eq("0AziOmDe1WNzvXgu_t4uOStgg", CloudKitAlbums.guid(new URL("https://www.icloud.com/photos/#0AziOmDe1WNzvXgu_t4uOStgg")));
        eq("0bdZYPjRYBpqLBb8g0O5jkHOw", CloudKitAlbums.guid(new URL("https://photos.icloud.com/shared/album/0bdZYPjRYBpqLBb8g0O5jkHOw")));
        eq("0bdZYPjRYBpqLBb8g0O5jkHOw", CloudKitAlbums.guid(new URL("https://photos.icloud.com/shared/album/0bdZYPjRYBpqLBb8g0O5jkHOw/")));
        fails(AlbumException.Reason.UNSUPPORTED, new Action() {
            @Override
            public void run() throws Exception {
                CloudKitAlbums.guid(new URL("https://photos.icloud.com/other/album/0bdZYPjRYBpqLBb8g0O5jkHOw"));
            }
        });
    }

    // ---- names and titles --------------------------------------------------------------------------------------

    private static void names() throws Exception {
        eq("Trip to Rome", Albums.cleanTitle("  Trip  to\nRome \t"));
        eq("", Albums.cleanTitle(null));
        eq(200, Albums.cleanTitle(repeat("a", 500)).length());
        String emoji = repeat("\ud83d\ude00", 100); // 400 bytes
        String cut = Albums.cleanTitle(emoji);
        isTrue(cut.getBytes(StandardCharsets.UTF_8).length <= 200);
        isTrue(cut.length() % 2 == 0);

        // A name that Google Photos sends percent-encoded; a name with a "%" that is no escape stays as sent.
        eq("\u7121\u984c.jpg", Downloader.percentDecodeUtf8("%E7%84%A1%E9%A1%8C.jpg"));
        eq("plain.jpg", Downloader.percentDecodeUtf8("plain.jpg"));
        isTrue(Downloader.percentDecodeUtf8("caf%C3%A9 100%.jpg") == null);
        isTrue(Downloader.percentDecodeUtf8("bad%FF.jpg") == null);
        isTrue(Downloader.percentDecodeUtf8("cut%") == null);
        isTrue(Downloader.percentDecodeUtf8("cut%4") == null);
        eq("a+b \ud83d\ude00.jpg", Downloader.percentDecodeUtf8("a+b \ud83d\ude00.jpg"));
        URL url = new URL("https://x.example/pw/AF1Qip");
        eq("\u7121\u984c.jpg", Downloader.chooseName("attachment;filename=\"%E7%84%A1%E9%A1%8C.jpg\"", url, null, "image/jpeg", true));
        eq("%E7%84%A1%E9%A1%8C.jpg", Downloader.chooseName("attachment;filename=\"%E7%84%A1%E9%A1%8C.jpg\"", url, null, "image/jpeg"));
        eq("caf%C3%A9 100%.jpg", Downloader.chooseName("attachment;filename=\"caf%C3%A9 100%.jpg\"", url, null, "image/jpeg", true));
        eq("photo.jpg", Downloader.chooseName(null, new URL("https://x.example/"), "photo", "image/jpeg", true));
    }

    // ---- Google Photos ------------------------------------------------------------------------------------------

    private static List<Object> googleItem(String id, String path, long ms, boolean video) {
        Map<String, Object> meta = Json.object("15", 15110);
        if (video) meta.put("76647426", Json.array(12000));
        return Json.array(id, Json.array("https://lh3.googleusercontent.com/pw/" + path, 4000, 3000), ms, "dedup", 0, ms, null, null, 2, meta);
    }

    private static void google() throws Exception {
        resetServices();
        final String album = "AF1QipAlbumKey0123456789";
        final String key = "S2V5Rm9yVGhlQWxidW0";
        final String share = "https://photos.google.com/share/" + album + "?key=" + key;
        host("photos.app.goo.gl", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                if (path.equals("/short")) {
                    if (!query.contains("_imcp=1")) {
                        // What browsers get.
                        send(e, 200, "text/html", "<html>open in the app</html>".getBytes(StandardCharsets.UTF_8));
                    } else {
                        send(e, 302, null, new byte[0], "Location", share);
                    }
                } else if (path.equals("/evil")) {
                    send(e, 302, null, new byte[0], "Location", "https://evil.example/share/" + album + "?key=" + key);
                } else if (path.equals("/direct")) {
                    send(e, 302, null, new byte[0], "Location", share);
                } else {
                    sendText(e, 404, "not found");
                }
            }
        });
        final Map<String, Object> pages = new HashMap<String, Object>();
        pages.put("", Json.array(null, Json.array(googleItem("AF1QipPhoto000001", "photo1", 1700000000000L, false),
                googleItem("AF1QipVideo000002", "video2", 1700000100000L, true)), "page2", Json.array(album, "Trip  to\nRome")));
        pages.put("page2", Json.array(null, Json.array(googleItem("AF1QipPhoto000003", "photo3", 1700000200000L, false),
                googleItem("AF1QipPhoto000001", "photo1", 1700000000000L, false)), ""));
        final boolean[] gone = {false};
        host("photos.google.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                try {
                    isTrue(path.equals("/_/PhotosUi/data/batchexecute"));
                    isTrue(query.contains("rpcids=snAcKc"));
                    isTrue(query.contains("source-path=%2Fshare%2F" + album));
                    eq("POST", e.getRequestMethod());
                    eq("https://photos.google.com", e.getRequestHeaders().getFirst("Origin"));
                    isTrue(e.getRequestHeaders().getFirst("Content-Type").startsWith("application/x-www-form-urlencoded"));
                    isTrue(body.startsWith("f.req="));
                    Object envelope = Json.parse(URLDecoder.decode(body.substring(6), "UTF-8"));
                    eq("snAcKc", Json.at(Json.at(Json.at(envelope, 0), 0), 0));
                    eq("generic", Json.at(Json.at(Json.at(envelope, 0), 0), 3));
                    Object inner = Json.parse((String) Json.at(Json.at(Json.at(envelope, 0), 0), 1));
                    eq(album, Json.at(inner, 0));
                    eq(key, Json.at(inner, 3));
                    Object token = Json.at(inner, 1);
                    Object payload = gone[0] ? null : Json.write(pages.get(token == null ? "" : token));
                    String reply = Json.write(Json.array(Json.array("wrb.fr", "snAcKc", payload, null, null, null, "generic"), Json.array("di", 30)));
                    send(e, 200, "application/json", (")]}'\n\n" + reply + "\n").getBytes(StandardCharsets.UTF_8));
                } catch (Throwable ex) {
                    ex.printStackTrace();
                    sendText(e, 500, "test server failure: " + ex);
                }
            }
        });
        host("lh3.googleusercontent.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                if (path.equals("/pw/photo1=d")) {
                    send(e, 200, "image/jpeg", JPEG, "Content-Disposition", "attachment;filename=\"%E7%84%A1%E9%A1%8C.jpg\"");
                } else if (path.equals("/pw/video2=dv")) {
                    send(e, 200, "video/mp4", "\0\0\0\u0018ftypmp42 a video".getBytes(StandardCharsets.ISO_8859_1),
                            "Content-Disposition", "attachment;filename=\"VID_2.mp4\"");
                } else if (path.equals("/pw/photo3=d")) {
                    send(e, 200, "image/jpeg", JPEG);
                } else {
                    sendText(e, 404, "not found");
                }
            }
        });

        Albums.Album listed = expand("https://photos.app.goo.gl/short");
        eq("google_photos", listed.kind);
        eq("Trip to Rome", listed.title);
        isTrue(!listed.reduced && !listed.truncated);
        eq(3, listed.items.size());
        isTrue(!listed.items.get(0).video && listed.items.get(1).video && !listed.items.get(2).video);
        eq(1700000000L, listed.items.get(0).date);
        eq(1700000200L, listed.items.get(2).date);
        eq("p:AF1QipPhoto000001:https://lh3.googleusercontent.com/pw/photo1", listed.items.get(0).ref);
        eq("v:AF1QipVideo000002:https://lh3.googleusercontent.com/pw/video2", listed.items.get(1).ref);
        // The short link was asked twice: a page the first time, the redirect with _imcp the second time.
        eq(2, requestsTo("photos.app.goo.gl /short"));
        // A link that already redirects needs one call; a share address needs none.
        int before = requestsTo("photos.app.goo.gl");
        eq(3, expand("https://photos.app.goo.gl/direct").items.size());
        eq(before + 1, requestsTo("photos.app.goo.gl"));
        eq(3, expand(share).items.size());
        eq(before + 1, requestsTo("photos.app.goo.gl"));
        eq(3, expand("https://photos.google.com/u/1/share/" + album + "?key=" + key).items.size());

        // Progress is reported per page.
        final List<Integer> reports = Collections.synchronizedList(new ArrayList<Integer>());
        source(share).expand(new Albums.Found() {
            @Override
            public void onFound(int count) {
                reports.add(count);
            }
        }, new Cancel());
        eq(Arrays.asList(2, 3), reports);

        DirSink sink = new DirSink(newDir("google"));
        Downloader.Fetched photo = fetch("https://photos.app.goo.gl/short", listed.items.get(0).ref, sink);
        eq("\u7121\u984c.jpg", photo.name);
        eq(new String(JPEG, StandardCharsets.ISO_8859_1), sink.read("\u7121\u984c.jpg"));
        Albums.Source src = source("https://photos.app.goo.gl/short");
        Downloader.Fetched video = fetch(src, listed.items.get(1), sink);
        eq("VID_2.mp4", video.name);
        eq("video/mp4", video.mime);
        // The capture date from the listing is handed to the sink.
        eq(Arrays.asList(0L, 1700000100000L), new ArrayList<Long>(sink.taken));
        fetch(src, listed.items.get(2), sink);
        eq(Arrays.asList(0L, 1700000100000L, 1700000200000L), new ArrayList<Long>(sink.taken));

        // One photo of an album.
        Albums.Album one = expand("https://photos.google.com/share/" + album + "/photo/AF1QipPhoto000003?key=" + key);
        eq(1, one.items.size());
        eq("p:AF1QipPhoto000003:https://lh3.googleusercontent.com/pw/photo3", one.items.get(0).ref);
        fails(AlbumException.Reason.NOT_FOUND, new Action() {
            @Override
            public void run() throws Exception {
                expand("https://photos.google.com/share/" + album + "/photo/AF1QipNoSuchPhoto?key=" + key);
            }
        });

        // A reference only reaches Google's photo servers.
        final String share0 = share;
        for (String ref : new String[] {"p:AF1QipPhoto000001:https://evil.example/pw/x", "p:AF1QipPhoto000001:http://lh3.googleusercontent.com/pw/x",
                "x:AF1QipPhoto000001:https://lh3.googleusercontent.com/pw/x", "p:AF1QipPhoto000001:https://lh3.googleusercontent.com/pw/x=s0",
                "p:AF1QipPhoto000001:https://lh3.googleusercontent.com/pw/x?a=b", "p:AF1QipPhoto000001:https://lh3.googleusercontent.com/pw/x#f",
                "p:https://lh3.googleusercontent.com/pw/x", "p:bad id:https://lh3.googleusercontent.com/pw/x", "p:short:https://lh3.googleusercontent.com/pw/x",
                "p", "", "p:AF1QipPhoto000001:https://lh3.googleusercontent.com.evil.example/pw/x"}) {
            final String r = ref;
            final DirSink s = sink;
            fails(AlbumException.Reason.INVALID, new Action() {
                @Override
                public void run() throws Exception {
                    fetch(share0, r, s);
                }
            });
        }
        eq(0, requestsTo("evil.example"));

        // A photo address that ran out: the album is listed again for a new one.
        DirSink fresh = new DirSink(newDir("google-fresh"));
        int listings = requestsTo("photos.google.com");
        Downloader.Fetched renewed = fetch("https://photos.app.goo.gl/short", "p:AF1QipPhoto000001:https://lh3.googleusercontent.com/pw/expired", fresh);
        eq("\u7121\u984c.jpg", renewed.name);
        isTrue(requestsTo("photos.google.com") > listings);
        // A photo that is no longer in the album.
        fails(AlbumException.Reason.NOT_FOUND, new Action() {
            @Override
            public void run() throws Exception {
                fetch("https://photos.app.goo.gl/short", "p:AF1QipGone00000001:https://lh3.googleusercontent.com/pw/expired", new DirSink(newDir("google-gone")));
            }
        });
        // The new addresses are kept for ten minutes: two more expired photos cost no more listings.
        Albums.Source cached = source("https://photos.app.goo.gl/short");
        fetch(cached, item("p:AF1QipPhoto000001:https://lh3.googleusercontent.com/pw/expired"), fresh);
        listings = requestsTo("photos.google.com");
        fetch(cached, item("p:AF1QipPhoto000003:https://lh3.googleusercontent.com/pw/expired"), fresh);
        eq(listings, requestsTo("photos.google.com"));

        fails(AlbumException.Reason.NOT_FOUND, new Action() {
            @Override
            public void run() throws Exception {
                expand("https://photos.app.goo.gl/missing");
            }
        });
        fails(AlbumException.Reason.UNSUPPORTED, new Action() {
            @Override
            public void run() throws Exception {
                expand("https://photos.app.goo.gl/evil");
            }
        });
        gone[0] = true;
        fails(AlbumException.Reason.NOT_FOUND, new Action() {
            @Override
            public void run() throws Exception {
                expand(share0);
            }
        });
    }

    // ---- iCloud Shared Albums (the older address) -----------------------------------------------------------------

    private static void sharedStreams() throws Exception {
        resetServices();
        final String token = "B1e5ZhN2vMlt0Z";
        host("p102-sharedstreams.icloud.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                send(e, 330, "application/json", "{\"X-Apple-MMe-Host\":\"p05-sharedstreams.icloud.com\"}".getBytes(StandardCharsets.UTF_8));
            }
        });
        final boolean[] removed = {false};
        host("p05-sharedstreams.icloud.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                try {
                    eq("text/plain", e.getRequestHeaders().getFirst("Content-Type"));
                    eq("https://www.icloud.com", e.getRequestHeaders().getFirst("Origin"));
                    if (path.equals("/" + token + "/sharedstreams/webstream")) {
                        Object request = requestJson(body);
                        isTrue(Json.map(request).containsKey("streamCtag") && Json.get(request, "streamCtag") == null);
                        sendJson(e, Json.parse("{\"streamName\":\"Family\",\"photos\":["
                                + "{\"photoGuid\":\"G-1\",\"dateCreated\":\"2024-11-03T14:53:30Z\",\"derivatives\":{"
                                + "\"342\":{\"checksum\":\"small1\",\"fileSize\":\"77429\"},\"2049\":{\"checksum\":\"big1\",\"fileSize\":\"803878\"}}},"
                                + "{\"photoGuid\":\"G-2\",\"mediaAssetType\":\"video\",\"dateCreated\":\"2024-11-04T10:00:00.250Z\",\"derivatives\":{"
                                + "\"PosterFrame\":{\"checksum\":\"poster2\",\"fileSize\":\"99999999\"},\"360p\":{\"checksum\":\"v360\",\"fileSize\":\"1002615\"},"
                                + "\"720p\":{\"checksum\":\"v720\",\"fileSize\":\"3155834\"}}},"
                                + "{\"photoGuid\":\"G-3\",\"derivatives\":{}},"
                                + "{\"photoGuid\":\"G-1\",\"derivatives\":{\"1\":{\"checksum\":\"dup\",\"fileSize\":\"1\"}}},"
                                + "{\"photoGuid\":\"G/4\",\"derivatives\":{\"1\":{\"checksum\":\"c4\",\"fileSize\":\"1\"}}}]}"));
                    } else if (path.equals("/" + token + "/sharedstreams/webasseturls")) {
                        Object request = requestJson(body);
                        List<Object> guids = Json.list(Json.get(request, "photoGuids"));
                        eq(1, guids.size());
                        Map<String, Object> items = new java.util.LinkedHashMap<String, Object>();
                        if (!removed[0] && "G-1".equals(guids.get(0))) {
                            items.put("big1", Json.object("url_location", "cvws.icloud-content.com", "url_path", "/S/AAA/IMG_1305.JPG?o=x"));
                            items.put("small1", Json.object("url_location", "cvws.icloud-content.com", "url_path", "/S/BBB/IMG_1305.JPG?o=y"));
                        } else if (!removed[0] && "G-2".equals(guids.get(0))) {
                            items.put("v720", Json.object("url_location", "evil.example", "url_path", "/S/CCC/IMG_1306.MP4"));
                        }
                        sendJson(e, Json.object("items", items));
                    } else {
                        sendText(e, 404, "not found");
                    }
                } catch (Throwable ex) {
                    ex.printStackTrace();
                    sendText(e, 500, "test server failure: " + ex);
                }
            }
        });
        host("cvws.icloud-content.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                if (path.equals("/S/AAA/IMG_1305.JPG")) send(e, 200, "image/jpeg", JPEG);
                else sendText(e, 404, "not found");
            }
        });

        String link = "https://www.icloud.com/sharedalbum/#" + token;
        // The album and its items are read through one source, as the app does: it remembers the partition.
        Albums.Source source = source(link);
        Albums.Album listed = source.expand(NO_PROGRESS, new Cancel());
        eq("icloud_shared_album", listed.kind);
        eq("Family", listed.title);
        isTrue(listed.reduced);
        eq(2, listed.items.size());
        eq("G-1/big1", listed.items.get(0).ref);
        eq(803878L, listed.items.get(0).size);
        eq(1730645610L, listed.items.get(0).date);
        eq("G-2/v720", listed.items.get(1).ref);
        isTrue(listed.items.get(1).video && !listed.items.get(0).video);
        eq(1730714400L, listed.items.get(1).date);

        DirSink sink = new DirSink(newDir("shared"));
        Downloader.Fetched got = fetch(source, listed.items.get(0), sink);
        eq("IMG_1305.JPG", got.name);
        eq(new String(JPEG, StandardCharsets.ISO_8859_1), sink.read("IMG_1305.JPG"));
        eq(Arrays.asList(1730645610000L), new ArrayList<Long>(sink.taken));
        // The partition the server named is remembered: one answer 330 in all, not one per call.
        eq(1, requestsTo("p102-"));
        fetch(source, listed.items.get(0), sink);
        eq(1, requestsTo("p102-"));
        // A download address on another host is refused before anything is requested from it.
        final Albums.Source src = source;
        final Albums.Item videoItem = listed.items.get(1);
        final DirSink s2 = sink;
        fails(AlbumException.Reason.SERVER, new Action() {
            @Override
            public void run() throws Exception {
                fetch(src, videoItem, s2);
            }
        });
        eq(0, requestsTo("evil.example"));
        removed[0] = true;
        final Albums.Item removedItem = item("G-1/big1");
        fails(AlbumException.Reason.NOT_FOUND, new Action() {
            @Override
            public void run() throws Exception {
                fetch(src, removedItem, s2);
            }
        });
        for (final String bad : new String[] {"no-slash", "/x", "x/", ""}) {
            fails(AlbumException.Reason.INVALID, new Action() {
                @Override
                public void run() throws Exception {
                    fetch(src, item(bad), s2);
                }
            });
        }

        // A partition that is not iCloud's.
        host("p102-sharedstreams.icloud.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                send(e, 330, "application/json", "{\"X-Apple-MMe-Host\":\"evil.example\"}".getBytes(StandardCharsets.UTF_8));
            }
        });
        final String link0 = link;
        fails(AlbumException.Reason.SERVER, new Action() {
            @Override
            public void run() throws Exception {
                expand(link0);
            }
        });
        eq(0, requestsTo("evil.example"));
        host("p102-sharedstreams.icloud.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                sendText(e, 404, "not found");
            }
        });
        fails(AlbumException.Reason.NOT_FOUND, new Action() {
            @Override
            public void run() throws Exception {
                expand(link0);
            }
        });
        fails(AlbumException.Reason.UNSUPPORTED, new Action() {
            @Override
            public void run() throws Exception {
                expand("https://www.icloud.com/sharedalbum/#bad!");
            }
        });
    }

    // ---- iCloud Links (CloudKit) ---------------------------------------------------------------------------------

    private static String b64(String s) {
        return java.util.Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, Object> master(String name, String file, String itemType, boolean live) {
        Map<String, Object> fields = Json.object(
                "filenameEnc", Json.object("value", b64(file), "type", "ENCRYPTED_BYTES"),
                "itemType", Json.object("value", itemType, "type", "STRING"),
                "resOriginalFileType", Json.object("value", itemType, "type", "STRING"),
                "resOriginalRes", Json.object("value", Json.object("downloadURL", "https://cvws.icloud-content.com/B/" + name + "/${f}?o=1",
                        "size", 100, "fileChecksum", "c"), "type", "ASSETID"));
        if (live) {
            fields.put("resOriginalVidComplRes", Json.object("value", Json.object("downloadURL",
                    "https://cvws.icloud-content.com/B/" + name + "-live/${f}?o=2", "size", 50), "type", "ASSETID"));
        }
        return Json.object("recordName", name, "recordType", "CPLMaster", "fields", fields);
    }

    private static Map<String, Object> asset(String name, String masterName, long ms) {
        Map<String, Object> fields = Json.object("masterRef", Json.object("value", Json.object("recordName", masterName), "type", "REFERENCE"));
        if (ms > 0) fields.put("assetDate", Json.object("value", ms, "type", "TIMESTAMP"));
        return Json.object("recordName", name, "recordType", "CPLAsset", "fields", fields);
    }

    private static void cloudKit() throws Exception {
        resetServices();
        final String guid = "0AziOmDe1WNzvXgu_t4uOStgg";
        final String[] mode = {"ok"};
        final AtomicInteger resolves = new AtomicInteger();
        host("ckdatabasews.icloud.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                try {
                    eq("/database/1/com.apple.photos.cloud/production/public/records/resolve", path);
                    isTrue(query.contains("remapEnums=true"));
                    eq("https://www.icloud.com", e.getRequestHeaders().getFirst("Origin"));
                    Object request = requestJson(body);
                    eq(guid, Json.get(Json.at(Json.get(request, "shortGUIDs"), 0), "value"));
                    int n = resolves.incrementAndGet();
                    if (mode[0].equals("expired")) {
                        sendJson(e, Json.parse("{\"results\":[{\"shortGUID\":{\"value\":\"x\"},\"reason\":\"Share not found\",\"serverErrorCode\":\"NOT_FOUND\"}]}"));
                    } else if (mode[0].equals("private")) {
                        sendJson(e, Json.parse("{\"results\":[{\"zoneID\":{\"zoneName\":\"CMM-1\"},\"databaseScope\":\"SHARED\",\"requireAppleLogin\":true}]}"));
                    } else if (mode[0].equals("elsewhere")) {
                        sendJson(e, Json.parse("{\"results\":[{\"containerIdentifier\":\"com.apple.photos.cloud\",\"databaseScope\":\"SHARED\","
                                + "\"zoneID\":{\"zoneName\":\"CMM-ABC\"},\"anonymousPublicAccess\":{\"token\":\"t\",\"tokenTTL\":3600,"
                                + "\"databasePartition\":\"https://evil.example\"}}]}"));
                    } else if (mode[0].equals("private-with-token")) {
                        sendJson(e, Json.parse("{\"results\":[{\"containerIdentifier\":\"com.apple.photos.cloud\",\"databaseScope\":\"SHARED\","
                                + "\"requireAppleLogin\":true,\"zoneID\":{\"zoneName\":\"CMM-ABC\"},\"anonymousPublicAccess\":{\"token\":\"t\",\"tokenTTL\":3600,"
                                + "\"databasePartition\":\"https://p46-ckdatabasews.icloud.com:443\"}}]}"));
                    } else if (mode[0].equals("subdomain")) {
                        sendJson(e, Json.parse("{\"results\":[{\"containerIdentifier\":\"com.apple.photos.cloud\",\"databaseScope\":\"SHARED\","
                                + "\"zoneID\":{\"zoneName\":\"CMM-ABC\"},\"anonymousPublicAccess\":{\"token\":\"t\",\"tokenTTL\":3600,"
                                + "\"databasePartition\":\"https://other.icloud.com\"}}]}"));
                    } else if (mode[0].equals("zone")) {
                        sendJson(e, Json.parse("{\"results\":[{\"containerIdentifier\":\"com.apple.photos.cloud\",\"databaseScope\":\"SHARED\","
                                + "\"zoneID\":{\"zoneName\":\"Other-ABC\"},\"anonymousPublicAccess\":{\"token\":\"t\",\"tokenTTL\":3600,"
                                + "\"databasePartition\":\"https://p46-ckdatabasews.icloud.com:443\"}}]}"));
                    } else if (mode[0].equals("container")) {
                        sendJson(e, Json.parse("{\"results\":[{\"containerIdentifier\":\"com.apple.other\",\"databaseScope\":\"SHARED\","
                                + "\"zoneID\":{\"zoneName\":\"CMM-ABC\"},\"anonymousPublicAccess\":{\"token\":\"t\",\"tokenTTL\":3600,"
                                + "\"databasePartition\":\"https://p46-ckdatabasews.icloud.com:443\"}}]}"));
                    } else {
                        sendJson(e, Json.parse("{\"results\":[{\"containerIdentifier\":\"com.apple.photos.cloud\",\"databaseScope\":\"SHARED\","
                                + "\"zoneID\":{\"zoneName\":\"CMM-ABC\",\"ownerRecordName\":\"_owner\",\"zoneType\":\"REGULAR_CUSTOM_ZONE\"},"
                                + "\"rootRecord\":{\"recordName\":\"root\",\"recordType\":\"CMMRoot\",\"fields\":{\"assetCount\":{\"value\":3,\"type\":\"INT64\"}}},"
                                + "\"share\":{\"recordName\":\"share\",\"recordType\":\"cloudkit.share\",\"fields\":{\"cloudkit.title\":{\"value\":\"Beach day\",\"type\":\"STRING\"}}},"
                                + "\"anonymousPublicAccess\":{\"token\":\"tok-" + n + "\",\"tokenTTL\":3600,\"databasePartition\":\"https://p46-ckdatabasews.icloud.com:443\","
                                + "\"resolvedPartitionNumber\":46}}]}"));
                    }
                } catch (Throwable ex) {
                    ex.printStackTrace();
                    sendText(e, 500, "test server failure: " + ex);
                }
            }
        });
        final Map<String, Map<String, Object>> masters = new HashMap<String, Map<String, Object>>();
        masters.put("M1", master("M1", "IMG_0001.HEIC", "public.heic", true));
        masters.put("M2", master("M2", "IMG_0002.MOV", "com.apple.quicktime-movie", false));
        masters.put("M3", master("M3", "IMG_0003.JPG", "public.jpeg", false));
        // A master whose file is on a host that is not iCloud's, and one without a file.
        Map<String, Object> foreign = master("M4", "IMG_0004.JPG", "public.jpeg", false);
        Json.map(Json.get(Json.get(foreign, "fields"), "resOriginalRes")).put("value",
                Json.object("downloadURL", "https://evil.example/B/M4/${f}", "size", 1));
        masters.put("M4", foreign);
        Map<String, Object> noFile = master("M5", "IMG_0005.JPG", "public.jpeg", false);
        Json.map(Json.get(noFile, "fields")).remove("resOriginalRes");
        masters.put("M5", noFile);
        final AtomicInteger failLookups = new AtomicInteger();
        host("p46-ckdatabasews.icloud.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                try {
                    isTrue(query.contains("publicAccessAuthToken=tok-"));
                    isTrue(query.contains("remapEnums=true"));
                    Object request = requestJson(body);
                    Object zone = Json.get(request, "zoneID");
                    eq("CMM-ABC", Json.get(zone, "zoneName"));
                    eq("_owner", Json.get(zone, "ownerRecordName"));
                    if (path.equals("/database/1/com.apple.photos.cloud/production/shared/records/query")) {
                        Object q = Json.get(request, "query");
                        eq("CPLAssetAndMasterByAssetDateWithoutHiddenOrDeleted", Json.get(q, "recordType"));
                        long rank = -1;
                        for (Object f : Json.list(Json.get(q, "filterBy"))) {
                            if ("startRank".equals(Json.get(f, "fieldName"))) rank = Json.number(Json.get(Json.get(f, "fieldValue"), "value"), -1);
                        }
                        List<Object> records = new ArrayList<Object>();
                        if (rank == 0) {
                            records.addAll(Arrays.<Object>asList(asset("A1", "M1", 1700000000123L), masters.get("M1"), asset("A2", "M2", 1700000100000L), masters.get("M2")));
                        } else if (rank == 2) {
                            records.addAll(Arrays.<Object>asList(asset("A3", "M3", 1700000200000L), masters.get("M3")));
                        } else {
                            throw new AssertionError("rank " + rank);
                        }
                        sendJson(e, Json.object("records", records));
                    } else if (path.equals("/database/1/com.apple.photos.cloud/production/shared/records/lookup")) {
                        if (failLookups.get() > 0) {
                            failLookups.decrementAndGet();
                            sendText(e, 401, "token expired");
                            return;
                        }
                        String name = Json.stringOr(Json.get(Json.at(Json.get(request, "records"), 0), "recordName"), "");
                        Map<String, Object> m = masters.get(name);
                        if (m == null) {
                            sendJson(e, Json.object("records", Json.array(Json.object("recordName", name, "serverErrorCode", "NOT_FOUND"))));
                        } else {
                            sendJson(e, Json.object("records", Json.array(m)));
                        }
                    } else {
                        sendText(e, 404, "not found");
                    }
                } catch (Throwable ex) {
                    ex.printStackTrace();
                    sendText(e, 500, "test server failure: " + ex);
                }
            }
        });
        host("cvws.icloud-content.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                if (path.equals("/B/M1/IMG_0001.HEIC")) send(e, 200, "application/octet-stream", "heic-still".getBytes(StandardCharsets.UTF_8));
                else if (path.equals("/B/M2/IMG_0002.MOV")) send(e, 200, "application/octet-stream", "a-movie".getBytes(StandardCharsets.UTF_8));
                else if (path.equals("/B/M3/IMG_0003.JPG")) send(e, 200, "image/jpeg", JPEG);
                else sendText(e, 404, "not found");
            }
        });

        final String link = "https://share.icloud.com/photos/" + guid;
        Albums.Album listed = expand(link);
        eq("icloud_link", listed.kind);
        eq("Beach day", listed.title);
        isTrue(!listed.reduced);
        eq(3, listed.items.size());
        Albums.Item live = listed.items.get(0);
        eq("M1", live.ref);
        eq("IMG_0001.HEIC", live.name);
        // The size is the still's: the video of a Live Photo is not downloaded.
        eq(100L, live.size);
        eq(1700000000L, live.date);
        isTrue(!live.video);
        isTrue(listed.items.get(1).video);
        eq("IMG_0003.JPG", listed.items.get(2).name);
        eq(1700000200L, listed.items.get(2).date);

        DirSink sink = new DirSink(newDir("cloudkit"));
        Albums.Source source = source(link);
        Downloader.Fetched still = fetch(source, live, sink);
        eq("IMG_0001.HEIC", still.name);
        eq("heic-still", sink.read("IMG_0001.HEIC"));
        eq(Arrays.asList("IMG_0001.HEIC"), sink.names());
        eq(0, requestsTo("cvws.icloud-content.com /B/M1-live"));
        eq(Arrays.asList(1700000000000L), new ArrayList<Long>(sink.taken));
        // The same album from the other kind of address.
        Downloader.Fetched movie = fetch("https://www.icloud.com/photos/#" + guid, "M2", sink);
        eq("IMG_0002.MOV", movie.name);
        eq("a-movie", sink.read("IMG_0002.MOV"));

        // A token that ran out: the link is resolved again, once, and the call is repeated.
        final Albums.Source s2 = source;
        final DirSink sink2 = sink;
        int before = resolves.get();
        failLookups.set(1);
        eq("IMG_0003.JPG", fetch(source, listed.items.get(2), sink).name);
        eq(before + 1, resolves.get());
        failLookups.set(0);
        fails(AlbumException.Reason.NOT_FOUND, new Action() {
            @Override
            public void run() throws Exception {
                fetch(s2, item("M9"), sink2);
            }
        });
        fails(AlbumException.Reason.SERVER, new Action() {
            @Override
            public void run() throws Exception {
                fetch(s2, item("M4"), sink2);
            }
        });
        eq(0, requestsTo("evil.example"));
        fails(AlbumException.Reason.NOT_FOUND, new Action() {
            @Override
            public void run() throws Exception {
                fetch(s2, item("M5"), sink2);
            }
        });
        // A token that is refused twice is not asked for again and again.
        failLookups.set(5);
        fails(AlbumException.Reason.AUTH, new Action() {
            @Override
            public void run() throws Exception {
                fetch(s2, item("M2"), sink2);
            }
        });
        failLookups.set(0);

        for (String m : new String[] {"expired", "private", "private-with-token", "elsewhere", "subdomain", "zone", "container"}) {
            mode[0] = m;
            AlbumException.Reason expected = m.equals("expired") ? AlbumException.Reason.NOT_FOUND
                    : m.startsWith("private") ? AlbumException.Reason.AUTH
                    : m.equals("container") ? AlbumException.Reason.UNSUPPORTED : AlbumException.Reason.SERVER;
            fails(expected, new Action() {
                @Override
                public void run() throws Exception {
                    expand(link);
                }
            });
        }
        eq(0, requestsTo("evil.example"));
        // A partition that is on icloud.com but is not a database partition is never called.
        eq(0, requestsTo("other.icloud.com"));
        mode[0] = "ok";
    }

    // ---- the newer iCloud Shared Albums ---------------------------------------------------------------------------

    private static void sharedCollection() throws Exception {
        resetServices();
        final String guid = "0bdZYPjRYBpqLBb8g0O5jkHOw";
        host("ckdatabasews.icloud.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                try {
                    sendJson(e, Json.parse("{\"results\":[{\"containerIdentifier\":\"com.apple.photos.cloud\",\"databaseScope\":\"SHARED\","
                            + "\"zoneID\":{\"zoneName\":\"SharedCollection-BD74E994\",\"ownerRecordName\":\"_owner\",\"zoneType\":\"REGULAR_CUSTOM_ZONE\"},"
                            + "\"share\":{\"recordName\":\"cloudkit.zoneshare\",\"recordType\":\"cloudkit.share\",\"fields\":{\"cloudkit.title\":{\"value\":\"Trip\",\"type\":\"STRING\"}}},"
                            + "\"anonymousPublicAccess\":{\"token\":\"tok\",\"tokenTTL\":1200000,\"databasePartition\":\"https://p120-ckdatabasews.icloud.com:443\","
                            + "\"resolvedPartitionNumber\":120}}]}"));
                } catch (Exception ex) {
                    sendText(e, 500, "test server failure: " + ex);
                }
            }
        });
        final String[] names = {"AbChR98f1g67IiUezKDZyoe+BGus", "AQzgdXj+4h+F9FdV8F8C/EPKL5VQ"};
        host("p120-ckdatabasews.icloud.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                try {
                    Object request = requestJson(body);
                    List<Object> records = new ArrayList<Object>();
                    if (path.endsWith("/records/query")) {
                        long rank = Json.number(Json.get(Json.get(Json.at(Json.get(Json.get(request, "query"), "filterBy"), 1), "fieldValue"), "value"), -1);
                        if (rank == 0) {
                            // Masters first, then their assets, as iCloud sends them.
                            for (int i = 0; i < names.length; i++) records.add(master(names[i], "IMG_" + i + ".PNG", "public.png", false));
                            for (int i = 0; i < names.length; i++) records.add(asset("asset-" + i, names[i], 0));
                        }
                    } else {
                        String name = Json.stringOr(Json.get(Json.at(Json.get(request, "records"), 0), "recordName"), "");
                        records.add(master(name, "IMG_1.PNG", "public.png", false));
                    }
                    sendJson(e, Json.object("records", records));
                } catch (Exception ex) {
                    sendText(e, 500, "test server failure: " + ex);
                }
            }
        });
        host("cvws.icloud-content.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                send(e, 200, "image/png", "\u0089PNG\r\n\u001a\n12".getBytes(StandardCharsets.ISO_8859_1));
            }
        });
        String link = "https://photos.icloud.com/shared/album/" + guid;
        Albums.Album album = expand(link);
        eq("Trip", album.title);
        eq(2, album.items.size());
        eq(names[1], album.items.get(1).ref);
        eq("IMG_1.PNG", album.items.get(1).name);
        eq(0L, album.items.get(1).date);
        // Record names hold "+" and "/"; they travel in JSON and the file name comes from the record.
        DirSink sink = new DirSink(newDir("collection"));
        Downloader.Fetched got = fetch(link, names[1], sink);
        eq("IMG_1.PNG", got.name);
        eq(Arrays.asList(0L), new ArrayList<Long>(sink.taken));
        eq(0, requestsTo("evil.example"));
    }

    // ---- the HTTP helper -------------------------------------------------------------------------------------------

    private static void http() throws Exception {
        isTrue(AlbumHttp.trustedHost(new URL("https://photos.google.com/x"), "photos.google.com"));
        isTrue(AlbumHttp.trustedHost(new URL("https://lh3.googleusercontent.com/x"), "googleusercontent.com"));
        isTrue(AlbumHttp.trustedHost(new URL("https://googleusercontent.com:443/x"), "googleusercontent.com"));
        isTrue(AlbumHttp.trustedHost(new URL("https://LH3.GoogleUserContent.com/x"), "googleusercontent.com"));
        isTrue(!AlbumHttp.trustedHost(new URL("http://lh3.googleusercontent.com/x"), "googleusercontent.com"));
        isTrue(!AlbumHttp.trustedHost(new URL("https://lh3.googleusercontent.com:8443/x"), "googleusercontent.com"));
        isTrue(!AlbumHttp.trustedHost(new URL("https://user@lh3.googleusercontent.com/x"), "googleusercontent.com"));
        isTrue(!AlbumHttp.trustedHost(new URL("https://evilgoogleusercontent.com/x"), "googleusercontent.com"));
        isTrue(!AlbumHttp.trustedHost(new URL("https://googleusercontent.com.evil.example/x"), "googleusercontent.com"));
        isTrue(!AlbumHttp.trustedHost(null, "googleusercontent.com"));

        // A busy server is asked again; a 404 is final.
        resetServices();
        final AtomicInteger busy = new AtomicInteger();
        host("busy.example", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                if (path.equals("/once")) {
                    if (busy.getAndIncrement() == 0) sendText(e, 503, "busy");
                    else sendText(e, 200, "ok");
                } else if (path.equals("/always")) {
                    busy.incrementAndGet();
                    sendText(e, 503, "busy");
                } else {
                    sendText(e, 404, "no");
                }
            }
        });
        AlbumHttp.Reply once = AlbumHttp.call("GET", new URL("https://busy.example/once"), null, null, null, new Cancel());
        eq(200, once.status);
        eq("ok", once.text());
        eq(2, busy.get());
        busy.set(0);
        AlbumHttp.Reply always = AlbumHttp.call("POST", new URL("https://busy.example/always"), "text/plain", new byte[] {1}, null, new Cancel());
        eq(503, always.status);
        eq(3, busy.get());
        eq(404, AlbumHttp.call("GET", new URL("https://busy.example/missing"), null, null, null, new Cancel()).status);
        eq(1, requestsTo("busy.example /missing"));

        // A call that is cancelled does not go out.
        Cancel cancelled = new Cancel();
        cancelled.cancel();
        int calls = requestsTo("busy.example");
        try {
            AlbumHttp.call("GET", new URL("https://busy.example/once"), null, null, null, cancelled);
            throw new AssertionError("not cancelled");
        } catch (Cancel.CancelledException expected) {
            CHECKS.incrementAndGet();
        }
        eq(calls, requestsTo("busy.example"));
        eq(AlbumException.Reason.AUTH, AlbumException.forStatus(403).reason);
        eq(AlbumException.Reason.NOT_FOUND, AlbumException.forStatus(410).reason);
        eq(AlbumException.Reason.SERVER, AlbumException.forStatus(500).reason);
    }

    // ---- waiting for a server that is slow to start ------------------------------------------------------------------

    private static void timeouts() throws Exception {
        // Google Photos took 35 seconds to start sending a 1.2 GB original; 30 seconds were not enough.
        isTrue(Albums.ITEM_READ_TIMEOUT_MS >= 90_000);
        Downloader.Request request = Albums.itemRequest(new URL("https://lh3.googleusercontent.com/pw/x=dv"), "video", true, 1700000100L);
        eq(Albums.ITEM_READ_TIMEOUT_MS, request.readTimeoutMs);
        eq(1700000100000L, request.takenMillis);
        isTrue(request.percentEncodedNames);
        eq("video", request.nameHint);
        eq(0, new Downloader.Request(new URL("https://example.com/a.jpg")).readTimeoutMs);

        resetServices();
        host("slow-start.example", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                try {
                    Thread.sleep(900);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                send(e, 200, "image/jpeg", JPEG);
            }
        });
        DirSink sink = new DirSink(newDir("timeouts"));
        // The request's own limit is what counts: too short, and the download fails after its tries; long enough, and it works.
        final DirSink failing = sink;
        try {
            Downloader.fetch(new Downloader.Request(new URL("https://slow-start.example/a.jpg"), null, "a", false, 0, 300), failing, null, new Cancel());
            throw new AssertionError("a 300 ms limit did not stop a server that takes 900 ms");
        } catch (java.net.SocketTimeoutException expected) {
            CHECKS.incrementAndGet();
        }
        eq(3, requestsTo("slow-start.example"));
        Downloader.Fetched fetched = Downloader.fetch(Albums.itemRequest(new URL("https://slow-start.example/b.jpg"), "b", false, 0), sink, null, new Cancel());
        eq("b.jpg", fetched.name);
        eq(4, requestsTo("slow-start.example"));
    }

    // ---- large albums ------------------------------------------------------------------------------------------------

    private static void large() throws Exception {
        // An album that never ends: reading stops at the guard, and says it was cut.
        resetServices();
        host("photos.google.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                try {
                    Object envelope = Json.parse(URLDecoder.decode(body.substring(6), "UTF-8"));
                    Object inner = Json.parse((String) Json.at(Json.at(Json.at(envelope, 0), 0), 1));
                    int start = 0;
                    Object token = Json.at(inner, 1);
                    if (token instanceof String) start = Integer.parseInt((String) token);
                    List<Object> items = new ArrayList<Object>();
                    for (int i = start; i < start + 300; i++) {
                        items.add(Json.array(String.format("AF1QipItem%08d", i), Json.array("https://lh3.googleusercontent.com/pw/i" + i), 1700000000000L));
                    }
                    String payload = Json.write(Json.array(null, items, Integer.toString(start + 300)));
                    send(e, 200, "application/json", (")]}'\n" + Json.write(Json.array(Json.array("wrb.fr", "snAcKc", payload)))).getBytes(StandardCharsets.UTF_8));
                } catch (Exception ex) {
                    sendText(e, 500, "test server failure: " + ex);
                }
            }
        });
        Albums.Album endless = expand("https://photos.google.com/share/AF1QipAlbum0000001?key=S2V5S2V5S2V5S2V5");
        eq(Albums.MAX_ITEMS, endless.items.size());
        isTrue(endless.truncated);

        // An iCloud album of 25,000 items, whose token is refused once in the middle; the items found are
        // reported as they come, and the token is renewed once.
        resetServices();
        final int n = 25_000;
        final AtomicInteger resolves = new AtomicInteger();
        final AtomicInteger pages = new AtomicInteger();
        host("ckdatabasews.icloud.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                int count = resolves.incrementAndGet();
                try {
                    sendJson(e, Json.parse("{\"results\":[{\"containerIdentifier\":\"com.apple.photos.cloud\",\"databaseScope\":\"SHARED\","
                            + "\"zoneID\":{\"zoneName\":\"SharedCollection-BIG\",\"ownerRecordName\":\"_owner\"},"
                            + "\"anonymousPublicAccess\":{\"token\":\"tok-" + count + "\",\"tokenTTL\":1200000,"
                            + "\"databasePartition\":\"https://p120-ckdatabasews.icloud.com:443\"}}]}"));
                } catch (Exception ex) {
                    sendText(e, 500, "test server failure: " + ex);
                }
            }
        });
        host("p120-ckdatabasews.icloud.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                try {
                    Object request = requestJson(body);
                    int page = pages.incrementAndGet();
                    if (page == 121 && query.contains("publicAccessAuthToken=tok-1")) {
                        sendText(e, 401, "token expired");
                        return;
                    }
                    int rank = (int) Json.number(Json.get(Json.get(Json.at(Json.get(Json.get(request, "query"), "filterBy"), 1), "fieldValue"), "value"), 0);
                    List<Object> records = new ArrayList<Object>();
                    for (int i = rank; i < rank + 100 && i < n; i++) {
                        String name = String.format("M%06d", i);
                        records.add(master(name, String.format("IMG_%06d.JPG", i), "public.jpeg", false));
                        records.add(asset("A" + i, name, 0));
                    }
                    sendJson(e, Json.object("records", records));
                } catch (Exception ex) {
                    sendText(e, 500, "test server failure: " + ex);
                }
            }
        });
        final List<Integer> reports = Collections.synchronizedList(new ArrayList<Integer>());
        Albums.Album big = source("https://photos.icloud.com/shared/album/0bdZYPjRYBpqLBb8g0O5jkHOw").expand(new Albums.Found() {
            @Override
            public void onFound(int count) {
                reports.add(count);
            }
        }, new Cancel());
        eq(n, big.items.size());
        isTrue(!big.truncated);
        eq(String.format("M%06d", n - 1), big.items.get(n - 1).ref);
        eq(2, resolves.get());
        isTrue(reports.size() >= n / 100);
        eq(100, reports.get(0));
        eq(n, reports.get(reports.size() - 1));
        for (int i = 1; i < reports.size(); i++) isTrue(reports.get(i) >= reports.get(i - 1));

        // Reading stops between pages when it is cancelled.
        pages.set(-1_000_000);
        final Cancel cancel = new Cancel();
        try {
            source("https://photos.icloud.com/shared/album/0bdZYPjRYBpqLBb8g0O5jkHOw").expand(new Albums.Found() {
                @Override
                public void onFound(int count) {
                    if (count >= 1000) cancel.cancel();
                }
            }, cancel);
            throw new AssertionError("not cancelled");
        } catch (Cancel.CancelledException expected) {
            CHECKS.incrementAndGet();
        }
    }

    // ---- the album items through the batch runner -----------------------------------------------------------------------

    private static void batches() throws Exception {
        resetServices();
        final String token = "B1e5ZhN2vMlt0Z";
        host("p102-sharedstreams.icloud.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                try {
                    if (path.endsWith("/webstream")) {
                        StringBuilder photos = new StringBuilder();
                        for (int i = 0; i < 12; i++) {
                            if (i > 0) photos.append(',');
                            photos.append("{\"photoGuid\":\"G").append(i).append("\",\"dateCreated\":\"2024-11-03T14:53:30Z\",\"derivatives\":{\"1\":{\"checksum\":\"c")
                                    .append(i).append("\",\"fileSize\":\"").append(100 + i).append("\"}}}");
                        }
                        sendJson(e, Json.parse("{\"streamName\":\"Twelve\",\"photos\":[" + photos + "]}"));
                    } else {
                        Object request = requestJson(body);
                        String guid = (String) Json.at(Json.get(request, "photoGuids"), 0);
                        String n = guid.substring(1);
                        Map<String, Object> items = new java.util.LinkedHashMap<String, Object>();
                        // Item 7 was removed; item 3 is served by a server that fails.
                        if (!n.equals("7")) items.put("c" + n, Json.object("url_location", "cvws.icloud-content.com", "url_path", "/S/" + n + "/IMG_" + n + ".JPG"));
                        sendJson(e, Json.object("items", items));
                    }
                } catch (Exception ex) {
                    sendText(e, 500, "test server failure: " + ex);
                }
            }
        });
        host("cvws.icloud-content.com", new Route() {
            @Override
            public void handle(HttpExchange e, String path, String query, String body) throws IOException {
                if (path.startsWith("/S/3/")) sendText(e, 404, "gone");
                else send(e, 200, "image/jpeg", JPEG);
            }
        });
        final Albums.Source source = source("https://www.icloud.com/sharedalbum/#" + token);
        Albums.Album album = source.expand(NO_PROGRESS, new Cancel());
        eq(12, album.items.size());
        final DirSink sink = new DirSink(newDir("batch"));
        List<Batch.Job> jobs = new ArrayList<Batch.Job>();
        for (final Albums.Item item : album.items) {
            jobs.add(new Batch.Job() {
                @Override
                public String label() {
                    return item.ref;
                }

                @Override
                public String run(Cancel cancel, Downloader.Progress progress) throws Exception {
                    return source.fetch(item, sink, progress, cancel).result;
                }
            });
        }
        Batch batch = new Batch(jobs);
        batch.start(3);
        Batch.Snapshot s = batch.snapshot();
        long end = System.currentTimeMillis() + 30_000;
        while (!s.finished && System.currentTimeMillis() < end) {
            Thread.sleep(50);
            s = batch.snapshot();
        }
        isTrue(s.finished);
        eq(10, s.done);
        eq(2, s.failed);
        eq(12, s.total);
        eq(10L * JPEG.length, s.bytes);
        List<String> failed = new ArrayList<String>();
        for (Batch.Failure f : s.failures) failed.add(f.label);
        Collections.sort(failed);
        eq(Arrays.asList("G3/c3", "G7/c7"), failed);
        for (Batch.Failure f : s.failures) {
            isTrue(f.message.contains("no longer in the album") || f.message.contains("HTTP 404"));
        }
        eq(10, sink.names().size());
    }

    // ---- helpers --------------------------------------------------------------------------------------------------------

    private static String repeat(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(s);
        return b.toString();
    }

    private static void deleteTree(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteTree(c);
        f.delete();
    }

    private static void isTrue(boolean condition) {
        int n = CHECKS.incrementAndGet();
        if (!condition) throw new AssertionError("check " + n + " failed");
    }

    private static void isTrue(String message, boolean condition) {
        int n = CHECKS.incrementAndGet();
        if (!condition) throw new AssertionError("check " + n + " failed: " + message);
    }

    private static void eq(Object expected, Object actual) {
        int n = CHECKS.incrementAndGet();
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("check " + n + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
