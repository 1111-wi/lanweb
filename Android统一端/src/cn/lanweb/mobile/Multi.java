package cn.lanweb.mobile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;

/**
 * 多线程分段下载：先用 Range: bytes=0-0 探一次总长，再把文件切成 n 段并发拉取，
 * 每段落到缓存目录的临时文件，最后按顺序拼进目标流（MediaStore 的输出流不可回退，只能这样拼）。
 * 总量未知、电脑端不认 Range、文件太小或只要求 1 段时，自动退回单连接下载。
 */
class Multi {
    /** 每段至少这么多字节，太小切了不划算 */
    private static final long MIN_PART = 256 * 1024;
    /** 小于这个大小直接单连接 */
    private static final long SPLIT_MIN = 1024 * 1024;

    /** 临时目录：cache/dl/<任务id>，用完即删 */
    static File dirFor(File cacheDir, int jobId) {
        return new File(new File(cacheDir, "dl"), String.valueOf(jobId));
    }

    static void download(Cfg c, String path, OutputStream out, Http.Progress p, int want, File tmpDir)
            throws Exception {
        int parts = Math.max(1, Math.min(8, want));
        long total = rangeTotal(c, path);
        if (p != null) {
            p.onStart(total);
        }
        if (parts <= 1 || total < SPLIT_MIN) {
            Http.download(c, path, out, p);
            return;
        }
        int n = (int) Math.min(parts, total / MIN_PART);
        if (n < 2) {
            Http.download(c, path, out, p);
            return;
        }
        if (!tmpDir.exists() && !tmpDir.mkdirs()) {
            throw new IllegalStateException("无法创建临时目录");
        }
        // 分片目录里记录总长：同一任务重试时直接复用已有分片续传；总长变化则清空重下
        File meta = new File(tmpDir, "total");
        long metaTotal = -1;
        if (meta.exists()) {
            try {
                byte[] mb = new byte[32];
                FileInputStream mis = new FileInputStream(meta);
                int mk = mis.read(mb);
                mis.close();
                if (mk > 0) {
                    metaTotal = Long.parseLong(new String(mb, 0, mk).trim());
                }
            } catch (Exception ignored) {
            }
        }
        if (metaTotal != total) {
            deleteTree(tmpDir);
            if (!tmpDir.mkdirs()) {
                throw new IllegalStateException("无法创建临时目录");
            }
            FileOutputStream mos = new FileOutputStream(meta);
            try {
                mos.write(String.valueOf(total).getBytes("UTF-8"));
            } finally {
                try {
                    mos.close();
                } catch (Exception ignored) {
                }
            }
        }
        File[] fs = new File[n];
        final java.util.concurrent.atomic.AtomicLong done = new java.util.concurrent.atomic.AtomicLong(0);
        long each = total / n;
        for (int i = 0; i < n; i++) {
            final long start = i * each;
            final long end = i == n - 1 ? total - 1 : start + each - 1;
            File f = new File(tmpDir, "p" + i);
            long expect = end - start + 1;
            if (f.exists() && f.length() > expect) {
                f.delete();
            }
            if (f.exists() && f.length() > 0) {
                done.addAndGet(f.length());
            }
            fs[i] = f;
        }
        if (p != null && done.get() > 0) {
            p.onBytes(done.get());
        }
        final java.util.concurrent.atomic.AtomicBoolean abort = new java.util.concurrent.atomic.AtomicBoolean(false);
        final Exception[] err = new Exception[1];
        Thread[] ts = new Thread[n];
        for (int i = 0; i < n; i++) {
            final long start = i * each;
            final long end = i == n - 1 ? total - 1 : start + each - 1;
            final File f = fs[i];
            if (f.exists() && f.length() == end - start + 1) {
                // 这一段上次已经下完
                continue;
            }
            ts[i] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        part(c, path, f, start, end, done, p, abort);
                    } catch (Exception e) {
                        synchronized (err) {
                            if (err[0] == null) {
                                err[0] = e;
                            }
                        }
                        abort.set(true);
                    }
                }
            }, "lanweb-dl-" + i);
            ts[i].start();
        }
        try {
            for (Thread t : ts) {
                if (t == null) {
                    continue;
                }
                try {
                    t.join();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("下载被中断");
                }
            }
            synchronized (err) {
                if (err[0] != null) {
                    throw err[0];
                }
            }
            long copied = 0;
            byte[] buf = new byte[131072];
            for (File f : fs) {
                FileInputStream in = new FileInputStream(f);
                try {
                    int k;
                    while ((k = in.read(buf)) > 0) {
                        out.write(buf, 0, k);
                        copied += k;
                    }
                } finally {
                    try {
                        in.close();
                    } catch (Exception ignored) {
                    }
                }
            }
            out.flush();
            if (copied != total) {
                throw new IOException("拼接后大小不对（" + copied + "/" + total + "）");
            }
            // 只有全部成功才清掉临时分片；失败时留给下一次重试续传
            deleteTree(tmpDir);
        } catch (Exception e) {
            throw e;
        }
    }

    /** 一段：必须拿到 206 且 Content-Range 对应，否则视为电脑端不支持 */
    private static void part(Cfg c, String path, File f, long start, long end,
                             java.util.concurrent.atomic.AtomicLong done, Http.Progress p,
                             java.util.concurrent.atomic.AtomicBoolean abort) throws Exception {
        HttpURLConnection con = Http.open(c.url(path), 8000, 30000);
        FileOutputStream fos = null;
        long fullStart = start;
        long already = f.length();
        long expect = end - start + 1;
        if (already >= expect) {
            con.disconnect();
            return;
        }
        if (already > 0) {
            // 续传：从已有字节之后继续拉，追加写入分片文件
            fullStart = start + already;
        }
        try {
            con.setRequestProperty("Range", "bytes=" + fullStart + "-" + end);
            int code = con.getResponseCode();
            if (code == 401) {
                throw new Http.ApiException(401, "need_pin");
            }
            if (code == 206) {
                String cr = con.getHeaderField("Content-Range");
                if (cr == null || !cr.startsWith("bytes " + fullStart + "-")) {
                    throw new IOException("服务端返回的分段位置不匹配");
                }
            } else if (code == 200 && already == 0) {
                // 服务端不支持 Range，但这是第一段且是完整文件时也可接受（后面段会失败并回退）
            } else {
                throw new IOException("服务端没有按段返回（" + code + "）");
            }
            InputStream in = con.getInputStream();
            fos = new FileOutputStream(f, already > 0);
            byte[] buf = new byte[65536];
            long left = end - fullStart + 1;
            while (left > 0) {
                if (p != null && p.cancelled()) {
                    throw new IOException("已取消");
                }
                if (abort.get()) {
                    throw new IOException("其它分片已失败");
                }
                int k = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (k < 0) {
                    throw new IOException("数据提前结束");
                }
                fos.write(buf, 0, k);
                left -= k;
                if (p != null) {
                    p.onBytes(done.addAndGet(k));
                }
            }
            fos.flush();
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (Exception ignored) {
                }
            }
            con.disconnect();
            // 失败时保留已写入的分片，下一次重试从文件末尾续传
        }
    }

    /** 探测总长；不支持 Range 或拿不到确切长度时返回 -1 */
    private static long rangeTotal(Cfg c, String path) throws IOException, Http.ApiException {
        HttpURLConnection con = Http.open(c.url(path), 8000, 20000);
        try {
            con.setRequestProperty("Range", "bytes=0-0");
            int code = con.getResponseCode();
            if (code == 401) {
                throw new Http.ApiException(401, "need_pin");
            }
            if (code == 404) {
                throw new Http.ApiException(404, "not_found");
            }
            if (code == 206) {
                String cr = con.getHeaderField("Content-Range");
                if (cr != null) {
                    int slash = cr.lastIndexOf('/');
                    if (slash > 0) {
                        try {
                            return Long.parseLong(cr.substring(slash + 1).trim());
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            return -1;
        } finally {
            con.disconnect();
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteTree(k);
            }
        }
        f.delete();
    }
}
