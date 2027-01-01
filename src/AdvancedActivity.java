package com.kiraieee.gifsave;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Advanced share target: a small bottom sheet with conversion options.
 * Last used options are remembered.
 */
public class AdvancedActivity extends Activity {

    private static final String PREFS = "gifshare";
    private static final String KEY = "opts";
    private static final int RC_PERMS = 102;

    private int bg, fg, dim, track, accent, onAccent;
    private final List<View> gifOnly = new ArrayList<>();
    private TextView saveBtn;
    private Seg segFormat, segRes, segFps, segLen, segSize, segDither;
    private TextView summary;
    private LinearLayout sheet;
    private View scrim;
    private String link;
    private Runnable pending;
    private boolean closing;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (night) {
            bg = 0xFF1C1C1E; fg = 0xFFFFFFFF; dim = 0xFF9A9AA0; track = 0xFF2C2C2E;
            accent = 0xFFFFFFFF; onAccent = 0xFF000000;
        } else {
            bg = 0xFFFFFFFF; fg = 0xFF000000; dim = 0xFF6E6E73; track = 0xFFF0F0F2;
            accent = 0xFF000000; onAccent = 0xFFFFFFFF;
        }
        String text = getIntent() != null ? getIntent().getStringExtra(Intent.EXTRA_TEXT) : null;
        link = LinkResolver.extractLink(text);
        if (link == null) {
            Toast.makeText(getApplicationContext(), "No link found in shared text", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        build();
    }

    private void build() {
        FrameLayout root = new FrameLayout(this);

        scrim = new View(this);
        scrim.setBackgroundColor(0x66000000);
        scrim.setOnClickListener(v -> dismiss());
        root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(bg);
        float r = dp(28);
        sbg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        sheet.setBackground(sbg);
        sheet.setClickable(true); // don't pass taps to the scrim
        final int side = dp(20);
        sheet.setPadding(side, dp(10), side, dp(20));

        int max = dp(560);
        int w = Math.min(getResources().getDisplayMetrics().widthPixels, max);
        root.addView(sheet, new FrameLayout.LayoutParams(w, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        // keep content clear of the nav bar
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            int nav = ins.getSystemWindowInsetBottom();
            sheet.setPadding(side, dp(10), side, dp(20) + nav);
            return ins;
        });

        // drag handle
        View handle = new View(this);
        GradientDrawable hd = round(dp(2), dim);
        hd.setAlpha(110);
        handle.setBackground(hd);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(dp(36), dp(4));
        hp.gravity = Gravity.CENTER_HORIZONTAL;
        hp.bottomMargin = dp(14);
        sheet.addView(handle, hp);

        TextView title = text("Save", 22, fg, true);
        sheet.addView(title);

        TextView pill = text(link.replaceFirst("^https?://(www\\.)?", ""), 13, dim, false);
        pill.setSingleLine(true);
        pill.setEllipsize(TextUtils.TruncateAt.END);
        pill.setPadding(dp(12), dp(7), dp(12), dp(7));
        pill.setBackground(round(dp(10), track));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-2, -2);
        pl.topMargin = dp(8);
        sheet.addView(pill, pl);

        Options o = Options.decode(getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY, null));
        o.video = false; // format is never remembered: always open on GIF
        segFormat = row("Format", new String[]{"GIF", "Video"}, new int[]{0, 1}, o.video ? 1 : 0, false);
        segRes = row("Resolution", new String[]{"320", "480", "640", "Max"},
                new int[]{320, 480, 640, 0}, o.width, true);
        segFps = row("Frame rate", new String[]{"10", "15", "20", "24"},
                new int[]{10, 15, 20, 24}, o.fps, true);
        segLen = row("Length", new String[]{"10s", "20s", "30s", "Full"},
                new int[]{10, 20, 30, 0}, o.maxDurationSec, true);
        segSize = row("Max size", new String[]{"1 MB", "2 MB", "5 MB", "10 MB"},
                new int[]{1, 2, 5, 10}, (int) Math.max(1, o.maxBytes / (1024 * 1024)), true);
        segDither = row("Dither", new String[]{"Off", "On"}, new int[]{0, 1}, o.dither ? 1 : 0, true);

        summary = text("", 13, dim, false);
        summary.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = dp(20);
        sheet.addView(summary, sl);
        updateSummary();

