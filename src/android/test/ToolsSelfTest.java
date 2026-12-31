package dev.revancedphotos.pixeltools;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests of the Pixel tools that need no Android classes: file types and names, pasted links, batching,
 * the downloader and the batch runner, against a local server. Run by tests/core/toolsJava.test.ts; it
 * prints "OK n" when every check passed and exits with 1 otherwise.
 */
public final class ToolsSelfTest {
    private static int checks;
    private static HttpServer server;
    private static java.util.concurrent.ExecutorService executor;
    private static int port;
    private static File work;
    private static final byte[] JPEG = new byte[200_000];
    private static final Map<String, AtomicInteger> HITS = new HashMap<String, AtomicInteger>();

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < JPEG.length; i++) JPEG[i] = (byte) (i * 13 + 5);
        work = File.createTempFile("pixel-tools-test", "");
        work.delete();
        work.mkdirs();
        try {
            media();
            links();
            planning();
            formatting();
            startServer();
            downloads();
            batches();
            System.out.println("OK " + checks);
        } catch (Throwable t) {
            t.printStackTrace();
            System.out.println("FAILED after " + checks + " checks");
            System.exit(1);
        } finally {
            if (server != null) server.stop(0);
            if (executor != null) executor.shutdownNow();
            deleteTree(work);
        }
    }

    // ---- Media ------------------------------------------------------------------------------------------

    private static void media() {
        isTrue(Media.isImage("image/jpeg", "a.jpg"));
        isTrue(Media.isImage("image/heic", "x"));
        isTrue(Media.isImage("application/octet-stream", "IMG_1.HEIC"));
        isTrue(Media.isImage("", "photo.DNG"));
        isTrue(!Media.isImage("application/octet-stream", "notes.txt"));
        isTrue(!Media.isImage("text/html", "page.jpg"));
        isTrue(Media.isVideo("video/mp4", "clip"));
        isTrue(Media.isVideo("application/octet-stream", "clip.MOV"));
        isTrue(Media.isMedia("image/png; charset=binary", "a"));
        isTrue(!Media.isMedia("audio/mpeg", "song.mp3"));
        isTrue(!Media.isMedia("application/pdf", "doc.pdf"));
        eq("image/jpeg", Media.mimeFor("a.JPG"));
        eq("video/quicktime", Media.mimeFor("a.mov"));
        eq("application/octet-stream", Media.mimeFor("a.txt"));
        eq("jpg", Media.extensionFor("image/jpeg; charset=x"));
        eq("", Media.extensionFor("text/plain"));
        eq("jpg", Media.extensionOf("A.B.JPG"));
        eq("", Media.extensionOf("noext"));
        eq("", Media.extensionOf("trailing."));
        eq("file", Media.cleanName(""));
        eq("file", Media.cleanName("..."));
        eq("pic.jpg", Media.cleanName("/etc/../pic.jpg"));
        eq("pic.jpg", Media.cleanName("C:\\Users\\x\\pic.jpg"));
        eq("a_b_c.jpg", Media.cleanName("a<b>c.jpg").replace("__", "_"));
        eq("name.jpg", Media.cleanName(".name.jpg"));
        String longName = repeat("x", 300) + ".jpeg";
        String cleaned = Media.cleanName(longName);
        isTrue(cleaned.length() == 120 && cleaned.endsWith(".jpeg"));
        isTrue(Media.isJunkName("._IMG_1.jpg"));
        isTrue(Media.isJunkName(".trashed-1700000000-IMG_1.jpg"));
        isTrue(Media.isJunkName(".thumbnails"));
        isTrue(Media.isJunkName("Thumbs.db"));
        isTrue(!Media.isJunkName("IMG_1.jpg"));
    }

    // ---- LinkList -----------------------------------------------------------------------------------------

    private static void links() {
        LinkList.Result r = LinkList.parse("https://a.example/1.jpg\nhttp://b.example/2.png  <https://c.example/3.mp4>,\n"
                + "\"https://d.example/4.jpg\".\r\n(https://e.example/x_(1).jpg)\nhttps://a.example/1.jpg\n");
        eq(Arrays.asList("https://a.example/1.jpg", "http://b.example/2.png", "https://c.example/3.mp4",
                "https://d.example/4.jpg", "https://e.example/x_(1).jpg"), r.links);
        eq(1, r.duplicates);
        isTrue(r.refused.isEmpty());

        LinkList.Result bad = LinkList.parse("ftp://x/y.jpg file:///sdcard/a.jpg www.example.com/a.jpg https://user:pw@host/a.jpg "
                + "https:///nohost mailto:a@b.c https://ok.example/a.jpg");
        eq(Arrays.asList("https://ok.example/a.jpg"), bad.links);
        eq(6, bad.refused.size());
        isTrue(bad.refused.get(3).contains("user name or password"));
        isTrue(LinkList.parse(null).links.isEmpty());
        isTrue(LinkList.parse("  \n\t ").links.isEmpty());
        eq("https://x.example/a.jpg", LinkList.trimDecoration("[https://x.example/a.jpg]."));
        eq("https://x.example/a_(1).jpg", LinkList.trimDecoration("https://x.example/a_(1).jpg)"));
        eq("https://x.example/a.jpg", LinkList.trimDecoration("https://x.example/a.jpg)"));
    }

    // ---- Chunks and UploadPlan ------------------------------------------------------------------------

    private static void planning() {
        List<Integer> numbers = new ArrayList<Integer>();
        for (int i = 0; i < 1250; i++) numbers.add(i);
        List<List<Integer>> parts = Chunks.split(numbers, 500);
        eq(3, parts.size());
        eq(500, parts.get(0).size());
        eq(250, parts.get(2).size());
        eq(0, Chunks.split(new ArrayList<Integer>(), 500).size());
        try {
            Chunks.split(numbers, 0);
            throw new AssertionError("size 0 must fail");
        } catch (IllegalArgumentException expected) {
            checks++;
        }

        List<UploadPlan.Item> items = new ArrayList<UploadPlan.Item>();
        for (int i = 0; i < 1250; i++) items.add(new UploadPlan.Item("content://x/" + i, i % 10 == 0));
        UploadPlan plan = new UploadPlan(items, 500);
        eq(3, plan.batchCount());
        eq(1250, plan.total());
        isTrue(plan.hasNext());
        eq(500, plan.nextSize());
        eq("mixed", UploadPlan.kindsOf(plan.peekNext()));
        plan.markTaken();
        eq(500, plan.itemsTaken());
        plan.markTaken();
        plan.markTaken();
        isTrue(!plan.hasNext());
        eq(1250, plan.itemsTaken());
        eq(0, plan.nextSize());
        plan.markTaken();
        eq(3, plan.batchesTaken());
        // The status says what was done, never that anything was uploaded.
        isTrue(plan.status().contains("all 1,250 files"));
        isTrue(!plan.status().contains("uploaded"));
        plan.reopenLast();
        isTrue(plan.hasNext());
        eq(250, plan.nextSize());
        eq(1000, plan.itemsTaken());
        isTrue(plan.status().contains("1,000 of 1,250"));
        plan.markTaken();
        // Entries that disappeared are dropped, and every count follows.
        UploadPlan narrowed = new UploadPlan(items.subList(0, 700), 500);
        eq(700, narrowed.total());
        narrowed.narrowNext(narrowed.peekNext().subList(0, 480));
        eq(680, narrowed.total());
        eq(480, narrowed.nextSize());
        narrowed.markTaken();
        eq(480, narrowed.itemsTaken());
        eq(200, narrowed.nextSize());
        narrowed.narrowNext(new ArrayList<UploadPlan.Item>());
        eq(480, narrowed.total());
        isTrue(narrowed.hasNext());
        eq(0, narrowed.nextSize());
        narrowed.markTaken();
        isTrue(!narrowed.hasNext());
        isTrue(narrowed.status().contains("all 480 files"));
        try {
            narrowed.narrowNext(new ArrayList<UploadPlan.Item>());
            throw new AssertionError("no batch left must fail");
        } catch (IllegalStateException expected) {
            checks++;
        }
        UploadPlan fresh = new UploadPlan(items.subList(0, 3), 500);
        eq("", fresh.status());
        fresh.reopenLast();
        eq(0, fresh.batchesTaken());
        fresh.markTaken();
        isTrue(fresh.status().contains("opened for 3 files"));
        eq("image", UploadPlan.kindsOf(Arrays.asList(new UploadPlan.Item("a", false))));
        eq("video", UploadPlan.kindsOf(Arrays.asList(new UploadPlan.Item("a", true))));
    }

    // ---- Format ------------------------------------------------------------------------------------------

    private static void formatting() {
        eq("0 B", Format.size(0));
        eq("512 B", Format.size(512));
        eq("2 KB", Format.size(2048));
        eq("1.5 MB", Format.size(1_572_864));
        eq("250 MB", Format.size(262_144_000L));
        eq("1.50 GB", Format.size(1_610_612_736L));
        eq("1,234", Format.count(1234));
        eq("1 photo", Format.plural(1, "photo", "photos"));
        eq("2 photos", Format.plural(2, "photo", "photos"));
        eq("", Format.speed(0));
        eq("2.0 MB/s", Format.speed(2 * 1024 * 1024));
        eq("about 30 s", Format.remaining(30));
        eq("about 5 min", Format.remaining(300));
        eq("", Format.remaining(Double.NaN));
        eq("short", Format.shorten("short", 20));
        isTrue(Format.shorten("https://example.com/some/long/path/to/photo.jpg", 24).length() == 24);
        isTrue(Format.shorten("https://example.com/some/long/path/to/photo.jpg", 24).endsWith("photo.jpg"));
    }

    // ---- Downloader --------------------------------------------------------------------------------------

    /** A sink that writes into a directory and publishes with a rename, like the phone's sink does with IS_PENDING. */
    private static final class DirSink implements Sink {
        final File dir;
        final List<String> committed = Collections.synchronizedList(new ArrayList<String>());
        final AtomicInteger aborted = new AtomicInteger();
        /** The capture dates the downloads asked the sink to record, in the order the files were opened. */
        final List<Long> taken = Collections.synchronizedList(new ArrayList<Long>());

        DirSink(File dir) {
            this.dir = dir;
            dir.mkdirs();
        }

        @Override
        public Target open(final String name, String mime, long takenMillis) throws IOException {
            taken.add(takenMillis);
            final File part = new File(dir, name + "." + System.nanoTime() + ".part");
            final FileOutputStream out = new FileOutputStream(part);
            return new Target() {
                @Override
                public OutputStream stream() {
                    return out;
                }

                @Override
                public String commit() throws IOException {
                    out.close();
                    File finalFile = new File(dir, name);
                    int n = 1;
                    while (finalFile.exists()) finalFile = new File(dir, "(" + n++ + ") " + name);
                    if (!part.renameTo(finalFile)) throw new IOException("rename failed");
                    committed.add(finalFile.getName());
                    return finalFile.getName();
                }

                @Override
                public void abort() {
                    aborted.incrementAndGet();
                    try {
                        out.close();
                    } catch (IOException ignored) {
                        // Deleted next.
                    }
                    part.delete();
                }
            };
        }

        int leftovers() {
            int n = 0;
            for (File f : dir.listFiles()) if (f.getName().endsWith(".part")) n++;
            return n;
        }
    }

    private static void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        port = server.getAddress().getPort();
        executor = java.util.concurrent.Executors.newFixedThreadPool(8);
        server.setExecutor(executor);
        route("/photo.jpg", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                send(e, 200, "image/jpeg", JPEG, null);
            }
        });
        route("/with space \u00e9.JPG", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                send(e, 200, "image/jpeg", JPEG, null);
            }
        });
        route("/star", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                e.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"fallback.jpg\"; filename*=UTF-8''caf%C3%A9%20au%20lait.jpg");
                send(e, 200, "image/jpeg", JPEG, null);
            }
        });
        route("/quoted", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                e.getResponseHeaders().add("Content-Disposition", "inline; filename=\"My \\\"best\\\" shot.jpg\"");
                send(e, 200, "image/jpeg", JPEG, null);
            }
        });
        route("/noext", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                send(e, 200, "image/png", JPEG, null);
            }
        });
        route("/octet.mov", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                send(e, 200, "application/octet-stream", JPEG, null);
            }
        });
        route("/octet-text", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                send(e, 200, "application/octet-stream", JPEG, null);
            }
        });
        route("/page", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                send(e, 200, "text/html; charset=utf-8", "<html>sign in</html>".getBytes(StandardCharsets.UTF_8), null);
            }
        });
        route("/pdf", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                send(e, 200, "application/pdf", JPEG, null);
            }
        });
        route("/redirect1", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                e.getResponseHeaders().add("Location", "/redirect2");
                send(e, 302, "text/plain", new byte[0], null);
            }
        });
        route("/redirect2", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                e.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/final/target-name.jpg");
                send(e, 301, "text/plain", new byte[0], null);
            }
        });
        route("/final/target-name.jpg", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                send(e, 200, "image/jpeg", JPEG, null);
            }
        });
        route("/loop", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                e.getResponseHeaders().add("Location", "/loop");
                send(e, 302, "text/plain", new byte[0], null);
            }
        });
        route("/missing", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                send(e, 404, "text/plain", "no".getBytes(StandardCharsets.UTF_8), null);
            }
        });
        route("/flaky.jpg", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                if (hit("attempt:/flaky.jpg") == 1) {
                    e.getResponseHeaders().add("Retry-After", "1");
                    send(e, 503, "text/plain", new byte[0], null);
                } else {
                    send(e, 200, "image/jpeg", JPEG, null);
                }
            }
        });
        route("/short.jpg", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                hit("/short.jpg");
                // Announces 1000 bytes, delivers 400, then closes the connection.
                e.getResponseHeaders().add("Content-Type", "image/jpeg");
                e.sendResponseHeaders(200, 1000);
                OutputStream out = e.getResponseBody();
                out.write(new byte[400]);
                out.flush();
                e.getResponseBody().close();
            }
        });
        route("/empty.jpg", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                send(e, 200, "image/jpeg", new byte[0], null);
            }
        });
        route("/chunked.jpg", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                e.getResponseHeaders().add("Content-Type", "image/jpeg");
                e.sendResponseHeaders(200, 0);
                OutputStream out = e.getResponseBody();
                out.write(JPEG, 0, 100_000);
                out.flush();
                out.write(JPEG, 100_000, 100_000);
                out.close();
            }
        });
        route("/slow.jpg", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                e.getResponseHeaders().add("Content-Type", "image/jpeg");
                e.sendResponseHeaders(200, 2_000_000);
                OutputStream out = e.getResponseBody();
                try {
                    for (int i = 0; i < 200; i++) {
                        out.write(new byte[10_000]);
                        out.flush();
                        Thread.sleep(100);
                    }
                } catch (Exception ignored) {
                    // The client went away.
                } finally {
                    try {
                        out.close();
                    } catch (IOException ignored) {
                        // Gone.
                    }
                }
            }
        });
        route("/needs-header", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                String token = e.getRequestHeaders().getFirst("X-Token");
                if ("secret".equals(token)) {
                    e.getResponseHeaders().add("Location", "http://localhost:" + port + "/echo-header.jpg");
                    send(e, 302, "text/plain", new byte[0], null);
                } else {
                    send(e, 403, "text/plain", new byte[0], null);
                }
            }
        });
        route("/echo-header.jpg", new HttpHandler() {
            @Override
            public void handle(HttpExchange e) throws IOException {
                // Reached on a different host name, so the token must not have been forwarded.
                boolean leaked = e.getRequestHeaders().getFirst("X-Token") != null;
                send(e, leaked ? 500 : 200, "image/jpeg", JPEG, null);
            }
        });
        server.start();
    }

    private static void route(String path, HttpHandler handler) {
        server.createContext(path, handler);
    }

    private static int hit(String key) {
        synchronized (HITS) {
            AtomicInteger n = HITS.get(key);
            if (n == null) {
                n = new AtomicInteger();
                HITS.put(key, n);
            }
            return n.incrementAndGet();
        }
    }

    private static void send(HttpExchange e, int code, String type, byte[] body, String unused) throws IOException {
        hit(e.getRequestURI().getRawPath());
        e.getResponseHeaders().add("Content-Type", type);
        if (body.length == 0 && code != 200) {
            e.sendResponseHeaders(code, -1);
            e.close();
            return;
        }
        if (body.length == 0) {
            e.sendResponseHeaders(code, -1);
            e.close();
            return;
        }
        e.sendResponseHeaders(code, body.length);
        OutputStream out = e.getResponseBody();
        out.write(body);
        out.close();
    }

    private static URL url(String path) throws Exception {
        return new URL("http://127.0.0.1:" + port + path);
    }

    private static Downloader.Fetched fetch(String path, DirSink sink) throws Exception {
        return Downloader.fetch(new Downloader.Request(url(path)), sink, null, new Cancel());
    }

    private static void downloads() throws Exception {
        DirSink sink = new DirSink(new File(work, "dl"));

        Downloader.Fetched a = fetch("/photo.jpg", sink);
        eq("photo.jpg", a.name);
        eq("image/jpeg", a.mime);
        eq((long) JPEG.length, a.bytes);
        isTrue(Arrays.equals(JPEG, readAll(new File(sink.dir, a.result))));

        // The same name again does not overwrite the first file.
        Downloader.Fetched again = fetch("/photo.jpg", sink);
        isTrue(!again.result.equals(a.result));

        eq("with space \u00e9.JPG", fetch("/with%20space%20%C3%A9.JPG", sink).name);
        eq("caf\u00e9 au lait.jpg", fetch("/star", sink).name);
        eq("My \"best\" shot.jpg".replace('"', '_'), fetch("/quoted", sink).name.replace('"', '_'));
        eq("noext.png", fetch("/noext", sink).name);
        eq("video/quicktime", fetch("/octet.mov", sink).mime);
        eq("target-name.jpg", fetch("/redirect1", sink).name);

        // Accepts a body with no length (chunked) and keeps all of it.
        Downloader.Fetched chunked = fetch("/chunked.jpg", sink);
        eq((long) JPEG.length, chunked.bytes);

        // Web pages and other types are refused, with a reason, and are not retried.
        int before = count("/page");
        try {
            fetch("/page", sink);
            throw new AssertionError("a web page must be refused");
        } catch (Downloader.NotMediaException e) {
            isTrue(e.getMessage().contains("web page"));
            checks++;
        }
        eq(before + 1, count("/page"));
        expectNotMedia("/octet-text", sink);
        expectNotMedia("/pdf", sink);

        // 404 fails at once; a loop of redirects ends.
        int missing = count("/missing");
        try {
            fetch("/missing", sink);
            throw new AssertionError("404 must fail");
        } catch (Downloader.HttpStatusException e) {
            eq(404, e.code);
            checks++;
        }
        eq(missing + 1, count("/missing"));
        try {
            fetch("/loop", sink);
            throw new AssertionError("a redirect loop must fail");
        } catch (IOException e) {
            isTrue(e.getMessage().contains("redirects"));
            checks++;
        }

        // A 503 with Retry-After is retried and then works.
        long t0 = System.currentTimeMillis();
        Downloader.Fetched flaky = fetch("/flaky.jpg", sink);
        eq("flaky.jpg", flaky.name);
        eq(2, count("/flaky.jpg"));
        isTrue(System.currentTimeMillis() - t0 >= 900);

        // A body shorter than announced, or empty, fails; nothing half-written stays behind.
        int abortedBefore = sink.aborted.get();
        try {
            fetch("/short.jpg", sink);
            throw new AssertionError("a short body must fail");
        } catch (IOException e) {
            isTrue(e.getMessage().contains("cut short"));
            checks++;
        }
        eq(3, count("/short.jpg"));
        isTrue(sink.aborted.get() >= abortedBefore + 3);
        try {
            fetch("/empty.jpg", sink);
            throw new AssertionError("an empty body must fail");
        } catch (IOException e) {
            isTrue(e.getMessage().contains("empty"));
            checks++;
        }
        eq(0, sink.leftovers());

        // Progress adds up to the bytes stored, also after a retry threw bytes away.
        final long[] total = {0};
        Downloader.fetch(new Downloader.Request(url("/photo.jpg")), sink, new Downloader.Progress() {
            @Override
            public void onBytes(long delta) {
                total[0] += delta;
            }
        }, new Cancel());
        eq((long) JPEG.length, total[0]);
        total[0] = 0;
        try {
            Downloader.fetch(new Downloader.Request(url("/short.jpg")), sink, new Downloader.Progress() {
                @Override
                public void onBytes(long delta) {
                    total[0] += delta;
                }
            }, new Cancel());
        } catch (IOException expected) {
            checks++;
        }
        eq(0L, total[0]);

        // Cancelling stops a download that is in progress, quickly, and leaves no partial file.
        final Cancel cancel = new Cancel();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(400);
                } catch (InterruptedException ignored) {
                    return;
                }
                cancel.cancel();
            }
        }).start();
        long started = System.currentTimeMillis();
        try {
            Downloader.fetch(new Downloader.Request(url("/slow.jpg")), sink, null, cancel);
            throw new AssertionError("cancel must stop the download");
        } catch (Cancel.CancelledException e) {
            checks++;
        }
        isTrue(System.currentTimeMillis() - started < 5000);
        eq(0, sink.leftovers());

        // A custom header goes to the first host only.
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("X-Token", "secret");
        Downloader.Fetched guarded = Downloader.fetch(new Downloader.Request(url("/needs-header"), headers, null), sink, null, new Cancel());
        eq("echo-header.jpg", guarded.name);

        // Only http and https are fetched.
        try {
            Downloader.fetch(new Downloader.Request(new URL("file:///etc/hosts")), sink, null, new Cancel());
            throw new AssertionError("file: must be refused");
        } catch (IOException e) {
            isTrue(e.getMessage().contains("http"));
            checks++;
        }
        eq(60_000L, Downloader.retryAfter("60") * 1L);
        eq(0L, Downloader.retryAfter("Wed, 21 Oct 2026 07:28:00 GMT"));
    }

    private static void expectNotMedia(String path, DirSink sink) throws Exception {
        try {
            fetch(path, sink);
            throw new AssertionError(path + " must be refused");
        } catch (Downloader.NotMediaException e) {
            checks++;
        }
    }

    private static int count(String key) {
        synchronized (HITS) {
            AtomicInteger n = HITS.get(key);
            return n == null ? 0 : n.get();
        }
    }

    // ---- Batch ---------------------------------------------------------------------------------------------

    private static void batches() throws Exception {
        final DirSink sink = new DirSink(new File(work, "batch"));
        List<Batch.Job> jobs = new ArrayList<Batch.Job>();
        for (int i = 0; i < 10; i++) jobs.add(job("/photo.jpg", sink));
        jobs.add(job("/missing", sink));
        jobs.add(job("/page", sink));
        Batch batch = new Batch(jobs);
        batch.start(3);
        Batch.Snapshot s = waitFor(batch);
        eq(12, s.total);
        eq(10, s.done);
        eq(2, s.failed);
        eq(0, s.remaining());
        eq(10, s.results.size());
        eq(10L * JPEG.length, s.bytes);
        isTrue(!s.cancelled);
        eq(2, s.failures.size());
        boolean pageReason = false;
        for (Batch.Failure f : s.failures) pageReason |= f.message.contains("web page");
        isTrue(pageReason);
        eq(0, sink.leftovers());

        // Cancel stops the rest and does not count the stopped ones as failures.
        DirSink sink2 = new DirSink(new File(work, "batch2"));
        List<Batch.Job> slow = new ArrayList<Batch.Job>();
        for (int i = 0; i < 8; i++) slow.add(job("/slow.jpg", sink2));
        Batch cancelled = new Batch(slow);
        cancelled.start(3);
        Thread.sleep(500);
        cancelled.cancel();
        Batch.Snapshot c = waitFor(cancelled);
        isTrue(c.cancelled);
        eq(0, c.failed);
        eq(0, c.done);
        eq(0, sink2.leftovers());

        // An empty batch is finished at once.
        Batch empty = new Batch(new ArrayList<Batch.Job>());
        empty.start(3);
        isTrue(empty.snapshot().finished);
    }

    private static Batch.Job job(final String path, final Sink sink) {
        return new Batch.Job() {
            @Override
            public String label() {
                return path;
            }

            @Override
            public String run(Cancel cancel, Downloader.Progress progress) throws Exception {
                return Downloader.fetch(new Downloader.Request(url(path)), sink, progress, cancel).result;
            }
        };
    }

    private static Batch.Snapshot waitFor(Batch batch) throws Exception {
        long end = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < end) {
            Batch.Snapshot s = batch.snapshot();
            if (s.finished) return s;
            Thread.sleep(50);
        }
        throw new AssertionError("batch did not finish");
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    private static byte[] readAll(File f) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        java.io.InputStream in = new java.io.FileInputStream(f);
        try {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        } finally {
            in.close();
        }
        return out.toByteArray();
    }

    private static void deleteTree(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteTree(c);
        f.delete();
    }

    private static String repeat(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(s);
        return b.toString();
    }

    private static void isTrue(boolean condition) {
        checks++;
        if (!condition) throw new AssertionError("check " + checks + " failed");
    }

    private static void eq(Object expected, Object actual) {
        checks++;
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("check " + checks + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
