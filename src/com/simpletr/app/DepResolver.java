package com.simpletr.app;

import android.content.Context;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * يكتشف الأدوات/المكتبات الناقصة (من نص السكربت قبل التشغيل ومن مخرجاته أثناءه) ويثبّتها تلقائياً
 * عبر apk (وpip لمكتبات بايثون) ثم يتيح إعادة التشغيل.
 */
final class DepResolver {
    private DepResolver() {}

    interface Sink {
        void log(String ansiText);
        void phase(String label);
        boolean cancelled();
    }

    /** ما تم رصده كناقص. */
    static final class Missing {
        final LinkedHashSet<String> cmds = new LinkedHashSet<>();
        final LinkedHashSet<String> pyMods = new LinkedHashSet<>();
        final LinkedHashSet<String> headers = new LinkedHashSet<>();
        final LinkedHashSet<String> apkPkgs = new LinkedHashSet<>();  // من التعليق @apk
        final LinkedHashSet<String> pipPkgs = new LinkedHashSet<>();  // من التعليق @pip
        final LinkedHashSet<String> npmPkgs = new LinkedHashSet<>();  // من التعليق @npm
        final LinkedHashSet<String> setupCmds = new LinkedHashSet<>(); // من التعليق @setup (أوامر تُنفَّذ مرة واحدة)

        boolean isEmpty() {
            return cmds.isEmpty() && pyMods.isEmpty() && headers.isEmpty() && apkPkgs.isEmpty() && pipPkgs.isEmpty()
                    && npmPkgs.isEmpty() && setupCmds.isEmpty();
        }
        void clear() {
            cmds.clear(); pyMods.clear(); headers.clear(); apkPkgs.clear(); pipPkgs.clear(); npmPkgs.clear(); setupCmds.clear();
        }
        int size() {
            return cmds.size() + pyMods.size() + headers.size() + apkPkgs.size() + pipPkgs.size()
                    + npmPkgs.size() + setupCmds.size();
        }
    }

    // ───────── خريطة الأمر ← حزمة Alpine ─────────
    private static final Map<String, String[]> PKG = new HashMap<>();
    static {
        put("ssh", "openssh-client"); put("scp", "openssh-client"); put("sftp", "openssh-client");
        put("ssh-keygen", "openssh-keygen"); put("ssh-copy-id", "openssh-client");
        put("ssh-keyscan", "openssh-client"); put("ssh-agent", "openssh-client"); put("ssh-add", "openssh-client");
        put("sshd", "openssh-server"); put("sshfs", "sshfs");
        put("nc", "netcat-openbsd"); put("netcat", "netcat-openbsd"); put("ncat", "nmap-ncat");
        put("ping", "iputils"); put("ping6", "iputils"); put("tracepath", "iputils");
        put("dig", "bind-tools"); put("nslookup", "bind-tools"); put("host", "bind-tools");
        put("ifconfig", "net-tools"); put("netstat", "net-tools"); put("route", "net-tools"); put("arp", "net-tools");
        put("ip", "iproute2"); put("ss", "iproute2");
        put("ps", "procps"); put("pkill", "procps"); put("pgrep", "procps"); put("free", "procps"); put("watch", "procps");
        put("top", "procps"); put("kill", "procps");
        put("python", "python3"); put("pip", "py3-pip"); put("pip3", "py3-pip");
        put("node", "nodejs"); put("nodejs", "nodejs"); put("npm", "npm"); put("npx", "npm"); put("yarn", "yarn");
        put("awk", "gawk"); put("gawk", "gawk"); put("timeout", "coreutils"); put("base64", "coreutils");
        put("column", "util-linux-misc", "util-linux"); put("hexdump", "util-linux-misc", "util-linux");
        put("xxd", "xxd"); put("7z", "7zip", "p7zip"); put("7za", "7zip", "p7zip"); put("7zr", "7zip", "p7zip");
        put("telnet", "busybox-extras"); put("ftp", "tnftp", "busybox-extras");
        put("convert", "imagemagick"); put("magick", "imagemagick"); put("sqlite3", "sqlite");
        put("g++", "g++"); put("cc", "gcc"); put("make", "make"); put("cmake", "cmake");
        put("rg", "ripgrep"); put("fd", "fd"); put("bat", "bat"); put("lolcat", "lolcat");
        put("mysql", "mariadb-client"); put("psql", "postgresql-client"); put("redis-cli", "redis");
        put("youtube-dl", "yt-dlp"); put("yt-dlp", "yt-dlp"); put("ffmpeg", "ffmpeg");
        put("gpg", "gnupg"); put("gpg2", "gnupg"); put("dos2unix", "dos2unix");
        put("tcpdump", "tcpdump"); put("traceroute", "traceroute"); put("whois", "whois");
        put("hydra", "hydra"); put("masscan", "masscan"); put("nmap", "nmap"); put("sshpass", "sshpass");
        put("socat", "socat"); put("jq", "jq"); put("git", "git"); put("curl", "curl"); put("wget", "wget");
        put("rsync", "rsync"); put("openssl", "openssl"); put("expect", "expect"); put("tmux", "tmux");
        put("figlet", "figlet"); put("zip", "zip"); put("unzip", "unzip"); put("nano", "nano"); put("vim", "vim");
        put("php", "php83", "php"); put("ruby", "ruby"); put("perl", "perl"); put("lsof", "lsof"); put("htop", "htop");
        put("mtr", "mtr"); put("iperf3", "iperf3"); put("tree", "tree"); put("file", "file"); put("bc", "bc");
        put("aria2c", "aria2"); put("john", "john"); put("hashcat", "hashcat"); put("proxychains", "proxychains-ng");
        put("proxychains4", "proxychains-ng"); put("tor", "tor"); put("sudo", "sudo"); put("screen", "screen");
        put("go", "go"); put("java", "openjdk17-jre", "openjdk17"); put("javac", "openjdk17");
    }

