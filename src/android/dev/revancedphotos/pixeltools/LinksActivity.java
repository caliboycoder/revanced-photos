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

import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * "Upload from links". The person pastes links to photos and videos. Each one is downloaded to the phone's
 * Pictures/Pixel imports (Movies/Pixel imports for video) and then given to Photos' own upload screen. A
 * link to a web page is refused with a reason, a failed download is retried and can be retried again, and
 * the downloads can be cancelled at any time.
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
    private List<String> failedLinks = new ArrayList<String>();
    private List<String> refusedNotes = new ArrayList<String>();
    private List<String> pendingLinks;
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
        super.onDestroy();
    }

    // ---- the three states of the screen -----------------------------------------------------------

    private void buildEditGroup(LinearLayout page) {
        editGroup = group(page);
        editGroup.addView(body("Paste links to photos and videos, one per line. Each file is saved to Pictures/Pixel imports "
                + "(Movies/Pixel imports for videos) and then given to Photos' own upload screen. Keep this screen open while "
                + "files download."));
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
        retryButton = button("Retry the failed links", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                begin(new ArrayList<String>(failedLinks));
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
        begin(result.links);
    }

    // ---- downloading ------------------------------------------------------------------------------------

    private void begin(List<String> links) {
        if (needsLocalNetwork(links) && !askedForLocalNetwork) {
            // Android 17 asks first; the answer arrives in onRequestPermissionsResult.
            askedForLocalNetwork = true;
            pendingLinks = links;
            LocalNetwork.request(this);
            return;
        }
        List<Batch.Job> jobs = new ArrayList<Batch.Job>(links.size());
        Sink sink = new MediaStoreSink(this);
        for (String link : links) jobs.add(new LinkJob(link, sink));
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
        if (requestCode == LocalNetwork.REQUEST_CODE && pendingLinks != null) {
            List<String> links = pendingLinks;
            pendingLinks = null;
            // Start either way; a link on the home network then fails with a hint about the permission.
            begin(links);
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
        failedLinks = new ArrayList<String>();
        for (Batch.Failure f : s.failures) failedLinks.add(f.label);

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
        doneStatus.setText(text.toString());

        List<String> lines = new ArrayList<String>();
        for (Batch.Failure f : s.failures) lines.add(Format.shorten(f.label, 56) + " \u2013 " + hintFor(f));
        lines.addAll(refusedNotes);
        doneProblems.setText(lines.isEmpty() ? "" : "Not downloaded:\n" + joinLimited(lines, MAX_LISTED));
        doneProblems.setVisibility(lines.isEmpty() ? View.GONE : View.VISIBLE);
        refusedNotes = new ArrayList<String>();
        retryButton.setVisibility(failedLinks.isEmpty() ? View.GONE : View.VISIBLE);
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
