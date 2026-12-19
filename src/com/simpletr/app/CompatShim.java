package com.simpletr.app;

import android.content.Context;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;

/**
 * إصلاح "Bad system call" (SIGSYS / الرمز 159) داخل proot.
 *
 * السبب: musl 1.2.5 (Alpine 3.20) يستدعي النداء faccessat2 (رقم 439) كلما طلب برنامج
 * فحص صلاحية بخيار AT_EACCESS، وbash يفعل ذلك عند كل بحث عن أمر في PATH. مرشّح seccomp
 * الخاص بأندرويد لا يعرف هذا النداء فيقتل العملية بالإشارة 31، وproot القديم لا يترجمه.
 * بايثون وbusybox لا يستدعيانه، لذلك "print('hi')" يعمل بينما أي سكربت bash يموت.
 *
 * العلاج: مكتبة صغيرة تُحمَّل بـ LD_PRELOAD داخل البيئة فقط وتستبدل faccessat/eaccess/euidaccess
 * بنداء faccessat القديم (رقم 48) المسموح به. تُترجم تلقائياً بواسطة gcc الموجود في البيئة.
 */
final class CompatShim {
    private CompatShim() {}

    /** يرفع الرقم عند تغيير الشيفرة ليُعاد بناء المكتبة. */
    static final String VERSION = "2";

    static final String SO_PATH = "/usr/local/lib/simpletr_fix.so";
    private static final String SRC_PATH = "/usr/local/lib/simpletr_fix.c";
    private static final String VER_PATH = "/usr/local/lib/simpletr_fix.ver";

    private static final String SRC = ""
            + "/* simpleTR compat shim v" + VERSION + " */\n"
            + "#define _GNU_SOURCE\n"
            + "#include <errno.h>\n"
            + "#include <fcntl.h>\n"
            + "#include <unistd.h>\n"
            + "#include <sys/syscall.h>\n"
            + "#ifndef AT_EACCESS\n"
            + "#define AT_EACCESS 0x200\n"
            + "#endif\n"
            + "#ifndef AT_SYMLINK_NOFOLLOW\n"
            + "#define AT_SYMLINK_NOFOLLOW 0x100\n"
            + "#endif\n"
            + "static int plain_access(int fd, const char *p, int m) {\n"
            + "    return (int)syscall(SYS_faccessat, fd, p, m);\n"
            + "}\n"
            + "int faccessat(int fd, const char *p, int m, int flag) {\n"
            + "    if (flag & ~(AT_EACCESS | AT_SYMLINK_NOFOLLOW)) { errno = EINVAL; return -1; }\n"
            + "    return plain_access(fd, p, m);\n"
            + "}\n"
            + "int eaccess(const char *p, int m) { return plain_access(AT_FDCWD, p, m); }\n"
            + "int euidaccess(const char *p, int m) { return plain_access(AT_FDCWD, p, m); }\n";

    private static File inRoot(Context c, String path) {
        return new File(EnvManager.rootfsDir(c), path.substring(1));
    }

    /** هل المكتبة جاهزة وبالإصدار الحالي؟ */
    static boolean isReady(Context c) {
        File so = inRoot(c, SO_PATH);
        File ver = inRoot(c, VER_PATH);
        if (!so.exists() || so.length() < 100 || !ver.exists()) return false;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(ver), "UTF-8"))) {
            return VERSION.equals(String.valueOf(r.readLine()).trim());
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * يبني المكتبة إن لزم (مرة واحدة، نحو ثانيتين). يعيد true إن كانت جاهزة بعد الاستدعاء.
     * يجب استدعاؤه من خيط خلفي. لا يرمي استثناءات.
     */
    static boolean ensure(Context c, DepResolver.Sink sink) {
        try {
            if (isReady(c)) return true;
            if (!EnvManager.commandExists(c, "gcc")) return false;

            File src = inRoot(c, SRC_PATH);
            File so = inRoot(c, SO_PATH);
            File ver = inRoot(c, VER_PATH);
            if (src.getParentFile() != null) src.getParentFile().mkdirs();
            so.delete();
            ver.delete();
            try (FileOutputStream o = new FileOutputStream(src)) {
                o.write(SRC.getBytes("UTF-8"));
            }

            if (sink != null) sink.phase(L10n.t("phase_prepare_compat"));
            // تحقق ذاتي: لا تُعتمد المكتبة إلا إذا نجح تحميلها فعلاً في عملية بسيطة، وإلا تُحذف
            String cmd = "gcc -shared -fPIC -O2 -o " + SO_PATH + " " + SRC_PATH
                    + " && LD_PRELOAD=" + SO_PATH + " /bin/true"
                    + " && echo " + VERSION + " > " + VER_PATH
                    + " || rm -f " + SO_PATH;
            Process p = EnvManager.newProotProcess(c, cmd).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"))) {
                while (r.readLine() != null) { /* تجاهل المخرجات */ }
            }
            p.waitFor();
            boolean ok = isReady(c);
            if (sink != null) {
                sink.log(ok ? DepResolver.ok(L10n.t("ok_compat_prepared"))
                            : DepResolver.warn(L10n.t("warn_compat_failed")));
            }
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    /** سطر يُضاف بداية كل أمر داخل البيئة: يفعّل المكتبة فقط إن وُجدت (LD_PRELOAD داخل proot لا خارجه). */
    static String preamble() {
        // TMPDIR=/tmp: قد يرث proot متغيراً من أندرويد يشير لمسار غير موجود داخل البيئة فيفشل mktemp
        return "mkdir -p /tmp /var/tmp 2>/dev/null; chmod 1777 /tmp /var/tmp 2>/dev/null; export TMPDIR=/tmp; "
                + "[ -f " + SO_PATH + " ] && export LD_PRELOAD=" + SO_PATH + "; ";
    }
}