    private static void put(String cmd, String... pkgs) {
        PKG.put(cmd, pkgs);
    }

    /** أدوات يُفحص وجودها مسبقاً من نص السكربت (كلمات عامة مثل file/host/route تُترك للكشف أثناء التشغيل). */
    private static final Set<String> PREFLIGHT = new HashSet<>(Arrays.asList(
            "sshpass", "ssh", "scp", "sftp", "ssh-keygen", "nmap", "ncat", "nc", "netcat", "curl", "wget", "git", "jq",
            "rsync", "openssl", "socat", "telnet", "ftp", "tcpdump", "traceroute", "whois", "dig", "nslookup", "hydra",
            "masscan", "ifconfig", "netstat", "expect", "tmux", "figlet", "zip", "unzip", "nano", "vim", "php", "ruby",
            "perl", "node", "npm", "ping", "lsof", "htop", "mtr", "iperf3", "ffmpeg", "sqlite3", "tor", "proxychains4"));

    private static final Set<String> STOP = new HashSet<>(Arrays.asList(
            "file", "files", "config", "argument", "arguments", "parameter", "value", "key", "password", "host", "ip",
            "target", "input", "dependency", "dependencies", "package", "packages", "tool", "tools", "command", "module",
            "arg", "args", "path", "directory", "folder", "name", "user", "username", "port", "url", "data", "option",
            "options", "token", "version", "permission", "permissions", "root", "internet", "network", "connection",
            "response", "output", "result", "list", "wordlist", "interface", "device", "variable", "env", "api", "the",
            "a", "an", "it", "this", "that", "some", "all", "any", "required", "optional", "of", "and", "or", "is", "not",
            "to", "in", "on", "for", "by", "at", "with", "from", "be", "as", "if", "first", "again", "now", "then",
            "sudo", "bash", "sh", "error", "failed", "failure", "found", "missing", "installed", "install", "dependencies:"));

