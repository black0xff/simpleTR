package com.simpletr.app;

import android.content.Context;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * سجلّ الجلسات (السكربتات العاملة والمنتهية) على مستوى التطبيق.
 * يبقى حياً طالما عملية التطبيق حية؛ وخدمة مقدّمة (RunService) تحمي العملية أثناء وجود سكربت يعمل.
 */
final class Sessions {
    private Sessions() {}

    private static final List<Session> ALL = new ArrayList<>();
    private static int nextId = 1;
    private static Context app;
    private static int lastRunning = -1;

    static synchronized Session create(Context c, File script) {
        app = c.getApplicationContext();
        int inst = 0;
        for (Session s : ALL) {
            if (s.script.getAbsolutePath().equals(script.getAbsolutePath())) inst = Math.max(inst, s.instance);
        }
        Session s = new Session(c, nextId++, script, inst + 1);
        ALL.add(s);
        return s;
    }

    static synchronized Session get(int id) {
        for (Session s : ALL) if (s.id == id) return s;
        return null;
    }

    static synchronized List<Session> all() {
        return new ArrayList<>(ALL);
    }

    static synchronized List<Session> runningFor(File script) {
        List<Session> r = new ArrayList<>();
        for (Session s : ALL) {
            if (s.isRunning() && s.script.getAbsolutePath().equals(script.getAbsolutePath())) r.add(s);
        }
        return r;
    }

    static synchronized int runningCount() {
        int n = 0;
        for (Session s : ALL) if (s.isRunning()) n++;
        return n;
    }

    static synchronized boolean hasFinished() {
        for (Session s : ALL) if (s.isDone()) return true;
        return false;
    }

    static void remove(Session s) {
        synchronized (Sessions.class) { ALL.remove(s); }
        s.dispose();
        onStateChanged();
    }

    static void stopAll() {
        for (Session s : all()) if (s.isRunning()) s.stop();
    }

    static void clearFinished() {
        for (Session s : all()) if (s.isDone()) remove(s);
    }

    /** يُستدعى عند أي تغيّر في حالة الجلسات: يشغّل/يحدّث/يوقف الخدمة المقدّمة حسب عدد العاملة. */
    static void onStateChanged() {
        final Context c;
        final int n;
        synchronized (Sessions.class) {
            c = app;
            n = runningCount();
            if (n == lastRunning) return;
            lastRunning = n;
        }
        if (c != null) RunService.update(c, n);
    }
}
