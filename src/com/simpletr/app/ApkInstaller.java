package com.simpletr.app;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * يفك حزمة Alpine ‎.apk‎ داخل rootfs مباشرة (دون تشغيل apk/proot)، ويعيد سجلها بصيغة قاعدة بيانات apk.
 *
 * ملف ‎.apk‎ = عدة أجزاء gzip متتالية: توقيع، ثم control (ملف ‎.PKGINFO‎ والسكربتات)، ثم data (الملفات الفعلية).
 * تُقرأ كلها كتيار tar واحد. السكربتات لا تُنفَّذ.
 */
final class ApkInstaller {
    private ApkInstaller() {}

    interface CancelCheck {
        void check();
    }

    static String install(File apk, File rootfs, CancelCheck cc) throws Exception {
        Map<String, List<String>> info = new LinkedHashMap<>();
        LinkedHashMap<String, List<String>> dirs = new LinkedHashMap<>();
        List<String[]> symlinks = new ArrayList<>();
        List<String[]> hardlinks = new ArrayList<>();
        long infoSize = 0;

        try (InputStream raw = new BufferedInputStream(new FileInputStream(apk), 65536);
             GZIPInputStream in = new GZIPInputStream(raw, 65536)) {
            byte[] h = new byte[512];
            byte[] buf = new byte[65536];
            String paxPath = null, paxLink = null, longName = null, longLink = null;

            while (true) {
                cc.check();
                int r = readFully(in, h, 512);
                if (r < 512) break;
                if (isZero(h)) continue;

                long size = parseSize(h);
                byte type = h[156];

                if (type == 'x' || type == 'g') {
                    byte[] data = readBytes(in, size);
                    skip(in, pad(size));
                    if (type == 'x') {
                        String[] pl = parsePax(data);
                        if (pl[0] != null) paxPath = pl[0];
                        if (pl[1] != null) paxLink = pl[1];
                    }
                    continue;
                }
                if (type == 'L' || type == 'K') {
                    byte[] data = readBytes(in, size);
                    skip(in, pad(size));
                    String s = cstr(data);
                    if (type == 'L') longName = s; else longLink = s;
                    continue;
                }

                String name = cstr(h, 0, 100);
                if ("ustar".equals(cstr(h, 257, 5))) {
                    String prefix = cstr(h, 345, 155);
                    if (!prefix.isEmpty()) name = prefix + "/" + name;
                }
                String link = cstr(h, 157, 100);
                if (paxPath != null) name = paxPath;
                else if (longName != null) name = longName;
                if (paxLink != null) link = paxLink;
                else if (longLink != null) link = longLink;
                paxPath = paxLink = longName = longLink = null;

                name = normalize(name);
                if (name.isEmpty()) {
                    skip(in, size + pad(size));
                    continue;
                }

                // ملفات التعريف (.PKGINFO, .SIGN.*, .post-install ...): لا تُستخرج
                if (name.charAt(0) == '.' && name.indexOf('/') < 0) {
                    if (".PKGINFO".equals(name)) {
                        byte[] data = readBytes(in, size);
                        skip(in, pad(size));
                        infoSize = size;
                        parsePkgInfo(new String(data, StandardCharsets.UTF_8), info);
                    } else {
                        skip(in, size + pad(size));
                    }
                    continue;
                }

                if (unsafe(name)) {
                    skip(in, size + pad(size));
                    continue;
                }

                int mode = (int) parseOctal(h, 100, 8);
                File out = new File(rootfs, name);

                if (type == '5') {
                    if (!out.isDirectory()) {
                        if (isLinkOrFile(out)) out.delete();
                        out.mkdirs();
                    }
                    setPerm(out, mode, true);
                    if (!dirs.containsKey(name)) dirs.put(name, new ArrayList<String>());
                    skip(in, size + pad(size));
                } else if (type == '2') {
                    symlinks.add(new String[]{name, link});
                    addEntry(dirs, name);
                    skip(in, size + pad(size));
                } else if (type == '1') {
                    hardlinks.add(new String[]{name, normalize(link)});
                    addEntry(dirs, name);
                    skip(in, size + pad(size));
                } else if (type == '0' || type == 0 || type == '7') {
                    File parent = out.getParentFile();
                    if (parent != null && !parent.isDirectory()) parent.mkdirs();
                    if (out.isDirectory()) {
                        skip(in, size + pad(size));
                        continue;
                    }
                    if (isLinkOrFile(out)) out.delete();
                    long remaining = size;
                    try (OutputStream fos = new FileOutputStream(out)) {
                        while (remaining > 0) {
                            int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
                            if (n <= 0) throw new IOException(L10n.t("err_pkg_truncated") + apk.getName());
                            fos.write(buf, 0, n);
                            remaining -= n;
                        }
                    }
                    skip(in, pad(size));
                    setPerm(out, mode, false);
                    addEntry(dirs, name);
                } else {
                    // أجهزة/FIFO: لا حاجة لها
                    skip(in, size + pad(size));
                }
            }
        }

        for (String[] pair : hardlinks) {
            File out = new File(rootfs, pair[0]);
            File target = new File(rootfs, pair[1]);
            File parent = out.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            if (isLinkOrFile(out)) out.delete();
            if (!target.exists()) continue;
            boolean linked = false;
            try {
                android.system.Os.link(target.getAbsolutePath(), out.getAbsolutePath());
                linked = out.exists();
            } catch (Throwable ignored) {}
            if (!linked) {
                copy(target, out);
                out.setExecutable(target.canExecute(), false);
            }
        }

        for (String[] pair : symlinks) {
            File out = new File(rootfs, pair[0]);
            File parent = out.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            if (isLinkOrFile(out)) out.delete();
            boolean created = false;
            try {
                android.system.Os.symlink(pair[1], out.getAbsolutePath());
                created = isLinkOrFile(out);
            } catch (Throwable ignored) {}
            if (!created) {
                // نسخ الهدف إن تعذر إنشاء الرابط (نادر)
                File target = pair[1].startsWith("/")
                        ? new File(rootfs, pair[1].substring(1))
                        : new File(parent, pair[1]);
                if (target.isFile()) {
                    copy(target, out);
                    out.setExecutable(target.canExecute(), false);
                }
            }
        }

        return buildDbBlock(apk, info, infoSize, dirs);
    }