    // ───────── الكشف من المخرجات ─────────
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;?]*[ -/]*[@-~]|\u001B\\][^\u0007]*\u0007");
    private static final Pattern P_NAME_MISSING = Pattern.compile(
            "['\"`]?([A-Za-z0-9][A-Za-z0-9._+-]{1,40})['\"`]?\\s+(?:is\\s+|was\\s+)?(?:missing|not\\s+found|not\\s+installed|is\\s+required|required)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern P_MISSING_NAME = Pattern.compile(
            "\\b(?:missing|install|requires?|needs?|lacking)(?:\\s+(?:dependency|command|package|tool|binary|program))?\\s*[:\\-]?\\s+['\"`]?([A-Za-z0-9][A-Za-z0-9._+-]{1,40})['\"`]?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern P_CMD_NOT_FOUND = Pattern.compile(
            "(?:^|[:\\s])([A-Za-z0-9][A-Za-z0-9._+-]{0,40}):\\s+(?:command\\s+)?not\\s+found\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern P_PYMOD = Pattern.compile("No module named ['\"]?([A-Za-z0-9_.]+)['\"]?");
    private static final Pattern P_HEADER = Pattern.compile("fatal error:\\s+([\\w./+-]+\\.h(?:pp)?):\\s+No such file");

    /** يحلّل سطراً واحداً من المخرجات ويضيف أي نقص إلى out. */
    static void detect(String rawLine, Missing out) {
        if (rawLine == null) return;
        String line = ANSI.matcher(rawLine).replaceAll("").replace("\r", "").trim();
        if (line.isEmpty() || line.length() > 300) return;

        Matcher m = P_PYMOD.matcher(line);
        if (m.find()) {
            String mod = m.group(1);
            int dot = mod.indexOf('.');
            out.pyMods.add(dot > 0 ? mod.substring(0, dot) : mod);
            return;
        }
        m = P_HEADER.matcher(line);
        if (m.find()) { out.headers.add(m.group(1)); return; }

        m = P_CMD_NOT_FOUND.matcher(line);
        while (m.find()) addCmd(out, m.group(1));
        m = P_NAME_MISSING.matcher(line);
        while (m.find()) addCmd(out, m.group(1));
        m = P_MISSING_NAME.matcher(line);
        while (m.find()) addCmd(out, m.group(1));
    }

    private static void addCmd(Missing out, String raw) {
        if (raw == null) return;
        String n = raw.toLowerCase(Locale.ROOT);
        if (n.length() < 2 || STOP.contains(n)) return;
        if (!n.matches("[a-z0-9][a-z0-9._+-]*")) return;
        if (n.startsWith("-") || n.matches("\\d+")) return;
        out.cmds.add(n);
    }

    // ───────── الفحص المسبق لنص السكربت ─────────
    // التعليقات المدعومة (في أول 200 سطر، بأي لغة تعليق: # أو // أو /* */):
    //   @require / @need / @tools / @cmd : أوامر (يُحوَّل اسم الأمر إلى حزمة تلقائياً)
    //   @apk / @pkg                     : حزم Alpine بأسمائها
    //   @pip / @py                      : مكتبات بايثون
    //   @npm                            : حزم npm العامة
    //   @setup                          : أمر شل يُنفَّذ مرة واحدة فقط (يُحفظ له ختم)
    private static final Pattern P_DIRECTIVE = Pattern.compile(
            "^\\s*(?:#+|//+|/\\*+|\\*)\\s*@(requires?|needs?|tools|cmds?|apk|pkgs?|pip|py|npm|setup)\\b\\s*[:=]?\\s*(.*?)\\s*(?:\\*/)?\\s*$",
            Pattern.CASE_INSENSITIVE);

    private static final String ITEM_OK = "[A-Za-z0-9][A-Za-z0-9._+=<>~\\[\\]-]*";
    private static final String NPM_ITEM_OK = "[@A-Za-z0-9][@A-Za-z0-9._+/=<>~^-]*";

    /** يقرأ تعليقات الترويسة مثل:  # @require: sshpass nmap   |   # @apk: openssh-client   |   # @pip: requests */
    private static void directives(Context c, File script, Missing out) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(script), "UTF-8"))) {
            String ln;
            int n = 0;
            while ((ln = r.readLine()) != null && n++ < 200) {
                Matcher m = P_DIRECTIVE.matcher(ln);
                if (!m.matches()) continue;
                String kind = m.group(1).toLowerCase(Locale.ROOT);
                String rest = m.group(2);
                if (kind.equals("setup")) {
                    if (!rest.isEmpty() && !setupDone(c, rest)) out.setupCmds.add(rest);
                    continue;
                }
                for (String item : rest.split("[,\\s]+")) {
                    if (item.isEmpty()) continue;
                    if (kind.equals("npm")) {
                        if (item.matches(NPM_ITEM_OK)) out.npmPkgs.add(item);
                    } else if (!item.matches(ITEM_OK)) {
                        continue;
                    } else if (kind.equals("apk") || kind.startsWith("pkg")) {
                        if (!EnvManager.isPkgInstalled(c, item.replaceAll("[=<>~].*$", ""))) out.apkPkgs.add(item);
                    } else if (kind.equals("pip") || kind.equals("py")) {
                        out.pipPkgs.add(item);
                    } else {
                        String cmd = item.toLowerCase(Locale.ROOT);
                        if (!EnvManager.commandExists(c, cmd)) out.cmds.add(cmd);
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    // ختم تنفيذ @setup: ملف داخل البيئة اسمه بصمة الأمر، فلا يُعاد التنفيذ ما دامت البيئة قائمة
    private static File setupStamp(Context c, String cmd) {
        String h;
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-1").digest(cmd.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            h = sb.toString();
        } catch (Exception e) {
            h = Integer.toHexString(cmd.hashCode());
        }
        return new File(EnvManager.rootfsDir(c), "root/.simpletr/setup/" + h);
    }

    private static boolean setupDone(Context c, String cmd) {
        return setupStamp(c, cmd).exists();
    }

    private static String npmBase(String spec) {
        int at = spec.indexOf('@', spec.startsWith("@") ? 1 : 0);
        return at > 0 ? spec.substring(0, at) : spec;
    }

    static void preflight(Context c, File script, Missing out) {
        directives(c, script, out);
        String lower = script.getName().toLowerCase(Locale.ROOT);
        if (!(lower.endsWith(".sh") || lower.endsWith(".bash") || lower.endsWith(".py"))) return;
        if (script.length() > 2L * 1024 * 1024) return;
        try {
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(script), "UTF-8"))) {
                String ln;
                while ((ln = r.readLine()) != null) {
                    String t = ln.trim();
                    if (t.startsWith("#") && !t.startsWith("#!")) continue;
                    sb.append(ln).append('\n');
                }
            }
            Matcher m = Pattern.compile("(?<![A-Za-z0-9_./-])([A-Za-z0-9][A-Za-z0-9._+-]*)(?![A-Za-z0-9_])").matcher(sb);
            Set<String> seen = new HashSet<>();
            while (m.find()) {
                String tok = m.group(1);
                if (!PREFLIGHT.contains(tok) || !seen.add(tok)) continue;
                if (!EnvManager.commandExists(c, tok)) out.cmds.add(tok);
            }
        } catch (Exception ignored) {}
    }

    // ───────── التثبيت ─────────
    private static final Map<String, String> PIP_NAMES = new HashMap<>();
    static {
        PIP_NAMES.put("cv2", "opencv-python-headless"); PIP_NAMES.put("yaml", "pyyaml"); PIP_NAMES.put("PIL", "pillow");
        PIP_NAMES.put("bs4", "beautifulsoup4"); PIP_NAMES.put("sklearn", "scikit-learn"); PIP_NAMES.put("Crypto", "pycryptodome");
        PIP_NAMES.put("serial", "pyserial"); PIP_NAMES.put("dotenv", "python-dotenv"); PIP_NAMES.put("dns", "dnspython");
        PIP_NAMES.put("OpenSSL", "pyopenssl"); PIP_NAMES.put("nacl", "pynacl"); PIP_NAMES.put("telegram", "python-telegram-bot");
        PIP_NAMES.put("socks", "pysocks"); PIP_NAMES.put("magic", "python-magic"); PIP_NAMES.put("attr", "attrs");
    }

    private static final Set<String> STDLIB = new HashSet<>(Arrays.asList(
            "os", "sys", "re", "json", "time", "math", "random", "socket", "subprocess", "threading", "typing"));

    /** يثبّت كل ما هو ناقص. يعيد true إن تحسّن شيء (تم تثبيت واحد على الأقل). */
    static boolean install(Context c, Missing miss, Sink sink) {
        boolean any = false;

        // 1) الأوامر: دفعة واحدة أولاً (جلب فهرس واحد) ثم المحاولات الفردية
        List<String> todo = new ArrayList<>();
        for (String cmd : miss.cmds) if (!EnvManager.commandExists(c, cmd)) todo.add(cmd);
        if (!todo.isEmpty()) {
            LinkedHashSet<String> first = new LinkedHashSet<>();
            for (String cmd : todo) first.add(candidates(cmd).get(0));
            sink.phase(L10n.t("phase_install_prefix") + join(todo));
            sink.log(info(L10n.t("info_missing_tools_prefix") + join(todo)));
            apk(c, new ArrayList<>(first), sink, true);
            for (String cmd : todo) {
                if (sink.cancelled()) return any;
                boolean done = EnvManager.commandExists(c, cmd);
                List<String> cands = candidates(cmd);
                for (int i = 0; i < cands.size() && !done && !sink.cancelled(); i++) {
                    if (first.contains(cands.get(i))) continue; // جُرّبت ضمن الدفعة
                    sink.phase(L10n.t("phase_install_prefix") + cmd);
                    apk(c, java.util.Collections.singletonList(cands.get(i)), sink, true);
                    done = EnvManager.commandExists(c, cmd);
                }
                if (done) { sink.log(ok(L10n.t("ok_installed_prefix") + cmd)); any = true; }
                else if (!sink.cancelled()) sink.log(warn(L10n.t("warn_pkg_not_found_prefix") + cmd));
            }
        }

        // 1b) حزم apk صريحة من @apk
        if (!miss.apkPkgs.isEmpty() && !sink.cancelled()) {
            sink.phase(L10n.t("phase_install_pkgs"));
            sink.log(info(L10n.t("info_pkgs_required_prefix") + join(miss.apkPkgs)));
            if (apk(c, new ArrayList<>(miss.apkPkgs), sink, false) == 0) { sink.log(ok(L10n.t("ok_pkgs_installed"))); any = true; }
            else {
                for (String pk : miss.apkPkgs) {
                    if (sink.cancelled()) return any;
                    if (EnvManager.isPkgInstalled(c, pk)) continue;
                    if (apk(c, java.util.Collections.singletonList(pk), sink, true) == 0) any = true;
                    else sink.log(warn(L10n.t("warn_pkg_install_failed_prefix") + pk));
                }
            }
        }

        // 1c) مكتبات pip صريحة من @pip (يُفحص المثبّت منها أولاً)
        if (!miss.pipPkgs.isEmpty() && !sink.cancelled()) {
            if (!EnvManager.commandExists(c, "pip3")) apk(c, java.util.Collections.singletonList("py3-pip"), sink, true);
            List<String> need = new ArrayList<>();
            for (String spec : miss.pipPkgs) {
                String base = spec.replaceAll("[=<>~\\[].*$", "");
                int code = shell(c, "python3 -c 'import importlib.metadata as m,sys; m.version(sys.argv[1])' "
                        + quote(base) + " >/dev/null 2>&1", sink, true);
                if (code != 0) need.add(spec);
            }
            if (!need.isEmpty()) {
                sink.phase(L10n.t("phase_install_pip"));
                sink.log(info(L10n.t("info_pip_required_prefix") + join(need)));
                StringBuilder cmd = new StringBuilder("pip3 install --break-system-packages --no-cache-dir");
                for (String n : need) cmd.append(' ').append(quote(n));
                if (shell(c, cmd.toString(), sink) == 0) { sink.log(ok(L10n.t("ok_pip_installed"))); any = true; }
                else sink.log(warn(L10n.t("warn_pip_failed")));
            }
        }

        // 1d) حزم npm العامة من @npm
        if (!miss.npmPkgs.isEmpty() && !sink.cancelled()) {
            if (!EnvManager.commandExists(c, "npm")) apk(c, java.util.Collections.singletonList("npm"), sink, true);
            List<String> need = new ArrayList<>();
            for (String spec : miss.npmPkgs) {
                int code = shell(c, "npm ls -g --depth=0 " + quote(npmBase(spec)) + " >/dev/null 2>&1", sink, true);
                if (code != 0) need.add(spec);
            }
            if (!need.isEmpty()) {
                sink.phase(L10n.t("phase_install_npm"));
                sink.log(info(L10n.t("info_npm_required_prefix") + join(need)));
                StringBuilder cmd = new StringBuilder("npm install -g --no-fund --no-audit");
                for (String n : need) cmd.append(' ').append(quote(n));
                if (shell(c, cmd.toString(), sink) == 0) { sink.log(ok(L10n.t("ok_npm_installed"))); any = true; }
                else sink.log(warn(L10n.t("warn_npm_failed")));
            }
        }

        // 1e) أوامر @setup: تُنفَّذ مرة واحدة ويُحفظ ختم عند النجاح
        for (String sc : miss.setupCmds) {
            if (sink.cancelled()) return any;
            sink.phase(L10n.t("phase_setup"));
            sink.log(info(L10n.t("info_setup_exec_prefix") + sc));
            if (shell(c, sc, sink) == 0) {
                try {
                    File st = setupStamp(c, sc);
                    if (st.getParentFile() != null) st.getParentFile().mkdirs();
                    st.createNewFile();
                } catch (Exception ignored) {}
                sink.log(ok(L10n.t("ok_setup_done")));
                any = true;
            } else {
                sink.log(warn(L10n.t("warn_setup_cmd_failed_prefix") + sc));
            }
        }

        // 2) ترويسات C
        for (String h : miss.headers) {
            if (sink.cancelled()) return any;
            String stem = h;
            int slash = stem.indexOf('/');
            if (slash > 0) stem = stem.substring(0, slash);
            else if (stem.contains(".")) stem = stem.substring(0, stem.lastIndexOf('.'));
            String pkg = stem.startsWith("linux") ? "linux-headers" : stem.replace('_', '-') + "-dev";
            sink.phase(L10n.t("phase_install_prefix") + pkg);
            if (apk(c, java.util.Collections.singletonList(pkg), sink, true) == 0) any = true;
        }

        // 3) مكتبات بايثون
        for (String mod : miss.pyMods) {
            if (sink.cancelled()) return any;
            if (STDLIB.contains(mod)) continue;
            sink.phase(L10n.t("phase_install_prefix") + mod);
            String apkName = "py3-" + mod.toLowerCase(Locale.ROOT).replace('_', '-');
            sink.log(info(L10n.t("info_py_lib_missing_prefix") + mod));
            if (apk(c, java.util.Collections.singletonList(apkName), sink, false) == 0) {
                sink.log(ok(L10n.t("ok_installed_prefix") + apkName));
                any = true;
                continue;
            }
            if (!EnvManager.commandExists(c, "pip3")) apk(c, java.util.Collections.singletonList("py3-pip"), sink, false);
            String pipName = PIP_NAMES.containsKey(mod) ? PIP_NAMES.get(mod) : mod;
            int code = shell(c, "pip3 install --break-system-packages --no-cache-dir " + quote(pipName), sink);
            if (code == 0) { sink.log(ok(L10n.t("ok_installed_prefix") + pipName + L10n.t("ok_installed_via_pip_suffix"))); any = true; }
            else sink.log(warn(L10n.t("warn_py_lib_failed_prefix") + mod));
        }
        return any;
    }

    private static List<String> candidates(String cmd) {
        List<String> l = new ArrayList<>();
        String[] mapped = PKG.get(cmd);
        if (mapped != null) l.addAll(Arrays.asList(mapped));
        if (!l.contains(cmd)) l.add(cmd);
        l.add("cmd:" + cmd);
        return l;
    }

    private static int apk(Context c, List<String> pkgs, Sink sink, boolean quietFail) {
        StringBuilder sb = new StringBuilder("apk add --no-cache");
        for (String p : pkgs) sb.append(' ').append(quote(p));
        return shell(c, sb.toString(), sink, quietFail);
    }

    private static int shell(Context c, String cmd, Sink sink) {
        return shell(c, cmd, sink, false);
    }

    private static int shell(Context c, String cmd, Sink sink, boolean quietFail) {
        Process p = null;
        int code = -1;
        List<String> tail = new ArrayList<>();
        try {
            p = EnvManager.newProotProcess(c, cmd).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (sink.cancelled()) { EnvManager.killProcessTree(p); break; }
                    String t = line.trim();
                    if (t.isEmpty() || EnvManager.isNoisySystemLine(line)) continue;
                    tail.add(t);
                    if (tail.size() > 6) tail.remove(0);
                    if (t.startsWith("(") && t.contains("Installing ")) {
                        sink.log("\u001B[90m   " + t + "\u001B[0m\n");
                    } else if (t.startsWith("ERROR") || t.contains("error") || t.contains("Error")) {
                        if (!quietFail) sink.log("\u001B[90m   " + t + "\u001B[0m\n");
                    }
                }
            }
            code = p.waitFor();
        } catch (Exception e) {
            code = -1;
        } finally {
            if (p != null) EnvManager.killProcessTree(p);
        }
        return code;
    }

    private static String quote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static String join(java.util.Collection<String> c) {
        StringBuilder sb = new StringBuilder();
        for (String s : c) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(s);
        }
        return sb.toString();
    }

    static String info(String s) { return "\u001B[1;36m[*]\u001B[0m " + s + "\n"; }
    static String ok(String s) { return "\u001B[1;32m[+]\u001B[0m " + s + "\n"; }
    static String warn(String s) { return "\u001B[1;33m[!]\u001B[0m " + s + "\n"; }
}
