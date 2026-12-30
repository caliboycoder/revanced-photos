package dev.revancedphotos.pixeltools;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * A cancel flag that also closes whatever is blocked in a read, because cancelling has to work while a
 * download is waiting for bytes. Closing a socket is not allowed on Android's main thread, so it is done
 * on a short-lived daemon thread. No Android classes.
 */
final class Cancel {
    /** Thrown when the user cancels. */
    static final class CancelledException extends IOException {
        CancelledException() {
            super("Cancelled");
        }
    }

    private volatile boolean cancelled;
    private final List<Closeable> open = new ArrayList<Closeable>();

    boolean isCancelled() {
        return cancelled;
    }

    void check() throws CancelledException {
        if (cancelled) throw new CancelledException();
    }

    /** Registers something to close when the flag is set; it is closed at once if that already happened. */
    void attach(Closeable closeable) {
        boolean closeNow;
        synchronized (open) {
            closeNow = cancelled;
            if (!closeNow) open.add(closeable);
        }
        if (closeNow) closeInBackground(closeable);
    }

    void detach(Closeable closeable) {
        synchronized (open) {
            open.remove(closeable);
        }
    }

    void cancel() {
        List<Closeable> toClose;
        synchronized (open) {
            cancelled = true;
            toClose = new ArrayList<Closeable>(open);
            open.clear();
        }
        for (Closeable c : toClose) closeInBackground(c);
    }

    private static void closeInBackground(final Closeable closeable) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    closeable.close();
                } catch (IOException | RuntimeException ignored) {
                    // Already closed.
                }
            }
        }, "tools-cancel");
        t.setDaemon(true);
        t.start();
    }
}
