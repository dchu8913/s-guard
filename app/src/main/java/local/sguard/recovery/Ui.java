package local.sguard.recovery;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** Shared palette and programmatic view helpers. Light/dark follow the system. */
final class Ui {
    final Context ctx;
    final boolean dark;
    final int bg, card, text, muted, accent, accentSoft, onAccent, border, ok, okSoft, warn, warnSoft, danger, dangerSoft;

    Ui(Context ctx) {
        this.ctx = ctx;
        dark = (ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            bg = Color.rgb(13, 20, 32); card = Color.rgb(22, 32, 47);
            text = Color.rgb(232, 238, 247); muted = Color.rgb(147, 164, 188);
            accent = Color.rgb(45, 212, 191); accentSoft = Color.rgb(18, 59, 58);
            onAccent = Color.rgb(6, 32, 29); border = Color.rgb(38, 52, 74);
            ok = Color.rgb(74, 222, 128); okSoft = Color.rgb(20, 53, 36);
            warn = Color.rgb(251, 191, 36); warnSoft = Color.rgb(61, 47, 13);
            danger = Color.rgb(248, 113, 113); dangerSoft = Color.rgb(62, 25, 25);
        } else {
            bg = Color.rgb(242, 245, 250); card = Color.WHITE;
            text = Color.rgb(22, 35, 58); muted = Color.rgb(91, 107, 130);
            accent = Color.rgb(15, 118, 110); accentSoft = Color.rgb(224, 242, 241);
            onAccent = Color.WHITE; border = Color.rgb(220, 227, 238);
            ok = Color.rgb(21, 128, 61); okSoft = Color.rgb(220, 252, 231);
            warn = Color.rgb(180, 83, 9); warnSoft = Color.rgb(254, 243, 199);
            danger = Color.rgb(185, 28, 28); dangerSoft = Color.rgb(254, 226, 226);
        }
    }

    int dp(int n) { return (int) (n * ctx.getResources().getDisplayMetrics().density + .5f); }

    GradientDrawable rounded(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill); d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    LinearLayout card() {
        LinearLayout c = new LinearLayout(ctx);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        c.setBackground(rounded(card, border, 16));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(12); c.setLayoutParams(p);
        return c;
    }

    TextView text(String s, int size, int color) {
        TextView v = new TextView(ctx);
        v.setText(s); v.setTextSize(size); v.setTextColor(color);
        v.setLineSpacing(dp(2), 1f);
        return v;
    }

    TextView title(String s) {
        TextView v = text(s, 26, text); v.setTypeface(null, Typeface.BOLD); return v;
    }

    TextView section(String s) {
        TextView v = text(s, 17, text); v.setTypeface(null, Typeface.BOLD);
        v.setPadding(0, dp(2), 0, dp(6)); return v;
    }

    TextView muted(String s, int size) {
        TextView v = text(s, size, muted); v.setPadding(0, dp(4), 0, dp(4)); return v;
    }

    /** Small pill label; call setBadge to recolor. */
    TextView badge(String s) {
        TextView v = text(s, 12, muted);
        v.setTypeface(null, Typeface.BOLD);
        v.setPadding(dp(10), dp(4), dp(10), dp(4));
        v.setBackground(rounded(accentSoft, 0, 999));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
        p.rightMargin = dp(8); p.topMargin = dp(6); v.setLayoutParams(p);
        return v;
    }

    void setBadge(TextView v, String s, int kind) { // 0 neutral, 1 ok, 2 warn, 3 danger
        v.setText(s);
        int fg = kind == 1 ? ok : kind == 2 ? warn : kind == 3 ? danger : muted;
        int bgc = kind == 1 ? okSoft : kind == 2 ? warnSoft : kind == 3 ? dangerSoft : accentSoft;
        v.setTextColor(fg); v.setBackground(rounded(bgc, 0, 999));
    }

    Button button(String label, boolean primary, Runnable action) {
        Button b = new Button(ctx);
        b.setText(label); b.setAllCaps(false); b.setTextSize(15);
        b.setTextColor(primary ? onAccent : accent);
        b.setBackground(primary ? rounded(accent, 0, 12) : rounded(card, border, 12));
        b.setPadding(dp(14), dp(10), dp(14), dp(10));
        b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(10); b.setLayoutParams(p);
        return b;
    }

    /** Row of equal-width buttons. */
    LinearLayout buttonRow(Button... buttons) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < buttons.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
            p.topMargin = dp(10);
            if (i > 0) p.leftMargin = dp(10);
            buttons[i].setLayoutParams(p);
            row.addView(buttons[i]);
        }
        return row;
    }

    void styleSwitch(Switch sw) {
        int[][] states = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(states, new int[]{accent, muted}));
        sw.setTrackTintList(new ColorStateList(states,
                new int[]{accentSoft, dark ? Color.rgb(45, 58, 78) : Color.rgb(203, 213, 225)}));
        sw.setTextColor(text);
    }

    LinearLayout header(String heading, String sub) {
        LinearLayout h = new LinearLayout(ctx);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView icon = new android.widget.ImageView(ctx);
        try { icon.setImageDrawable(ctx.getPackageManager().getApplicationIcon(ctx.getPackageName())); }
        catch (Exception ignored) {}
        h.addView(icon, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(14), 0, 0, 0);
        col.addView(title(heading));
        col.addView(text(sub, 13, muted));
        h.addView(col);
        return h;
    }
}
