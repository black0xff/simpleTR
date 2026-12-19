package com.simpletr.app;

import android.graphics.Typeface;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;

/**
 * مفسّر مبسّط لرموز ANSI: يحوّل مخرجات الطرفية إلى نص ملوّن.
 * يدعم: ألوان SGR (16 / 256 / RGB)، غامق، تسطير، \r لإعادة كتابة السطر (أشرطة التقدم)،
 * \b، مسح الشاشة، ويتجاهل بقية تسلسلات التحكم بدل عرضها كرموز غريبة.
 */
final class AnsiBuffer {
    private static final int[] BASE16 = {
        0xFF6E7681, 0xFFF85149, 0xFF3FB950, 0xFFD29922, 0xFF58A6FF, 0xFFBC8CFF, 0xFF39C5CF, 0xFFC9D1D9,
        0xFF8B949E, 0xFFFF7B72, 0xFF56D364, 0xFFE3B341, 0xFF79C0FF, 0xFFD2A8FF, 0xFF56D4DD, 0xFFF0F6FC
    };

    private final SpannableStringBuilder sb = new SpannableStringBuilder();
    private final StringBuilder run = new StringBuilder();
    private final StringBuilder esc = new StringBuilder();
    private final int maxChars;

    private int state = 0; // 0 عادي، 1 بعد ESC، 2 داخل CSI، 3 داخل OSC، 4 حرف واحد بعد ESC( )
    private int lineStart = 0;
    private boolean overwrite = false;

    private int fg = 0, bg = 0; // 0 = افتراضي
    private boolean bold = false, underline = false, inverse = false;

    AnsiBuffer(int maxChars) {
        this.maxChars = maxChars;
    }

    synchronized void clear() {
        sb.clear();
        sb.clearSpans();
        run.setLength(0);
        esc.setLength(0);
        state = 0;
        lineStart = 0;
        overwrite = false;
        fg = bg = 0;
        bold = underline = inverse = false;
    }

    synchronized boolean isEmpty() {
        return sb.length() == 0 && run.length() == 0;
    }

    /** نسخة آمنة للعرض في TextView. */
    synchronized CharSequence snapshot() {
        flushRun();
        return new SpannableStringBuilder(sb);
    }

    synchronized void append(CharSequence text) {
        for (int i = 0; i < text.length(); i++) feed(text.charAt(i));
        flushRun();
        trim();
    }

    private void feed(char ch) {
        switch (state) {
            case 1:
                if (ch == '[') { state = 2; esc.setLength(0); }
                else if (ch == ']') { state = 3; esc.setLength(0); }
                else if (ch == '(' || ch == ')' || ch == '#' || ch == '%') state = 4;
                else state = 0;
                return;
            case 2:
                if (ch >= 0x40 && ch <= 0x7E) { csi(ch, esc.toString()); state = 0; }
                else if (esc.length() < 64) esc.append(ch);
                else state = 0;
                return;
            case 3:
                if (ch == 0x07) state = 0;
                else if (ch == 0x1B) state = 1; // ESC \ ينهي OSC
                return;
            case 4:
                state = 0;
                return;
            default:
                break;
        }
        switch (ch) {
            case 0x1B: flushRun(); state = 1; break;
            case '\r': flushRun(); overwrite = true; break;
            case '\n':
                flushRun();
                overwrite = false;
                sb.append('\n');
                lineStart = sb.length();
                break;
            case '\b':
                flushRun();
                if (sb.length() > lineStart) sb.delete(sb.length() - 1, sb.length());
                break;
            case '\t': run.append("    "); break;
            case 0x07: break;
            default:
                if (ch >= 0x20 || ch > 0x7F) {
                    if (overwrite) { flushRun(); eraseLine(); overwrite = false; }
                    run.append(ch);
                }
        }
    }

    private void eraseLine() {
        if (sb.length() > lineStart) sb.delete(lineStart, sb.length());
    }

