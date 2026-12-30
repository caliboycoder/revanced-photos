package dev.revancedphotos.pixeltools;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;

/**
 * Hands photos and videos to Google Photos' own upload screen, the one Android's share sheet opens as
 * "Upload to Photos". Photos then uploads them with the account and the backup quality it has set, so
 * nothing here uploads anything itself. The screen is Photos' own activity (declared in its manifest, so
 * its name does not change between versions) and shows its own confirmation.
 */
final class UploadHandoff {
    private UploadHandoff() {}

    static final String UPLOAD_ACTIVITY = "com.google.android.apps.photos.upload.intent.UploadContentActivity";
    /** Items per hand-off. Each one is a Binder parcel and one confirmation screen. */
    static final int BATCH_SIZE = 500;

    /** The intent for one batch; every URI must be readable by this app. `kinds` is "image", "video" or "mixed". */
    static Intent intentFor(Activity from, List<Uri> uris, String kinds) {
        if (uris.isEmpty()) throw new IllegalArgumentException("nothing to upload");
        Intent intent;
        if (uris.size() == 1) {
            intent = new Intent(Intent.ACTION_SEND);
            intent.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        } else {
            intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
            intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, new ArrayList<Uri>(uris));
        }
        intent.setType("image".equals(kinds) ? "image/*" : "video".equals(kinds) ? "video/*" : "*/*");
        intent.setComponent(new ComponentName(from.getPackageName(), UPLOAD_ACTIVITY));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return intent;
    }

    /** Opens Photos' upload screen for a batch. False when this build of Photos has no such screen. */
    static boolean start(Activity from, List<Uri> uris, String kinds, int requestCode) {
        try {
            from.startActivityForResult(intentFor(from, uris, kinds), requestCode);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }
}
