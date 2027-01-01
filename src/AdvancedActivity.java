package com.kiraieee.gifsave;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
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
 * Advanced share target: a minimal Material 3 dialog with conversion options.
 * Last used options are remembered.
 */
public class AdvancedActivity extends Activity {

    private static final String PREFS = "gifshare";
    private static final String KEY = "opts";
    private static final int RC_PERMS = 102;

    // M3 baseline palette
    private boolean night;
    private int primary, onPrimary, surface, onSurface, onSurfaceVar,
            secContainer, onSecContainer, outline, ripple, scrim;

    private ChipRow rowRes, rowFps, rowLen, rowSize, rowDither;
    private String link;
    private Runnable pending;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (night) {
            primary = 0xFFD0BCFF; onPrimary = 0xFF381E72;
            surface = 0xFF36343B; onSurface = 0xFFE6E0E9; onSurfaceVar = 0xFFCAC4D0;
            secContainer = 0xFF4A4458; onSecContainer = 0xFFE8DEF8;
            outline = 0xFF938F99; ripple = 0x33FFFFFF;
        } else {
            primary = 0xFF6750A4; onPrimary = 0xFFFFFFFF;
            surface = 0xFFECE6F0; onSurface = 0xFF1D1B20; onSurfaceVar = 0xFF49454F;
            secContainer = 0xFFE8DEF8; onSecContainer = 0xFF1D1B20;
            outline = 0xFF79747E; ripple = 0x1F000000;
        }
        scrim = 0x52000000;

        String text = getIntent() != null ? getIntent().getStringExtra(Intent.EXTRA_TEXT) : null;
        link = LinkResolver.extractLink(text);
        if (link == null) {
            toast("No link found in shared text");
            finish();
            return;
        }
        buildUi();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        View scrimView = new View(this);
        scrimView.setBackgroundColor(scrim);
        scrimView.setOnClickListener(v -> finish());
        root.addView(scrimView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // dialog card
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(dp(28), surface, 0, 0));
        int pad = dp(24);
        card.setPadding(pad, pad, pad, pad);

        float screenW = getResources().getDisplayMetrics().widthPixels;
        int width = (int) Math.min(screenW - dp(48), dp(560));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                width, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        lp.leftMargin = lp.rightMargin = dp(24);
        root.addView(card, lp);

        // title
        TextView title = new TextView(this);
        title.setText("Save as GIF");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        title.setTextColor(onSurface);
        card.addView(title);
        TextView sub = new TextView(this);
        sub.setText(link.replaceFirst("^https?://(www\\.)?", ""));
        sub.setSingleLine(true);
        sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sub.setTextColor(onSurfaceVar);
        sub.setPadding(0, dp(4), 0, 0);
        card.addView(sub);
        spacer(card, dp(16));

        Options o = loadOptions(getSharedPreferences(PREFS, MODE_PRIVATE));

        rowRes = addRow(card, "Resolution",
                new String[]{"320", "480", "640", "Max"},
                new int[]{320, 480, 640, 0},
                indexOf(new int[]{320, 480, 640, 0}, o.width));
        rowFps = addRow(card, "Frame rate (fps)",
                new String[]{"10", "15", "20", "24"},
                new int[]{10, 15, 20, 24},
                indexOf(new int[]{10, 15, 20, 24}, o.fps));
        rowLen = addRow(card, "Length",
                new String[]{"10s", "20s", "30s", "All"},
                new int[]{10, 20, 30, 0},
                indexOf(new int[]{10, 20, 30, 0}, o.maxDurationSec));
        rowSize = addRow(card, "Max size (MB)",
                new String[]{"1", "2", "5", "10"},
                new int[]{1, 2, 5, 10},
                indexOf(new int[]{1, 2, 5, 10}, (int) Math.max(1, o.maxBytes / (1024 * 1024))));
        rowDither = addRow(card, "Dither",
                new String[]{"Off", "On"},
                new int[]{0, 1},
                o.dither ? 1 : 0);

        // buttons
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(24);
        card.addView(btns, blp);

        TextView cancel = new TextView(this);
        cancel.setText("Cancel");
        styleBtn(cancel, false);
        cancel.setOnClickListener(v -> finish());
        btns.addView(cancel, btnParams(false));

        TextView save = new TextView(this);
        save.setText("Save GIF");
        styleBtn(save, true);
        save.setOnClickListener(v -> onSave());
        btns.addView(save, btnParams(true));

