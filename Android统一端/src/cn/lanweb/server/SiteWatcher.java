package cn.lanweb.server;

import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 基于 FileObserver 的递归目录监听：替代内核 700ms 轮询，文件变化后做 280ms 防抖再通知引擎。
 * 只监听发布站点所在目录（单页站点监听其父目录），深度最多 8 层，预算最多 2000 个目录。
 */
public final class SiteWatcher {
    private static final int MASK = FileObserver.CREATE | FileObserver.DELETE | FileObserver.MOVED_FROM
            | FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE | FileObserver.ATTRIB
            | FileObserver.DELETE_SELF | FileObserver.MOVE_SELF;
    private static final int MAX_DEPTH = 8;
    private static final int MAX_DIRS = 2000;

    public interface Callback {
        void onChanged();
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, FileObserver> watchers = new HashMap<String, FileObserver>();
    private final List<File> roots = new ArrayList<File>();
    private final Callback callback;
    private boolean started;
    private boolean dirty;
    private final Runnable fire = new Runnable() {
        @Override
        public void run() {
            if (!started) {
                return;
            }
            if (dirty) {
                dirty = false;
                callback.onChanged();
            }
        }
    };

    public SiteWatcher(List<File> roots, Callback callback) {
        if (roots != null) {
            for (File f : roots) {
                if (f != null) {
                    this.roots.add(f);
                }
            }
        }
        this.callback = callback;
    }

    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        rebuild();
    }

    public synchronized void stop() {
        started = false;
        main.removeCallbacks(fire);
        for (FileObserver o : watchers.values()) {
            try {
                o.stopWatching();
            } catch (Throwable ignored) {
            }
        }
        watchers.clear();
    }

    private void rebuild() {
        for (FileObserver o : watchers.values()) {
            try {
                o.stopWatching();
            } catch (Throwable ignored) {
            }
        }
        watchers.clear();
        Set<String> seen = new HashSet<String>();
        int[] budget = new int[]{MAX_DIRS};
        for (File root : roots) {
            if (root == null) {
                continue;
            }
            File dir = root.isDirectory() ? root : root.getParentFile();
            if (dir != null && dir.exists()) {
                watchTree(dir, 0, seen, budget);
            }
        }
    }

    private void watchTree(File dir, int depth, Set<String> seen, int[] budget) {
        if (depth > MAX_DEPTH || budget[0] <= 0) {
            return;
        }
        String key;
        try {
            key = dir.getCanonicalPath();
        } catch (Exception e) {
            key = dir.getAbsolutePath();
        }
        if (!seen.add(key)) {
            return;
        }
        budget[0]--;
        final String path = key;
        FileObserver observer = new FileObserver(path, MASK) {
            @Override
            public void onEvent(int event, String name) {
                int type = event & FileObserver.ALL_EVENTS;
                if (type == FileObserver.CREATE || type == FileObserver.MOVED_TO) {
                    // 新建子目录后重建监听树，保证后续在里面放文件也能收到事件
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            synchronized (SiteWatcher.this) {
                                if (started) {
                                    rebuild();
                                }
                            }
                        }
                    });
                }
                if (type == FileObserver.OPEN || type == FileObserver.ACCESS
                        || type == FileObserver.CLOSE_NOWRITE) {
                    return;
                }
                notifyChanged();
            }
        };
        try {
            observer.startWatching();
            watchers.put(path, observer);
        } catch (Throwable ignored) {
            return;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory() && !child.getName().startsWith(".")) {
                watchTree(child, depth + 1, seen, budget);
            }
        }
    }

    private void notifyChanged() {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!started) {
                    return;
                }
                if (dirty) {
                    return;
                }
                dirty = true;
                main.postDelayed(fire, 280);
            }
        });
    }
}