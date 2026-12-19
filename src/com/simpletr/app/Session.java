package com.simpletr.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * جلسة تشغيل سكربت واحدة. تعيش في الذاكرة بمعزل عن أي شاشة، فتستمر العملية بالعمل
 * حتى لو غادر المستخدم شاشة التشغيل أو التطبيق، ويستطيع الرجوع لها لاحقاً.
 */
final class Session implements DepResolver.Sink {
    interface Listener {
        /** وصل مخرجات جديدة (على الخيط الرئيسي، مع تقليل التكرار). */
        void onOutput(Session s);
        /** تغيّرت الحالة: بدء/انتهاء/مرحلة (على الخيط الرئيسي). */
        void onState(Session s);
    }

    static final int IDLE = 0, RUNNING = 1, DONE = 2;
    private static final int MAX_CHARS = 120000;
    private static final int MAX_AUTO_RETRIES = 3;

    final int id;
    final File script;
    final int instance;
    final long created = System.currentTimeMillis();
    final AnsiBuffer ansi = new AnsiBuffer(MAX_CHARS);

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean outPending = new AtomicBoolean(false);
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final SharedPreferences prefs;

    volatile Listener listener;
    volatile int state = IDLE;
    volatile int exitCode = -1;
    volatile boolean stopRequested;
    volatile long startedAt;
    volatile long endedAt;
    volatile String phaseLabel = "";
    volatile int cols = 80, rows = 30;

    private volatile Process proc;
    private volatile boolean usePty;
    private volatile boolean selfEcho;
    private volatile int outChars;
    private volatile int runSeq;
    private volatile Thread lastThread;

    // تنقية سطر المخرجات الحالي (إخفاء رسائل proot الداخلية فقط)
    private final StringBuilder lineAcc = new StringBuilder();
    private int lineEmitted = 0;
    // ذيل المخرجات الخام لعرض آخر سطر في لوحة الجلسات
    private final StringBuilder tail = new StringBuilder();

    private static final String SSHPASS_SHIM = ""
            + "#!/bin/sh\n"
            + "# simpleTR: غلاف sshpass. إن قُتل sshpass الأصلي بـ \"Bad system call\" (159) نستخدم SSH_ASKPASS بدل الطرفية الوهمية.\n"
            + "/usr/bin/sshpass \"$@\"\n"
            + "rc=$?\n"
            + "[ \"$rc\" -ne 159 ] && exit \"$rc\"\n"
            + "pass=\"\"\n"
            + "while [ $# -gt 0 ]; do\n"
            + "  case \"$1\" in\n"
            + "    -p) pass=\"$2\"; shift 2;;\n"
            + "    -p*) pass=\"${1#-p}\"; shift;;\n"
            + "    -e) pass=\"$SSHPASS\"; shift;;\n"
            + "    -f) pass=\"$(head -n1 \"$2\")\"; shift 2;;\n"
            + "    -P) shift 2;;\n"
            + "    -v|-d) shift;;\n"
            + "    --) shift; break;;\n"
            + "    -*) shift;;\n"
            + "    *) break;;\n"
            + "  esac\n"
            + "done\n"
            + "ask=\"$(mktemp)\"\n"
            + "printf '#!/bin/sh\\necho \"$SIMPLETR_PW\"\\n' > \"$ask\"\n"
            + "chmod 700 \"$ask\"\n"
            + "SIMPLETR_PW=\"$pass\" SSH_ASKPASS=\"$ask\" SSH_ASKPASS_REQUIRE=force DISPLAY=\"${DISPLAY:-:0}\" \"$@\"\n"
            + "rc=$?\n"
            + "rm -f \"$ask\"\n"
            + "exit \"$rc\"\n";

