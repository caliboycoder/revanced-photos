package dev.revancedphotos.pixeltools;

import android.app.ActionBar;
import android.app.Activity;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * The look and the small helpers every Pixel settings screen shares: a theme that follows the phone's light
 * or dark mode, an action bar with a back arrow, and plain text, button and row builders. The screens are
 * built in code because this app's resources cannot be extended.
 */
abstract class ToolActivity extends Activity {
    final Handler main = new Handler(Looper.getMainLooper());
    private float density = 1f;

    @Override
    protected void onCreate(Bundle state) {
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        setTheme(night ? android.R.style.Theme_DeviceDefault : android.R.style.Theme_DeviceDefault_Light);
        super.onCreate(state);
        density = getResources().getDisplayMetrics().density;
        ActionBar bar = getActionBar();
        if (bar != null) bar.setDisplayHomeAsUpEnabled(true);
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    boolean alive() {
        return !isFinishing() && !isDestroyed();
    }

    /** Runs `r` on the main thread unless the screen is gone. */
    void post(final Runnable r) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (alive()) r.run();
            }
        });
    }

    int dp(int value) {
        return Math.round(value * density);
    }

    /** A scrolling column that fills the screen and stays clear of the system bars. */
    LinearLayout page() {
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(20), dp(8), dp(20), dp(24));
        scroll.addView(column, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            @SuppressWarnings("deprecation")
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                // The framework's own insets (deprecated since Android 11, still delivered) are the ones that
                // include the action bar when it overlays the content and the keyboard when it is open. The
                // newer per-type insets leave both out, which drew the first row under the action bar.
                v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
                return insets;
            }
        });
        setContentView(scroll);
        return column;
    }

    TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setPadding(0, 0, 0, dp(12));
        return t;
    }

    TextView body(String s) {
        return text(s, 15, false);
    }

    TextView heading(String s) {
        TextView t = text(s, 18, true);
        t.setPadding(0, dp(8), 0, dp(8));
        return t;
    }

    /** Smaller text in the theme's secondary colour. */
    TextView note(String s) {
        TextView t = text(s, 13, false);
        applySecondaryColor(t);
        return t;
    }

    void applySecondaryColor(TextView t) {
        TypedArray a = obtainStyledAttributes(new int[] {android.R.attr.textColorSecondary});
        try {
            ColorStateList color = a.getColorStateList(0);
            if (color != null) t.setTextColor(color);
        } finally {
            a.recycle();
        }
    }

    Button button(String label, View.OnClickListener onClick) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(onClick);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.bottomMargin = dp(8);
        b.setLayoutParams(p);
        return b;
    }

    /** A tappable row with a title and a line of explanation. */
    View row(String title, String subtitle, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(4), dp(14), dp(4), dp(14));
        TypedValue background = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, background, true)) {
            row.setBackgroundResource(background.resourceId);
        }
        TextView t = text(title, 17, false);
        t.setPadding(0, 0, 0, dp(2));
        row.addView(t);
        TextView s = note(subtitle);
        s.setPadding(0, 0, 0, 0);
        row.addView(s);
        row.setClickable(true);
        row.setOnClickListener(onClick);
        return row;
    }

    View divider() {
        View v = new View(this);
        v.setBackgroundColor(0x22808080);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        return v;
    }
}
