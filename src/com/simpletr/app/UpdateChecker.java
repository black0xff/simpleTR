package com.simpletr.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.View;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * يتحقق من توفر إصدار أحدث من التطبيق نفسه من مستودع GitHub الرسمي للمشروع،
 * عبر تنزيل ملف الـ APK مباشرة وقراءة رقم إصداره بواسطة PackageManager
 * (أبسط وأدق من تحليل AndroidManifest يدوياً، ولا يحتاج واجهة GitHub Releases).
 *
 * يطلب التثبيت فقط بموافقة المستخدم عبر نافذة النظام القياسية (لا تثبيت صامت).
 */
final class UpdateChecker {
    private UpdateChecker() {}

    private static final String UPDATE_URL =
            "https://github.com/black0xff/simpleTR/raw/refs/heads/main/simpleTR.apk";
    private static final String AUTHORITY = "com.simpletr.app.fileprovider";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 20000;
    private static final long MAX_APK_SIZE = 200L * 1024 * 1024; // حد أمان: 200 م.ب

    /** يبدأ التحقق في خيط خلفي. silent=true لا يظهر شيئاً إن كان الإصدار الحالي هو الأحدث. */
    static void check(final Activity activity, final boolean silent) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                File downloaded = null;
                try {
                    downloaded = downloadApk(activity);

                    PackageManager pm = activity.getPackageManager();
                    final PackageInfo archiveInfo = pm.getPackageArchiveInfo(downloaded.getAbsolutePath(), 0);
                    if (archiveInfo == null) {
                        throw new IOException("تعذرت قراءة معلومات الإصدار من الملف المُنزَّل");
                    }
                    long newCode = versionCodeOf(archiveInfo);
                    final String newVersionName = archiveInfo.versionName != null
                            ? archiveInfo.versionName : String.valueOf(newCode);

                    PackageInfo current = pm.getPackageInfo(activity.getPackageName(), 0);
                    long curCode = versionCodeOf(current);

                    final File apkFinal = downloaded;
                    if (newCode > curCode) {
                        activity.runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (activity.isFinishing()) return;
                                showUpdateDialog(activity, apkFinal, newVersionName);
                            }
                        });
                    } else {
                        deleteQuiet(apkFinal);
                        if (!silent) {
                            activity.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    Toast.makeText(activity, L10n.t("toast_up_to_date"), Toast.LENGTH_SHORT).show();
                                }
                            });
                        }
                    }
                } catch (final Exception e) {
                    if (downloaded != null) deleteQuiet(downloaded);
                    if (!silent) {
                        activity.runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                                Toast.makeText(activity, L10n.t("toast_update_check_failed_prefix") + msg,
                                        Toast.LENGTH_LONG).show();
                            }
                        });
                    }
                }
            }
        }, "simpletr-update-check").start();
    }

    private static void showUpdateDialog(final Activity activity, final File apkFile, String newVersionName) {
        AlertDialog d = new AlertDialog.Builder(activity, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle(L10n.t("update_dialog_title"))
                .setMessage(newVersionName)
                .setPositiveButton(L10n.t("update_dialog_install"), new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        requestInstall(activity, apkFile);
                    }
                })
                .setNegativeButton(L10n.t("later"), null)
                .create();
        d.show();
        if (d.getWindow() != null) {
            d.getWindow().getDecorView().setLayoutDirection(
                    L10n.AR ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        }
    }

    private static long versionCodeOf(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return info.getLongVersionCode();
        }
        return info.versionCode;
    }

    private static File downloadApk(android.content.Context ctx) throws IOException {
        File dir = new File(ctx.getCacheDir(), "update");
        dir.mkdirs();
        File out = new File(dir, "simpleTR-update.apk");
        File tmp = new File(dir, "simpleTR-update.apk.part");

        URL url = new URL(UPDATE_URL);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);
        c.setReadTimeout(READ_TIMEOUT_MS);
        c.setRequestProperty("User-Agent", "simpleTR-updater");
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
                    total += n;
                    if (total > MAX_APK_SIZE) throw new IOException(L10n.t("err_file_too_large"));
                    fos.write(buf, 0, n);
                }
            }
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
