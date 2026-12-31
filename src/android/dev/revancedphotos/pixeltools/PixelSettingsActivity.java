package dev.revancedphotos.pixeltools;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;

/**
 * "Pixel settings": the ways this build adds to get photos and videos into Google Photos. Opened from the
 * "Pixel settings" row of Photos' Settings, right below "Check for updates". Every tool gives its files to
 * Photos' own upload screen, so the account, the backup quality and the storage rules stay Photos' own.
 */
public final class PixelSettingsActivity extends ToolActivity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("Pixel settings");
        LinearLayout page = page();
        page.addView(note("Ways to get photos and videos into Google Photos. Photos does the upload itself, "
                + "with your account and your backup quality."));
        addTool(page, "Upload from links", "Paste links to photos and videos", LinksActivity.class);
        addTool(page, "Upload a folder", "A folder on this phone, a USB drive or a cloud app, with its sub-folders", FolderActivity.class);
    }

    private void addTool(LinearLayout page, String title, String subtitle, final Class<?> screen) {
        page.addView(divider());
        page.addView(row(title, subtitle, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(PixelSettingsActivity.this, screen));
            }
        }));
    }
}
