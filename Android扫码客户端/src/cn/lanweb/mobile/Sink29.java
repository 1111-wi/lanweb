package cn.lanweb.mobile;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.OutputStream;

/**
 * Android 10 及以上用 MediaStore 写入「下载」目录。
 * 29 才有的常量全部关在这个类里，老系统不会加载到它。
 */
class Sink29 {
    static void save(Context app, Downloads.Job j, String rel) throws Exception {
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, j.name);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, Http.mimeOf(j.name));
        cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + rel);
        cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = app.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) {
            throw new IllegalStateException("系统不允许写入下载目录");
        }
        OutputStream os = null;
        try {
            os = app.getContentResolver().openOutputStream(uri);
            if (os == null) {
                throw new IllegalStateException("无法写入文件");
            }
            Multi.download(j.cfg, j.url, os, j.progress(), Settings.parts(app),
                    Multi.dirFor(app.getCacheDir(), j.id));
            os.close();
            os = null;
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            app.getContentResolver().update(uri, done, null, null);
            j.savedUri = uri.toString();
            j.savedPath = rel + "/" + j.name;
        } catch (Exception e) {
            if (os != null) {
                try {
                    os.close();
                } catch (Exception ignored) {
                }
            }
            try {
                app.getContentResolver().delete(uri, null, null);
            } catch (Exception ignored) {
            }
            throw e;
        }
    }
}
