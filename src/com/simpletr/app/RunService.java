package com.simpletr.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** خدمة مقدّمة بسيطة: تُبقي العملية والمعالج مستيقظين ما دام هناك سكربت يعمل، وتعرض إشعاراً للرجوع للتطبيق. */
public class RunService extends Service {
    private static final String CH = "simpletr_run";
    private static final int NID = 4101;
    static final String ACT_STOP_ALL = "com.simpletr.app.STOP_ALL";

    private PowerManager.WakeLock wl;

    static void update(Context c, int running) {
        try {
            Intent i = new Intent(c, RunService.class);
            if (running <= 0) {
                c.stopService(i);
                return;
            }
            i.putExtra("count", running);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) {}
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACT_STOP_ALL.equals(intent.getAction())) {
            Sessions.stopAll();
            // لو لم تكن هناك جلسات عاملة فعلاً نغلق الخدمة بأنفسنا
            if (Sessions.runningCount() == 0) stopSelf();
            return START_NOT_STICKY;
        }
        int n = intent == null ? Math.max(1, Sessions.runningCount()) : intent.getIntExtra("count", 1);
        try {
            startForeground(NID, buildNotification(n));
        } catch (Throwable ignored) {}
        try {
            if (wl == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "simpleTR:sessions");
                wl.setReferenceCounted(false);
            }
            if (!wl.isHeld()) wl.acquire();
        } catch (Throwable ignored) {}
        return START_NOT_STICKY;
    }

    private Notification buildNotification(int n) {
        L10n.refresh();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            if (nm != null && nm.getNotificationChannel(CH) == null) {
                NotificationChannel ch = new NotificationChannel(CH, "simpleTR", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            b = new Notification.Builder(this, CH);
        } else {
            b = new Notification.Builder(this);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT);
        Intent stop = new Intent(this, RunService.class).setAction(ACT_STOP_ALL);
        PendingIntent sp = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_UPDATE_CURRENT);
        b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(L10n.t("notif_title_prefix") + n + L10n.t("notif_title_suffix"))
                .setContentText(L10n.t("notif_text"))
                .setContentIntent(pi)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,
                        L10n.t("sessions_stop_all"), sp).build());
        return b.build();
    }

    @Override
    public void onDestroy() {
        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Throwable ignored) {}
        super.onDestroy();
    }
}
