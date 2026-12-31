package dev.revancedphotos.pixeltools;

import java.io.IOException;
import java.io.OutputStream;

/**
 * Where downloaded files go. On the phone it is the media collection (MediaStoreSink); the tests use a
 * directory. A file is final only after commit(), so a download that fails never leaves a partial photo.
 */
interface Sink {
    /**
     * Starts a new file. `name` is a clean display name, `mime` the type to record, and `takenMillis` when the
     * photo or video was taken (milliseconds since 1970), or 0 when that is not known.
     */
    Target open(String name, String mime, long takenMillis) throws IOException;

    interface Target {
        OutputStream stream();

        /** Makes the file final and returns what identifies it (a content URI on the phone). */
        String commit() throws IOException;

        /** Throws the unfinished file away. Safe to call after a failed commit. */
        void abort();
    }
}
