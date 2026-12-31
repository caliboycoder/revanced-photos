package dev.revancedphotos.pixeltools;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Stores downloads in the phone's photo and video collections, in a folder of their own
 * (Pictures/Pixel imports and Movies/Pixel imports). A file is written as "pending", which keeps it out
 * of galleries and out of Photos' backup, and is published only when it is complete. Android 10 or newer.
 *
 * Two files with the same name are given different names here, under a lock, before Android sees them:
 * when two downloads of the same name were inserted at once, Android's media provider kept one file and
 * lost the row of the other. A published file is checked once more (its row has to exist and have the
 * size that was written), so a file that Android lost is a failure and never a silent success.
 */
final class MediaStoreSink implements Sink {
    static final String FOLDER = "Pixel imports";

    /** Names being written right now ("collection/name"), so a second download of the same name picks another one. */
    private static final Set<String> CLAIMED = new HashSet<String>();
    private static final Object LOCK = new Object();

    private final ContentResolver resolver;

    MediaStoreSink(Context context) {
        this.resolver = context.getContentResolver();
    }

    @Override
    public Target open(String name, String mime, long takenMillis) throws IOException {
        final boolean video = mime.startsWith("video/");
        final Uri collection = video
                ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                : MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        final String relativePath = (video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES) + "/" + FOLDER + "/";

        final String chosen;
        final String claim;
        final Uri uri;
        synchronized (LOCK) {
            chosen = uniqueName(collection, relativePath, name);
            claim = (video ? "v/" : "i/") + chosen.toLowerCase(Locale.ROOT);
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, chosen);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            uri = resolver.insert(collection, values);
            if (uri == null) throw new IOException("Android would not create the file " + chosen);
            CLAIMED.add(claim);
        }
        final CountingStream stream;
        try {
            OutputStream raw = resolver.openOutputStream(uri, "w");
            if (raw == null) throw new IOException("Android would not open the file " + chosen);
            stream = new CountingStream(raw);
        } catch (IOException | RuntimeException e) {
            discard(uri, claim);
            throw e;
        }
        final String finalName = chosen;
        return new Target() {
            private boolean finished;

            @Override
            public OutputStream stream() {
                return stream;
            }

            @Override
            public String commit() throws IOException {
                try {
                    stream.close();
                    if (takenMillis > 0) setModifiedTime(uri, takenMillis);
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    if (resolver.update(uri, done, null, null) < 1) throw new IOException("Android could not publish the file " + finalName);
                    verifyPublished(uri, finalName, stream.count);
                } catch (IOException | RuntimeException e) {
                    abort();
                    throw e;
                }
                finished = true;
                synchronized (LOCK) {
                    CLAIMED.remove(claim);
                }
                return uri.toString();
            }

            @Override
            public void abort() {
                if (finished) return;
                finished = true;
                try {
                    stream.close();
                } catch (IOException | RuntimeException ignored) {
                    // The file is deleted next anyway.
                }
                discard(uri, claim);
            }
        };
    }

    private void discard(Uri uri, String claim) {
        try {
            resolver.delete(uri, null, null);
        } catch (RuntimeException ignored) {
            // Already gone.
        }
        synchronized (LOCK) {
            CLAIMED.remove(claim);
        }
    }

    /**
     * Gives a file that is still pending the date it was taken, as its modified time, which Android keeps as
     * the file's date when the file has no capture date of its own (a PNG, a screenshot). It has to be done
     * after the bytes are written and before the file is published: an app cannot change a published file's
     * "date taken", and Android does not set the modified time from it. A date that cannot be set is not a
     * failure; the file is saved with the date of the download.
     */
    private void setModifiedTime(Uri uri, long takenMillis) {
        Cursor cursor = null;
        try {
            cursor = resolver.query(uri, new String[] {MediaStore.MediaColumns.DATA}, null, null, null);
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                new java.io.File(cursor.getString(0)).setLastModified(takenMillis);
            }
        } catch (RuntimeException ignored) {
            // Only the date is missing.
        } finally {
            if (cursor != null) cursor.close();
        }
    }
    /** The row of a published file must exist and hold what was written. */
    private void verifyPublished(Uri uri, String name, long expectedBytes) throws IOException {
        Cursor cursor = resolver.query(uri, new String[] {MediaStore.MediaColumns.SIZE}, null, null, null);
        if (cursor == null) throw new IOException("Android could not look up the saved file " + name);
        try {
            if (!cursor.moveToFirst()) throw new IOException("Android lost the file " + name + " after saving it");
            long size = cursor.isNull(0) ? -1 : cursor.getLong(0);
            if (size != expectedBytes) {
                throw new IOException("Android reports " + size + " bytes for " + name + ", but " + expectedBytes + " were saved");
            }
        } finally {
            cursor.close();
        }
    }

    /** `name`, or "base (n).ext" for the first n that is neither in the folder yet nor being written by another download. */
    private String uniqueName(Uri collection, String relativePath, String name) {
        String base = name;
        String extension = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            extension = name.substring(dot);
        }
        boolean video = collection.toString().contains("/video/");
        String candidate = name;
        for (int n = 1; n < 10_000; n++) {
            String claim = (video ? "v/" : "i/") + candidate.toLowerCase(Locale.ROOT);
            if (!CLAIMED.contains(claim) && !existsInFolder(collection, relativePath, candidate)) return candidate;
            candidate = base + " (" + n + ")" + extension;
        }
        return base + " (" + System.currentTimeMillis() + ")" + extension;
    }

    private boolean existsInFolder(Uri collection, String relativePath, String displayName) {
        Cursor cursor = resolver.query(collection, new String[] {MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.DISPLAY_NAME + " = ? AND " + MediaStore.MediaColumns.RELATIVE_PATH + " = ?",
                new String[] {displayName, relativePath}, null);
        if (cursor == null) return false;
        try {
            return cursor.moveToFirst();
        } finally {
            cursor.close();
        }
    }

    /** Counts what passes through, so the saved size can be checked. */
    private static final class CountingStream extends FilterOutputStream {
        long count;

        CountingStream(OutputStream out) {
            super(out);
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            count += len;
        }
    }
}
