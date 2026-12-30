package dev.revancedphotos.pixeltools;

import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * "Upload a folder". The person picks a folder with Android's own folder picker (this phone, a USB drive
 * or a cloud app that offers its files). Every photo and video inside it, sub-folders included, is found
 * and given to Photos' own upload screen in batches. Nothing is copied: Photos reads the files where they
 * are, through the access the person just granted.
 */
public final class FolderActivity extends ToolActivity {
    private static final String TAG = "PixelTools";
    private static final int REQ_TREE = 1;
    private static final int REQ_UPLOAD = 2;

    private TextView summary;
    private TextView hint;
    private Button chooseButton;
    private Button uploadButton;
    private Button reopenButton;

    private Thread scanner;
    private volatile boolean stopScan;
    private volatile boolean scanning;
    private volatile int images;
    private volatile int videos;
    private volatile int empty;
    private volatile int others;
    private volatile long bytes;
    private String folderName = "";
    private UploadPlan plan;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("Upload a folder");
        LinearLayout page = page();
        page.addView(body("Choose a folder. Every photo and video in it, including its sub-folders, is given to "
                + "Photos' own upload screen, so your account and backup quality apply as usual. Nothing is copied."));
        chooseButton = button("Choose folder", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chooseFolder();
            }
        });
        page.addView(chooseButton);
        summary = body("");
        summary.setVisibility(View.GONE);
        page.addView(summary);
        uploadButton = button("Upload to Photos", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                uploadNext();
            }
        });
        uploadButton.setVisibility(View.GONE);
        page.addView(uploadButton);
        reopenButton = button("Show Photos' upload screen again", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                plan.reopenLast();
                uploadNext();
            }
        });
        reopenButton.setVisibility(View.GONE);
        page.addView(reopenButton);
        hint = note("");
        hint.setVisibility(View.GONE);
        page.addView(hint);
    }

    @Override
    protected void onDestroy() {
        stopScan = true;
        super.onDestroy();
    }

    // ---- choosing and scanning ------------------------------------------------------------------

    private void chooseFolder() {
        if (scanning) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_TREE);
        } catch (RuntimeException e) {
            showMessage("Couldn't open the folder picker", "This phone has no app that can pick a folder.");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_TREE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri tree = data.getData();
                try {
                    getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (SecurityException | IllegalArgumentException e) {
                    // The grant still works until this screen is closed, which is all a hand-off needs.
                    Log.i(TAG, "Not persisted: " + e.getMessage());
                }
                startScan(tree);
            }
        } else if (requestCode == REQ_UPLOAD) {
            renderPlan();
        }
    }

    private void startScan(final Uri tree) {
        folderName = describeFolder(tree);
        images = 0;
        videos = 0;
        empty = 0;
        others = 0;
        bytes = 0;
        stopScan = false;
        scanning = true;
        plan = null;
        uploadButton.setVisibility(View.GONE);
        hint.setVisibility(View.GONE);
        chooseButton.setEnabled(false);
        summary.setVisibility(View.VISIBLE);
        showScanProgress();
        main.postDelayed(progressTick, 300);
        scanner = new Thread(new Runnable() {
            @Override
            public void run() {
                final List<UploadPlan.Item> found = new ArrayList<UploadPlan.Item>();
                try {
                    scan(tree, found);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Scanning failed", e);
                }
                post(new Runnable() {
                    @Override
                    public void run() {
                        onScanned(found);
                    }
                });
            }
        }, "pixel-tools-scan");
        scanner.setDaemon(true);
        scanner.start();
    }

    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            if (!scanning || !alive()) return;
            showScanProgress();
            main.postDelayed(this, 300);
        }
    };

    private void showScanProgress() {
        summary.setText("Looking in " + folderName + "\u2026\n" + Format.plural(images, "photo", "photos") + ", "
                + Format.plural(videos, "video", "videos") + " so far");
    }

    private void scan(Uri tree, List<UploadPlan.Item> out) {
        ContentResolver resolver = getContentResolver();
        ArrayDeque<String> directories = new ArrayDeque<String>();
        directories.push(DocumentsContract.getTreeDocumentId(tree));
        String[] columns = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE};
        while (!directories.isEmpty() && !stopScan) {
            String directory = directories.pop();
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, directory);
            Cursor cursor;
            try {
                cursor = resolver.query(children, columns, null, null, null);
            } catch (RuntimeException e) {
                Log.w(TAG, "Cannot list " + directory, e);
                continue;
            }
            if (cursor == null) continue;
            try {
                while (!stopScan && cursor.moveToNext()) {
                    String id = cursor.getString(0);
                    String name = cursor.getString(1);
                    String mime = cursor.getString(2);
                    long size = cursor.isNull(3) ? -1 : cursor.getLong(3);
                    if (id == null || name == null) continue;
                    if (Document.MIME_TYPE_DIR.equals(mime)) {
                        if (!Media.isJunkName(name)) directories.push(id);
                    } else if (Media.isJunkName(name)) {
                        others++;
                    } else if (Media.isMedia(mime, name)) {
                        if (size == 0) {
                            empty++;
                            continue;
                        }
                        boolean video = Media.isVideo(mime, name);
                        out.add(new UploadPlan.Item(DocumentsContract.buildDocumentUriUsingTree(tree, id).toString(), video));
                        if (video) videos++;
                        else images++;
                        if (size > 0) bytes += size;
                    } else {
                        others++;
                    }
                }
            } finally {
                cursor.close();
            }
        }
    }

    private void onScanned(List<UploadPlan.Item> found) {
        scanning = false;
        chooseButton.setEnabled(true);
        chooseButton.setText("Choose another folder");
        if (stopScan) return;
        if (found.isEmpty()) {
            plan = null;
            summary.setText("No photos or videos found in " + folderName + "." + skippedText());
            return;
        }
        plan = new UploadPlan(found, UploadHandoff.BATCH_SIZE);
        renderPlan();
    }

    private String skippedText() {
        String s = "";
        if (others > 0) s += "\nSkipped " + Format.plural(others, "other file", "other files") + ".";
        if (empty > 0) s += "\nSkipped " + Format.plural(empty, "empty file", "empty files") + ".";
        return s;
    }

    // ---- handing over -------------------------------------------------------------------------

    private void renderPlan() {
        if (plan == null) return;
        StringBuilder text = new StringBuilder();
        text.append(folderName).append(": ").append(Format.plural(images, "photo", "photos")).append(" and ")
                .append(Format.plural(videos, "video", "videos")).append(" (").append(Format.size(bytes)).append(").")
                .append(skippedText());
        summary.setText(text.toString());
        reopenButton.setVisibility(plan.batchesTaken() > 0 ? View.VISIBLE : View.GONE);
        uploadButton.setVisibility(View.VISIBLE);
        if (plan.hasNext()) {
            uploadButton.setEnabled(true);
            if (plan.itemsTaken() == 0) {
                uploadButton.setText(plan.batchCount() == 1
                        ? "Upload " + Format.plural(plan.total(), "file", "files") + " to Photos"
                        : "Upload to Photos (" + plan.batchCount() + " batches of up to " + UploadHandoff.BATCH_SIZE + ")");
            } else {
                uploadButton.setText("Send the next " + Format.count(plan.nextSize()) + " to Photos");
            }
            hint.setText(plan.itemsTaken() == 0
                    ? "Photos opens its own upload screen for each batch. Tap Upload there to confirm."
                    : plan.status());
        } else {
            uploadButton.setVisibility(View.GONE);
            hint.setText(plan.status());
        }
        hint.setVisibility(View.VISIBLE);
    }

    private void uploadNext() {
        if (plan == null || !plan.hasNext()) return;
        List<UploadPlan.Item> batch = plan.peekNext();
        List<Uri> uris = new ArrayList<Uri>(batch.size());
        for (UploadPlan.Item item : batch) uris.add(Uri.parse(item.uri));
        if (!UploadHandoff.start(this, uris, UploadPlan.kindsOf(batch), REQ_UPLOAD)) {
            showMessage("Couldn't open Photos' upload screen", "This version of Photos has no \u201cUpload to Photos\u201d screen.");
            return;
        }
        plan.markTaken();
        renderPlan();
    }

    // ---- small helpers ------------------------------------------------------------------------------

    /** "DCIM/Camera" for the folder of a tree URI; its raw id when it has no readable path. */
    private static String describeFolder(Uri tree) {
        try {
            String id = DocumentsContract.getTreeDocumentId(tree);
            int colon = id.indexOf(':');
            String path = colon >= 0 ? id.substring(colon + 1) : id;
            return path.isEmpty() ? "the selected storage" : path;
        } catch (RuntimeException e) {
            return "the selected folder";
        }
    }

    private void showMessage(String title, String message) {
        if (!alive()) return;
        new AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("OK", null).show();
    }
}
