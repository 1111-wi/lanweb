package cn.lanweb.mobile;


import cn.lanweb.app.R;
import android.content.Context;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 全局上传队列：上传任务进列表后台执行，离开上传页也不会中断 */
public class Uploads {
    public static final String QUEUED = "排队中";
    public static final String RUNNING = "上传中";
    public static final String DONE = "已完成";
    public static final String FAILED = "失败";
    public static final String CANCELLED = "已取消";
    private static final long MAX_UPLOAD_BYTES = 2L * 1024 * 1024 * 1024;

    public static class Job {
        public final int id;
        public final String name;
        public final String relativePath;
        public final File file;
        public final Uri uri;

        public volatile String state = QUEUED;
        public volatile long bytes = 0;
        public volatile long total = -1;
        public volatile double speed = 0;
        public volatile String error = "";
        public volatile String savedPath = "";

        volatile boolean cancel = false;
        volatile Cfg cfg;
        volatile InputStream input;
        volatile Http.Progress progress;

        Job(int id, File file, Uri uri, String name, String relativePath, long total) {
            this.id = id;
            this.file = file;
            this.uri = uri;
            this.name = name == null || name.isEmpty() ? "file" : name;
            this.relativePath = relativePath == null || relativePath.isEmpty() ? this.name : relativePath;
            this.total = total;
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
            int slash = relativePath.lastIndexOf('/');
            if (slash <= 0) {
                return "服务端接收目录";
            }
            return relativePath.substring(0, slash).replace('/', '›');
        }

        InputStream open(Context c) throws IOException {
            if (file != null) {
                return new FileInputStream(file);
            }
            InputStream in = c.getContentResolver().openInputStream(uri);
            if (in == null) {
                throw new IOException("读不到这个文件");
            }
            return in;
        }

        /** 剩余时间：总量和速度都已知时估算 */
        public String etaText() {
            if (RUNNING.equals(state) && total > 0 && speed > 1 && bytes < total) {
                return "约剩 " + Downloads.formatEta((long) ((total - bytes) / speed));
            }
            return "";
        }
    }

    private static Uploads instance;

    private static final String PREF = "lanweb_uploads";
    private static final String KEY = "history";
    private static final int HISTORY_MAX = 300;

    public static synchronized Uploads get(Context c) {
        if (instance == null) {
            instance = new Uploads(c.getApplicationContext());
        }
        return instance;
    }

    private final Context app;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private final List<Job> jobs = new ArrayList<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final AtomicInteger seq = new AtomicInteger(1);

    private ThreadPoolExecutor pool;
    private int poolSize = 0;

    private Uploads(Context app) {
        this.app = app;
        loadHistory();
    }

    /** 上次运行留下的已结束任务，重启后还能在「上传」页看到 */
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
                Job j = new Job(seq.getAndIncrement(), null, null, name,
                        o.optString("relativePath", name), o.optLong("total", -1));
                j.state = o.optString("state", DONE);
                j.bytes = o.optLong("bytes", 0);
                j.error = o.optString("error", "");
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
                    o.put("relativePath", j.relativePath);
                    o.put("state", j.state);
                    o.put("bytes", j.bytes);
                    o.put("total", j.total);
                    o.put("error", j.error == null ? "" : j.error);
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

    public Job newJob(File file, String relativePath) {
        return new Job(seq.getAndIncrement(), file, null, file == null ? "file" : file.getName(),
                relativePath, file == null ? -1 : file.length());
    }

    public Job newUriJob(Uri uri, String name, long size, String relativePath) {
        return new Job(seq.getAndIncrement(), null, uri, name, relativePath, size);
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

    private void perform(Job j) {
        if (j.cancel) {
            j.state = CANCELLED;
            changed();
            persist();
            return;
        }
        j.state = RUNNING;
        j.bytes = 0;
        if (j.total < 0) {
            j.total = -1;
        }
        j.speed = 0;
        j.error = "";
        changed();
        InputStream in = null;
        try {
            if (j.total > MAX_UPLOAD_BYTES) {
                throw new IOException("文件超过服务端单次上限（2 GB）：" + j.name);
            }
            if (j.file != null && (!j.file.isFile() || !j.file.canRead())) {
                throw new IOException("读不到这个文件：" + j.name);
            }
            in = j.open(app);
            j.input = in;
            JSONObject r = Http.upload(j.cfg, j.relativePath, Http.mimeOf(j.name), in, j.total, j.progress);
            if (!r.optBoolean("ok", false)) {
                throw new IOException("服务端未能保存：" + j.name);
            }
            JSONArray saved = r.optJSONArray("files");
            if (saved == null || saved.length() == 0) {
                throw new IOException("服务端没有确认保存，请升级服务端到 v2.1.0 及以上");
            }
            j.savedPath = saved.optString(0, "");
            j.bytes = j.total > 0 ? j.total : j.bytes;
            j.state = j.cancel ? CANCELLED : DONE;
        } catch (Exception e) {
            j.state = j.cancel ? CANCELLED : FAILED;
            j.error = j.cancel ? "已取消" : reason(e);
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
            j.input = null;
            j.speed = 0;
            changed();
            persist();
        }
    }

    private Http.Progress progressOf(final Job j) {
        return new Http.Progress() {
            private long lastAt = 0;
            private long lastBytes = 0;

            @Override
            public void onStart(long total) {
                if (total >= 0) {
                    j.total = total;
                }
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

    public void cancel(Job j) {
        if (j == null || !j.active()) {
            return;
        }
        j.cancel = true;
        try {
            if (j.input != null) {
                j.input.close();
            }
        } catch (Exception ignored) {
        }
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

    public void remove(Job j) {
        if (j == null || j.active()) {
            return;
        }
        synchronized (this) {
            jobs.remove(j);
        }
        changed();
        persist();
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
        persist();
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
        return Downloads.speedText(bps);
    }

    public static String reason(Exception e) {
        if (e instanceof Http.ApiException) {
            Http.ApiException a = (Http.ApiException) e;
            if (a.status == 401) {
                return "口令已过期";
            }
            return "服务端返回 " + a.status;
        }
        String m = e.getMessage();
        return m == null || m.isEmpty() ? "上传失败" : m;
    }
}
