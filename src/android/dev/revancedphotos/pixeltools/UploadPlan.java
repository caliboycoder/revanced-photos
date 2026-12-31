package dev.revancedphotos.pixeltools;

import java.util.ArrayList;
import java.util.List;

/**
 * The photos and videos to give to Google Photos, split into hand-offs of at most `batchSize`. Photos asks
 * for a confirmation per hand-off, so a big collection is sent one batch at a time, each when the person
 * is ready for the next. No Android classes.
 */
final class UploadPlan {
    static final class Item {
        final String uri;
        final boolean video;

        Item(String uri, boolean video) {
            this.uri = uri;
            this.video = video;
        }
    }

    private final List<List<Item>> batches;
    private int total;
    private int taken;

    UploadPlan(List<Item> items, int batchSize) {
        this.batches = Chunks.split(items, batchSize);
        this.total = items.size();
    }

    int total() {
        return total;
    }

    int batchCount() {
        return batches.size();
    }

    /** Batches already handed over. */
    int batchesTaken() {
        return taken;
    }

    int itemsTaken() {
        int n = 0;
        for (int i = 0; i < taken; i++) n += batches.get(i).size();
        return n;
    }

    boolean hasNext() {
        return taken < batches.size();
    }

    /** Size of the batch that comes next, or 0. */
    int nextSize() {
        return hasNext() ? batches.get(taken).size() : 0;
    }

    /** The next batch; call {@link #markTaken()} once it was handed over. */
    List<Item> peekNext() {
        if (!hasNext()) throw new IllegalStateException("no batch left");
        return batches.get(taken);
    }

    void markTaken() {
        if (hasNext()) taken++;
    }

    /**
     * Replaces the next batch with the entries that are still usable (some may have been deleted from the
     * phone since they were saved). The total shrinks by what was dropped, so every count stays true.
     */
    void narrowNext(List<Item> kept) {
        if (!hasNext()) throw new IllegalStateException("no batch left");
        List<Item> old = batches.get(taken);
        if (kept.size() > old.size()) throw new IllegalArgumentException("cannot add entries");
        total -= old.size() - kept.size();
        batches.set(taken, new ArrayList<Item>(kept));
    }

    /**
     * Takes the last batch back, so it is the next one again. Photos' upload screen does not say whether
     * the person pressed Upload or Cancel, so a batch can always be shown once more.
     */
    void reopenLast() {
        if (taken > 0) taken--;
    }

    /**
     * What to tell the person after a hand-off, or an empty string before the first one. It says what was
     * done (Photos' screen was opened), not that anything was uploaded, because only Photos knows that.
     */
    String status() {
        if (taken == 0) return "";
        if (hasNext()) {
            return "Photos' upload screen was opened for " + Format.count(itemsTaken()) + " of " + Format.count(total)
                    + " files. Tap Upload there to confirm, then come back for the next batch.";
        }
        return "Photos' upload screen was opened for " + (batches.size() == 1 ? "" : "all ") + Format.plural(total, "file", "files")
                + ". What you confirm there uploads in the background; Photos' notification shows the progress.";
    }

    /** "image", "video" or "mixed", for the MIME type of a hand-off. */
    static String kindsOf(List<Item> items) {
        boolean images = false;
        boolean videos = false;
        for (Item item : items) {
            if (item.video) videos = true;
            else images = true;
        }
        return images && videos ? "mixed" : videos ? "video" : "image";
    }

    static List<Item> items(List<String> uris, List<Boolean> videos) {
        List<Item> out = new ArrayList<Item>(uris.size());
        for (int i = 0; i < uris.size(); i++) out.add(new Item(uris.get(i), videos.get(i)));
        return out;
    }
}
