package cn.lanweb.mobile;


import cn.lanweb.app.R;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.List;

/**
 * 传输前台服务：下载/上传任务在后台继续执行时，把实时进度放进通知栏。
 * 任务队列仍在 Downloads / Uploads 里；这里只负责保活和通知。
 */
public class TransferService extends Service {
    private static final String CHANNEL = "lanweb_transfer";
    private static final int NOTIFY_ID = 4107;

    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean listening;
    private boolean updating;

    private final Runnable listener = new Runnable() {
        @Override
        public void run() {
            schedule();
        }
    };

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            updating = false;
            updateNotification();
        }
    };

    public static void start(Context c) {
        if (c == null) {
            return;
        }
        try {
            Intent i = new Intent(c.getApplicationContext(), TransferService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                c.getApplicationContext().startForegroundService(i);
            } else {
                c.getApplicationContext().startService(i);
            }
        } catch (Exception ignored) {
            // 系统限制后台启动时，任务仍会在进程内执行；只是没有通知栏进度
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "传输进度",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("下载和上传任务的后台进度");
            ch.setShowBadge(false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(ch);
            }
        }
        Downloads.get(this).addListener(listener);
        Uploads.get(this).addListener(listener);
        listening = true;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (activeCount() == 0) {
            stopSelf();
            return START_NOT_STICKY;
        }
        updateNotification();
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        if (listening) {
            Downloads.get(this).removeListener(listener);
            Uploads.get(this).removeListener(listener);
            listening = false;
        }
        main.removeCallbacks(refresh);
        try {
            stopForeground(true);
        } catch (Exception ignored) {
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.cancel(NOTIFY_ID);
        }
        super.onDestroy();
    }

    private void schedule() {
        if (updating) {
            return;
        }
        updating = true;
        main.removeCallbacks(refresh);
        main.postDelayed(refresh, 350);
    }

    private int activeCount() {
        return Downloads.get(this).activeCount() + Uploads.get(this).activeCount();
    }

    private void updateNotification() {
        if (activeCount() == 0) {
            stopForeground(true);
            stopSelf();
            return;
        }
        Notification n = buildNotification();
        try {
            startForeground(NOTIFY_ID, n);
        } catch (Exception ignored) {
        }
    }

    private Notification buildNotification() {
        List<Downloads.Job> downloads = Downloads.get(this).snapshot();
        List<Uploads.Job> uploads = Uploads.get(this).snapshot();

        int dActive = 0;
        int uActive = 0;
        int dQueued = 0;
        int uQueued = 0;
        long bytes = 0;
        long total = 0;
        double speed = 0;
        String first = "";

        for (Downloads.Job j : downloads) {
            if (!j.active()) {
                continue;
            }
            dActive++;
            if (Downloads.QUEUED.equals(j.state)) {
                dQueued++;
            }
            if (j.bytes > 0) {
                bytes += j.bytes;
            }
            if (j.total > 0) {
                total += j.total;
            }
            if (Downloads.RUNNING.equals(j.state)) {
                speed += j.speed;
            }
            if (first.isEmpty()) {
                first = j.name;
            }
        }
        for (Uploads.Job j : uploads) {
            if (!j.active()) {
                continue;
            }
            uActive++;
            if (Uploads.QUEUED.equals(j.state)) {
                uQueued++;
            }
            if (j.bytes > 0) {
                bytes += j.bytes;
            }
            if (j.total > 0) {
                total += j.total;
            }
            if (Uploads.RUNNING.equals(j.state)) {
                speed += j.speed;
            }
            if (first.isEmpty()) {
                first = j.name;
            }
        }

        String title = "正在传输";
        StringBuilder text = new StringBuilder();
        if (dActive > 0) {
            text.append("下载 ").append(dActive);
        }
        if (uActive > 0) {
            if (text.length() > 0) {
                text.append(" · ");
            }
            text.append("上传 ").append(uActive);
        }
        if (speed > 0) {
            text.append(" · ").append(Downloads.speedText(speed));
        }
        if (!first.isEmpty()) {
            text.append(" · ").append(first);
        }

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(R.drawable.ic_upload)
                .setContentTitle(title)
                .setContentText(text)
                .setColor(Ui.ACCENT)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setVisibility(Notification.VISIBILITY_PUBLIC);

        if (total > 0) {
            int pct = (int) Math.min(100, bytes * 100 / total);
            b.setProgress(100, pct, false);
        } else {
            b.setProgress(0, 0, true);
        }

        Intent open = new Intent(this, DownloadsActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra("mode", uActive > 0 && dActive == 0 ? "upload" : "download");
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        b.setContentIntent(PendingIntent.getActivity(this, 0, open, flags));
        return b.build();
    }
}
