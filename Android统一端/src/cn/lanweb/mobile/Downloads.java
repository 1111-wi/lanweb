package cn.lanweb.mobile;


import cn.lanweb.app.R;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 全局下载队列：浏览页往里加任务，下载页看进度和速度，离开浏览页也不会中断 */
public class Downloads {
    public static final String QUEUED = "排队中";
    public static final String RUNNING = "下载中";
    public static final String DONE = "已完成";
    public static final String FAILED = "失败";
    public static final String CANCELLED = "已取消";

    public static class Job {
        public final int id;
        public final String name;
        public final String url;
        public final String relDir;
        public final String root;

        public volatile String state = QUEUED;
        public volatile long bytes = 0;
        public volatile long total = -1;
        public volatile double speed = 0;
        public volatile String error = "";
        public volatile String savedPath = "";
        public volatile String savedUri = "";

        volatile boolean cancel = false;
        volatile Cfg cfg;
        volatile Http.Progress progress;

        Job(int id, String url, String relDir, String name, String root) {
            this.id = id;
            this.url = url == null ? "" : url;
            this.relDir = relDir == null ? "" : relDir;
            this.name = name == null || name.isEmpty() ? "file" : name;
            this.root = root == null ? "局域网文件服务" : root;
        }

        Http.Progress progress() {
            return progress;
        }

        public boolean active() {
            return QUEUED.equals(state) || RUNNING.equals(state);
        }

        /** 0..100，总量未知时返回 -1 */
        public int percent() {
            if (total > 0) {
                return (int) Math.min(100, bytes * 100 / total);
            }
            return -1;
        }

        public String where() {
            return relDir.isEmpty() ? "根目录" : relDir.replace('/', '›');
        }

        /** 剩余时间：总量和速度都已知时估算 */
        public String etaText() {
            if (RUNNING.equals(state) && total > 0 && speed > 1 && bytes < total) {
                return "约剩 " + formatEta((long) ((total - bytes) / speed));
            }
            return "";
        }
    }

    public static String formatEta(long seconds) {
        if (seconds < 0) {
            return "—";
        }
        if (seconds < 1) {
            return "不足 1 秒";
        }
        if (seconds >= 3600) {
            return (seconds / 3600) + " 小时 " + ((seconds % 3600) / 60) + " 分";
        }
        if (seconds >= 60) {
            long m = seconds / 60;
            long s = seconds % 60;
            return s == 0 ? (m + " 分") : (m + " 分 " + s + " 秒");
        }
        return seconds + " 秒";
    }

    private static Downloads instance;

    private static final String PREF = "lanweb_downloads";
    private static final String KEY = "history";
    private static final int HISTORY_MAX = 300;

