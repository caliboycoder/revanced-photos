package dev.revancedphotos.updater;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.util.Log;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import dev.revancedphotos.pixeltools.ToolsActivity;

import java.io.File;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.Date;

import javax.net.ssl.SSLException;

/**
 * "Check for updates". Opened from the Settings screen of the patched Photos. It reads the latest
 * release of the GitHub repository that built this APK, offers the update when that release is newer,
 * downloads and checks the APK, and hands it to Android's installer. Nothing is installed without
 * the user's confirmation in the system dialog, and nothing runs in the background: the app contacts
 * GitHub only while this screen is open.
 */
public final class UpdateActivity extends Activity {
    private static final String TAG = "PhotosUpdater";
    private static final int MAX_META_BYTES = 256 * 1024;
    private static final long STORAGE_MARGIN = 64L * 1024 * 1024;
    private static final String CACHE_DIR = "photos-updater";

    // True while an instance is open, so a second tap on the Settings row does not stack another one.
    private static boolean open;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Http.Policy policy = new Http.Policy() {
        @Override
        public boolean allows(URL url) {
            return UpdateLogic.isAllowedUrl(url);
        }
    };

    private boolean ownsOpen;
    private boolean destroyed;
    private boolean awaitingPermission;
    private boolean receiverRegistered;
    private Http.Cancel cancel = new Http.Cancel();
    private BuildInfo installed;
    private ReleaseMeta release;
    private volatile int sessionId = -1;

    private AlertDialog dialog;
    private ProgressBar bar;
    private TextView detail;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (open) {
            finish();
            return;
        }
        open = true;
        ownsOpen = true;
        try {
            installed = BuildInfo.load(this);
        } catch (Exception e) {
            Log.w(TAG, "No update information in this build", e);
            showMessage("Updates are not available", "This build of Photos was made without update support.", null, null);
            return;
        }
        registerResultReceiver();
        deleteStaleDownloads();
        checkForUpdate();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (awaitingPermission && installed != null) {
            awaitingPermission = false;
            if (canInstallPackages()) startDownload();
            else showNeedPermission();
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        cancel.cancel();
        if (receiverRegistered) {
            try {
                unregisterReceiver(resultReceiver);
            } catch (RuntimeException ignored) {
                // Not registered any more.
            }
        }
        if (dialog != null) {
            dialog.setOnDismissListener(null);
            dialog.dismiss();
        }
        if (ownsOpen) open = false;
        super.onDestroy();
    }

    // ---- check ---------------------------------------------------------------------------------

    private void checkForUpdate() {
        showProgress("Checking for updates", "Contacting GitHub\u2026", false, true);
        final Http.Cancel token = newCancel();
        runInBackground(new Task() {
            @Override
            public void run() throws Exception {
                URL url = UpdateLogic.metaUrl(installed.repository, installed.tag);
                String json = Http.readText(url, policy, MAX_META_BYTES, token);
                final ReleaseMeta meta = ReleaseMeta.parse(json);
                post(new Runnable() {
                    @Override
                    public void run() {
                        onChecked(meta);
                    }
                });
            }
        }, "Couldn't check for updates", new Runnable() {
            @Override
            public void run() {
                checkForUpdate();
            }
        });
    }

    private void onChecked(ReleaseMeta meta) {
        release = meta;
        String have = describe(installed.versionName, installed.commitTime);
        if (!meta.hasBuildInfo()) {
            showMessage("Nothing to update to", "The latest release (" + meta.version + ") was published before in-app "
                    + "updates existed, so it cannot be compared with this build.\n\nInstalled: " + have, null, null, true);
            return;
        }
        if (!UpdateLogic.isNewer(meta.versionCode, meta.commitTime, installed.versionCode, installed.commitTime)) {
            showMessage("You're up to date", "This is the latest build.\n\nInstalled: " + have, null, null, true);
            return;
        }
        showMessage("Update available",
                "New: " + describe(meta.version, meta.commitTime) + "\nSize: " + UpdateLogic.formatSize(meta.apkSize)
                        + "\n\nInstalled: " + have
                        + "\n\nThe update comes from github.com/" + installed.repository
                        + ". Android asks you to confirm before it installs.",
                "Update", new Runnable() {
                    @Override
                    public void run() {
                        beginUpdate();
                    }
                }, true);
    }

