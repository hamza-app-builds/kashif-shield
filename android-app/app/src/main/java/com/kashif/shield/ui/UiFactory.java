package com.kashif.shield.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.kashif.shield.data.SettingsStore;

/**
 * Material RTL UI Helpers with dynamic Senior Large-Font Mode and Dark/Light Theme support!
 */
public class UiFactory {

    public static int COLOR_BG = Color.parseColor("#070B14");
    public static int COLOR_SURFACE = Color.parseColor("#0F172A");
    public static int COLOR_SURFACE_2 = Color.parseColor("#16213A");
    public static final int COLOR_EMERALD = Color.parseColor("#10B981");
    public static final int COLOR_BLUE = Color.parseColor("#38BDF8");
    public static final int COLOR_DANGER = Color.parseColor("#EF4444");
    public static final int COLOR_GOLD = Color.parseColor("#F59E0B");
    public static int COLOR_TEXT = Color.parseColor("#F1F5F9");
    public static int COLOR_MUTED = Color.parseColor("#94A3B8");
    public static int COLOR_BORDER = Color.parseColor("#2A3B58");

    private static float fontBoostSp = 0f;

    public static void applyAppearanceFromPrefs(Context ctx) {
        SettingsStore prefs = new SettingsStore(ctx);
        fontBoostSp = prefs.isSeniorLargeFont() ? 4.0f : 0f;
        if (prefs.isLightTheme()) {
            COLOR_BG = Color.parseColor("#F1F5F9");
            COLOR_SURFACE = Color.parseColor("#FFFFFF");
            COLOR_SURFACE_2 = Color.parseColor("#E2E8F0");
            COLOR_TEXT = Color.parseColor("#0F172A");
            COLOR_MUTED = Color.parseColor("#475569");
            COLOR_BORDER = Color.parseColor("#CBD5E1");
        } else {
            COLOR_BG = Color.parseColor("#070B14");
            COLOR_SURFACE = Color.parseColor("#0F172A");
            COLOR_SURFACE_2 = Color.parseColor("#16213A");
            COLOR_TEXT = Color.parseColor("#F1F5F9");
            COLOR_MUTED = Color.parseColor("#94A3B8");
            COLOR_BORDER = Color.parseColor("#2A3B58");
        }
    }

    public static int dp(Context ctx, int dp) {
        return Math.round(dp * ctx.getResources().getDisplayMetrics().density);
    }

    public static GradientDrawable roundedBg(Context ctx, int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(ctx, radiusDp));
        if (strokeColor != 0) gd.setStroke(dp(ctx, 1), strokeColor);
        return gd;
    }

    public static LinearLayout card(Context ctx) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        int p = dp(ctx, 14);
        ll.setPadding(p, p, p, p);
        ll.setBackground(roundedBg(ctx, COLOR_SURFACE, COLOR_BORDER, 14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 12);
        ll.setLayoutParams(lp);
        return ll;
    }

    public static TextView title(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(COLOR_TEXT);
        tv.setTextSize(16f + fontBoostSp);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    public static TextView subtitle(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(COLOR_MUTED);
        tv.setTextSize(12.5f + fontBoostSp);
        return tv;
    }

    public static TextView badge(Context ctx, String text, int bgColor, int textColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(11f + (fontBoostSp * 0.5f));
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(ctx, 8), dp(ctx, 3), dp(ctx, 8), dp(ctx, 3));
        tv.setBackground(roundedBg(ctx, bgColor, 0, 20));
        return tv;
    }

    public static EditText input(Context ctx, String hint, String initial) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setHintTextColor(COLOR_MUTED);
        et.setTextColor(COLOR_TEXT);
        et.setTextSize(14f + fontBoostSp);
        if (initial != null) et.setText(initial);
        et.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        et.setBackground(roundedBg(ctx, COLOR_BG, COLOR_BORDER, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 8);
        et.setLayoutParams(lp);
        return et;
    }

    public static Button button(Context ctx, String label, int bgColor, int textColor) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(textColor);
        b.setTextSize(13f + (fontBoostSp * 0.7f));
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8));
        b.setBackground(roundedBg(ctx, bgColor, 0, 10));
        return b;
    }
}