    public static synchronized Downloads get(Context c) {
        if (instance == null) {
            instance = new Downloads(c.getApplicationContext());
        }
        return instance;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Job> jobs = new ArrayList<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final AtomicInteger seq = new AtomicInteger(1);

    private ThreadPoolExecutor pool;
    private int poolSize = 0;

    private Downloads(Context app) {
        this.app = app;
        loadHistory();
    }

    /** 上次运行留下的已结束任务，重启后还能在「已下载」里看到并删文件 */
    private void loadHistory() {
        String raw = app.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String name = o.optString("name", "");
                if (name.isEmpty()) {
                    continue;
                }
                Job j = new Job(seq.getAndIncrement(), o.optString("url", ""), o.optString("relDir", ""),
                        name, o.optString("root", "局域网文件服务"));
                j.state = o.optString("state", DONE);
                j.bytes = o.optLong("bytes", 0);
                j.total = o.optLong("total", -1);
                j.error = o.optString("error", "");
                j.savedUri = o.optString("savedUri", "");
                j.savedPath = o.optString("savedPath", "");
                jobs.add(j);
            }
        } catch (Exception ignored) {
        }
    }

    private void persist() {
        JSONArray arr = new JSONArray();
        synchronized (this) {
            for (Job j : jobs) {
                if (j.active()) {
                    continue;
                }
                try {
                    JSONObject o = new JSONObject();
                    o.put("name", j.name);
                    o.put("url", j.url);
                    o.put("relDir", j.relDir);
                    o.put("root", j.root);
                    o.put("state", j.state);
                    o.put("bytes", j.bytes);
                    o.put("total", j.total);
                    o.put("error", j.error == null ? "" : j.error);
                    o.put("savedUri", j.savedUri == null ? "" : j.savedUri);
                    o.put("savedPath", j.savedPath == null ? "" : j.savedPath);
                    arr.put(o);
                } catch (Exception ignored) {
                }
            }
        }
        JSONArray out = new JSONArray();
        int start = Math.max(0, arr.length() - HISTORY_MAX);
        for (int i = start; i < arr.length(); i++) {
            try {
                out.put(arr.get(i));
            } catch (Exception ignored) {
            }
        }
        app.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY, out.toString()).apply();
    }

    public Job newJob(String url, String relDir, String name, String root) {
        return new Job(seq.getAndIncrement(), url, relDir, name, root);
    }

    public void enqueue(Cfg cfg, List<Job> batch) {
        if (batch == null || batch.isEmpty()) {
            return;
        }
        synchronized (this) {
            jobs.addAll(batch);
        }
        ensurePool(Settings.threads(app));
        for (final Job j : batch) {
            j.cfg = cfg;
            j.progress = progressOf(j);
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    perform(j);
                }
            });
        }
        changed();
        TransferService.start(app);
    }

    private void ensurePool(int threads) {
        if (pool != null && poolSize == threads) {
            return;
        }
        if (pool != null) {
            pool.shutdown();
        }
        pool = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS,
                new LinkedBlockingQueue<Runnable>());
        pool.allowCoreThreadTimeOut(true);
        poolSize = threads;
    }

    private static final int MAX_AUTO_RETRY = 2;

    private void perform(Job j) {
        if (j.cancel) {
            j.state = CANCELLED;
            changed();
            return;
        }
        j.state = RUNNING;
        j.bytes = 0;
        j.total = -1;
        j.speed = 0;
        j.error = "";
        changed();
        Exception last = null;
        try {
            for (int attempt = 0; attempt <= MAX_AUTO_RETRY; attempt++) {
                if (j.cancel) {
                    j.state = CANCELLED;
                    j.error = "已取消";
                    break;
                }
                try {
                    save(j);
                    j.state = j.cancel ? CANCELLED : DONE;
                    if (DONE.equals(j.state) && j.total > 0) {
                        j.bytes = j.total;
                    }
                    j.error = "";
                    last = null;
                    break;
                } catch (Exception e) {
                    last = e;
                    if (j.cancel) {
                        j.state = CANCELLED;
                        j.error = "已取消";
                        break;
                    }
                    boolean retryable = !(e instanceof Http.ApiException);
                    if (attempt < MAX_AUTO_RETRY && retryable) {
                        j.error = "网络波动，正在续传重试（" + (attempt + 1) + "/" + MAX_AUTO_RETRY + "）…";
                        changed();
                        try {
                            Thread.sleep(attempt == 0 ? 1000L : 2500L);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            j.cancel = true;
                            j.state = CANCELLED;
                            j.error = "已取消";
                            break;
                        }
                        // 重试前保留已下载分片与进度，Multi 会从各分片末尾继续
                        continue;
                    }
                    j.state = j.cancel ? CANCELLED : FAILED;
                    j.error = j.cancel ? "已取消" : reason(e);
                    break;
                }
            }
        } finally {
            j.speed = 0;
            changed();
            persist();
        }
    }

    private void save(Job j) throws Exception {
        String rel = j.relDir.isEmpty() ? j.root : j.root + "/" + j.relDir;
        if (Settings.dateFolder(app)) {
            String day = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
            rel = j.root + "/" + day + (j.relDir.isEmpty() ? "" : "/" + j.relDir);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            Sink29.save(app, j, rel);
        } else {
            saveLegacy(j, rel);
        }
    }

    private void saveLegacy(Job j, String rel) throws Exception {
        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), rel);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IllegalStateException("无法创建目录 " + rel);
        }
        File f = unique(dir, j.name);
        FileOutputStream fos = new FileOutputStream(f);
        boolean ok = false;
        try {
            Multi.download(j.cfg, j.url, fos, j.progress(), Settings.parts(app),
                    Multi.dirFor(app.getCacheDir(), j.id));
            ok = true;
        } finally {
            try {
                fos.close();
            } catch (Exception ignored) {
            }
            if (!ok) {
                f.delete();
            }
        }
        j.savedPath = f.getAbsolutePath();
        j.savedUri = Uri.fromFile(f).toString();
    }

    private Http.Progress progressOf(final Job j) {
        return new Http.Progress() {
            private long lastAt = 0;
            private long lastBytes = 0;

            @Override
            public void onStart(long total) {
                j.total = total;
                lastAt = System.currentTimeMillis();
                lastBytes = 0;
                changed();
            }

            @Override
            public void onBytes(long read) {
                j.bytes = read;
                long now = System.currentTimeMillis();
                long dt = now - lastAt;
                if (dt >= 350) {
                    double inst = (read - lastBytes) * 1000.0 / dt;
                    j.speed = j.speed <= 0 ? inst : j.speed * 0.55 + inst * 0.45;
                    lastAt = now;
                    lastBytes = read;
                }
            }

            @Override
            public boolean cancelled() {
                return j.cancel;
            }
        };
    }

    private static File unique(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) {
            return f;
        }
        String base = name;
        String ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            ext = name.substring(dot);
        }
        int n = 1;
        while (f.exists()) {
            f = new File(dir, base + "(" + n + ")" + ext);
            n++;
        }
        return f;
    }

    public void cancel(Job j) {
        if (j == null || !j.active()) {
            return;
        }
        j.cancel = true;
        if (QUEUED.equals(j.state)) {
            j.state = CANCELLED;
            changed();
            persist();
        }
    }

    public void cancelAll() {
        List<Job> all;
        synchronized (this) {
            all = new ArrayList<>(jobs);
        }
        for (Job j : all) {
            cancel(j);
        }
    }

    public void clearFinished() {
        synchronized (this) {
            for (int i = jobs.size() - 1; i >= 0; i--) {
                if (!jobs.get(i).active()) {
                    jobs.remove(i);
                }
            }
        }
        changed();
    }

    /** 删掉已经下载到手机里的文件；返回 true 表示文件确实没了（或本来就没有文件） */
    public boolean deleteSaved(Job j) {
        if (j == null) {
            return false;
        }
        try {
            if (!j.savedUri.isEmpty()) {
                Uri u = Uri.parse(j.savedUri);
                String scheme = u.getScheme();
                if ("content".equals(scheme)) {
                    app.getContentResolver().delete(u, null, null);
                } else {
                    String path = u.getPath();
                    if (path != null && !path.isEmpty()) {
                        new File(path).delete();
                    }
                }
            }
            if (!j.savedPath.isEmpty() && !j.savedPath.contains("://")) {
                new File(j.savedPath).delete();
            }
            j.savedUri = "";
            j.savedPath = "";
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 删除一条已完成任务，同时删掉它下载的文件；返回 false 表示文件没删掉 */
    public boolean removeWithFile(Job j) {
        if (j == null || j.active()) {
            return false;
        }
        boolean ok = deleteSaved(j);
        synchronized (this) {
            jobs.remove(j);
        }
        changed();
        persist();
        return ok;
    }

    /** 删除全部已完成任务，同时删掉它们下载的文件；返回删除失败的文件数 */
    public int removeAllFinishedWithFiles() {
        List<Job> gone = new ArrayList<>();
        synchronized (this) {
            for (int i = jobs.size() - 1; i >= 0; i--) {
                if (!jobs.get(i).active()) {
                    gone.add(jobs.remove(i));
                }
            }
        }
        int failed = 0;
        for (Job j : gone) {
            if (!deleteSaved(j)) {
                failed++;
            }
        }
        changed();
        persist();
        return failed;
    }

    public List<Job> snapshot() {
        synchronized (this) {
            return new ArrayList<>(jobs);
        }
    }

    public int activeCount() {
        int n = 0;
        synchronized (this) {
            for (Job j : jobs) {
                if (j.active()) {
                    n++;
                }
            }
        }
        return n;
    }

    public int finishedCount() {
        int n = 0;
        synchronized (this) {
            for (Job j : jobs) {
                if (!j.active()) {
                    n++;
                }
            }
        }
        return n;
    }

    public void addListener(Runnable r) {
        if (r != null && !listeners.contains(r)) {
            listeners.add(r);
        }
    }

    public void removeListener(Runnable r) {
        listeners.remove(r);
    }

    private void changed() {
        if (listeners.isEmpty()) {
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Runnable r : listeners) {
                    try {
                        r.run();
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    public static String speedText(double bps) {
        if (bps <= 0) {
            return "—";
        }
        return Http.human((long) bps) + "/s";
    }

    public static String reason(Exception e) {
        if (e instanceof Http.ApiException) {
            Http.ApiException a = (Http.ApiException) e;
            if (a.status == 401) {
                return "口令已过期";
            }
            if (a.status == 404) {
                return "服务端上找不到这个文件";
            }
            return "服务端返回 " + a.status;
        }
        String m = e.getMessage();
        return m == null || m.isEmpty() ? "下载失败" : m;
    }
}
