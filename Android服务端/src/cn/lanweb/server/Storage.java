package cn.lanweb.server;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** 安卓存储位置与默认工作目录：优先共享存储「/存储/局域网文件服务」，未授权时退回应用专属目录。 */
public final class Storage {
    public static final String WORKSPACE_NAME = "局域网文件服务";
    public static final String SAMPLE_NAME = "欢迎";

    private Storage() {
    }

    public static boolean canWriteShared(Context c) {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                || Environment.getExternalStorageDirectory().canWrite();
    }

    public static boolean canBrowse(Context c) {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    public static File sharedRoot() {
        return new File(Environment.getExternalStorageDirectory(), WORKSPACE_NAME);
    }

    public static File fallbackRoot(Context c) {
        File base = c.getExternalFilesDir(null);
        if (base == null) {
            base = c.getFilesDir();
        }
        return new File(base, WORKSPACE_NAME);
    }

    public static File workspace(Context c) {
        if (canWriteShared(c)) {
            File shared = sharedRoot();
            if (prepareWorkspace(shared)) {
                return shared;
            }
        }
        return fallbackRoot(c);
    }

    public static File sitesDir(File workspace) {
        return new File(workspace, "站点");
    }

    public static File inboxDir(File workspace) {
        return new File(workspace, "接收文件");
    }

    public static File sampleDir(File workspace) {
        return new File(sitesDir(workspace), SAMPLE_NAME);
    }

    /** 创建工作目录与欢迎站点，不覆盖已有文件。 */
    public static boolean prepareWorkspace(File root) {
        if (root == null) {
            return false;
        }
        if (!root.exists() && !root.mkdirs()) {
            return false;
        }
        File sites = sitesDir(root);
        File inbox = inboxDir(root);
        File sample = sampleDir(root);
        if (!sites.exists() && !sites.mkdirs()) {
            return false;
        }
        if (!inbox.exists() && !inbox.mkdirs()) {
            return false;
        }
        if (!sample.exists() && !sample.mkdirs()) {
            return false;
        }
        File index = new File(sample, "index.html");
        if (index.exists() && index.length() > 0) {
            return true;
        }
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(index);
            fos.write(SampleSite.INDEX_HTML.getBytes(StandardCharsets.UTF_8));
            fos.flush();
            return true;
        } catch (IOException e) {
            return false;
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    public static ServerConfig defaultConfig(Context c) {
        File root = workspace(c);
        if (!prepareWorkspace(root)) {
            root = fallbackRoot(c);
            prepareWorkspace(root);
        }
        ServerConfig cfg = new ServerConfig();
        cfg.port = ServerConfig.DEFAULT_PORT;
        cfg.ip = "";
        ServerConfig.Site s = new ServerConfig.Site(SAMPLE_NAME, sampleDir(root).getAbsolutePath());
        cfg.sites.add(s);
        cfg.recent.add(s.path);
        cfg.readOnly = false;
        cfg.auth = false;
        cfg.authTtl = 0;
        cfg.upload = true;
        cfg.inbox = inboxDir(root).getAbsolutePath();
        cfg.live = true;
        return cfg;
    }
}