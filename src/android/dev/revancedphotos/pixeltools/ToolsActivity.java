package dev.revancedphotos.pixeltools;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;

/**
 * "Pixel tools": the ways this build adds to get photos and videos into Google Photos. Opened from
 * "Check for updates" in Photos' Settings. Every tool gives its files to Photos' own upload screen, so
 * the account, the backup quality and the storage rules stay Photos' own.
 */
public final class ToolsActivity extends ToolActivity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("Pixel tools");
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
                startActivity(new Intent(ToolsActivity.this, screen));
            }
        }));
    }
}
