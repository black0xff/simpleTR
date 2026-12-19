package com.simpletr.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * تحديث التطبيق نفسه من مستودع GitHub:
 *  1) فحص خفيف: يقرأ AndroidManifest.xml الصغير من المستودع (بضع مئات من البايتات) بدل تنزيل الـ APK كاملاً.
 *  2) لو توفر إصدار أحدث: نافذة بالإصدارين، وعند الموافقة تنزيل بشريط تقدّم قابل للإلغاء.
 *  3) تحقق من سلامة الملف (نفس الحزمة وإصدار أحدث) ثم فتح التثبيت تلقائياً.
 * الفحص الصامت عند البدء يتكرر كل 6 ساعات كحد أقصى. إن تعذر قراءة المانيفست يُستعمل الأسلوب القديم (تنزيل الـ APK) في الفحص اليدوي فقط.
 */
final class UpdateChecker {
    private UpdateChecker() {}

    private static final String BASE = "https://github.com/black0xff/simpleTR/raw/refs/heads/main/";
    private static final String UPDATE_URL = BASE + "simpleTR.apk";
    private static final String MANIFEST_URL = BASE + "AndroidManifest.xml";
    private static final String AUTHORITY = "com.simpletr.app.fileprovider";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final long MAX_APK_SIZE = 200L * 1024 * 1024;
    private static final long SILENT_INTERVAL_MS = 6L * 60 * 60 * 1000;

    private static final AtomicBoolean busy = new AtomicBoolean(false);

