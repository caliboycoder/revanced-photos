package dev.revancedphotos.pixeltools;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * "Upload from links". The person pastes links to photos and videos. Each one is downloaded to the phone's
 * Pictures/Pixel imports (Movies/Pixel imports for video) and then given to Photos' own upload screen. A
 * link to a shared album (Google Photos, iCloud) stands for every photo and video in it: the album is read
 * first, then its items are downloaded like any other link. A link to a web page is refused with a
 * reason, a failed download is retried and can be retried again, and the downloads can be cancelled at
 * any time.
 */
public final class LinksActivity extends ToolActivity {
    private static final int REQ_UPLOAD = 2;
    private static final int THREADS = 3;
    private static final int MAX_LISTED = 8;

    private EditText input;
    private TextView counter;
    private LinearLayout editGroup;
    private LinearLayout runGroup;
    private LinearLayout doneGroup;
    private TextView runStatus;
    private ProgressBar bar;
    private TextView doneStatus;
    private TextView doneProblems;
    private TextView doneHint;
    private Button uploadButton;
    private Button reopenButton;
    private Button retryButton;

    private Batch batch;
    private UploadPlan plan = new UploadPlan(new ArrayList<UploadPlan.Item>(), UploadHandoff.BATCH_SIZE);
    private List<Batch.Job> failedJobs = new ArrayList<Batch.Job>();
    private List<String> refusedNotes = new ArrayList<String>();
    private List<String> pendingFiles;
    private List<Albums.Source> pendingAlbums;
    /** Set while shared albums are being read, before any download starts. */
    private Cancel readCancel;
    private volatile boolean reading;
    private volatile int readingIndex;
    private volatile int readingTotal;
    private volatile int readingFound;
    /** What to tell the person about the albums that were read, in the summary of the downloads. */
    private List<String> albumNotes = new ArrayList<String>();
    private boolean askedForLocalNetwork;
    private long speedBytes;
    private long speedTime;
    private double speed;
    /** Saved files that were deleted from the phone before they could be handed to Photos. */
    private int removedSinceSaving;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("Upload from links");
        LinearLayout page = page();
        if (Build.VERSION.SDK_INT < 29) {
            page.addView(body("This tool needs Android 10 or newer."));
            return;
        }
        buildEditGroup(page);
        buildRunGroup(page);
        buildDoneGroup(page);
        showGroup(editGroup);
    }

    @Override
    protected void onDestroy() {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (batch != null) batch.cancel();
        if (readCancel != null) readCancel.cancel();
        super.onDestroy();
    }

    // ---- the three states of the screen -----------------------------------------------------------

    private void buildEditGroup(LinearLayout page) {
        editGroup = group(page);
        editGroup.addView(body("Paste links to photos and videos, one per line. Each file is saved to Pictures/Pixel imports "
                + "(Movies/Pixel imports for videos) and then given to Photos' own upload screen. Keep this screen open while "
                + "files download."));
        editGroup.addView(note("A link to a shared album works too, when anyone with the link can open it: Google Photos "
                + "(photos.app.goo.gl) and iCloud (icloud.com/sharedalbum, share.icloud.com/photos). Every photo and video in "
                + "the album is saved."));
        input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_VARIATION_URI);
        input.setMinLines(6);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setHorizontallyScrolling(false);
        input.setHint("https://example.com/photo.jpg");
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                updateCounter();
            }
        });
        editGroup.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button paste = button("Paste", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pasteFromClipboard();
            }
        });
        Button clear = button("Clear", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                input.setText("");
            }
        });
        for (Button b : new Button[] {paste, clear}) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            b.setLayoutParams(p);
            buttons.addView(b);
        }
        editGroup.addView(buttons);
        counter = note("");
        editGroup.addView(counter);
        editGroup.addView(button("Download and upload", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startFromInput();
            }
        }));
        updateCounter();
    }

    private void buildRunGroup(LinearLayout page) {
        runGroup = group(page);
        runStatus = body("");
        runGroup.addView(runStatus);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
        barParams.bottomMargin = dp(16);
        runGroup.addView(bar, barParams);
        runGroup.addView(button("Cancel", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (batch != null) batch.cancel();
                if (readCancel != null) readCancel.cancel();
            }
        }));
    }

    private void buildDoneGroup(LinearLayout page) {
        doneGroup = group(page);
        doneStatus = body("");
        doneGroup.addView(doneStatus);
        doneProblems = note("");
        doneGroup.addView(doneProblems);
        uploadButton = button("Upload to Photos", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                uploadNext();
            }
        });
        doneGroup.addView(uploadButton);
        reopenButton = button("Show Photos' upload screen again", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                plan.reopenLast();
                uploadNext();
            }
        });
        doneGroup.addView(reopenButton);
        retryButton = button("Retry the failed downloads", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runJobs(new ArrayList<Batch.Job>(failedJobs));
            }
        });
        doneGroup.addView(retryButton);
        doneGroup.addView(button("Start over", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                input.setText("");
                showGroup(editGroup);
            }
        }));
        doneHint = note("");
        doneGroup.addView(doneHint);
    }

    private LinearLayout group(LinearLayout page) {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setVisibility(View.GONE);
        page.addView(g, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return g;
    }

    private void showGroup(LinearLayout shown) {
        editGroup.setVisibility(shown == editGroup ? View.VISIBLE : View.GONE);
        runGroup.setVisibility(shown == runGroup ? View.VISIBLE : View.GONE);
        doneGroup.setVisibility(shown == doneGroup ? View.VISIBLE : View.GONE);
    }

    // ---- input ------------------------------------------------------------------------------------------

    private void pasteFromClipboard() {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return;
        CharSequence pasted = clip.getItemAt(0).coerceToText(this);
        if (pasted == null || pasted.length() == 0) return;
        String current = input.getText().toString();
        input.setText(current.isEmpty() || current.endsWith("\n") ? current + pasted : current + "\n" + pasted);
        input.setSelection(input.getText().length());
    }

    private void updateCounter() {
        LinkList.Result result = LinkList.parse(input.getText().toString());
        String text = Format.plural(result.links.size(), "link", "links");
        int albums = 0;
        for (String link : result.links) if (Albums.sourceFor(link) != null) albums++;
        if (albums > 0) text += " (" + Format.plural(albums, "shared album", "shared albums") + ")";
        if (!result.refused.isEmpty()) text += ", " + Format.count(result.refused.size()) + " not usable";
        if (result.duplicates > 0) text += ", " + Format.count(result.duplicates) + " repeated";
        int waiting = plan.total() - plan.itemsTaken();
        if (waiting > 0) {
            text += "\n" + Format.plural(waiting, "saved file from an earlier download is", "saved files from earlier downloads are")
                    + " still waiting to go to Photos and will be added to the next upload.";
        }
        counter.setText(text);
    }

    private void startFromInput() {
        LinkList.Result result = LinkList.parse(input.getText().toString());
        refusedNotes = result.refused;
        if (result.links.isEmpty()) {
            showMessage("No links to download", result.refused.isEmpty()
                    ? "Paste at least one link that starts with http:// or https://."
                    : "None of the pasted text is a usable link:\n\n" + joinLimited(result.refused, MAX_LISTED));
            return;
        }
        List<String> files = new ArrayList<String>();
        List<Albums.Source> albums = new ArrayList<Albums.Source>();
        for (String link : result.links) {
            Albums.Source album = Albums.sourceFor(link);
            if (album == null) files.add(link);
            else albums.add(album);
        }
        begin(files, albums);
    }

    // ---- downloading ------------------------------------------------------------------------------------

    /** Starts on links to single files and on shared albums, which are read first. */
    private void begin(List<String> files, List<Albums.Source> albums) {
        if (needsLocalNetwork(files) && !askedForLocalNetwork) {
            // Android 17 asks first; the answer arrives in onRequestPermissionsResult.
            askedForLocalNetwork = true;
            pendingFiles = files;
            pendingAlbums = albums;
            LocalNetwork.request(this);
            return;
        }
        List<Batch.Job> jobs = new ArrayList<Batch.Job>(files.size());
        Sink sink = new MediaStoreSink(this);
        for (String link : files) jobs.add(new LinkJob(link, sink));
        albumNotes = new ArrayList<String>();
        if (albums.isEmpty()) runJobs(jobs);
        else readAlbums(albums, jobs, sink);
    }
    /** Downloads the jobs on a few threads and shows how far they are. */
    private void runJobs(List<Batch.Job> jobs) {
        batch = new Batch(jobs);
        speed = 0;
        speedBytes = 0;
        speedTime = SystemClock.elapsedRealtime();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        showGroup(runGroup);
        renderRun(batch.snapshot());
        batch.start(THREADS);
        main.postDelayed(poller, 400);
    }

    // ---- reading shared albums --------------------------------------------------------------------------

    /**
     * Lists every shared album on a worker thread (a few requests each, many for a big album), then
     * downloads the items together with the single files. Cancelling stops the listing, and nothing is
     * downloaded.
     */
    private void readAlbums(final List<Albums.Source> albums, final List<Batch.Job> jobs, final Sink sink) {
        final Cancel cancel = new Cancel();
        readCancel = cancel;
        reading = true;
        readingIndex = 0;
        readingTotal = albums.size();
        readingFound = 0;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        bar.setIndeterminate(true);
        showGroup(runGroup);
        renderReading();
        main.postDelayed(readPoller, 400);
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                final List<Batch.Job> all = new ArrayList<Batch.Job>(jobs);
                final List<String> problems = new ArrayList<String>();
                final List<String> notes = new ArrayList<String>();
                try {
                    for (int i = 0; i < albums.size() && !cancel.isCancelled(); i++) {
                        readingIndex = i;
                        readingFound = 0;
                        Albums.Source source = albums.get(i);
                        try {
                            Albums.Album album = source.expand(new Albums.Found() {
                                @Override
                                public void onFound(int count) {
                                    readingFound = count;
                                }
                            }, cancel);
                            String name = album.title.isEmpty() ? Format.shorten(source.url.toString(), 40) : album.title;
                            if (album.items.isEmpty()) problems.add(name + " \u2013 the album has no photos or videos");
                            for (int n = 0; n < album.items.size(); n++) all.add(new AlbumJob(source, album.items.get(n), name, n + 1, sink));
                            if (album.reduced) {
                                notes.add("iCloud keeps smaller copies in a shared album, so \u201c" + name
                                        + "\u201d was saved at up to about 2,048 pixels (videos at 720p), not as the originals.");
                            }
                            if (album.truncated) {
                                notes.add("\u201c" + name + "\u201d has more than " + Format.count(Albums.MAX_ITEMS) + " items; only the first "
                                        + Format.count(Albums.MAX_ITEMS) + " were read.");
                            }
                        } catch (Cancel.CancelledException e) {
                            break;
                        } catch (IOException | RuntimeException e) {
                            if (cancel.isCancelled()) break;
                            problems.add(Format.shorten(source.url.toString(), 56) + " \u2013 " + Batch.describe(e));
                        }
                    }
                } catch (Throwable t) {
                    // Whatever went wrong, the screen must not stay on "Reading".
                    if (!cancel.isCancelled()) problems.add("Reading the albums failed \u2013 " + Batch.describe(t));
                } finally {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            afterReading(cancel, all, problems, notes);
                        }
                    });
                }
            }
        }, "pixel-albums");
        worker.setDaemon(true);
        worker.start();
    }

    private final Runnable readPoller = new Runnable() {
        @Override
        public void run() {
            if (!reading || !alive()) return;
            renderReading();
            main.postDelayed(this, 400);
        }
    };

    private void renderReading() {
        String text = readingTotal == 1 ? "Reading the album\u2026" : "Reading album " + (readingIndex + 1) + " of " + readingTotal + "\u2026";
        if (readingFound > 0) text += "\n" + Format.plural(readingFound, "photo or video", "photos and videos") + " found";
        runStatus.setText(text);
    }

    /** The albums have been read (or reading was stopped): start downloading, or say why not. */
    private void afterReading(Cancel cancel, List<Batch.Job> jobs, List<String> problems, List<String> notes) {
        reading = false;
        if (readCancel == cancel) readCancel = null;
        if (!alive()) return;
        if (cancel.isCancelled()) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            showGroup(editGroup);
            refusedNotes = new ArrayList<String>();
            showMessage("Stopped", "Reading the albums was stopped. Nothing was downloaded.");
            return;
        }
        List<String> notReady = new ArrayList<String>(refusedNotes);
        notReady.addAll(problems);
        refusedNotes = notReady;
        albumNotes = notes;
        if (jobs.isEmpty()) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            showGroup(editGroup);
            refusedNotes = new ArrayList<String>();
            showMessage("Nothing to download", "Nothing could be read from the pasted links:\n\n" + joinLimited(notReady, MAX_LISTED));
            return;
        }
        runJobs(jobs);
    }

    private boolean needsLocalNetwork(List<String> links) {
        for (String link : links) {
            try {
                if (LocalNetwork.needsPermission(this, new URL(link))) return true;
            } catch (MalformedURLException ignored) {
                // Not reachable anyway; refused earlier.
            }
        }
        return false;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == LocalNetwork.REQUEST_CODE && pendingFiles != null) {
            List<String> files = pendingFiles;
            List<Albums.Source> albums = pendingAlbums;
            pendingFiles = null;
            pendingAlbums = null;
            // Start either way; a link on the home network then fails with a hint about the permission.
            begin(files, albums == null ? new ArrayList<Albums.Source>() : albums);
        }
    }

    private final Runnable poller = new Runnable() {
        @Override
        public void run() {
            if (batch == null || !alive()) return;
            Batch.Snapshot s = batch.snapshot();
            if (s.finished) {
                finishRun(s);
                return;
            }
            renderRun(s);
            main.postDelayed(this, 400);
        }
    };

    private void renderRun(Batch.Snapshot s) {
        long now = SystemClock.elapsedRealtime();
        if (now - speedTime >= 1500) {
            double instant = (s.bytes - speedBytes) * 1000.0 / (now - speedTime);
            speed = speed == 0 ? instant : speed * 0.6 + instant * 0.4;
            speedBytes = s.bytes;
            speedTime = now;
        }
        StringBuilder text = new StringBuilder("Downloaded ").append(Format.count(s.done)).append(" of ").append(Format.count(s.total));
        if (s.failed > 0) text.append(" \u00b7 ").append(Format.count(s.failed)).append(" failed");
        text.append('\n').append(Format.size(s.bytes));
        String rate = Format.speed(speed);
        if (!rate.isEmpty()) text.append(" \u00b7 ").append(rate);
        runStatus.setText(text.toString());
        // Counting files says little about one big file, so a small batch shows a moving bar instead.
        bar.setIndeterminate(s.total < 4);
        if (s.total >= 4) bar.setProgress((int) ((s.done + s.failed) * 1000L / s.total));
    }

    private void finishRun(Batch.Snapshot s) {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        List<UploadPlan.Item> items = new ArrayList<UploadPlan.Item>();
        // Files from an earlier run that Photos has not been given yet stay in line, unless they were
        // deleted from this phone in the meantime.
        List<UploadPlan.Item> carried = remainingOf(plan);
        List<UploadPlan.Item> stillThere = stillOnPhone(carried);
        removedSinceSaving += carried.size() - stillThere.size();
        items.addAll(stillThere);
        for (String uri : s.results) items.add(new UploadPlan.Item(uri, isVideo(uri)));
        plan = new UploadPlan(items, UploadHandoff.BATCH_SIZE);
        failedJobs = new ArrayList<Batch.Job>();
        for (Batch.Failure f : s.failures) failedJobs.add(f.job);

        StringBuilder text = new StringBuilder();
        if (s.cancelled) {
            text.append("Stopped. ").append(Format.plural(s.done, "file", "files")).append(" saved");
            if (s.failed > 0) text.append(", ").append(Format.count(s.failed)).append(" failed");
            if (s.remaining() > 0) text.append(", ").append(Format.count(s.remaining())).append(" not finished");
            text.append('.');
        } else {
            text.append("Downloaded ").append(Format.count(s.done)).append(" of ").append(Format.count(s.total)).append(" (")
                    .append(Format.size(s.bytes)).append(").");
        }
        for (String albumNote : albumNotes) text.append('\n').append(albumNote);
        doneStatus.setText(text.toString());

        List<String> lines = new ArrayList<String>();
        for (Batch.Failure f : s.failures) lines.add(Format.shorten(f.label, 56) + " \u2013 " + hintFor(f));
        lines.addAll(refusedNotes);
        doneProblems.setText(lines.isEmpty() ? "" : "Not downloaded:\n" + joinLimited(lines, MAX_LISTED));
        doneProblems.setVisibility(lines.isEmpty() ? View.GONE : View.VISIBLE);
        refusedNotes = new ArrayList<String>();
        retryButton.setVisibility(failedJobs.isEmpty() ? View.GONE : View.VISIBLE);
        renderUploadButton();
        showGroup(doneGroup);
        batch = null;
    }

    private String hintFor(Batch.Failure f) {
        String message = f.message;
        try {
            if (Build.VERSION.SDK_INT >= 36 && LocalNetwork.isLocalHost(new URL(f.label).getHost()) && !LocalNetwork.hasPermission(this)) {
                message += ". Allow \u201cNearby devices\u201d for Photos in Settings > Apps to reach devices on your home network";
            }
        } catch (MalformedURLException ignored) {
            // Keep the plain message.
        }
        return message;
    }

    /** The entries whose file still exists; a saved file can be deleted from a gallery at any time. */
    private List<UploadPlan.Item> stillOnPhone(List<UploadPlan.Item> items) {
        List<UploadPlan.Item> present = new ArrayList<UploadPlan.Item>(items.size());
        for (UploadPlan.Item item : items) {
            Cursor cursor = null;
            try {
                cursor = getContentResolver().query(Uri.parse(item.uri), new String[] {MediaStore.MediaColumns._ID}, null, null, null);
                if (cursor != null && cursor.moveToFirst()) present.add(item);
            } catch (RuntimeException ignored) {
                // Not readable any more; treated as gone.
            } finally {
                if (cursor != null) cursor.close();
            }
        }
        return present;
    }

    private boolean isVideo(String uri) {
        String type = getContentResolver().getType(Uri.parse(uri));
        return type != null && type.startsWith("video/");
    }

    private static List<UploadPlan.Item> remainingOf(UploadPlan p) {
        List<UploadPlan.Item> rest = new ArrayList<UploadPlan.Item>();
        while (p.hasNext()) {
            rest.addAll(p.peekNext());
            p.markTaken();
        }
        return rest;
    }

    // ---- handing over -------------------------------------------------------------------------------

    private void renderUploadButton() {
        reopenButton.setVisibility(plan.batchesTaken() > 0 && plan.total() > 0 ? View.VISIBLE : View.GONE);
        String removed = removedSinceSaving > 0
                ? "\n" + Format.plural(removedSinceSaving, "saved file was", "saved files were") + " deleted from this phone and left out."
                : "";
        if (!plan.hasNext()) {
            uploadButton.setVisibility(View.GONE);
            doneHint.setText(plan.total() > 0
                    ? plan.status() + "\nWhen Photos has finished uploading, \u201cFree up space\u201d in Photos removes the copies from this phone." + removed
                    : removed.trim());
            return;
        }
        uploadButton.setVisibility(View.VISIBLE);
        if (plan.itemsTaken() == 0) {
            uploadButton.setText(plan.batchCount() == 1
                    ? "Upload " + Format.plural(plan.total(), "file", "files") + " to Photos"
                    : "Upload to Photos (" + plan.batchCount() + " batches of up to " + UploadHandoff.BATCH_SIZE + ")");
        } else {
            uploadButton.setText("Send the next " + Format.count(plan.nextSize()) + " to Photos");
        }
        String status = plan.status();
        doneHint.setText((status.isEmpty() ? "Photos opens its own upload screen; tap Upload there to confirm. " : status + "\n")
                + "The files stay in Pictures/Pixel imports until you remove them." + removed);
    }

    private void uploadNext() {
        if (!plan.hasNext()) return;
        List<UploadPlan.Item> batch = plan.peekNext();
        List<UploadPlan.Item> next = stillOnPhone(batch);
        removedSinceSaving += batch.size() - next.size();
        plan.narrowNext(next);
        if (next.isEmpty()) {
            plan.markTaken();
            renderUploadButton();
            showMessage("Nothing left to upload", "These saved files are no longer on this phone, so there is nothing to give to Photos.");
            return;
        }
        List<Uri> uris = new ArrayList<Uri>(next.size());
        for (UploadPlan.Item item : next) uris.add(Uri.parse(item.uri));
        if (!UploadHandoff.start(this, uris, UploadPlan.kindsOf(next), REQ_UPLOAD)) {
            showMessage("Couldn't open Photos' upload screen", "This version of Photos has no \u201cUpload to Photos\u201d screen.");
            return;
        }
        plan.markTaken();
        renderUploadButton();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_UPLOAD && doneGroup != null) renderUploadButton();
    }

    // ---- helpers ----------------------------------------------------------------------------------------

    private static String joinLimited(List<String> lines, int max) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.size() && i < max; i++) {
            if (i > 0) out.append('\n');
            out.append("\u2022 ").append(lines.get(i));
        }
        if (lines.size() > max) out.append("\n\u2026and ").append(Format.count(lines.size() - max)).append(" more");
        return out.toString();
    }

    private void showMessage(String title, String message) {
        if (!alive()) return;
        new AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("OK", null).show();
    }

    /** One photo or video of a shared album. */
    private static final class AlbumJob implements Batch.Job {
        private final Albums.Source source;
        private final Albums.Item item;
        private final String label;
        private final Sink sink;

        AlbumJob(Albums.Source source, Albums.Item item, String album, int number, Sink sink) {
            this.source = source;
            this.item = item;
            this.sink = sink;
            this.label = (item.name.isEmpty() ? (item.video ? "Video " : "Photo ") + number : item.name) + " (" + Format.shorten(album, 30) + ")";
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String run(Cancel cancel, Downloader.Progress progress) throws Exception {
            return source.fetch(item, sink, progress, cancel).result;
        }
    }

    /** One link to download into the media collection. */
    private static final class LinkJob implements Batch.Job {
        private final String link;
        private final Sink sink;

        LinkJob(String link, Sink sink) {
            this.link = link;
            this.sink = sink;
        }

        @Override
        public String label() {
            return link;
        }

        @Override
        public String run(Cancel cancel, Downloader.Progress progress) throws Exception {
            return Downloader.fetch(new Downloader.Request(new URL(link)), sink, progress, cancel).result;
        }
    }
}
