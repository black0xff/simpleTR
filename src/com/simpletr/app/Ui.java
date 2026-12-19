package com.simpletr.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.util.Locale;

/**
 * نظام تصميم عصري موحّد: ألوان، أنصاف أقطار أكبر، ظلال/ارتفاع (elevation)،
 * مساحات لمس أكبر، وغلاف يحدّ العرض الأقصى للمحتوى على الشاشات الكبيرة
 * (أجهزة لوحية) بحيث يبقى التطبيق مريحاً على كل المقاسات.
 */
final class Ui {
    private Ui() {}

    static final Typeface FONT = Typeface.SANS_SERIF;
    static final Typeface MONO = Typeface.MONOSPACE;

    // لوحة ألوان داكنة عصرية بلمسة أخضر-زمردي
    static final int BG = 0xFF0B0F0E;
    static final int SURFACE = 0xFF121816;
    static final int CARD = 0xFF182420;
    static final int CARD_BORDER = 0xFF263832;
    static final int GREEN = 0xFF2FD98E;         // اللون الأساسي (أكثر حيوية)
    static final int GREEN_DARK = 0xFF21A86E;
    static final int GREEN_SOFT = 0xFF14271F;
    static final int ON_GREEN = 0xFF04150C;      // نص فوق الأخضر
    static final int TEXT = 0xFFEAF2EE;
    static final int MUTED = 0xFF93ABA1;
    static final int RED = 0xFFE05A5A;
    static final int RED_SOFT = 0xFF2B1717;
    static final int OK = 0xFF3DDC84;
    static final int WARN = 0xFFE0B04C;
    static final int KEY = 0xFF182420;

    // أنصاف أقطار موحّدة (أكبر = مظهر أحدث وأنعم)
    static final int R_SM = 12;
    static final int R_MD = 16;
    static final int R_LG = 22;

    // مساحات موحّدة
    static final int SPACE_XS = 6;
    static final int SPACE_SM = 10;
    static final int SPACE_MD = 16;
    static final int SPACE_LG = 24;

    static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    static GradientDrawable rect(Context c, int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    static GradientDrawable cardBox(Context c, int color, int strokeColor, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setStroke(dp(c, 1), strokeColor);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    /** يضيف ظلاً خفيفاً (ارتفاع Material) يتبع تلقائياً حواف خلفية العنصر المستديرة. */
    static void elevate(Context c, View v, int dpVal) {
        v.setElevation(dp(c, dpVal));
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(FONT, bold ? Typeface.BOLD : Typeface.NORMAL);
        return t;
    }

    static Button button(Context c, String s, int bg, int fg, int radiusDp) {
        Button b = new Button(c);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setTextSize(13.5f);
        b.setTypeface(FONT, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setStateListAnimator(null);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(c, 42));
        b.setMinimumHeight(dp(c, 42));
        b.setPadding(dp(c, 16), 0, dp(c, 16), 0);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x332FD98E), rect(c, bg, radiusDp), null));
        return b;
    }

    /** زر مفتاح صغير وهادئ، بمساحة لمس أريح. */
    static Button keyButton(Context c, String s) {
        Button b = button(c, s, KEY, MUTED, R_SM);
        b.setTypeface(MONO, Typeface.NORMAL);
        b.setTextSize(12f);
        b.setMinHeight(dp(c, 36));
        b.setMinimumHeight(dp(c, 36));
        b.setMinWidth(dp(c, 46));
        b.setMinimumWidth(dp(c, 46));
        b.setPadding(dp(c, 12), 0, dp(c, 12), 0);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x332FD98E), cardBox(c, KEY, CARD_BORDER, R_SM), null));
        b.setFocusable(false);
        b.setFocusableInTouchMode(false);
        return b;
    }

    /** زر إجراء عائم دائري (FAB) للإجراء الرئيسي — أسهل وصولاً من زر طويل أسفل الشاشة. */
    static Button fab(Context c, String symbol) {
        Button b = new Button(c);
        b.setText(symbol);
        b.setAllCaps(false);
        b.setTextColor(ON_GREEN);
        b.setTextSize(26f);
        b.setTypeface(FONT, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setStateListAnimator(null);
        b.setIncludeFontPadding(false);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(0, dp(c, 2), 0, 0);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x4404150C), rect(c, GREEN, 28), null));
        elevate(c, b, 6);
        return b;
    }

    /** هل الشاشة كبيرة بما يكفي (جهاز لوحي) لتستفيد من تحديد عرض المحتوى؟ */
    static boolean isWide(Context c) {
        return c.getResources().getConfiguration().smallestScreenWidthDp >= 600;
    }

    /**
     * يغلّف المحتوى بحيث لا يتمدد عرضه إلى ما لا نهاية على الأجهزة اللوحية/الشاشات
     * الكبيرة: يبقى التطبيق بعرض كامل على الهواتف، ويتوسّط بعرض مريح على الشاشات الكبيرة.
     */
    static ViewGroup wrapResponsive(Context c, View content, int maxWidthDp) {
        FrameLayout outer = new FrameLayout(c);
        outer.setBackgroundColor(BG);
        MaxWidthContainer inner = new MaxWidthContainer(c, dp(c, maxWidthDp));
        inner.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        ilp.gravity = Gravity.CENTER_HORIZONTAL;
        outer.addView(inner, ilp);
        return outer;
    }

    private static final class MaxWidthContainer extends FrameLayout {
        private final int maxWidthPx;

        MaxWidthContainer(Context c, int maxWidthPx) {
            super(c);
            this.maxWidthPx = maxWidthPx;
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int mode = View.MeasureSpec.getMode(widthSpec);
            int size = View.MeasureSpec.getSize(widthSpec);
            if (maxWidthPx > 0 && size > maxWidthPx) {
                widthSpec = View.MeasureSpec.makeMeasureSpec(maxWidthPx, View.MeasureSpec.EXACTLY);
            } else if (mode != View.MeasureSpec.EXACTLY) {
                widthSpec = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY);
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    static boolean isSupported(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".sh") || n.endsWith(".bash")
                || n.endsWith(".py")
                || n.endsWith(".c")
                || n.endsWith(".cpp") || n.endsWith(".cc") || n.endsWith(".cxx");
    }

    static String ext(String name) {
        int i = name.lastIndexOf('.');
        if (i < 0 || i == name.length() - 1) return L10n.t("q_mark");
        return name.substring(i + 1).toLowerCase(Locale.ROOT);
    }

    static String size(long bytes) {
        if (bytes < 1024) return bytes + L10n.t("unit_byte");
        if (bytes < 1024 * 1024) return String.format(Locale.US, L10n.t("unit_kb_fmt"), bytes / 1024.0);
        return String.format(Locale.US, L10n.t("unit_mb_fmt"), bytes / (1024.0 * 1024.0));
    }
}