    private void csi(char fin, String params) {
        flushRun();
        switch (fin) {
            case 'm': sgr(params); break;
            case 'K': {
                String p = params.isEmpty() ? "0" : params;
                if (p.equals("2") || p.equals("1")) eraseLine();
                else if (overwrite) { eraseLine(); }
                break;
            }
            case 'G': overwrite = true; break;
            case 'J':
                if (params.equals("2") || params.equals("3")) {
                    sb.clear();
                    sb.clearSpans();
                    lineStart = 0;
                    overwrite = false;
                }
                break;
            default: break; // حركة المؤشر وغيرها: تُتجاهل
        }
    }

    private void sgr(String params) {
        if (params.isEmpty()) params = "0";
        String[] parts = params.split("[;:]", -1);
        for (int i = 0; i < parts.length; i++) {
            int n = 0;
            try { n = parts[i].isEmpty() ? 0 : Integer.parseInt(parts[i]); } catch (NumberFormatException e) { continue; }
            if (n == 0) { fg = bg = 0; bold = underline = inverse = false; }
            else if (n == 1) bold = true;
            else if (n == 4) underline = true;
            else if (n == 7) inverse = true;
            else if (n == 22) bold = false;
            else if (n == 24) underline = false;
            else if (n == 27) inverse = false;
            else if (n >= 30 && n <= 37) fg = BASE16[n - 30];
            else if (n >= 90 && n <= 97) fg = BASE16[n - 90 + 8];
            else if (n == 39) fg = 0;
            else if (n >= 40 && n <= 47) bg = BASE16[n - 40];
            else if (n >= 100 && n <= 107) bg = BASE16[n - 100 + 8];
            else if (n == 49) bg = 0;
            else if (n == 38 || n == 48) {
                int color = 0;
                if (i + 2 < parts.length && "5".equals(parts[i + 1])) {
                    color = color256(parse(parts[i + 2]));
                    i += 2;
                } else if (i + 4 < parts.length && "2".equals(parts[i + 1])) {
                    color = 0xFF000000 | (clamp(parse(parts[i + 2])) << 16)
                            | (clamp(parse(parts[i + 3])) << 8) | clamp(parse(parts[i + 4]));
                    i += 4;
                }
                if (n == 38) fg = color; else bg = color;
            }
        }
    }

    private static int parse(String s) {
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return 0; }
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }

    private static int color256(int n) {
        if (n < 0) n = 0;
        if (n < 16) return BASE16[n];
        if (n >= 232) {
            int g = 8 + (Math.min(n, 255) - 232) * 10;
            return 0xFF000000 | (g << 16) | (g << 8) | g;
        }
        n -= 16;
        int r = n / 36, g = (n / 6) % 6, b = n % 6;
        return 0xFF000000 | (lvl(r) << 16) | (lvl(g) << 8) | lvl(b);
    }

    private static int lvl(int v) {
        return v == 0 ? 0 : 55 + v * 40;
    }

    private void flushRun() {
        if (run.length() == 0) return;
        int start = sb.length();
        sb.append(run);
        run.setLength(0);
        int end = sb.length();
        int f = fg, b = bg;
        if (inverse) {
            int tf = f == 0 ? Ui.TEXT : f;
            int tb = b == 0 ? Ui.BG : b;
            f = tb;
            b = tf;
        }
        if (f != 0) sb.setSpan(new ForegroundColorSpan(f), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (b != 0) sb.setSpan(new BackgroundColorSpan(b), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (bold) sb.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (underline) sb.setSpan(new UnderlineSpan(), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void trim() {
        int len = sb.length();
        if (len <= maxChars) return;
        int cut = len - maxChars * 3 / 4;
        int nl = -1;
        for (int i = cut; i < len; i++) {
            if (sb.charAt(i) == '\n') { nl = i + 1; break; }
        }
        if (nl > 0) cut = nl;
        sb.delete(0, cut);
        lineStart = Math.max(0, lineStart - cut);
    }
}
