package com.simpletr.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPInputStream;

final class EnvManager {
    static final class State {
        static final String NOT_INSTALLED = "NOT_INSTALLED";
        static final String INSTALLING = "INSTALLING";
        static final String UPDATING = "UPDATING";
        static final String READY = "READY";
        static final String FAILED = "FAILED";
        private State() {}
    }

    interface StateObserver {
        void onEnvStateChanged(String state, String currentStep, int percent, String logSnapshot, int exitCode);
    }

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<StateObserver> OBSERVERS = new CopyOnWriteArrayList<>();
    private static final StringBuilder TASK_LOG = new StringBuilder();

    private static volatile String currentState = null;
    private static volatile String currentStep = "";
    private static volatile int currentPercent = 0;
    private static volatile int lastExitCode = 0;
    private static volatile Process activeEnvProc = null;
    private static volatile boolean cancelRequested = false;
    private static volatile String lastProotError = null;
    private static PowerManager.WakeLock wakeLock = null;

    private EnvManager() {}

    private static void acquireWakeLock(Context c) {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "simpleTR:envLock");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) {
                wakeLock.acquire(20 * 60 * 1000L);
            }
        } catch (Throwable ignored) {}
    }

    private static void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {}
    }

    static File envDir(Context c) {
        return new File(c.getFilesDir(), "alpine_env");
    }

    /** كاش التحميل الدائم: لا تحذفه إعادة ضبط البيئة. */
    static File cacheRoot(Context c) {
        return new File(c.getFilesDir(), "dl_cache");
    }

    static void clearDownloadCache(Context c) {
        deleteRecursively(cacheRoot(c));
        deleteRecursively(new File(c.getCacheDir(), "env_dl"));
        cachedMainIndex = null;
        cachedCommunityIndex = null;
        activeMirrorBase = null;
    }

    static File rootfsDir(Context c) {
        return new File(envDir(c), "rootfs");
    }

    static File nativeProotBin(Context c) {
        try {
            String nativeDir = c.getApplicationInfo().nativeLibraryDir;
            if (nativeDir != null) {
                File f1 = new File(nativeDir, "libproot.so");
                if (f1.exists() && isElfBinary(f1)) return f1;
                File f2 = new File(nativeDir, "proot");
                if (f2.exists() && isElfBinary(f2)) return f2;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    static File prootBin(Context c) {
        File nativeBin = nativeProotBin(c);
        if (nativeBin != null) return nativeBin;
        return new File(envDir(c), "proot");
    }

    static File readyFlag(Context c) {
        return new File(envDir(c), ".ready_v1");
    }

    static boolean isReady(Context c) {
        File rootfs = rootfsDir(c);
        File proot = prootBin(c);
        return readyFlag(c).exists() && proot != null && isElfBinary(proot)
                && isCoreReady(rootfs);
    }

    static String getState(Context c) {
        if (State.INSTALLING.equals(currentState) || State.UPDATING.equals(currentState)) {
            return currentState;
        }
        if (isReady(c)) {
            currentState = State.READY;
            currentPercent = 100;
            if (currentStep.isEmpty()) currentStep = L10n.t("ready");
            return State.READY;
        }
        if (State.FAILED.equals(currentState)) {
            return State.FAILED;
        }
        currentState = State.NOT_INSTALLED;
        currentPercent = 0;
        if (currentStep.isEmpty()) currentStep = L10n.t("not_setup");
        return State.NOT_INSTALLED;
    }

    static String getCurrentStep() {
        return currentStep;
    }

    static int getCurrentPercent() {
        return currentPercent;
    }

    static String getLogSnapshot() {
        synchronized (TASK_LOG) {
            return TASK_LOG.toString();
        }
    }

    static int getLastExitCode() {
        return lastExitCode;
    }

    static boolean isBusy() {
        return State.INSTALLING.equals(currentState) || State.UPDATING.equals(currentState);
    }

    static void addObserver(Context c, StateObserver obs) {
        if (obs == null) return;
        OBSERVERS.addIfAbsent(obs);
        String st = getState(c);
        obs.onEnvStateChanged(st, currentStep, currentPercent, getLogSnapshot(), lastExitCode);
    }

    static void removeObserver(StateObserver obs) {
        if (obs != null) OBSERVERS.remove(obs);
    }

    private static void logLine(String line) {
        synchronized (TASK_LOG) {
            TASK_LOG.append(line).append("\n");
            if (TASK_LOG.length() > 40000) {
                TASK_LOG.delete(0, TASK_LOG.length() - 30000);
            }
        }
    }

    private static void emit(String state, String step, int percent, int exitCode) {
        currentState = state;
        currentStep = step;
        currentPercent = Math.max(0, Math.min(100, percent));
        lastExitCode = exitCode;
        final String snap = getLogSnapshot();
        final int pFinal = currentPercent;
        MAIN.post(() -> {
            for (StateObserver obs : OBSERVERS) {
                obs.onEnvStateChanged(state, step, pFinal, snap, exitCode);
            }
        });
    }

    static void startInstallAsync(Context c) {
        final Context app = c.getApplicationContext();
        synchronized (LOCK) {
            if (isBusy()) return;
            if (isReady(app)) {
                emit(State.READY, L10n.t("ready"), 100, 0);
                return;
            }
            cancelRequested = false;
            synchronized (TASK_LOG) { TASK_LOG.setLength(0); }
            acquireWakeLock(app);
            emit(State.INSTALLING, L10n.t("start_setup"), 2, -1);
        }
        new Thread(() -> {
            try {
                ensureInstalledInternal(app);
                emit(State.READY, L10n.t("ready"), 100, 0);
            } catch (Exception e) {
                String msg = cancelRequested ? L10n.t("stopped_msg") : (e.getMessage() != null ? e.getMessage() : L10n.t("setup_failed_msg"));
                logLine(msg);
                boolean ready = isReady(app);
                emit(ready ? State.READY : State.FAILED, msg, ready ? 100 : currentPercent, 1);
            } finally {
                releaseWakeLock();
            }
        }, "env-install").start();
    }

    static void startUpdateAsync(Context c) {
        final Context app = c.getApplicationContext();
        synchronized (LOCK) {
            if (isBusy()) return;
            cancelRequested = false;
            synchronized (TASK_LOG) { TASK_LOG.setLength(0); }
            acquireWakeLock(app);
            emit(State.UPDATING, L10n.t("start_update"), 5, -1);
        }
        new Thread(() -> {
            try {
                updatePackagesInternal(app);
                emit(State.READY, L10n.t("ready"), 100, 0);
            } catch (Exception e) {
                String msg = cancelRequested ? L10n.t("stopped_msg") : (e.getMessage() != null ? e.getMessage() : L10n.t("update_failed_msg"));
                logLine(msg);
                boolean ready = isReady(app);
                emit(ready ? State.READY : State.FAILED, msg, ready ? 100 : currentPercent, 1);
            } finally {
                releaseWakeLock();
            }
        }, "env-update").start();
    }

    static void cancelCurrentTask() {
        cancelRequested = true;
        releaseWakeLock();
        Process p = activeEnvProc;
        if (p != null) {
            killProcessTree(p);
        }
    }

    static void killProcessTree(Process p) {
        if (p == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                p.destroyForcibly();
            } else {
                p.destroy();
            }
        } catch (Throwable ignored) {}
        try {
            java.lang.reflect.Field f = p.getClass().getDeclaredField("pid");
            f.setAccessible(true);
            int pid = f.getInt(p);
            if (pid > 0) {
                android.os.Process.sendSignal(pid, 9);
            }
        } catch (Throwable ignored) {}
    }

    static void resetAll(Context c, boolean includeScripts) {
        final Context app = c.getApplicationContext();
        cancelCurrentTask();
        new Thread(() -> {
            try {
                Thread.sleep(150);
            } catch (InterruptedException ignored) {}
            deleteRecursively(envDir(app));
            deleteRecursively(new File(app.getCacheDir(), "env_dl"));
            deleteRecursively(new File(app.getCacheDir(), "proot_tmp"));
            if (includeScripts) {
                deleteRecursively(new File(app.getFilesDir(), "scripts"));
            }
            synchronized (TASK_LOG) {
                TASK_LOG.setLength(0);
            }
            lastExitCode = 0;
            emit(State.NOT_INSTALLED, L10n.t("not_setup"), 0, 0);
        }, "env-reset").start();
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        boolean isSymlink = false;
        try {
            android.system.StructStat st = android.system.Os.lstat(f.getAbsolutePath());
            isSymlink = android.system.OsConstants.S_ISLNK(st.st_mode);
        } catch (Throwable ignored) {}
        if (!isSymlink && f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        f.delete();
    }

    static String detectArch() {
        String[] abis = Build.SUPPORTED_ABIS;
        if (abis != null && abis.length > 0) {
            String primary = abis[0];
            if (primary.contains("arm64") || primary.contains("aarch64")) return "aarch64";
            if (primary.contains("armeabi") || primary.contains("arm")) return "armv7";
            if (primary.contains("x86_64")) return "x86_64";
            if (primary.contains("x86")) return "x86";
        }
        return "aarch64";
    }

    private static void checkCancelled() {
        if (cancelRequested) throw new RuntimeException(L10n.t("stopped_msg"));
    }

    private static void ensureInstalledInternal(Context c) throws Exception {
        File env = envDir(c);
        File rootfs = rootfsDir(c);
        File tmp = new File(c.getCacheDir(), "env_dl");
        env.mkdirs();
        rootfs.mkdirs();
        tmp.mkdirs();

        String arch = detectArch();
        checkCancelled();

        File baseCache = new File(cacheRoot(c), "base");
        baseCache.mkdirs();

        File proot = nativeProotBin(c);
        if (proot == null) {
            proot = new File(env, "proot");
            if (!proot.exists() || !isElfBinary(proot)) {
                if (proot.exists()) proot.delete();
                File cachedProot = new File(baseCache, "proot-" + arch);
                if (isElfBinary(cachedProot)) {
                    logLine(L10n.t("log_runtime_from_cache"));
                } else {
                    step(State.INSTALLING, L10n.t("step_download_runtime"), 5);
                    downloadFile(getProotUrl(arch), cachedProot, L10n.t("label_runtime_tool"), 5, 15);
                    if (!isElfBinary(cachedProot)) {
                        cachedProot.delete();
                        throw new RuntimeException(L10n.t("err_verify_runtime_failed"));
                    }
                }
                copyFile(cachedProot, proot);
            }
            ensureExecutable(proot);
        }
        step(State.INSTALLING, L10n.t("step_prepare_runtime"), 15);
        checkCancelled();

        File alpineTarGz = new File(baseCache, "alpine-minirootfs-3.20.3-" + arch + ".tar.gz");
        if (!new File(rootfs, "bin/busybox").exists()) {
            boolean alpineOk = alpineTarGz.exists() && alpineTarGz.length() > 100000;
            if (alpineOk) {
                logLine(L10n.t("log_sysfiles_from_cache"));
            } else {
                step(State.INSTALLING, L10n.t("step_download_sysfiles"), 16);
            }
            for (int r = 0; !alpineOk && r < ALPINE_RELEASES_BASES.length; r++) {
                checkCancelled();
                String baseRel = ALPINE_RELEASES_BASES[r];
                String url = baseRel + "/" + arch + "/alpine-minirootfs-3.20.3-" + arch + ".tar.gz";
                logLine(L10n.t("log_trying_source_prefix") + hostOf(url));
                try {
                    downloadFile(url, alpineTarGz, L10n.t("label_sysfiles"), 16, 35);
                    if (alpineTarGz.exists() && alpineTarGz.length() > 100000) {
                        alpineOk = true;
                        logLine(L10n.t("log_sysfiles_downloaded_prefix") + hostOf(url));
                        break;
                    }
                } catch (Exception e) {
                    logLine(L10n.t("log_download_failed_prefix") + hostOf(url));
                }
            }
            if (!alpineOk) {
                throw new RuntimeException(L10n.t("err_sysfiles_all_failed"));
            }
            checkCancelled();

            step(State.INSTALLING, L10n.t("step_extract_system"), 36);
            try {
                extractTarGz(alpineTarGz, rootfs);
            } catch (Exception ex) {
                // ملف الكاش قد يكون تالفاً: يُحذف ليُحمَّل من جديد في المحاولة التالية
                if (!cancelRequested) alpineTarGz.delete();
                throw ex;
            }
            logLine(L10n.t("log_extracted_cached"));
        }
        ensureEssentialBinaries(rootfs);
        step(State.INSTALLING, L10n.t("step_prepare_sysfiles"), 45);
        checkCancelled();

        cleanApkLocks(rootfs);
        writeNetworkConfig(rootfs, 0);
        step(State.INSTALLING, L10n.t("step_fetch_pkglist"), 48);
        boolean indexReady = fetchIndexWithFallback(c, rootfs, State.INSTALLING, 48, 56, false);
        if (!indexReady) {
            throw new RuntimeException(L10n.t("err_fetch_pkglist_failed"));
        }
        checkCancelled();

        step(State.INSTALLING, L10n.t("step_download_install_pkgs"), 56);
        boolean pkgsInstalled = installCorePackagesWithFallback(c, rootfs, State.INSTALLING, 56, 99);
        if (!pkgsInstalled) {
            throw new RuntimeException(L10n.t("err_download_install_pkgs_failed"));
        }

        try (FileOutputStream flag = new FileOutputStream(readyFlag(c))) {
            flag.write("ok".getBytes("UTF-8"));
        }
        writeOnlineRepositories(rootfs);
        logLine(L10n.t("log_setup_complete"));
    }

    private static void updatePackagesInternal(Context c) throws Exception {
        File rootfs = rootfsDir(c);
        ensureEssentialBinaries(rootfs);
        if (!isElfBinary(prootBin(c)) || !new File(rootfs, "bin/busybox").exists() || !new File(rootfs, "bin/sh").exists()) {
            readyFlag(c).delete();
            ensureInstalledInternal(c);
            return;
        }
        cleanApkLocks(rootfs);
        writeNetworkConfig(rootfs, 0);
        checkCancelled();

        step(State.UPDATING, L10n.t("step_fetch_pkglist"), 10);
        boolean indexReady = fetchIndexWithFallback(c, rootfs, State.UPDATING, 10, 35, true);
        if (!indexReady) {
            throw new RuntimeException(L10n.t("err_fetch_pkglist_failed"));
        }
        checkCancelled();

        step(State.UPDATING, L10n.t("step_update_pkgs"), 35);
        boolean pkgsUpdated = installCorePackagesWithFallback(c, rootfs, State.UPDATING, 35, 99);
        if (!pkgsUpdated) {
            throw new RuntimeException(L10n.t("err_update_pkgs_failed"));
        }

        try (FileOutputStream flag = new FileOutputStream(readyFlag(c))) {
            flag.write("ok".getBytes("UTF-8"));
        }
        writeOnlineRepositories(rootfs);
        logLine(L10n.t("log_update_complete"));
    }

    private static String hostOf(String urlStr) {
        try {
            return new URL(urlStr).getHost();
        } catch (Exception e) {
            return urlStr;
        }
    }

    private static void step(String st, String msg, int pct) {
        logLine("• " + msg + " (" + pct + "%)");
        emit(st, msg, pct, -1);
    }

    private static final String[] ALPINE_BASES = {
        "https://dl-cdn.alpinelinux.org/alpine/v3.20",
        "http://dl-cdn.alpinelinux.org/alpine/v3.20",
        "https://uk.alpinelinux.org/alpine/v3.20",
        "http://uk.alpinelinux.org/alpine/v3.20",
        "https://mirror.leaseweb.com/alpine/v3.20",
        "http://mirror.leaseweb.com/alpine/v3.20",
        "https://mirrors.edge.kernel.org/alpine/v3.20",
        "http://mirrors.edge.kernel.org/alpine/v3.20"
    };

    private static final String[] ALPINE_RELEASES_BASES = {
        "https://dl-cdn.alpinelinux.org/alpine/v3.20/releases",
        "http://dl-cdn.alpinelinux.org/alpine/v3.20/releases",
        "https://mirror.aarnet.edu.au/pub/alpine/v3.20/releases",
        "https://mirrors.tuna.tsinghua.edu.cn/alpine/v3.20/releases",
        "https://mirror.leaseweb.com/alpine/v3.20/releases",
        "https://uk.alpinelinux.org/alpine/v3.20/releases"
    };

    private static final class ApkEntry {
        final String pkg;
        final String version;
        final String repo;
        final List<String> deps = new ArrayList<>();
        final List<String> provides = new ArrayList<>();
        long size = -1;
        ApkEntry(String pkg, String version, String repo) {
            this.pkg = pkg;
            this.version = version;
            this.repo = repo;
        }
    }

    private static volatile String activeMirrorBase = null;
    private static volatile File cachedMainIndex = null;
    private static volatile File cachedCommunityIndex = null;

    private static void cleanApkLocks(File rootfs) {
        String[] lockPaths = {
            "lib/apk/db/lock"
        };
        for (String rel : lockPaths) {
            File f = new File(rootfs, rel);
            if (f.exists()) f.delete();
        }
    }

    private static void writeNetworkConfig(File rootfs, int mirrorIndex) {
        try {
            File etcDir = new File(rootfs, "etc");
            etcDir.mkdirs();
            try (FileOutputStream resolv = new FileOutputStream(new File(etcDir, "resolv.conf"))) {
                resolv.write("nameserver 8.8.8.8\nnameserver 1.1.1.1\nnameserver 9.9.9.9\n".getBytes("UTF-8"));
            }
            File apkDir = new File(etcDir, "apk");
            apkDir.mkdirs();
            try (FileOutputStream repos = new FileOutputStream(new File(apkDir, "repositories"))) {
                repos.write("/var/cache/apk/local_repo\n".getBytes("UTF-8"));
            }
        } catch (Exception ignored) {}
    }

    private static boolean validIndex(File f) {
        return f != null && f.exists() && f.length() > 1000;
    }

    private static boolean fetchIndexWithFallback(Context c, File rootfs, String st, int minPct, int maxPct, boolean force) throws Exception {
        String arch = detectArch();
        File dlDir = new File(cacheRoot(c), "index/" + arch);
        dlDir.mkdirs();
        File mainIdx = new File(dlDir, "APKINDEX_main.tar.gz");
        File commIdx = new File(dlDir, "APKINDEX_community.tar.gz");

        // الفهرس المحفوظ أقل من 24 ساعة: نستخدمه دون أي تحميل
        long maxAge = 24L * 60 * 60 * 1000;
        if (!force && validIndex(mainIdx) && validIndex(commIdx)
                && System.currentTimeMillis() - mainIdx.lastModified() < maxAge) {
            activeMirrorBase = ALPINE_BASES[0];
            cachedMainIndex = mainIdx;
            cachedCommunityIndex = commIdx;
            logLine(L10n.t("log_pkglist_from_cache"));
            return true;
        }

        for (int m = 0; m < ALPINE_BASES.length; m++) {
            checkCancelled();
            String base = ALPINE_BASES[m];
            String host = hostOf(base);
            int stepPct = minPct + (((m + 1) * (maxPct - minPct)) / ALPINE_BASES.length);
            emit(st, L10n.t("step_fetch_pkglist_paren_prefix") + host + ")", stepPct, -1);
            logLine(L10n.t("log_fetch_pkglist_isolated_prefix") + host);

            try {
                // التحميل ذري (.part ثم إعادة تسمية) فلا يُستبدل الفهرس القديم إلا بنسخة كاملة
                downloadFile(base + "/main/" + arch + "/APKINDEX.tar.gz", mainIdx, L10n.t("label_index_main"), minPct, stepPct);
                downloadFile(base + "/community/" + arch + "/APKINDEX.tar.gz", commIdx, L10n.t("label_index_community"), stepPct, stepPct);
                if (validIndex(mainIdx) && validIndex(commIdx)) {
                    activeMirrorBase = base;
                    cachedMainIndex = mainIdx;
                    cachedCommunityIndex = commIdx;
                    logLine(L10n.t("log_index_fetched_prefix") + host);
                    return true;
                }
            } catch (Exception e) {
                if (cancelRequested) throw e;
                logLine(L10n.t("log_fetch_failed_prefix") + host + ": " + e.getMessage());
            }
        }

        // لا شبكة أو المرايا فاشلة: استخدم الفهرس القديم المحفوظ إن وُجد
        if (validIndex(mainIdx) && validIndex(commIdx)) {
            activeMirrorBase = ALPINE_BASES[0];
            cachedMainIndex = mainIdx;
            cachedCommunityIndex = commIdx;
            logLine(L10n.t("log_index_update_failed_use_cache"));
            return true;
        }
        return false;
    }

    private static boolean installCorePackagesWithFallback(Context c, File rootfs, String st, int minPct, int maxPct) throws Exception {
        return installCorePackages(c, rootfs, st, minPct, maxPct, false);
    }

    private static boolean validApk(File f, long expected) {
        if (f == null || !f.exists()) return false;
        return expected > 0 ? f.length() == expected : f.length() > 100;
    }

    private static boolean installCorePackages(Context c, File rootfs, String st, int minPct, int maxPct, boolean indexRefreshed) throws Exception {
        String arch = detectArch();
        if (activeMirrorBase == null || cachedMainIndex == null || !cachedMainIndex.exists()) {
            if (!fetchIndexWithFallback(c, rootfs, st, minPct, minPct + 5, false)) {
                return false;
            }
        }

        Map<String, ApkEntry> byName = new HashMap<>();
        Map<String, ApkEntry> byProvide = new HashMap<>();
        parseApkIndexTarGz(cachedMainIndex, "main", byName, byProvide);
        if (cachedCommunityIndex != null && cachedCommunityIndex.exists()) {
            parseApkIndexTarGz(cachedCommunityIndex, "community", byName, byProvide);
        }

        Set<String> installed = parseInstalledPackages(new File(rootfs, "lib/apk/db/installed"));
        String[] rootTargets = {"bash", "python3", "musl-dev", "gcc", "g++", "ca-certificates", "curl"};

        LinkedHashSet<ApkEntry> toDownload = new LinkedHashSet<>();
        Set<String> visited = new HashSet<>();
        for (String target : rootTargets) {
            resolveDependenciesRecursive(target, byName, byProvide, installed, visited, toDownload);
        }

        if (toDownload.isEmpty()) {
            logLine(L10n.t("log_all_pkgs_already_installed"));
            return isCoreReady(rootfs);
        }

        // كاش الحزم الدائم خارج rootfs (يبقى بعد إعادة ضبط البيئة)، ويظهر داخل proot عبر /app_files
        File localRepoArchDir = new File(cacheRoot(c), "apk/" + arch);
        localRepoArchDir.mkdirs();

        List<ApkEntry> pkgList = new ArrayList<>(toDownload);
        int total = pkgList.size();
        logLine(L10n.t("log_pkgs_to_download_prefix") + total);

        int dlEndPct = minPct + ((maxPct - minPct) * 75) / 100;
        List<String> localApkPaths = new ArrayList<>();
        List<File> localApkFiles = new ArrayList<>();

        for (int i = 0; i < total; i++) {
            checkCancelled();
            ApkEntry entry = pkgList.get(i);
            String fileName = entry.pkg + "-" + entry.version + ".apk";
            File destApk = new File(localRepoArchDir, fileName);
            int curPct = minPct + (((i + 1) * (dlEndPct - minPct)) / total);
            emit(st, L10n.t("step_downloading_prefix") + (i + 1) + "/" + total + "): " + entry.pkg, curPct, -1);

            if (destApk.exists() && !validApk(destApk, entry.size)) {
                logLine(L10n.t("log_corrupt_cache_redownload_prefix") + fileName);
                destApk.delete();
            }
            if (!destApk.exists()) {
                boolean downloaded = false;
                List<String> mirrorsToTry = new ArrayList<>();
                if (activeMirrorBase != null) mirrorsToTry.add(activeMirrorBase);
                for (String b : ALPINE_BASES) {
                    if (!mirrorsToTry.contains(b)) mirrorsToTry.add(b);
                }
                for (String mirror : mirrorsToTry) {
                    checkCancelled();
                    String pkgUrl = mirror + "/" + entry.repo + "/" + arch + "/" + fileName;
                    try {
                        downloadFile(pkgUrl, destApk, entry.pkg, curPct, curPct);
                        if (validApk(destApk, entry.size)) {
                            downloaded = true;
                            break;
                        }
                        destApk.delete();
                    } catch (Exception e) {
                        if (cancelRequested) throw e;
                        if (destApk.exists()) destApk.delete();
                    }
                }
                if (!downloaded) {
                    logLine(L10n.t("log_pkg_download_failed_prefix") + fileName);
                    if (!indexRefreshed) {
                        // قد يكون الفهرس المحفوظ قديماً (الحزمة أُزيلت من المرآة): حدّثه وأعد المحاولة مرة واحدة
                        logLine(L10n.t("log_update_index_retry"));
                        if (fetchIndexWithFallback(c, rootfs, st, minPct, minPct + 5, true)) {
                            return installCorePackages(c, rootfs, st, minPct, maxPct, true);
                        }
                    }
                    return false;
                }
            }
            if ((i + 1) % 5 == 0 || i + 1 == total) {
                logLine(L10n.t("log_pkg_ready_prefix") + (i + 1) + "/" + total + L10n.t("log_pkg_ready_suffix"));
            }
            localApkPaths.add("/app_files/dl_cache/apk/" + arch + "/" + fileName);
            localApkFiles.add(destApk);
        }

        checkCancelled();
        cleanApkLocks(rootfs);
        writeNetworkConfig(rootfs, 0);
        emit(st, L10n.t("step_installing_locally"), dlEndPct + 2, -1);
        logLine(L10n.t("log_local_install_start"));

        // --repositories-file /dev/null: لا مستودعات إطلاقاً، فلا يفشل apk بسبب فهرس مفقود أو شبكة
        // التثبيت بفك ملفات ‎.apk‎ مباشرة (ApkInstaller) دون apk: محلل الاعتماديات في apk يفشل داخل proot
        // (46 خطأ so:libc.musl) والسكربتات تُحدث "1 error" صامتاً. السجل يُكتب في قاعدة بيانات apk.
        final ApkInstaller.CancelCheck cancel = new ApkInstaller.CancelCheck() {
            @Override public void check() { checkCancelled(); }
        };
        int total2 = localApkFiles.size();
        int instStart = dlEndPct + 2;
        for (int i = 0; i < total2; i++) {
            checkCancelled();
            File apkFile = localApkFiles.get(i);
            String shown = pkgList.get(i).pkg;
            int pct = instStart + (((i + 1) * (maxPct - instStart)) / total2);
            emit(st, L10n.t("step_installing_item_prefix") + (i + 1) + "/" + total2 + "): " + shown, pct, -1);
            try {
                String block = ApkInstaller.install(apkFile, rootfs, cancel);
                appendInstalledDb(rootfs, block);
            } catch (Exception e) {
                if (cancelRequested) throw e;
                logLine(L10n.t("log_install_item_failed_prefix") + shown + ": " + e);
                // الملف قد يكون تالفاً: يُحذف من الكاش ليُحمَّل من جديد في المحاولة التالية
                apkFile.delete();
                return false;
            }
        }
        logLine(L10n.t("log_unpacked_registered_prefix") + total2 + L10n.t("log_pkg_suffix_dot"));
        updateWorld(rootfs, rootTargets);

        String missing = coreMissing(rootfs);
        if (!missing.isEmpty()) {
            logLine(L10n.t("log_still_missing_prefix") + missing);
            return false;
        }
        finishPostInstall(c, st, maxPct);
        return true;
    }

    /** يضيف سجل الحزمة إلى lib/apk/db/installed مع فاصل أسطر صحيح بين السجلات. */
    private static void appendInstalledDb(File rootfs, String block) throws Exception {
        File db = new File(rootfs, "lib/apk/db/installed");
        if (db.getParentFile() != null) db.getParentFile().mkdirs();
        String prefix = "";
        if (db.exists() && db.length() > 0) {
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(db, "r")) {
                long len = raf.length();
                if (len >= 2) {
                    raf.seek(len - 2);
                    int b0 = raf.read();
                    int b1 = raf.read();
                    if (b0 == '\n' && b1 == '\n') prefix = "";
                    else if (b1 == '\n') prefix = "\n";
                    else prefix = "\n\n";
                } else {
                    prefix = "\n";
                }
            }
        }
        try (FileOutputStream fos = new FileOutputStream(db, true)) {
            fos.write((prefix + block).getBytes("UTF-8"));
        }
    }

    /** يضيف الحزم المطلوبة إلى /etc/apk/world لتبقى متسقة مع apk داخل البيئة. */
    private static void updateWorld(File rootfs, String[] targets) {
        try {
            File world = new File(rootfs, "etc/apk/world");
            if (world.getParentFile() != null) world.getParentFile().mkdirs();
            LinkedHashSet<String> names = new LinkedHashSet<>();
            if (world.exists()) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(world), StandardCharsets.UTF_8))) {
                    String l;
                    while ((l = br.readLine()) != null) {
                        for (String s : l.trim().split("\\s+")) if (!s.isEmpty()) names.add(s);
                    }
                }
            }
            for (String t : targets) names.add(t);
            StringBuilder sb = new StringBuilder();
            for (String n : names) sb.append(n).append('\n');
            try (FileOutputStream fos = new FileOutputStream(world)) {
                fos.write(sb.toString().getBytes("UTF-8"));
            }
        } catch (Exception ignored) {}
    }

    /** خطوات ما بعد التثبيت (لا يضر فشلها): شهادات HTTPS. */
    private static void finishPostInstall(Context c, String st, int pct) {
        try {
            emit(st, L10n.t("step_https_certs"), pct, -1);
            runApkWithProgress(c, "[ -x /usr/sbin/update-ca-certificates ] && update-ca-certificates >/dev/null 2>&1; exit 0", st, pct, pct);
        } catch (Exception ignored) {}
    }

    private static void parseApkIndexTarGz(File tarGz, String repo, Map<String, ApkEntry> byName, Map<String, ApkEntry> byProvide) throws Exception {
        try (InputStream fis = new BufferedInputStream(new FileInputStream(tarGz));
             GZIPInputStream gis = new GZIPInputStream(fis)) {
            byte[] header = new byte[512];
            byte[] buf = new byte[8192];
            while (true) {
                int read = readFully(gis, header, 0, 512);
                if (read < 512 || isZeroBlock(header)) break;
                String name = parseString(header, 0, 100);
                long size = parseOctal(header, 124, 12);
                byte type = header[156];
                if ("APKINDEX".equals(name) && (type == '0' || type == 0)) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream((int) Math.max(1024, size));
                    long rem = size;
                    while (rem > 0) {
                        int r = gis.read(buf, 0, (int) Math.min(buf.length, rem));
                        if (r <= 0) break;
                        baos.write(buf, 0, r);
                        rem -= r;
                    }
                    parseApkIndexText(baos.toString("UTF-8"), repo, byName, byProvide);
                    break;
                } else {
                    long blocks = ((size + 511) / 512) * 512;
                    if (blocks > 0) skipBytes(gis, blocks);
                }
            }
        }
    }

    private static void parseApkIndexText(String text, String repo, Map<String, ApkEntry> byName, Map<String, ApkEntry> byProvide) {
        String[] blocks = text.split("\n\n");
        for (String block : blocks) {
            if (block.trim().isEmpty()) continue;
            String pkg = null;
            String ver = null;
            String depsLine = null;
            String provLine = null;
            long pkgSize = -1;
            for (String line : block.split("\n")) {
                if (line.startsWith("S:")) {
                    try { pkgSize = Long.parseLong(line.substring(2).trim()); } catch (NumberFormatException ignored) {}
                } else if (line.startsWith("P:")) pkg = line.substring(2).trim();
                else if (line.startsWith("V:")) ver = line.substring(2).trim();
                else if (line.startsWith("D:")) depsLine = line.substring(2).trim();
                else if (line.startsWith("p:")) provLine = line.substring(2).trim();
            }
            if (pkg == null || ver == null) continue;
            ApkEntry entry = new ApkEntry(pkg, ver, repo);
            entry.size = pkgSize;
            if (depsLine != null && !depsLine.isEmpty()) {
                for (String d : depsLine.split("\\s+")) {
                    String clean = cleanConstraint(d);
                    if (!clean.isEmpty() && !clean.startsWith("!")) {
                        entry.deps.add(clean);
                    }
                }
            }
            if (provLine != null && !provLine.isEmpty()) {
                for (String p : provLine.split("\\s+")) {
                    String clean = cleanConstraint(p);
                    if (!clean.isEmpty()) {
                        entry.provides.add(clean);
                        if (!byProvide.containsKey(clean)) {
                            byProvide.put(clean, entry);
                        }
                    }
                }
            }
            byName.put(pkg, entry);
            if (!byProvide.containsKey(pkg)) {
                byProvide.put(pkg, entry);
            }
        }
    }

    private static String cleanConstraint(String token) {
        if (token == null) return "";
        int cut = token.length();
        for (int i = 0; i < token.length(); i++) {
            char ch = token.charAt(i);
            if (ch == '=' || ch == '<' || ch == '>' || ch == '~') {
                cut = i;
                break;
            }
        }
        return token.substring(0, cut).trim();
    }

    private static Set<String> parseInstalledPackages(File installedFile) {
        Set<String> set = new HashSet<>();
        if (!installedFile.exists()) return set;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(installedFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("P:")) {
                    set.add(line.substring(2).trim());
                } else if (line.startsWith("p:")) {
                    for (String p : line.substring(2).trim().split("\\s+")) {
                        String c = cleanConstraint(p);
                        if (!c.isEmpty()) set.add(c);
                    }
                }
            }
        } catch (Exception ignored) {}
        return set;
    }

    private static void resolveDependenciesRecursive(
            String req,
            Map<String, ApkEntry> byName,
            Map<String, ApkEntry> byProvide,
            Set<String> installed,
            Set<String> visited,
            LinkedHashSet<ApkEntry> result) {
        if (req == null || req.isEmpty() || installed.contains(req) || visited.contains(req)) return;
        visited.add(req);

        ApkEntry entry = byName.get(req);
        if (entry == null) entry = byProvide.get(req);
        if (entry == null) return;
        if (installed.contains(entry.pkg)) return;

        for (String dep : entry.deps) {
            resolveDependenciesRecursive(dep, byName, byProvide, installed, visited, result);
        }
        result.add(entry);
    }

    private static boolean isSinglePkgInstalled(File rootfs, String pkg) {
        if ("bash".equals(pkg)) return new File(rootfs, "bin/bash").exists();
        if ("python3".equals(pkg)) return new File(rootfs, "usr/bin/python3").exists();
        if ("gcc".equals(pkg)) return new File(rootfs, "usr/bin/gcc").exists();
        if ("g++".equals(pkg)) return new File(rootfs, "usr/bin/g++").exists();
        if ("musl-dev".equals(pkg)) return new File(rootfs, "usr/include/stdlib.h").exists();
        return false;
    }

    private static final String[] CORE_FILES = {
        "bin/busybox", "bin/sh", "bin/bash", "usr/bin/python3", "usr/bin/g++", "usr/bin/gcc"
    };

    /** يفحص الوجود بـlstat فتُحسب الروابط الرمزية حتى لو كان هدفها مطلقاً (يشير لجذر أندرويد). */
    private static boolean present(File rootfs, String rel) {
        File f = new File(rootfs, rel);
        return f.exists() || pathExistsOrSymlink(f);
    }

    /** أسماء ملفات النواة الناقصة (نص فارغ = الكل موجود). */
    private static String coreMissing(File rootfs) {
        StringBuilder sb = new StringBuilder();
        for (String rel : CORE_FILES) {
            if (!present(rootfs, rel)) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(rel);
            }
        }
        return sb.toString();
    }

    private static boolean isCoreReady(File rootfs) {
        return coreMissing(rootfs).isEmpty();
    }

    private static boolean isElfBinary(File f) {
        if (f == null || !f.exists() || f.length() < 4) return false;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] magic = new byte[4];
            if (fis.read(magic) != 4) return false;
            return magic[0] == 0x7F && magic[1] == 'E' && magic[2] == 'L' && magic[3] == 'F';
        } catch (Exception e) {
            return false;
        }
    }

    private static void ensureExecutable(File f) {
        if (f == null || !f.exists()) return;
        f.setReadable(true, false);
        f.setExecutable(true, false);
        try {
            android.system.Os.chmod(f.getAbsolutePath(), 0755);
        } catch (Throwable ignored) {}
    }

    private static String getProotUrl(String arch) {
        if ("aarch64".equals(arch)) {
            return "https://github.com/proot-me/proot-static-build/raw/master/static/proot-arm64";
        } else if ("armv7".equals(arch)) {
            return "https://github.com/proot-me/proot-static-build/raw/master/static/proot-arm";
        } else if ("x86_64".equals(arch)) {
            return "https://github.com/proot-me/proot-static-build/raw/master/static/proot-x86_64";
        } else {
            return "https://github.com/proot-me/proot-static-build/raw/master/static/proot-x86";
        }
    }

    private static String getAlpineUrl(String arch) {
        String ver = "3.20.3";
        String majorMinor = "v3.20";
        return "https://dl-cdn.alpinelinux.org/alpine/" + majorMinor + "/releases/" + arch
                + "/alpine-minirootfs-" + ver + "-" + arch + ".tar.gz";
    }

    private static void downloadFile(String urlStr, File dest, String label, int minPct, int maxPct) throws Exception {
        try {
            downloadFileOnce(urlStr, dest, label, minPct, maxPct, false);
        } catch (java.net.UnknownHostException | java.net.ConnectException | java.net.SocketTimeoutException e) {
            if (cancelRequested) throw e;
            int port = NetBridge.ensureStarted();
            if (port <= 0) throw e;
            logLine(L10n.t("log_direct_connect_failed_prefix") + hostOf(urlStr) + L10n.t("log_direct_connect_failed_suffix"));
            downloadFileOnce(urlStr, dest, label, minPct, maxPct, true);
        }
    }

    private static void downloadFileOnce(String urlStr, File dest, String label, int minPct, int maxPct, boolean viaBridge) throws Exception {
        HttpURLConnection conn = null;
        int redirects = 0;
        while (redirects < 6) {
            checkCancelled();
            URL url = new URL(urlStr);
            if (viaBridge) {
                java.net.Proxy px = new java.net.Proxy(java.net.Proxy.Type.HTTP,
                        new java.net.InetSocketAddress("127.0.0.1", NetBridge.getPort()));
                conn = (HttpURLConnection) url.openConnection(px);
            } else {
                conn = (HttpURLConnection) url.openConnection();
            }
            conn.setConnectTimeout(25000);
            conn.setReadTimeout(45000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", "simpleTR/1.7");
            conn.setRequestProperty("Accept-Encoding", "identity");
            int status = conn.getResponseCode();
            if (status == HttpURLConnection.HTTP_MOVED_TEMP
                    || status == HttpURLConnection.HTTP_MOVED_PERM
                    || status == 307 || status == 308) {
                urlStr = conn.getHeaderField("Location");
                conn.disconnect();
                redirects++;
            } else {
                break;
            }
        }
        if (conn == null || conn.getResponseCode() >= 400) {
            throw new RuntimeException(L10n.t("err_download_label_failed_prefix") + label);
        }
        long total = conn.getContentLengthLong();
        // تحميل ذري: يُكتب في .part ولا يُعتمد إلا بعد اكتماله (يمنع بقاء ملفات مقطوعة في الكاش)
        final File part = new File(dest.getPath() + ".part");
        if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
        boolean ok = false;
        try (InputStream in = new BufferedInputStream(conn.getInputStream());
             FileOutputStream out = new FileOutputStream(part)) {
            byte[] buf = new byte[16384];
            long downloaded = 0;
            int lastPct = minPct;
            int n;
            while ((n = in.read(buf)) != -1) {
                checkCancelled();
                out.write(buf, 0, n);
                downloaded += n;
                if (total > 0) {
                    int filePct = (int) ((downloaded * 100) / total);
                    int mappedPct = minPct + ((filePct * (maxPct - minPct)) / 100);
                    if (mappedPct != lastPct && (mappedPct - lastPct >= 2 || filePct == 100)) {
                        lastPct = mappedPct;
                        emit(currentState, L10n.t("step_downloading_label_prefix") + label + " (" + filePct + "%)", mappedPct, -1);
                    }
                }
            }
            out.flush();
            if (total > 0 && downloaded != total) {
                throw new java.io.IOException(L10n.t("err_download_incomplete_prefix") + label);
            }
            ok = true;
        } finally {
            conn.disconnect();
            if (!ok) part.delete();
        }
        if (dest.exists()) dest.delete();
        if (!part.renameTo(dest)) {
            copyFile(part, dest);
            part.delete();
        }
    }

    private static void extractTarGz(File tarGz, File destDir) throws Exception {
        InputStream fis = new BufferedInputStream(new FileInputStream(tarGz));
        GZIPInputStream gis = new GZIPInputStream(fis);
        byte[] header = new byte[512];
        byte[] buf = new byte[8192];

        List<String[]> pendingSymlinks = new ArrayList<>();
        List<String[]> pendingHardlinks = new ArrayList<>();

        while (true) {
            checkCancelled();
            int read = readFully(gis, header, 0, 512);
            if (read < 512 || isZeroBlock(header)) break;

            String name = parseString(header, 0, 100);
            String prefix = parseString(header, 345, 155);
            if (prefix.length() > 0) name = prefix + "/" + name;
            while (name.startsWith("./")) name = name.substring(2);

            long size = parseOctal(header, 124, 12);
            byte type = header[156];
            String linkName = parseString(header, 157, 100);

            if (name.length() == 0) {
                if (size > 0) skipBytes(gis, ((size + 511) / 512) * 512);
                continue;
            }

            File outFile = new File(destDir, name);
            if (!outFile.getCanonicalPath().startsWith(destDir.getCanonicalPath())) {
                skipBytes(gis, ((size + 511) / 512) * 512);
                continue;
            }

            if (type == '5' || name.endsWith("/")) {
                outFile.mkdirs();
            } else if (type == '2') {
                pendingSymlinks.add(new String[]{name, linkName});
            } else if (type == '1') {
                pendingHardlinks.add(new String[]{name, linkName});
            } else if (type == '0' || type == 0) {
                outFile.getParentFile().mkdirs();
                FileOutputStream fos = new FileOutputStream(outFile);
                long remaining = size;
                while (remaining > 0) {
                    int toRead = (int) Math.min(buf.length, remaining);
                    int r = gis.read(buf, 0, toRead);
                    if (r <= 0) break;
                    fos.write(buf, 0, r);
                    remaining -= r;
                }
                fos.close();

                int mode = (int) parseOctal(header, 100, 8);
                if ((mode & 0111) != 0) {
                    outFile.setExecutable(true, false);
                }
            }

            long pad = (512 - (size % 512)) % 512;
            if (pad > 0) skipBytes(gis, pad);
        }
        gis.close();

        for (String[] pair : pendingHardlinks) {
            File outFile = new File(destDir, pair[0]);
            String linkName = pair[1];
            while (linkName.startsWith("./")) linkName = linkName.substring(2);
            File target = linkName.startsWith("/")
                    ? new File(destDir, linkName.substring(1))
                    : new File(destDir, linkName);
            outFile.getParentFile().mkdirs();
            if (outFile.exists()) outFile.delete();
            if (target.exists()) {
                boolean linked = false;
                try {
                    android.system.Os.link(target.getAbsolutePath(), outFile.getAbsolutePath());
                    linked = outFile.exists();
                } catch (Throwable ignored) {}
                if (!linked) {
                    copyFile(target, outFile);
                    outFile.setExecutable(target.canExecute(), false);
                }
            }
        }

        for (String[] pair : pendingSymlinks) {
            File outFile = new File(destDir, pair[0]);
            String linkName = pair[1];
            outFile.getParentFile().mkdirs();
            if (outFile.exists()) outFile.delete();
            boolean created = false;
            try {
                android.system.Os.symlink(linkName, outFile.getAbsolutePath());
                created = (android.system.Os.lstat(outFile.getAbsolutePath()) != null);
            } catch (Throwable ignored) {}
            if (!created) {
                materializeTarget(destDir, outFile, linkName);
            }
        }

        ensureEssentialBinaries(destDir);
    }

    private static void materializeTarget(File rootfs, File outFile, String linkName) {
        try {
            File resolved = linkName.startsWith("/")
                    ? new File(rootfs, linkName.substring(1))
                    : new File(outFile.getParentFile(), linkName);
            if (resolved.exists() && resolved.isFile()) {
                copyFile(resolved, outFile);
                outFile.setExecutable(true, false);
            }
        } catch (Exception ignored) {}
    }

    private static boolean pathExistsOrSymlink(File f) {
        try {
            return android.system.Os.lstat(f.getAbsolutePath()) != null;
        } catch (Throwable t) {
            return f.exists();
        }
    }

    static void ensureEssentialBinaries(File rootfs) {
        File binDir = new File(rootfs, "bin");
        binDir.mkdirs();
        File binSh = new File(binDir, "sh");
        File busybox = new File(binDir, "busybox");
        try {
            if (busybox.exists()) busybox.setExecutable(true, false);
            if (busybox.exists() && busybox.isFile() && !binSh.exists()) {
                if (pathExistsOrSymlink(binSh)) binSh.delete();
                copyFile(busybox, binSh);
            }
            if (binSh.exists()) binSh.setExecutable(true, false);
        } catch (Exception ignored) {}
    }

    private static int readFully(InputStream in, byte[] b, int off, int len) throws Exception {
        int total = 0;
        while (total < len) {
            int r = in.read(b, off + total, len - total);
            if (r < 0) break;
            total += r;
        }
        return total;
    }

    private static void skipBytes(InputStream in, long n) throws Exception {
        while (n > 0) {
            long s = in.skip(n);
            if (s <= 0) {
                if (in.read() < 0) break;
                s = 1;
            }
            n -= s;
        }
    }

    private static boolean isZeroBlock(byte[] b) {
        for (byte v : b) if (v != 0) return false;
        return true;
    }

    private static String parseString(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && b[end] != 0) end++;
        return new String(b, off, end - off);
    }

    private static long parseOctal(byte[] b, int off, int len) {
        long val = 0;
        int end = off + len;
        for (int i = off; i < end; i++) {
            byte c = b[i];
            if (c == 0 || c == ' ') continue;
            if (c >= '0' && c <= '7') val = (val << 3) + (c - '0');
        }
        return val;
    }

    private static void copyFile(File src, File dst) throws Exception {
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    // نتائج فحص الخيارات الاختيارية في نسخة proot الموجودة (تختلف النسخ في دعمها)
    private static final Map<String, Boolean> PROOT_FLAGS = new HashMap<>();

    /**
     * يجرّب تشغيل proot بالخيار فعلياً: إن أجاب "unknown option" فهو غير مدعوم.
     * لا يُخزَّن الجواب إلا إذا أمكن التشغيل (وجود /bin/sh داخل rootfs).
     */
    private static boolean prootSupports(Context c, File rootfs, String flag) {
        synchronized (PROOT_FLAGS) {
            Boolean known = PROOT_FLAGS.get(flag);
            if (known != null) return known;
        }
        File sh = new File(rootfs, "bin/sh");
        if (!sh.exists()) return false;
        boolean supported = false;
        boolean conclusive = false;
        try {
            List<String> t = new ArrayList<>();
            t.add(prootBin(c).getAbsolutePath());
            t.add(flag);
            t.add("-0");
            t.add("-r");
            t.add(rootfs.getAbsolutePath());
            t.add("-w");
            t.add("/");
            t.add("/bin/sh");
            t.add("-c");
            t.add("exit 0");
            ProcessBuilder pb = new ProcessBuilder(t);
            File tmp = new File(c.getCacheDir(), "proot_tmp");
            tmp.mkdirs();
            pb.environment().put("PROOT_TMP_DIR", tmp.getAbsolutePath());
            pb.environment().put("PROOT_NO_SECCOMP", "1");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"))) {
                String line;
                while ((line = r.readLine()) != null) out.append(line).append('\n');
            }
            int code = p.waitFor();
            String o = out.toString();
            if (o.contains("unknown option") || o.contains("invalid option")) {
                supported = false;
                conclusive = true;
            } else if (code == 0) {
                supported = true;
                conclusive = true;
            }
            logLine(L10n.t("log_proot_check_prefix") + flag + ": " + (supported ? L10n.t("text_supported") : L10n.t("suffix_unsupported")));
        } catch (Throwable ignored) {}
        if (conclusive) {
            synchronized (PROOT_FLAGS) { PROOT_FLAGS.put(flag, supported); }
        }
        return supported;
    }

    static List<String> buildProotCommand(Context c, String innerCmd) {
        File rootfs = rootfsDir(c);
        ensureEssentialBinaries(rootfs);
        // mktemp وغيره يحتاجون /tmp و/var/tmp؛ قد لا يُنشآن عند فك الضغط
        for (String d : new String[]{"tmp", "var/tmp", "root"}) {
            File dir = new File(rootfs, d);
            dir.mkdirs();
            dir.setReadable(true, false);
            dir.setWritable(true, false);
            dir.setExecutable(true, false);
        }
        NetBridge.ensureStarted();
        ensureHostsAndResolv(c, rootfs);
        List<String> cmd = new ArrayList<>();
        cmd.add(prootBin(c).getAbsolutePath());
        if (prootSupports(c, rootfs, "-L")) cmd.add("-L");
        if (prootSupports(c, rootfs, "--link2symlink")) cmd.add("--link2symlink");
        cmd.add("-0");
        cmd.add("-r");
        cmd.add(rootfs.getAbsolutePath());
        cmd.add("-b");
        cmd.add("/dev");
        if (new File("/dev/urandom").exists()) {
            cmd.add("-b");
            cmd.add("/dev/urandom:/dev/random");
        }
        cmd.add("-b");
        cmd.add("/proc");
        cmd.add("-b");
        cmd.add("/sys");
        cmd.add("-b");
        cmd.add(c.getFilesDir().getAbsolutePath() + ":/app_files");
        if (new File("/sdcard").exists()) {
            cmd.add("-b");
            cmd.add("/sdcard:/sdcard");
        }
        cmd.add("-w");
        cmd.add("/root");
        cmd.add("/bin/sh");
        cmd.add("-c");
        // LD_PRELOAD يُضبط داخل البيئة فقط (لو وُضع في بيئة proot نفسه لحاول linker أندرويد تحميله)
        cmd.add(CompatShim.preamble() + innerCmd);
        return cmd;
    }

    // مواقع شائعة تُحل من جهة التطبيق وتُكتب في /etc/hosts حتى لو تعطل DNS داخل proot
    private static final String[] PREFETCH_HOSTS = {
        "dl-cdn.alpinelinux.org", "uk.alpinelinux.org", "mirror.leaseweb.com",
        "pypi.org", "files.pythonhosted.org", "github.com", "raw.githubusercontent.com",
        "objects.githubusercontent.com", "registry.npmjs.org", "example.com"
    };

    /** عناوين DNS الحالية لشبكة الجهاز (IPv4 فقط). */
    private static List<String> deviceDnsServers(Context c) {
        List<String> out = new ArrayList<>();
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network n = cm.getActiveNetwork();
                if (n != null) {
                    LinkProperties lp = cm.getLinkProperties(n);
                    if (lp != null) {
                        for (java.net.InetAddress a : lp.getDnsServers()) {
                            if (a instanceof java.net.Inet4Address) out.add(a.getHostAddress());
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void ensureHostsAndResolv(Context c, File rootfs) {
        try {
            File etcDir = new File(rootfs, "etc");
            etcDir.mkdirs();

            // /etc/hosts: localhost + أسماء محلولة من جهة التطبيق
            StringBuilder hosts = new StringBuilder("127.0.0.1 localhost\n::1 localhost\n");
            try {
                hosts.append(NetBridge.hostsBlockFor(PREFETCH_HOSTS));
            } catch (Throwable ignored) {}
            try (FileOutputStream fos = new FileOutputStream(new File(etcDir, "hosts"))) {
                fos.write(hosts.toString().getBytes("UTF-8"));
            }

            // /etc/resolv.conf: DNS الجهاز أولاً (حتى 2) ثم عناوين عامة (musl يقرأ 3 كحد أقصى)
            List<String> ns = new ArrayList<>(deviceDnsServers(c));
            if (ns.size() > 2) ns = new ArrayList<>(ns.subList(0, 2));
            String[] fallback = {"1.1.1.1", "8.8.8.8", "9.9.9.9"};
            for (String f : fallback) {
                if (ns.size() >= 3) break;
                if (!ns.contains(f)) ns.add(f);
            }
            StringBuilder rc = new StringBuilder();
            for (String s : ns) rc.append("nameserver ").append(s).append('\n');
            rc.append("options timeout:3 attempts:2\n");
            try (FileOutputStream fos = new FileOutputStream(new File(etcDir, "resolv.conf"))) {
                fos.write(rc.toString().getBytes("UTF-8"));
            }
        } catch (Exception ignored) {}
    }

    /** يضيف متغيرات الوكيل المحلي إلى بيئة عملية proot ليمر الإنترنت عبر جسر التطبيق. */
    static void applyNetEnv(Map<String, String> env) {
        String proxy = NetBridge.proxyUrl();
        if (proxy == null) return;
        env.put("http_proxy", proxy);
        env.put("https_proxy", proxy);
        env.put("HTTP_PROXY", proxy);
        env.put("HTTPS_PROXY", proxy);
        env.put("ALL_PROXY", proxy);
        env.put("no_proxy", "localhost,127.0.0.1,::1");
        env.put("NO_PROXY", "localhost,127.0.0.1,::1");
        env.put("PIP_DISABLE_PIP_VERSION_CHECK", "1");
    }

    /** بعد اكتمال التجهيز: مستودعات Alpine الحقيقية لتعمل apk add داخل البيئة (عبر الجسر). */
    private static void writeOnlineRepositories(File rootfs) {
        try {
            File apkDir = new File(rootfs, "etc/apk");
            apkDir.mkdirs();
            String repos = "http://dl-cdn.alpinelinux.org/alpine/v3.20/main\n"
                    + "http://dl-cdn.alpinelinux.org/alpine/v3.20/community\n";
            try (FileOutputStream fos = new FileOutputStream(new File(apkDir, "repositories"))) {
                fos.write(repos.getBytes("UTF-8"));
            }
        } catch (Exception ignored) {}
    }

    /** عملية proot جاهزة (بيئة + شبكة) لتشغيل أمر داخل النظام المعزول. */
    static ProcessBuilder newProotProcess(Context c, String innerCmd) {
        ProcessBuilder pb = new ProcessBuilder(buildProotCommand(c, innerCmd));
        File tmp = new File(c.getCacheDir(), "proot_tmp");
        tmp.mkdirs();
        Map<String, String> env = pb.environment();
        env.put("PROOT_TMP_DIR", tmp.getAbsolutePath());
        env.put("PROOT_NO_SECCOMP", "1");
        env.put("HOME", "/root");
        env.put("TERM", "xterm-256color");
        env.put("LANG", "C.UTF-8");
        env.put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        applyNetEnv(env);
        pb.redirectErrorStream(true);
        return pb;
    }

    /** هل حزمة apk مثبتة (حسب قاعدة بيانات apk)؟ */
    static boolean isPkgInstalled(Context c, String pkg) {
        try {
            return parseInstalledPackages(new File(rootfsDir(c), "lib/apk/db/installed")).contains(pkg);
        } catch (Throwable t) {
            return false;
        }
    }

    private static final String[] BIN_DIRS = {"usr/local/bin", "usr/bin", "bin", "usr/local/sbin", "usr/sbin", "sbin"};

    /** هل الأمر موجود داخل نظام الملفات المعزول؟ (فحص مباشر بلا تشغيل proot، ويشمل الروابط الرمزية). */
    static boolean commandExists(Context c, String name) {
        if (name == null || name.isEmpty() || name.indexOf('/') >= 0) return false;
        File rootfs = rootfsDir(c);
        for (String d : BIN_DIRS) {
            if (pathExistsOrSymlink(new File(rootfs, d + "/" + name))) return true;
        }
        return false;
    }

    static boolean isNoisySystemLine(String line) {
        if (line == null) return true;
        String t = line.trim();
        if (t.isEmpty()) return true;
        if (t.startsWith("proot warning:")) return true;
        if (t.startsWith("fetch http")) return true;
        if (t.startsWith("v3.") && t.contains("[http")) return true;
        if (t.startsWith("OK: ") && t.contains("distinct packages")) return true;
        if (t.startsWith("(") && t.contains("/") && t.contains("Installing ")) return true;
        if (t.startsWith("Executing ")) return true;
        return false;
    }

    private static int runApkWithRetry(Context c, String apkCmd, int maxAttempts, String st, int minPct, int maxPct) throws Exception {
        int code = -1;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            checkCancelled();
            code = runApkWithProgress(c, apkCmd, st, minPct, maxPct);
            if (code == 0) return 0;
            if (attempt < maxAttempts && !cancelRequested) {
                writeNetworkConfig(rootfsDir(c), 0);
                emit(st, L10n.t("step_retry_prefix") + attempt + "/" + maxAttempts + ")", currentPercent, -1);
                try {
                    Thread.sleep(1500L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return code;
    }

    private static int runApkWithProgress(Context c, String innerCmd, String st, int minPct, int maxPct) throws Exception {
        List<String> cmd = buildProotCommand(c, innerCmd);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        File tmp = new File(c.getCacheDir(), "proot_tmp");
        tmp.mkdirs();
        pb.environment().put("PROOT_TMP_DIR", tmp.getAbsolutePath());
        pb.environment().put("PROOT_NO_SECCOMP", "1");
        pb.environment().put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        pb.environment().put("HOME", "/root");
        pb.environment().put("TERM", "xterm-256color");
        applyNetEnv(pb.environment());
        pb.redirectErrorStream(true);

        lastProotError = null;
        Process p = pb.start();
        activeEnvProc = p;
        int lastLoggedPct = -1;
        final java.util.LinkedList<String> tail = new java.util.LinkedList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (cancelRequested) {
                    killProcessTree(p);
                    break;
                }
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("proot warning:")) continue;
                if (!(trimmed.startsWith("(") && trimmed.indexOf('/') > 0)) {
                    tail.add(trimmed);
                    if (tail.size() > 30) tail.removeFirst();
                }
                if (trimmed.startsWith("proot error")) lastProotError = trimmed;

                int slashIdx = trimmed.indexOf('/');
                int closeParen = trimmed.indexOf(')');
                if (trimmed.startsWith("(") && slashIdx > 1 && closeParen > slashIdx + 1) {
                    try {
                        int curItem = Integer.parseInt(trimmed.substring(1, slashIdx).trim());
                        int totalItems = Integer.parseInt(trimmed.substring(slashIdx + 1, closeParen).trim());
                        if (totalItems > 0 && curItem >= 0 && curItem <= totalItems) {
                            int span = Math.max(1, maxPct - minPct);
                            int pct = minPct + ((curItem * span) / totalItems);
                            String actionText = trimmed.contains("Installing ")
                                    ? L10n.t("step_installing_pkgs_prefix") + curItem + "/" + totalItems + ")"
                                    : L10n.t("step_downloading_pkgs_prefix") + curItem + "/" + totalItems + ")";
                            emit(st, actionText, pct, -1);
                            if (pct / 10 != lastLoggedPct / 10 || curItem == totalItems) {
                                lastLoggedPct = pct;
                                logLine("• " + actionText + " · " + pct + "%");
                            }
                        }
                    } catch (NumberFormatException ignored) {}
                }
            }
        } finally {
            int code = p.waitFor();
            activeEnvProc = null;
            if (code != 0 && !cancelRequested) {
                logLine(L10n.t("log_last_apk_output_prefix") + code + "):");
                for (String t : tail) logLine("› " + t);
            }
            return code;
        }
    }
}
