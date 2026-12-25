package cn.lanweb.mobile;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** 自定义应用背景：从图库选图后复制到应用私有目录，按屏幕需要缩放并修正方向 */
public class Background {
    private static final String NAME = "app_background.jpg";
    private static final int MAX_SIDE = 2048;

    private static Bitmap cache;
    private static String cachePath = "";
    private static long cacheTime;
    private static int cacheBlur = -1;

    public static File file(Context c) {
        return new File(c.getFilesDir(), NAME);
    }

    public static String path(Context c) {
        String p = Settings.background(c);
        if (p == null || p.isEmpty()) {
            return "";
        }
        return new File(p).isFile() ? p : "";
    }

    public static boolean has(Context c) {
        return !path(c).isEmpty();
    }

    /** 路径 + 修改时间；换图后时间会变，页面据此判断要不要换背景 */
    public static String signature(Context c) {
        String p = path(c);
        if (p.isEmpty()) {
            return "";
        }
        return p + ":" + new File(p).lastModified() + ":b" + Settings.blur(c);
    }

    public static Bitmap load(Context c) {
        String p = path(c);
        if (p.isEmpty()) {
            return null;
        }
        File f = new File(p);
        int blur = Settings.blur(c);
        synchronized (Background.class) {
            if (cache != null && p.equals(cachePath) && f.lastModified() == cacheTime
                    && blur == cacheBlur) {
                return cache;
            }
            Bitmap b;
            if (blur > 0) {
                // 反正要缩到 640 再模糊，先按 1/2 采样解码，少占一半内存
                BitmapFactory.Options opt = new BitmapFactory.Options();
                opt.inSampleSize = 2;
                opt.inPreferredConfig = Bitmap.Config.RGB_565;
                b = BitmapFactory.decodeFile(p, opt);
            } else {
                b = BitmapFactory.decodeFile(p);
            }
            if (b != null && blur > 0) {
                b = soften(b, blur);
            }
            if (b != null) {
                cache = b;
                cachePath = p;
                cacheTime = f.lastModified();
                cacheBlur = blur;
            }
            return b;
        }
    }

    public static void clearCache() {
        synchronized (Background.class) {
            cache = null;
            cachePath = "";
            cacheTime = 0;
            cacheBlur = -1;
        }
    }

    /** 只解码出预览图，不写入设置、不覆盖现有背景 */
    public static Bitmap preview(Context c, Uri uri, int maxSide) throws IOException {
        return decode(c, uri, Math.max(320, maxSide));
    }