        TextView save = text("Save GIF", 16, onAccent, true);
        saveBtn = save;
        save.setGravity(Gravity.CENTER);
        save.setBackground(new RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33808080), round(dp(16), accent), null));
        save.setOnClickListener(v -> onSave());
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, dp(54));
        bp.topMargin = dp(10);
        sheet.addView(save, bp);
        updateSummary();

        setContentView(root);

        // slide up
        scrim.setAlpha(0f);
        sheet.setVisibility(View.INVISIBLE);
        sheet.post(() -> {
            sheet.setTranslationY(sheet.getHeight());
            sheet.setVisibility(View.VISIBLE);
            sheet.animate().translationY(0).setDuration(240)
                    .setInterpolator(new DecelerateInterpolator(2f)).start();
            scrim.animate().alpha(1f).setDuration(240).start();
        });
    }

    private void dismiss() {
        if (closing) return;
        closing = true;
        scrim.animate().alpha(0f).setDuration(160).start();
        sheet.animate().translationY(sheet.getHeight()).setDuration(170)
                .withEndAction(this::finish).start();
    }

    @Override
    public void onBackPressed() {
        dismiss();
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }

    private void updateSummary() {
        boolean video = segFormat.value() == 1;
        for (View v : gifOnly) v.setVisibility(video ? View.GONE : View.VISIBLE);
        if (saveBtn != null) saveBtn.setText(video ? "Save video" : "Save GIF");
        if (video) {
            summary.setText("Original file, no conversion");
            return;
        }
        String res = segRes.value() == 0 ? "Original size" : segRes.value() + " px";
        String len = segLen.value() == 0 ? "full length" : "up to " + segLen.value() + " s";
        summary.setText(res + "  ·  " + segFps.value() + " fps  ·  " + len
                + "  ·  ≤ " + segSize.value() + " MB");
    }

    // ------------------------------------------------------------------
    // segmented control
    // ------------------------------------------------------------------

    private final class Seg {
        final int[] values;
        final List<TextView> cells = new ArrayList<>();
        int sel;

        Seg(int[] values, int sel) {
            this.values = values;
            this.sel = sel;
        }

        int value() {
            return values[sel];
        }

        void paint() {
            for (int i = 0; i < cells.size(); i++) {
                TextView c = cells.get(i);
                boolean on = i == sel;
                c.setTextColor(on ? onAccent : fg);
                c.setBackground(on ? round(dp(9), accent) : null);
            }
        }
    }

    private Seg row(String label, String[] labels, int[] values, int current, boolean isGifOnly) {
        int sel = values.length > 1 ? values.length / 2 : 0;
        for (int i = 0; i < values.length; i++) if (values[i] == current) sel = i;
        final Seg seg = new Seg(values, sel);

        TextView lt = text(label, 13, dim, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(18);
        lp.bottomMargin = dp(7);
        sheet.addView(lt, lp);
        if (isGifOnly) gifOnly.add(lt);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setBackground(round(dp(12), track));
        box.setPadding(dp(3), dp(3), dp(3), dp(3));
        sheet.addView(box, new LinearLayout.LayoutParams(-1, dp(42)));
        if (isGifOnly) gifOnly.add(box);

        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView c = text(labels[i], 14, fg, true);
            c.setGravity(Gravity.CENTER);
            c.setOnClickListener(v -> {
                seg.sel = idx;
                seg.paint();
                updateSummary();
            });
            box.addView(c, new LinearLayout.LayoutParams(0, -1, 1f));
            seg.cells.add(c);
        }
        seg.paint();
        return seg;
    }

    // ------------------------------------------------------------------
    // save
    // ------------------------------------------------------------------

    private void onSave() {
        Options o = new Options();
        o.width = segRes.value();
        o.fps = segFps.value();
        o.maxDurationSec = segLen.value();
        o.maxBytes = segSize.value() * 1024L * 1024L;
        o.dither = segDither.value() != 0;
        o.video = segFormat.value() == 1;
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        p.edit().putString(KEY, o.encode()).apply();

        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != PackageManager.PERMISSION_GRANTED) {
            need.add("android.permission.POST_NOTIFICATIONS");
        }
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE")
                        != PackageManager.PERMISSION_GRANTED) {
            need.add("android.permission.WRITE_EXTERNAL_STORAGE");
        }
        if (need.isEmpty()) {
            launch(o);
        } else {
            pending = () -> launch(o);
            requestPermissions(need.toArray(new String[0]), RC_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code == RC_PERMS && pending != null) {
            Runnable r = pending;
            pending = null;
            r.run();
        }
    }

    private void launch(Options o) {
        GifService.start(this, link, o);
        dismiss();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable round(int radius, int fill) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(radius);
        d.setColor(fill);
        return d;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