        // enter animation
        root.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        card.setAlpha(0f);
        root.animate().alpha(1f).setDuration(160).start();
        card.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(180).setInterpolator(new DecelerateInterpolator(1.6f)).start();
        setContentView(root);
    }

    private LinearLayout.LayoutParams btnParams(boolean filled) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(40));
        p.leftMargin = dp(8);
        return p;
    }

    private void styleBtn(TextView t, boolean filled) {
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(20), 0, dp(20), 0);
        t.setLetterSpacing(0.04f);
        if (filled) {
            t.setTextColor(onPrimary);
            t.setBackground(ripple(blend(onPrimary, 0x33FFFFFF), rounded(dp(20), primary, 0, 0)));
        } else {
            t.setTextColor(primary);
            t.setBackground(ripple(blend(primary, 0x1F000000), rounded(dp(20), 0, 0, 0)));
        }
    }

    private ChipRow addRow(LinearLayout card, String label, String[] labels, int[] values, int sel) {
        ChipRow row = new ChipRow(label, labels, values, sel);
        LinearLayout ll = row.build();
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(16);
        card.addView(ll, p);
        return row;
    }

    private void spacer(LinearLayout card, int h) {
        View v = new View(this);
        card.addView(v, new LinearLayout.LayoutParams(1, h));
    }

    private void onSave() {
        Options o = new Options();
        o.width = rowRes.value();
        o.fps = rowFps.value();
        o.maxDurationSec = rowLen.value();
        o.maxBytes = rowSize.value() * 1024L * 1024L;
        o.dither = rowDither.value() != 0;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY, o.encode()).apply();

        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            need.add("android.permission.POST_NOTIFICATIONS");
        }
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE")
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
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
        finish();
    }

    private static Options loadOptions(SharedPreferences prefs) {
        return Options.decode(prefs.getString(KEY, null));
    }

    // ------------------------------------------------------------------
    // chip row widget (Material filter chips)
    // ------------------------------------------------------------------

    private final class ChipRow {
        final String label;
        final String[] labels;
        final int[] values;
        int sel;
        final List<TextView> chips = new ArrayList<>();

        ChipRow(String label, String[] labels, int[] values, int sel) {
            this.label = label;
            this.labels = labels;
            this.values = values;
            this.sel = Math.max(0, Math.min(sel, values.length - 1));
        }

        int value() {
            return values[sel];
        }

        LinearLayout build() {
            LinearLayout col = new LinearLayout(AdvancedActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);

            TextView lt = new TextView(AdvancedActivity.this);
            lt.setText(label);
            lt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            lt.setTextColor(onSurfaceVar);
            col.addView(lt);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            lt.setLayoutParams(lp);

            LinearLayout row = new LinearLayout(AdvancedActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            col.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                TextView c = new TextView(AdvancedActivity.this);
                c.setText(labels[i]);
                c.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                c.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                c.setGravity(Gravity.CENTER);
                c.setPadding(dp(8), 0, dp(8), 0);
                c.setMinHeight(dp(32));
                c.setBackground(chipBg());
                c.setTextColor(new android.content.res.ColorStateList(
                        new int[][]{{android.R.attr.state_selected}, {}},
                        new int[]{onPrimary, onSurface}));
                c.setSelected(i == sel);
                c.setOnClickListener(v -> {
                    sel = idx;
                    for (TextView other : chips) other.setSelected(false);
                    c.setSelected(true);
                });
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                        0, dp(32), 1f);
                cp.rightMargin = dp(6);
                row.addView(c, cp);
                chips.add(c);
            }
            return col;
        }
    }

    private static int indexOf(int[] arr, int v) {
        for (int i = 0; i < arr.length; i++) if (arr[i] == v) return i;
        return arr.length > 1 ? arr.length / 2 : 0;
    }

    // ------------------------------------------------------------------
    // drawables / helpers
    // ------------------------------------------------------------------

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int radius, int fill, int strokeColor, int strokeW) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(radius);
        if (fill != 0) d.setColor(fill);
        if (strokeW > 0) {
            d.setStroke(strokeW, strokeColor);
        }
        return d;
    }

    private RippleDrawable ripple(int color, GradientDrawable content) {
        return new RippleDrawable(android.content.res.ColorStateList.valueOf(color), content, null);
    }

    /** Filter-chip background: outlined when unselected, filled when selected. */
    private android.graphics.drawable.Drawable chipBg() {
        GradientDrawable sel = rounded(dp(18), primary, primary, 1);
        GradientDrawable unsel = rounded(dp(18), 0, outline, dp(1));
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_selected}, sel);
        sld.addState(new int[]{}, unsel);
        return new RippleDrawable(android.content.res.ColorStateList.valueOf(ripple), sld, null);
    }

    private static int blend(int color, int layer) {
        int sr = (layer >> 16) & 0xFF, sg = (layer >> 8) & 0xFF, sb = layer & 0xFF, sa = (layer >>> 24) & 0xFF;
        int dr = (color >> 16) & 0xFF, dg = (color >> 8) & 0xFF, db = color & 0xFF;
        int r = (sr * sa + dr * (255 - sa)) / 255;
        int g = (sg * sa + dg * (255 - sa)) / 255;
        int b = (sb * sa + db * (255 - sa)) / 255;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private void toast(String s) {
        Toast.makeText(getApplicationContext(), s, Toast.LENGTH_SHORT).show();
    }
}
