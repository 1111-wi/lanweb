package cn.lanweb.server;


import cn.lanweb.app.R;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** 前台服务：承载 HTTP 服务与 mDNS 广播，退出界面后继续在通知栏运行。 */
public class ServerService extends Service {
    public static final String ACTION_START = "cn.lanweb.server.action.START";
    public static final String ACTION_STOP = "cn.lanweb.server.action.STOP";
    public static final String ACTION_RESTART = "cn.lanweb.server.action.RESTART";
    public static final String ACTION_REFRESH = "cn.lanweb.server.action.REFRESH";

    public static void requestStart(Context c) {
        Intent i = new Intent(c, ServerService.class).setAction(ACTION_START);
        startCompat(c, i);
    }

    public static void requestRestart(Context c) {
        ServerController ctl = ServerController.get(c);
        if (!ctl.isRunning() && !ctl.isDesiredRunning()) {
            return;
        }
        c.startService(new Intent(c, ServerService.class).setAction(ACTION_RESTART));
    }

    public static void requestRefresh(Context c) {
        ServerController ctl = ServerController.get(c);
        if (!ctl.isRunning() && !ctl.isDesiredRunning()) {
            return;
        }
        c.startService(new Intent(c, ServerService.class).setAction(ACTION_REFRESH));
    }

    private static void startCompat(Context c, Intent i) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            c.startForegroundService(i);
        } else {
            c.startService(i);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ServerController.ensureChannel(this);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ServerController ctl = ServerController.get(this);
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            ctl.doStop();
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_RESTART.equals(action)) {
            if (!ctl.isRunning() && !ctl.isDesiredRunning()) {
                stopSelf();
                return START_NOT_STICKY;
            }
            startForegroundCompat("正在重启服务…");
            boolean ok = ctl.restartIfRunning();
            if (ok) {
                refreshNotification();
                return START_STICKY;
            }
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_REFRESH.equals(action)) {
            ctl.refreshNetwork();
            if (ctl.isRunning()) {
                refreshNotification();
                return START_STICKY;
            }
            stopSelf();
            return START_NOT_STICKY;
        }
        // ACTION_START 或系统重建（intent == null）
        boolean stickyRestart = intent == null;
        if (stickyRestart && !ctl.isDesiredRunning()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForegroundCompat("正在启动服务…");
        ctl.refreshNetwork();
        boolean ok = ctl.doStart();
        if (ok) {
            refreshNotification();
            return START_STICKY;
        }
        stopForegroundCompat();
        stopSelf();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        ServerController.get(this).doStop();
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // 从最近任务划掉界面时保持服务运行，用户可在通知栏停止
        super.onTaskRemoved(rootIntent);
    }

    private void startForegroundCompat(String text) {
        Notification n = buildNotification(text);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ServerController.NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(ServerController.NOTIF_ID, n);
        }
    }

    private void stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
    }

    private void refreshNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(ServerController.NOTIF_ID,
                        buildNotification(ServerController.get(this).notificationText()));
            }
        } catch (Throwable ignored) {
        }
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent content = PendingIntent.getActivity(this, 1, open, piFlags);
        Intent stop = new Intent(this, ServerService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 2, stop, piFlags);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, ServerController.CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(R.drawable.ic_stat_server)
                .setContentTitle("局域网文件服务")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(content)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(0, "停止服务", stopPi);
        return b.build();
    }
}