    Session(Context ctx, int id, File script, int instance) {
        this.app = ctx.getApplicationContext();
        this.id = id;
        this.script = script;
        this.instance = instance;
        this.prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE);
    }

    String name() { return script.getName(); }
    boolean isRunning() { return state == RUNNING; }
    boolean isDone() { return state == DONE; }

    long elapsedMs() {
        long s = startedAt;
        if (s == 0) return 0;
        long e = state == RUNNING ? System.currentTimeMillis() : endedAt;
        return Math.max(0, e - s);
    }

    /** آخر سطر غير فارغ من المخرجات (بلا رموز ANSI) لعرضه في لوحة الجلسات. */
    String lastLine() {
        String t;
        synchronized (tail) { t = tail.toString(); }
        t = t.replaceAll("\u001B\\[[0-9;?]*[ -/]*[@-~]", "").replaceAll("\u001B\\][^\u0007]*\u0007", "");
        String[] parts = t.split("[\r\n]+");
        for (int i = parts.length - 1; i >= 0; i--) {
            String p = parts[i].trim();
            if (!p.isEmpty()) return p.length() > 140 ? p.substring(p.length() - 140) : p;
        }
        return "";
    }

    void setSize(int c, int r) {
        cols = Math.max(40, Math.min(220, c));
        rows = Math.max(12, Math.min(80, r));
    }

    // ───────────────────────── التحكم ─────────────────────────

    /** يبدأ (أو يعيد) التشغيل. آمن لو استُدعي أثناء العمل (يُتجاهل). */
    void start() {
        if (state == RUNNING) return;
        final int mySeq = ++runSeq;
        state = RUNNING;
        exitCode = -1;
        startedAt = System.currentTimeMillis();
        endedAt = 0;
        phaseLabel = "";
        final Thread prev = lastThread;
        Thread t = new Thread(() -> runWorker(mySeq, prev), "session-" + id);
        lastThread = t;
        Sessions.onStateChanged();
        notifyState();
        t.start();
    }

    /** إيقاف فوري: تُوسَم الجلسة منتهية ويُقتل شجرة العمليات. */
    void stop() {
        if (state != RUNNING) return;
        stopRequested = true;
        state = DONE;
        endedAt = System.currentTimeMillis();
        final Process p = proc;
        proc = null;
        if (p != null) new Thread(() -> EnvManager.killProcessTree(p)).start();
        Sessions.onStateChanged();
        notifyState();
    }

    /** إنهاء كامل وتحرير الموارد (عند إزالة الجلسة من القائمة). */
    void dispose() {
        listener = null;
        stopRequested = true;
        state = DONE;
        Process p = proc;
        proc = null;
        if (p != null) EnvManager.killProcessTree(p);
        io.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }

    /** يرسل بايتات خام إلى عملية السكربت (على خيط مستقل حتى لا تتجمد الواجهة). */
    void sendRaw(final String s) {
        final Process p = proc;
        if (p == null || s.isEmpty() || state != RUNNING) return;
        try {
            io.execute(() -> {
                try {
                    OutputStream o = p.getOutputStream();
                    o.write(s.getBytes("UTF-8"));
                    o.flush();
                } catch (Exception ignored) {}
            });
        } catch (Exception ignored) {}
    }

    void submitLine(String t) {
        if (state != RUNNING || proc == null) return;
        if (usePty) {
            sendRaw(t + "\r");
        } else {
            if (!selfEcho) append("\u001B[36m" + t + "\u001B[0m\n");
            sendRaw(t + "\n");
        }
    }

    boolean ptyMode() { return usePty; }

    // ───────────────────────── التنفيذ ─────────────────────────

    private void runWorker(final int mySeq, Thread prev) {
        if (prev != null) {
            try { prev.join(4000); } catch (InterruptedException ignored) {}
        }
        if (state != RUNNING || mySeq != runSeq) return; // أُوقفت أثناء الانتظار
        ansi.clear();
        synchronized (lineAcc) { lineAcc.setLength(0); lineEmitted = 0; }
        synchronized (tail) { tail.setLength(0); }
        stopRequested = false;
        scheduleOutput();
        int code = run();
        final int fc = code;
        main.post(() -> {
            if (mySeq != runSeq) return;
            exitCode = fc;
            if (state == RUNNING) {
                state = DONE;
                endedAt = System.currentTimeMillis();
            }
            proc = null;
            if (ansi.isEmpty() && !stopRequested && fc == 0) {
                ansi.append(L10n.t("out_no_output"));
            }
            Sessions.onStateChanged();
            flushOutputNow();
            notifyState();
        });
    }

    private int run() {
        int code = -1;
        final DepResolver.Missing detected = new DepResolver.Missing();
        final DepResolver.Sink sink = this;
        try {
            PtyScript.install(app.getFilesDir());
            // إصلاح Bad system call (159) في bash: يُبنى مرة واحدة ثم يُفعَّل تلقائياً لكل أمر
            CompatShim.ensure(app, sink);
            phase("");
            // المفتاح الجديد no_pty2: القديم no_pty قد يكون سُجّل خطأً بسبب موت bash وليس PTY
            usePty = EnvManager.commandExists(app, "python3")
                    && new File(app.getFilesDir(), "ptyrun.py").exists()
                    && !prefs.getBoolean("no_pty2", false);

            // 1) فحص مسبق: أدوات مذكورة في السكربت وغير موجودة
            DepResolver.Missing pre = new DepResolver.Missing();
            DepResolver.preflight(app, script, pre);
            if (!pre.isEmpty() && !stopRequested) {
                DepResolver.install(app, pre, sink);
                phase("");
                append("\n");
            }

            // 2) التشغيل مع اكتشاف النواقص أثناءه وإعادة المحاولة بعد تثبيتها
            int attempt = 0;
            while (!stopRequested) {
                code = runOnce(detected);
                if (usePty && !stopRequested && (code == 159 || (code > 128 && outChars == 0))) {
                    // الطرفية الوهمية (PTY) غير مدعومة على هذا الجهاز: نعيد بالوضع المباشر ونتذكر ذلك
                    usePty = false;
                    if (!ptySelfTest()) prefs.edit().putBoolean("no_pty2", true).apply();
                    detected.clear();
                    append(DepResolver.warn(L10n.t("warn_interactive_not_supported")));
                    code = runOnce(detected);
                }
                if (stopRequested || detected.isEmpty()) break;

                DepResolver.Missing todo = new DepResolver.Missing();
                todo.cmds.addAll(detected.cmds);
                todo.pyMods.addAll(detected.pyMods);
                todo.headers.addAll(detected.headers);
                detected.clear();

                append("\n");
                boolean installed = DepResolver.install(app, todo, sink);
                phase("");
                if (installed && code != 0 && attempt < MAX_AUTO_RETRIES && !stopRequested) {
                    attempt++;
                    append(DepResolver.info(L10n.t("info_restart_script_prefix") + attempt + "/" + MAX_AUTO_RETRIES + ")") + "\n");
                    continue;
                }
                if (installed && code == 0) {
                    append(DepResolver.ok(L10n.t("ok_missing_tools_installed")));
                }
                break;
            }
        } catch (Exception e) {
            if (!stopRequested) append(DepResolver.warn(L10n.t("warn_run_failed")));
        }
        return code;
    }

    /** يجرّب غلاف PTY مع أمر بسيط لا يستعمل faccessat2: true = الطرفية الوهمية تعمل على هذا الجهاز. */
    private boolean ptySelfTest() {
        Process p = null;
        try {
            p = EnvManager.newProotProcess(app, "python3 /app_files/ptyrun.py /bin/true").start();
            java.io.InputStream in = p.getInputStream();
            byte[] buf = new byte[512];
            while (in.read(buf) > 0) { /* تفريغ */ }
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        } finally {
            if (p != null) EnvManager.killProcessTree(p);
        }
    }

    /** يضع غلاف sshpass داخل البيئة إن كانت الأداة مثبتة (يعمل كبديل تلقائي عند Bad system call). */
    private void ensureSshpassShim() {
        try {
            File root = EnvManager.rootfsDir(app);
            if (!new File(root, "usr/bin/sshpass").exists()) return;
            File dir = new File(root, "usr/local/bin");
            dir.mkdirs();
            File f = new File(dir, "sshpass");
            byte[] b = SSHPASS_SHIM.getBytes("UTF-8");
            if (f.exists() && f.length() == b.length) return;
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { o.write(b); }
            f.setExecutable(true, false);
            f.setReadable(true, false);
        } catch (Exception ignored) {}
    }

    private int runOnce(DepResolver.Missing detected) throws Exception {
        ensureSshpassShim();
        selfEcho = false;
        String innerCommand = buildInnerCommand(script);
        ProcessBuilder pb = EnvManager.newProotProcess(app, innerCommand);
        pb.environment().put("COLUMNS", String.valueOf(cols));
        pb.environment().put("LINES", String.valueOf(rows));
        pb.environment().put("COLORTERM", "truecolor");

        outChars = 0;
        Process p = pb.start();
        proc = p;
        int code = -1;
        try {
            InputStreamReader r = new InputStreamReader(p.getInputStream(), "UTF-8");
            char[] cb = new char[2048];
            int n;
            while ((n = r.read(cb)) > 0) {
                if (stopRequested) break;
                feed(cb, n, detected);
            }
            flushPartial(detected);
            code = p.waitFor();
        } finally {
            if (proc == p) proc = null;
            try { p.getOutputStream().close(); } catch (Exception ignored) {}
        }
        return code;
    }

    /** يمرّر المخرجات الخام فوراً (حتى الأسئلة بلا سطر جديد) ويخفي رسائل proot الداخلية فقط. */
    private void feed(char[] cb, int n, DepResolver.Missing detected) {
        StringBuilder emit = new StringBuilder();
        if (!selfEcho) {
            for (int i = 0; i + 3 < n; i++) {
                if (cb[i] == 27 && cb[i + 1] == '[' && cb[i + 2] == '2' && cb[i + 3] == 'K') { selfEcho = true; break; }
            }
        }
        synchronized (lineAcc) {
            for (int i = 0; i < n; i++) {
                char ch = cb[i];
                if (ch == '\n') {
                    String ln = lineAcc.toString();
                    boolean held = lineEmitted < lineAcc.length();
                    boolean noisy = isProotChatter(ln);
                    if (held && !noisy) emit.append(lineAcc, lineEmitted, lineAcc.length());
                    if (!(held && noisy)) emit.append('\n');
                    DepResolver.detect(ln, detected);
                    lineAcc.setLength(0);
                    lineEmitted = 0;
                } else {
                    lineAcc.append(ch);
                    if (lineEmitted == 0 && isHeldPrefix(lineAcc)) continue;
                    if (lineEmitted < lineAcc.length() && !isProotChatter(lineAcc.toString())) {
                        emit.append(lineAcc, lineEmitted, lineAcc.length());
                        lineEmitted = lineAcc.length();
                    }
                }
            }
        }
        if (emit.length() > 0) {
            outChars += emit.length();
            append(emit.toString());
        }
    }

    private void flushPartial(DepResolver.Missing detected) {
        String rest = null;
        synchronized (lineAcc) {
            if (lineAcc.length() > 0) {
                String ln = lineAcc.toString();
                if (lineEmitted < ln.length() && !isProotChatter(ln)) rest = ln.substring(lineEmitted);
                DepResolver.detect(ln, detected);
            }
            lineAcc.setLength(0);
            lineEmitted = 0;
        }
        if (rest != null) append(rest);
    }

    private static boolean isProotChatter(String line) {
        String t = line.trim();
        return t.startsWith("proot warning:") || t.startsWith("proot info:");
    }

    private static boolean isHeldPrefix(CharSequence s) {
        return prefixOrStarts(s, "proot warning:") || prefixOrStarts(s, "proot info:");
    }

    private static boolean prefixOrStarts(CharSequence s, String t) {
        int n = s.length();
        if (n <= t.length()) return t.contentEquals(s) || t.startsWith(s.toString());
        return s.toString().startsWith(t);
    }

    private String buildInnerCommand(File f) {
        String mappedPath = "/app_files/scripts/" + f.getName();
        String safeSrc = "'" + mappedPath.replace("'", "'\\''") + "'";
        String lower = f.getName().toLowerCase(Locale.ROOT);

        // run: يشغّل الأمر داخل PTY إن توفر بايثون، وإلا مباشرة
        String run = usePty
                ? "run() { python3 /app_files/ptyrun.py \"$@\"; }; "
                : "run() { \"$@\"; }; ";
        // كل جلسة لها ملف تنفيذي مؤقت خاص بها حتى لا تتعارض نسختان من سكربت C/C++
        String bin = "/tmp/app_bin_" + id;
        if (lower.endsWith(".py")) {
            return run + "run python3 -u " + safeSrc;
        } else if (lower.endsWith(".c")) {
            return run + "gcc -O2 " + safeSrc + " -o " + bin + " && run " + bin;
        } else if (lower.endsWith(".cpp") || lower.endsWith(".cc") || lower.endsWith(".cxx")) {
            return run + "g++ -std=c++17 -O2 " + safeSrc + " -o " + bin + " && run " + bin;
        } else {
            return run + "run /bin/bash " + safeSrc;
        }
    }

    // ───────────────────────── المخرجات والإشعار ─────────────────────────

    void append(String s) {
        ansi.append(s);
        synchronized (tail) {
            tail.append(s);
            if (tail.length() > 1200) tail.delete(0, tail.length() - 800);
        }
        scheduleOutput();
    }

    private void scheduleOutput() {
        if (outPending.compareAndSet(false, true)) {
            main.postDelayed(() -> {
                outPending.set(false);
                Listener l = listener;
                if (l != null) l.onOutput(this);
            }, 60);
        }
    }

    private void flushOutputNow() {
        Listener l = listener;
        if (l != null) l.onOutput(this);
    }

    private void notifyState() {
        Runnable r = () -> {
            Listener l = listener;
            if (l != null) l.onState(this);
        };
        if (Looper.myLooper() == Looper.getMainLooper()) r.run(); else main.post(r);
    }

    @Override public void log(String t) { append(t); }
    @Override public void phase(String l) {
        phaseLabel = l == null ? "" : l;
        notifyState();
    }
    @Override public boolean cancelled() { return stopRequested; }
}