    // ---- download and install -------------------------------------------------------------------

    private void beginUpdate() {
        if (!canInstallPackages()) {
            showNeedPermission();
            return;
        }
        startDownload();
    }

    private boolean canInstallPackages() {
        return Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls();
    }

    private void showNeedPermission() {
        showMessage("Allow installing updates",
                "Android only lets an app install updates after you allow it. Turn on \u201cAllow from this source\u201d "
                        + "on the next screen, then come back here.",
                "Open settings", new Runnable() {
                    @Override
                    public void run() {
                        awaitingPermission = true;
                        Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()));
                        try {
                            startActivity(intent);
                        } catch (RuntimeException e) {
                            awaitingPermission = false;
                            showMessage("Couldn't open settings", "Open Settings \u203a Apps \u203a Photos \u203a Install unknown apps "
                                    + "and allow it, then try again.", null, null);
                        }
                    }
                });
    }

    private void startDownload() {
        final ReleaseMeta meta = release;
        if (getCacheDir().getUsableSpace() < meta.apkSize + STORAGE_MARGIN) {
            showMessage("Not enough storage", "The update needs about " + UpdateLogic.formatSize(meta.apkSize + STORAGE_MARGIN)
                    + " of free space. Free some up and try again.", "Try again", new Runnable() {
                @Override
                public void run() {
                    startDownload();
                }
            });
            return;
        }
        final File apk = new File(new File(getCacheDir(), CACHE_DIR), "update.apk");
        showProgress("Downloading update", UpdateLogic.formatSize(meta.apkSize), true, true);
        final Http.Cancel token = newCancel();
        runInBackground(new Task() {
            @Override
            public void run() throws Exception {
                URL url = UpdateLogic.assetUrl(installed.repository, meta.tag, meta.apkName);
                Http.download(url, policy, apk, meta.apkSize, meta.sha256, new Http.Progress() {
                    @Override
                    public void onProgress(final long done, final long total) {
                        post(new Runnable() {
                            @Override
                            public void run() {
                                showDownloadProgress(done, total);
                            }
                        });
                    }
                }, token);
                post(new Runnable() {
                    @Override
                    public void run() {
                        showProgress("Checking the download", "Verifying the package\u2026", false, false);
                    }
                });
                final int session;
                try {
                    ApkInstaller.verify(UpdateActivity.this, apk);
                    token.check();
                    session = ApkInstaller.stage(UpdateActivity.this, apk);
                } finally {
                    // The installer session holds its own copy.
                    //noinspection ResultOfMethodCallIgnored
                    apk.delete();
                }
                sessionId = session;
                try {
                    token.check();
                    ApkInstaller.commit(UpdateActivity.this, session);
                } catch (Exception e) {
                    sessionId = -1;
                    ApkInstaller.abandon(UpdateActivity.this, session);
                    throw e;
                }
                post(new Runnable() {
                    @Override
                    public void run() {
                        showProgress("Waiting for Android", "Confirm the update when Android asks. Photos closes while "
                                + "it updates and may need to be opened again.", false, true);
                    }
                });
            }
        }, "Couldn't install the update", new Runnable() {
            @Override
            public void run() {
                startDownload();
            }
        });
    }

    private void showDownloadProgress(long done, long total) {
        if (bar == null || detail == null || total <= 0) return;
        bar.setProgress((int) (done * 1000 / total));
        detail.setText(UpdateLogic.formatSize(done) + " of " + UpdateLogic.formatSize(total));
    }

    // ---- the installer's answers -----------------------------------------------------------------

    private final BroadcastReceiver resultReceiver = new BroadcastReceiver() {
        @Override
        @SuppressWarnings("deprecation")
        public void onReceive(Context context, Intent intent) {
            if (destroyed) return;
            int id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
            if (id == -1 || id != sessionId) return;
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Log.i(TAG, "Installer status " + status + (message == null ? "" : ": " + message));
            switch (status) {
                case PackageInstaller.STATUS_PENDING_USER_ACTION:
                    Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                    // The system names its installer by package (some builds also by component). Only that
                    // screen is started, never one of this app's.
                    String target = confirm == null ? null
                            : confirm.getComponent() != null ? confirm.getComponent().getPackageName() : confirm.getPackage();
                    if (target == null || target.equals(getPackageName())) {
                        Log.w(TAG, "Unusable install screen: " + confirm);
                        showMessage("Couldn't install the update", "Android did not provide an install screen.", null, null);
                        return;
                    }
                    try {
                        startActivity(confirm);
                    } catch (RuntimeException e) {
                        Log.w(TAG, "Cannot open the install screen", e);
                        showMessage("Couldn't install the update", "The install screen could not be opened.", null, null);
                    }
                    return;
                case PackageInstaller.STATUS_SUCCESS:
                    finishScreen();
                    return;
                case PackageInstaller.STATUS_FAILURE_ABORTED:
                    sessionId = -1;
                    showMessage("Update cancelled", "The update was not installed.", "Try again", new Runnable() {
                        @Override
                        public void run() {
                            beginUpdate();
                        }
                    });
                    return;
                default:
                    sessionId = -1;
                    showMessage("Update failed", describeInstallFailure(status, message), "Try again", new Runnable() {
                        @Override
                        public void run() {
                            beginUpdate();
                        }
                    });
            }
        }
    };

    private void registerResultReceiver() {
        IntentFilter filter = new IntentFilter(ApkInstaller.ACTION_RESULT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(resultReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(resultReceiver, filter);
        }
        receiverRegistered = true;
    }

    private static String describeInstallFailure(int status, String message) {
        String reason;
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                reason = "Something on this phone blocked the install, for example a security setting that only allows "
                        + "apps from stores.";
                break;
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                reason = "It conflicts with an app that is already installed.";
                break;
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                reason = "It is not compatible with this phone.";
                break;
            case PackageInstaller.STATUS_FAILURE_INVALID:
                reason = "The package is not valid.";
                break;
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                reason = "There is not enough storage.";
                break;
            default:
                reason = "Android could not install it.";
        }
        return message == null || message.isEmpty() ? reason : reason + "\n\n" + message;
    }

    // ---- dialogs ----------------------------------------------------------------------------------

    private AlertDialog.Builder builder() {
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return new AlertDialog.Builder(this, night
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert);
    }

    private void dismissDialog() {
        if (dialog != null) {
            dialog.setOnDismissListener(null);
            dialog.dismiss();
            dialog = null;
        }
        bar = null;
        detail = null;
    }

    /**
     * A dialog with a message. With `positive`, a second button "Close" ends the screen; the first
     * runs `onPositive`. Without it the only button is "OK" or "Close". Dismissing the dialog ends the
     * screen unless the positive button continued the flow.
     */
    private void showMessage(String title, String message, String positive, final Runnable onPositive) {
        showMessage(title, message, positive, onPositive, false);
    }

    /**
     * As above. With `withTools` a third button, "Pixel tools", opens the tools screen (the way into them
     * from Settings) and ends this one.
     */
    private void showMessage(String title, String message, String positive, final Runnable onPositive, boolean withTools) {
        if (destroyed || isFinishing()) return;
        dismissDialog();
        final boolean[] continued = {false};
        AlertDialog.Builder b = builder().setTitle(title).setMessage(message);
        if (positive != null) {
            b.setPositiveButton(positive, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    continued[0] = true;
                    onPositive.run();
                }
            });
            b.setNegativeButton("Close", null);
        } else {
            b.setPositiveButton("OK", null);
        }
        if (withTools) {
            b.setNeutralButton("Pixel tools", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    try {
                        startActivity(new Intent(UpdateActivity.this, ToolsActivity.class));
                    } catch (RuntimeException e) {
                        Log.w(TAG, "Cannot open Pixel tools", e);
                    }
                }
            });
        }
        b.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                if (!continued[0] && !destroyed) finishScreen();
            }
        });
        dialog = b.create();
        dialog.show();
    }

    /**
     * A dialog with a progress bar. With `cancellable` it has a Cancel button that stops the work and
     * ends the screen; without it the dialog stays until the next step replaces it.
     */
    private void showProgress(String title, String message, boolean determinate, boolean cancellable) {
        if (destroyed || isFinishing()) return;
        dismissDialog();
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (24 * density);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        // Without a button row the content needs its own space at the bottom of the dialog.
        box.setPadding(pad, (int) (8 * density), pad, (int) ((cancellable ? 4 : 24) * density));
        TextView text = new TextView(this);
        text.setText(message);
        text.setTextSize(15);
        ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setIndeterminate(!determinate);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) (6 * density));
        barParams.topMargin = (int) (16 * density);
        box.addView(text, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(progress, barParams);

        AlertDialog.Builder b = builder().setTitle(title).setView(box);
        // The back button ends the update like Cancel does, so no state can trap the user.
        b.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override
            public void onCancel(DialogInterface d) {
                abortUpdate();
            }
        });
        if (cancellable) {
            b.setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    abortUpdate();
                }
            });
        }
        dialog = b.create();
        dialog.show();
        bar = progress;
        detail = text;
    }

    /** Stops whatever is running, drops a session that was staged but not confirmed, and closes the screen. */
    private void abortUpdate() {
        cancel.cancel();
        int session = sessionId;
        if (session != -1) ApkInstaller.abandon(this, session);
        finishScreen();
    }

    private void finishScreen() {
        if (!isFinishing()) finish();
    }

    // ---- background work --------------------------------------------------------------------------

    private interface Task {
        void run() throws Exception;
    }

    /** Runs `task` on a worker thread. A failure becomes an error dialog whose "Try again" runs `retry`. */
    private void runInBackground(final Task task, final String failureTitle, final Runnable retry) {
        final Http.Cancel token = cancel;
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    task.run();
                } catch (Http.CancelledException e) {
                    Log.i(TAG, "Cancelled");
                } catch (final ApkInstaller.VerifyException e) {
                    post(new Runnable() {
                        @Override
                        public void run() {
                            showMessage(failureTitle, e.getMessage(), null, null);
                        }
                    });
                } catch (final Throwable t) {
                    if (token.isCancelled()) return;
                    Log.w(TAG, failureTitle, t);
                    final Exception e = t instanceof Exception ? (Exception) t : new RuntimeException(t);
                    post(new Runnable() {
                        @Override
                        public void run() {
                            showMessage(failureTitle, friendly(e), "Try again", retry, true);
                        }
                    });
                }
            }
        }, "photos-updater");
        worker.setDaemon(true);
        worker.start();
    }

    private Http.Cancel newCancel() {
        cancel = new Http.Cancel();
        return cancel;
    }

    private void post(final Runnable r) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!destroyed) r.run();
            }
        });
    }

    private static String friendly(Exception e) {
        if (e instanceof UnknownHostException || e instanceof ConnectException || e instanceof SocketTimeoutException) {
            return "Couldn't reach GitHub. Check your internet connection and try again.";
        }
        if (e instanceof SSLException) {
            return "The secure connection to GitHub failed. Check the date and time on this phone and try again.";
        }
        if (e instanceof Http.IntegrityException) {
            return e.getMessage() + ". Try again; if it keeps happening, the release may be in the middle of an update.";
        }
        String message = e.getMessage();
        if (message != null && message.startsWith("HTTP 404")) {
            return "No release was found on GitHub (HTTP 404).";
        }
        return message == null ? e.getClass().getSimpleName() : message;
    }

    private void deleteStaleDownloads() {
        File[] files = new File(getCacheDir(), CACHE_DIR).listFiles();
        if (files == null) return;
        for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private String describe(String version, long commitTime) {
        String when = commitTime > 0 ? DateFormat.getMediumDateFormat(this).format(new Date(commitTime * 1000)) : "date unknown";
        return version + ", build of " + when;
    }
}