    // ------------------------------------------------------------------ قاعدة بيانات apk

    private static String first(Map<String, List<String>> info, String key) {
        List<String> l = info.get(key);
        return (l == null || l.isEmpty()) ? "" : l.get(0);
    }

    private static String joined(Map<String, List<String>> info, String key) {
        List<String> l = info.get(key);
        if (l == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String s : l) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(s);
        }
        return sb.toString();
    }

    private static void line(StringBuilder sb, char k, String v) {
        if (v != null && !v.isEmpty()) sb.append(k).append(':').append(v).append('\n');
    }

    private static String buildDbBlock(File apk, Map<String, List<String>> info, long infoSize,
                                       LinkedHashMap<String, List<String>> dirs) throws Exception {
        String name = first(info, "pkgname");
        String ver = first(info, "pkgver");
        if (name.isEmpty() || ver.isEmpty()) {
            throw new IOException(L10n.t("err_pkg_incomplete") + apk.getName());
        }
        StringBuilder sb = new StringBuilder();
        // معرّف فريد لكل حزمة (بصيغة C:Q1<base64 sha1>)؛ يُستعمل للتمييز فقط
        byte[] sha = MessageDigest.getInstance("SHA-1").digest((name + "-" + ver).getBytes(StandardCharsets.UTF_8));
        sb.append("C:Q1").append(base64(sha)).append('\n');
        line(sb, 'P', name);
        line(sb, 'V', ver);
        line(sb, 'A', first(info, "arch"));
        line(sb, 'S', String.valueOf(apk.length()));
        line(sb, 'I', first(info, "size").isEmpty() ? String.valueOf(infoSize) : first(info, "size"));
        line(sb, 'T', first(info, "pkgdesc"));
        line(sb, 'U', first(info, "url"));
        line(sb, 'L', first(info, "license"));
        line(sb, 'o', first(info, "origin"));
        line(sb, 'm', first(info, "maintainer"));
        line(sb, 't', first(info, "builddate"));
        line(sb, 'c', first(info, "commit"));
        line(sb, 'k', first(info, "provider_priority"));
        line(sb, 'D', joined(info, "depend"));
        line(sb, 'p', joined(info, "provides"));
        line(sb, 'i', joined(info, "install_if"));
        for (Map.Entry<String, List<String>> e : dirs.entrySet()) {
            sb.append("F:").append(e.getKey()).append('\n');
            for (String f : e.getValue()) sb.append("R:").append(f).append('\n');
        }
        sb.append('\n');
        return sb.toString();
    }

    private static final char[] B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    private static String base64(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < d.length; i += 3) {
            int b0 = d[i] & 0xff;
            int b1 = i + 1 < d.length ? d[i + 1] & 0xff : 0;
            int b2 = i + 2 < d.length ? d[i + 2] & 0xff : 0;
            sb.append(B64[b0 >> 2]);
            sb.append(B64[((b0 & 3) << 4) | (b1 >> 4)]);
            sb.append(i + 1 < d.length ? B64[((b1 & 15) << 2) | (b2 >> 6)] : '=');
            sb.append(i + 2 < d.length ? B64[b2 & 63] : '=');
        }
        return sb.toString();
    }

    private static void addEntry(LinkedHashMap<String, List<String>> dirs, String path) {
        int i = path.lastIndexOf('/');
        String dir = i < 0 ? "" : path.substring(0, i);
        String base = i < 0 ? path : path.substring(i + 1);
        List<String> l = dirs.get(dir);
        if (l == null) {
            l = new ArrayList<>();
            dirs.put(dir, l);
        }
        l.add(base);
    }

    private static void parsePkgInfo(String text, Map<String, List<String>> info) {
        for (String raw : text.split("\n")) {
            String l = raw.trim();
            if (l.isEmpty() || l.charAt(0) == '#') continue;
            int eq = l.indexOf(" = ");
            if (eq < 0) continue;
            String k = l.substring(0, eq).trim();
            String v = l.substring(eq + 3).trim();
            List<String> list = info.get(k);
            if (list == null) {
                list = new ArrayList<>();
                info.put(k, list);
            }
            list.add(v);
        }
    }

    // ------------------------------------------------------------------ أدوات tar

    private static String normalize(String n) {
        if (n == null) return "";
        while (n.startsWith("./")) n = n.substring(2);
        while (n.startsWith("/")) n = n.substring(1);
        while (n.endsWith("/")) n = n.substring(0, n.length() - 1);
        return n;
    }

    private static boolean unsafe(String name) {
        for (String seg : name.split("/")) {
            if (seg.equals("..")) return true;
        }
        return false;
    }

    private static boolean isLinkOrFile(File f) {
        if (f.exists()) return true;
        try {
            return android.system.Os.lstat(f.getAbsolutePath()) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setPerm(File f, int mode, boolean dir) {
        try {
            android.system.Os.chmod(f.getAbsolutePath(), (mode & 07777) | (dir ? 0700 : 0600));
        } catch (Throwable t) {
            f.setReadable(true, false);
            f.setWritable(true, true);
            if (dir || (mode & 0111) != 0) f.setExecutable(true, false);
        }
    }

    private static void copy(File src, File dst) throws IOException {
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
    }

    private static long pad(long size) {
        return (512 - (size % 512)) % 512;
    }

    private static boolean isZero(byte[] b) {
        for (byte v : b) if (v != 0) return false;
        return true;
    }

    private static int readFully(InputStream in, byte[] b, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int r = in.read(b, total, len - total);
            if (r < 0) break;
            total += r;
        }
        return total;
    }

    private static byte[] readBytes(InputStream in, long size) throws IOException {
        if (size > 4 * 1024 * 1024) throw new IOException(L10n.t("err_header_big"));
        byte[] d = new byte[(int) size];
        int r = readFully(in, d, d.length);
        if (r < d.length) throw new IOException(L10n.t("err_pkg_truncated_plain"));
        return d;
    }

    private static void skip(InputStream in, long n) throws IOException {
        byte[] sink = null;
        while (n > 0) {
            long s = in.skip(n);
            if (s <= 0) {
                if (sink == null) sink = new byte[8192];
                int r = in.read(sink, 0, (int) Math.min(sink.length, n));
                if (r < 0) break;
                s = r;
            }
            n -= s;
        }
    }

    private static String cstr(byte[] b) {
        return cstr(b, 0, b.length);
    }

    private static String cstr(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8);
    }

    private static long parseOctal(byte[] b, int off, int len) {
        long v = 0;
        for (int i = off; i < off + len; i++) {
            byte c = b[i];
            if (c == 0 || c == ' ') continue;
            if (c >= '0' && c <= '7') v = (v << 3) + (c - '0');
            else break;
        }
        return v;
    }

    private static long parseSize(byte[] h) {
        if ((h[124] & 0x80) != 0) {
            long v = 0;
            for (int i = 125; i < 136; i++) v = (v << 8) | (h[i] & 0xff);
            return v;
        }
        return parseOctal(h, 124, 12);
    }

    /** يقرأ سجلات PAX بصيغة "len key=value\n" ويعيد {path, linkpath}. */
    private static String[] parsePax(byte[] data) {
        String path = null, link = null;
        int pos = 0;
        while (pos < data.length) {
            int sp = pos;
            while (sp < data.length && data[sp] != ' ') sp++;
            if (sp >= data.length) break;
            int len;
            try {
                len = Integer.parseInt(new String(data, pos, sp - pos, StandardCharsets.US_ASCII));
            } catch (NumberFormatException e) {
                break;
            }
            if (len <= 0 || pos + len > data.length) break;
            String rec = new String(data, sp + 1, pos + len - sp - 2, StandardCharsets.UTF_8);
            int eq = rec.indexOf('=');
            if (eq > 0) {
                String k = rec.substring(0, eq);
                String v = rec.substring(eq + 1);
                if (k.equals("path")) path = v;
                else if (k.equals("linkpath")) link = v;
            }
            pos += len;
        }
        return new String[]{path, link};
    }
}
