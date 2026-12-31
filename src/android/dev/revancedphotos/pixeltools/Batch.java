package dev.revancedphotos.pixeltools;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Runs a list of downloads on a few worker threads and keeps the counts a screen shows. The screen asks
 * for a {@link Snapshot} every so often instead of being called from the workers. No Android classes.
 */
final class Batch {
    /** One item of work. It returns what identifies the stored file. */
    interface Job {
        String label();

        String run(Cancel cancel, Downloader.Progress progress) throws Exception;
    }

    static final class Failure {
        /** The job that failed, so that it can be run again. */
        final Job job;
        final String label;
        final String message;

        Failure(Job job, String message) {
            this.job = job;
            this.label = job.label();
            this.message = message;
        }
    }

    static final class Snapshot {
        final int total;
        final int done;
        final int failed;
        final long bytes;
        final boolean finished;
        final boolean cancelled;
        final List<String> results;
        final List<Failure> failures;

        Snapshot(int total, int done, int failed, long bytes, boolean finished, boolean cancelled,
                 List<String> results, List<Failure> failures) {
            this.total = total;
            this.done = done;
            this.failed = failed;
            this.bytes = bytes;
            this.finished = finished;
            this.cancelled = cancelled;
            this.results = results;
            this.failures = failures;
        }

        int remaining() {
            return total - done - failed;
        }
    }

    private final List<Job> jobs;
    private final Cancel cancel = new Cancel();
    private final AtomicInteger done = new AtomicInteger();
    private final AtomicInteger failed = new AtomicInteger();
    private final AtomicInteger finishedJobs = new AtomicInteger();
    private final AtomicLong bytes = new AtomicLong();
    private final List<String> results = Collections.synchronizedList(new ArrayList<String>());
    private final List<Failure> failures = Collections.synchronizedList(new ArrayList<Failure>());
    private ExecutorService pool;

    Batch(List<Job> jobs) {
        this.jobs = new ArrayList<Job>(jobs);
    }

    /** Starts the work on `threads` workers. Call once. */
    synchronized void start(int threads) {
        if (pool != null) throw new IllegalStateException("already started");
        if (jobs.isEmpty()) return;
        pool = Executors.newFixedThreadPool(Math.max(1, threads), new ThreadFactory() {
            private final AtomicInteger n = new AtomicInteger();

            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "pixel-tools-" + n.incrementAndGet());
                t.setDaemon(true);
                return t;
            }
        });
        final Downloader.Progress progress = new Downloader.Progress() {
            @Override
            public void onBytes(long delta) {
                bytes.addAndGet(delta);
            }
        };
        for (final Job job : jobs) {
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (!cancel.isCancelled()) {
                            results.add(job.run(cancel, progress));
                            done.incrementAndGet();
                        }
                    } catch (Cancel.CancelledException e) {
                        // The user stopped the batch; not a failure of this item.
                    } catch (Throwable t) {
                        if (!cancel.isCancelled()) {
                            failures.add(new Failure(job, describe(t)));
                            failed.incrementAndGet();
                        }
                    } finally {
                        finishedJobs.incrementAndGet();
                    }
                }
            });
        }
        pool.shutdown();
    }

    void cancel() {
        cancel.cancel();
        ExecutorService p;
        synchronized (this) {
            p = pool;
        }
        if (p != null) p.shutdownNow();
    }

    Snapshot snapshot() {
        boolean cancelled = cancel.isCancelled();
        boolean finished = jobs.isEmpty() || finishedJobs.get() >= jobs.size() || (cancelled && pool != null && pool.isTerminated());
        List<String> r;
        List<Failure> f;
        synchronized (results) {
            r = new ArrayList<String>(results);
        }
        synchronized (failures) {
            f = new ArrayList<Failure>(failures);
        }
        return new Snapshot(jobs.size(), done.get(), failed.get(), Math.max(0, bytes.get()), finished, cancelled, r, f);
    }

    static String describe(Throwable t) {
        String message = t.getMessage();
        if (t instanceof java.net.UnknownHostException) return "Could not find the server " + (message == null ? "" : "(" + message + ")");
        if (t instanceof java.net.ConnectException) return "Could not connect to the server";
        if (t instanceof java.net.SocketTimeoutException) return "The server did not answer in time";
        if (t instanceof javax.net.ssl.SSLException) return "The secure connection failed" + (message == null ? "" : " (" + message + ")");
        if (message == null || message.isEmpty()) return t.getClass().getSimpleName();
        return message;
    }
}