    /** يبدأ التحقق في خيط خلفي. silent=true لا يظهر شيئاً إن كان الإصدار الحالي هو الأحدث. */
    static void check(final Activity activity, final boolean silent) {
        final SharedPreferences sp = activity.getSharedPreferences("app", Context.MODE_PRIVATE);
        if (silent && System.currentTimeMillis() - sp.getLong("upd_last", 0) < SILENT_INTERVAL_MS) return;
        if (!busy.compareAndSet(false, true)) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    PackageManager pm = activity.getPackageManager();
                    PackageInfo cur = pm.getPackageInfo(activity.getPackageName(), 0);
                    final long curCode = versionCodeOf(cur);
                    final String curName = cur.versionName != null ? cur.versionName : String.valueOf(curCode);

                    long newCode = -1;
                    String newName = null;
                    try {
                        String xml = fetchText(MANIFEST_URL);
                        Matcher mc = Pattern.compile("android:versionCode=\"(\\d+)\"").matcher(xml);
                        Matcher mn = Pattern.compile("android:versionName=\"([^\"]+)\"").matcher(xml);
                        if (mc.find()) newCode = Long.parseLong(mc.group(1));
                        if (mn.find()) newName = mn.group(1);
                    } catch (Exception ignored) {
                        newCode = -1;
                    }

                    if (newCode < 0) {
                        // المانيفست غير متاح: الفحص الصامت يتوقف بهدوء، واليدوي يرجع للأسلوب القديم
                        if (silent) return;
                        legacyCheck(activity, curCode);
                        sp.edit().putLong("upd_last", System.currentTimeMillis()).apply();
                        return;
                    }
                    sp.edit().putLong("upd_last", System.currentTimeMillis()).apply();

                    if (newCode > curCode) {
                        final String nn = newName != null ? newName : String.valueOf(newCode);
                        final long nc = newCode;
                        activity.runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (activity.isFinishing()) return;
                                showUpdateDialog(activity, curName, nn, nc, null);
                            }
                        });
                    } else if (!silent) {
                        toast(activity, L10n.t("toast_up_to_date"), false);
                    }
                } catch (final Exception e) {
                    if (!silent) {
                        String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                        toast(activity, L10n.t("toast_update_check_failed_prefix") + msg, true);
                    }
                } finally {
                    busy.set(false);
                }
            }
        }, "simpletr-update-check").start();
    }

    /** الأسلوب القديم: تنزيل الـ APK كاملاً وقراءة إصداره (احتياطي للفحص اليدوي فقط). */
    private static void legacyCheck(final Activity activity, long curCode) throws Exception {
        File f = downloadApk(activity, null, null);
        PackageInfo ai = activity.getPackageManager().getPackageArchiveInfo(f.getAbsolutePath(), 0);
        if (ai == null) {
            f.delete();
            throw new IOException(L10n.t("upd_verify_failed"));
        }
        long nc = versionCodeOf(ai);
        if (nc > curCode) {
            final String nn = ai.versionName != null ? ai.versionName : String.valueOf(nc);
            final String cn = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName;
            final File apk = f;
            final long fnc = nc;
            activity.runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (!activity.isFinishing()) showUpdateDialog(activity, cn, nn, fnc, apk);
                }
            });
        } else {
            f.delete();
            toast(activity, L10n.t("toast_up_to_date"), false);
        }
    }

    private static void toast(final Activity a, final String msg, final boolean longer) {
        a.runOnUiThread(new Runnable() {
            @Override public void run() {
                Toast.makeText(a, msg, longer ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT).show();
            }
        });
    }

    private static void showUpdateDialog(final Activity activity, String curName, String newName,
                                         final long newCode, final File preDownloaded) {
        AlertDialog d = new AlertDialog.Builder(activity, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle(L10n.t("update_dialog_title"))
                .setMessage(L10n.t("upd_ver_current") + curName + "\n" + L10n.t("upd_ver_new") + newName)
                .setPositiveButton(L10n.t("upd_now"), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        if (preDownloaded != null) requestInstall(activity, preDownloaded);
                        else startDownload(activity, newCode);
                    }
                })
                .setNegativeButton(L10n.t("later"), null)
                .create();
        d.show();
        Ui.styleDialog(d);
        if (d.getWindow() != null) {
            d.getWindow().getDecorView().setLayoutDirection(
                    L10n.AR ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        }
    }

    /** تنزيل مع نافذة تقدّم قابلة للإلغاء، ثم تحقق وتثبيت. */
    private static void startDownload(final Activity activity, final long expectCode) {
        final AtomicBoolean cancelled = new AtomicBoolean(false);

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(activity, 22), Ui.dp(activity, 14), Ui.dp(activity, 22), Ui.dp(activity, 6));
        final TextView label = Ui.text(activity, "0%", 13.5f, Ui.TEXT, true);
        label.setTextDirection(View.TEXT_DIRECTION_LTR);
        box.addView(label);
        final ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(ColorStateList.valueOf(Ui.GREEN));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.CARD_BORDER));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(activity, 10));
        bl.topMargin = Ui.dp(activity, 12);
        box.addView(bar, bl);

        final AlertDialog dlg = new AlertDialog.Builder(activity, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle(L10n.t("upd_downloading"))
                .setView(box)
                .setCancelable(false)
                .setNegativeButton(L10n.t("cancel"), new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int w) { cancelled.set(true); }
                })
                .create();
        dlg.show();
        Ui.styleDialog(dlg);
        if (dlg.getWindow() != null) {
            dlg.getWindow().getDecorView().setLayoutDirection(
                    L10n.AR ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        }

        final Progress prog = new Progress() {
            long lastUi = 0;
            @Override public void onProgress(final long done, final long total) {
                long now = System.currentTimeMillis();
                if (now - lastUi < 100 && done != total) return;
                lastUi = now;
                activity.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (total > 0) {
                            bar.setIndeterminate(false);
                            bar.setProgress((int) (done * 1000L / total));
                            label.setText(String.format(Locale.US, "%d%%  \u00B7  %.1f / %.1f MB",
                                    done * 100 / total, done / 1048576.0, total / 1048576.0));
                        } else {
                            bar.setIndeterminate(true);
                            label.setText(String.format(Locale.US, "%.1f MB", done / 1048576.0));
                        }
                    }
                });
            }
        };

        new Thread(new Runnable() {
            @Override
            public void run() {
                File apk = null;
                String err = null;
                try {
                    apk = downloadApk(activity, prog, cancelled);
                    PackageManager pm = activity.getPackageManager();
                    PackageInfo ai = pm.getPackageArchiveInfo(apk.getAbsolutePath(), 0);
                    if (ai == null) throw new IOException(L10n.t("upd_verify_failed"));
                    if (!activity.getPackageName().equals(ai.packageName)) throw new IOException(L10n.t("upd_not_same_app"));
                    PackageInfo cur = pm.getPackageInfo(activity.getPackageName(), 0);
                    if (versionCodeOf(ai) <= versionCodeOf(cur)) throw new IOException(L10n.t("upd_verify_failed"));
                } catch (CancelledException ce) {
                    err = L10n.t("upd_cancelled");
                } catch (Exception e) {
                    err = e.getMessage() != null ? e.getMessage() : e.toString();
                }
                final File fApk = apk;
                final String fErr = err;
                activity.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        try { dlg.dismiss(); } catch (Exception ignored) {}
                        if (fErr != null) {
                            if (fApk != null) deleteQuiet(fApk);
                            Toast.makeText(activity, fErr, Toast.LENGTH_LONG).show();
                        } else if (!activity.isFinishing()) {
                            Toast.makeText(activity, L10n.t("upd_ready_installing"), Toast.LENGTH_SHORT).show();
                            requestInstall(activity, fApk);
                        }
                    }
                });
            }
        }, "simpletr-update-download").start();
    }

    private interface Progress { void onProgress(long done, long total); }
    private static final class CancelledException extends IOException {}

    private static long versionCodeOf(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return info.getLongVersionCode();
        }
        return info.versionCode;
    }

    private static String fetchText(String urlStr) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);
        c.setReadTimeout(READ_TIMEOUT_MS);
        c.setRequestProperty("User-Agent", "simpleTR-updater");
        c.setUseCaches(false);
        try {
            int code = c.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException(L10n.t("err_download_failed_prefix") + code + ")");
            }
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) > 0) {
                    bo.write(b, 0, n);
                    if (bo.size() > 256 * 1024) throw new IOException(L10n.t("err_file_too_large"));
                }
                return bo.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    private static File downloadApk(Context ctx, Progress prog, AtomicBoolean cancelled) throws IOException {
        File dir = new File(ctx.getCacheDir(), "update");
        dir.mkdirs();
        File out = new File(dir, "simpleTR-update.apk");
        File tmp = new File(dir, "simpleTR-update.apk.part");

        HttpURLConnection c = (HttpURLConnection) new URL(UPDATE_URL).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);
        c.setReadTimeout(READ_TIMEOUT_MS);
        c.setRequestProperty("User-Agent", "simpleTR-updater");
        c.setUseCaches(false);
        try {
            int code = c.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException(L10n.t("err_download_failed_prefix") + code + ")");
            }
            long len = c.getContentLengthLong();
            if (len > MAX_APK_SIZE) {
                throw new IOException(L10n.t("err_file_too_large"));
            }
            try (InputStream in = c.getInputStream();
                 OutputStream fos = new FileOutputStream(tmp)) {
                byte[] buf = new byte[65536];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelled != null && cancelled.get()) {
                        tmp.delete();
                        throw new CancelledException();
                    }
                    total += n;
                    if (total > MAX_APK_SIZE) throw new IOException(L10n.t("err_file_too_large"));
                    fos.write(buf, 0, n);
                    if (prog != null) prog.onProgress(total, len);
                }
                if (prog != null) prog.onProgress(total, total);
            }
        } catch (IOException e) {
            tmp.delete();
            throw e;
        } finally {
            c.disconnect();
        }
        if (out.exists()) out.delete();
        if (!tmp.renameTo(out)) {
            copyFile(tmp, out);
            tmp.delete();
        }
        return out;
    }

    private static void copyFile(File src, File dst) throws IOException {
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
    }

    private static void deleteQuiet(File f) {
        try {
            if (f != null) f.delete();
        } catch (Throwable ignored) {
        }
    }

    /** يطلب تثبيت ملف apk تم تنزيله مسبقاً عبر مزوّد المحتوى المحلي، بعد تأكيد المستخدم. */
    static void requestInstall(Activity activity, File apkFile) {
        if (activity == null || apkFile == null || !apkFile.exists()) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(activity, L10n.t("toast_allow_unknown_sources"), Toast.LENGTH_LONG).show();
            try {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName())));
            } catch (Exception ignored) {
            }
            return;
        }
        Uri uri = Uri.parse("content://" + AUTHORITY + "/update/" + apkFile.getName());
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            activity.startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(activity, L10n.t("toast_install_open_failed"), Toast.LENGTH_SHORT).show();
        }
    }
}