    private static Bitmap decode(Context c, Uri uri, int maxSide) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        InputStream in = c.getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new IOException("读不到图片");
        }
        BitmapFactory.decodeStream(in, null, bounds);
        in.close();
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new IOException("不是有效图片");
        }

        int sample = 1;
        while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) {
            sample *= 2;
        }
        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inSampleSize = sample;
        in = c.getContentResolver().openInputStream(uri);
        Bitmap bmp = in == null ? null : BitmapFactory.decodeStream(in, null, opt);
        if (in != null) {
            in.close();
        }
        if (bmp == null) {
            throw new IOException("图片解码失败");
        }

        int orient = orientation(c, uri);
        if (orient != ExifInterface.ORIENTATION_NORMAL) {
            Bitmap rotated = rotate(bmp, orient);
            if (rotated != bmp) {
                bmp.recycle();
                bmp = rotated;
            }
        }

        int max = Math.max(bmp.getWidth(), bmp.getHeight());
        if (max > maxSide) {
            float s = maxSide / (float) max;
            Bitmap scaled = Bitmap.createScaledBitmap(bmp,
                    Math.max(1, Math.round(bmp.getWidth() * s)),
                    Math.max(1, Math.round(bmp.getHeight() * s)), true);
            if (scaled != bmp) {
                bmp.recycle();
                bmp = scaled;
            }
        }
        return bmp;
    }

    /** 把图库里的图复制成应用背景；返回保存后的路径 */
    public static String save(Context c, Uri uri) throws IOException {
        Bitmap bmp = decode(c, uri, MAX_SIDE);
        File tmp = new File(c.getFilesDir(), NAME + ".tmp");
        FileOutputStream fos = new FileOutputStream(tmp);
        bmp.compress(Bitmap.CompressFormat.JPEG, 86, fos);
        fos.flush();
        fos.close();
        bmp.recycle();

        File dst = file(c);
        if (dst.exists()) {
            dst.delete();
        }
        if (!tmp.renameTo(dst)) {
            throw new IOException("背景保存失败");
        }
        Settings.setBackground(c, dst.getAbsolutePath());
        clearCache();
        load(c);
        return dst.getAbsolutePath();
    }

    public static void clear(Context c) {
        File f = file(c);
        if (f.exists()) {
            f.delete();
        }
        Settings.setBackground(c, "");
        clearCache();
    }

    /** 先把图缩小到最长边 640，再做一次横向 + 纵向盒式模糊，成本可控且肉眼是柔化效果 */
    private static Bitmap soften(Bitmap src, int strength) {
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= 0 || h <= 0) {
            return src;
        }
        float scale = Math.min(1f, 640f / Math.max(w, h));
        int nw = Math.max(1, Math.round(w * scale));
        int nh = Math.max(1, Math.round(h * scale));
        Bitmap small = null;
        try {
            small = Bitmap.createScaledBitmap(src, nw, nh, true);
        } catch (Exception ignored) {
        }
        if (small == null) {
            return src;
        }
        if (small != src) {
            src.recycle();
        }
        int radius = Math.max(1, Math.round(strength * 0.45f));
        try {
            int[] px = new int[nw * nh];
            int[] tmp = new int[nw * nh];
            small.getPixels(px, 0, nw, 0, 0, nw, nh);
            blurH(px, tmp, nw, nh, radius);
            blurV(tmp, px, nw, nh, radius);
            Bitmap out = Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888);
            out.setPixels(px, 0, nw, 0, 0, nw, nh);
            small.recycle();
            return out;
        } catch (Throwable t) {
            // 内存不够时退回未模糊图，至少不闪退
            return small;
        }
    }

    private static void blurH(int[] in, int[] out, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int a = 0, rr = 0, gg = 0, bb = 0;
            for (int i = -r; i <= r; i++) {
                int p = in[row + clamp(i, 0, w - 1)];
                a += (p >>> 24) & 0xFF;
                rr += (p >> 16) & 0xFF;
                gg += (p >> 8) & 0xFF;
                bb += p & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                out[row + x] = ((a / div) << 24) | ((rr / div) << 16)
                        | ((gg / div) << 8) | (bb / div);
                int add = in[row + clamp(x + r + 1, 0, w - 1)];
                int sub = in[row + clamp(x - r, 0, w - 1)];
                a += ((add >>> 24) & 0xFF) - ((sub >>> 24) & 0xFF);
                rr += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                gg += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                bb += (add & 0xFF) - (sub & 0xFF);
            }
        }
    }

    private static void blurV(int[] in, int[] out, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int x = 0; x < w; x++) {
            int a = 0, rr = 0, gg = 0, bb = 0;
            for (int i = -r; i <= r; i++) {
                int p = in[clamp(i, 0, h - 1) * w + x];
                a += (p >>> 24) & 0xFF;
                rr += (p >> 16) & 0xFF;
                gg += (p >> 8) & 0xFF;
                bb += p & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                out[y * w + x] = ((a / div) << 24) | ((rr / div) << 16)
                        | ((gg / div) << 8) | (bb / div);
                int add = in[clamp(y + r + 1, 0, h - 1) * w + x];
                int sub = in[clamp(y - r, 0, h - 1) * w + x];
                a += ((add >>> 24) & 0xFF) - ((sub >>> 24) & 0xFF);
                rr += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                gg += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                bb += (add & 0xFF) - (sub & 0xFF);
            }
        }
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }

    private static int orientation(Context c, Uri uri) {
        InputStream in = null;
        try {
            in = c.getContentResolver().openInputStream(uri);
            ExifInterface ex = new ExifInterface(in);
            return ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (Exception e) {
            return ExifInterface.ORIENTATION_NORMAL;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static Bitmap rotate(Bitmap bmp, int orient) {
        Matrix m = new Matrix();
        switch (orient) {
            case ExifInterface.ORIENTATION_ROTATE_90:
                m.postRotate(90);
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                m.postRotate(180);
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                m.postRotate(270);
                break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                m.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                m.postScale(1, -1);
                break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                m.postRotate(90);
                m.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                m.postRotate(270);
                m.postScale(-1, 1);
                break;
            default:
                return bmp;
        }
        try {
            return Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
        } catch (Exception e) {
            return bmp;
        }
    }
}
