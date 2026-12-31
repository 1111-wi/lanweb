package cn.lanweb.server;

import android.Manifest;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 自绘图库（仅图片，不含视频）：更换背景图时使用，单选后返回图片 Uri，由外观页先预览再确认。 */
public class ImagePickActivity extends BaseActivity {
    private static final int REQ_MEDIA = 71;
    private static final int MAX_ITEMS = 300;

    private static final class Item {
        final Uri uri;

        Item(Uri uri) {
            this.uri = uri;
        }
    }

    private LinearLayout content;
    private ScrollView scroll;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newFixedThreadPool(3);
    private final List<ImageView> thumbs = new ArrayList<ImageView>();
    private AppLoading busy;
    private boolean loaded;
    private boolean loading;
    private int cellPx;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cellPx = Math.max(Ui.dp(this, 58),
                (getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 16) - Ui.dp(this, 12)) / 5);
        buildUi();
        if (hasPermission()) {
            load();
        } else {
            showPermission(null);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (hasPermission() && !loaded && !loading) {
            load();
        }
    }

    private void buildUi() {
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.bg(this));

        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 6));
        root.addView(top, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView back = Ui.text(this, "‹", 26, Ui.TEXT, false);
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> finish());
        top.addView(back, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        TextView title = Ui.text(this, "选择背景图片", 17, Ui.TEXT, true);
        title.setPadding(Ui.dp(this, 6), 0, 0, 0);
        top.addView(title, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        scroll = new ScrollView(this);
        root.addView(scroll, Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        content = Ui.column(this);
        content.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 26));
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
    }

    private boolean hasPermission() {
        if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
            if (Build.VERSION.SDK_INT >= 34
                    && checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
            return false;
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestMedia() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (Build.VERSION.SDK_INT >= 34) {
                requestPermissions(new String[]{
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
                }, REQ_MEDIA);
            } else {
                requestPermissions(new String[]{Manifest.permission.READ_MEDIA_IMAGES}, REQ_MEDIA);
            }
        } else {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_MEDIA);
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req != REQ_MEDIA) {
            return;
        }
        if (hasPermission()) {
            load();
        } else {
            showPermission("没有获得图库权限，暂时无法显示图片。");
        }
    }

    private void clearThumbs() {
        for (ImageView iv : thumbs) {
            Drawable d = iv.getDrawable();
            iv.setImageDrawable(null);
            if (d instanceof BitmapDrawable) {
                Bitmap b = ((BitmapDrawable) d).getBitmap();
                if (b != null && !b.isRecycled()) {
                    b.recycle();
                }
            }
        }
        thumbs.clear();
    }

    private void showPermission(String note) {
        clearThumbs();
        content.removeAllViews();
        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.round(this, Ui.CARD, 20));
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        int p = Ui.dp(this, 22);
        card.setPadding(p, Ui.dp(this, 26), p, Ui.dp(this, 22));

        TextView ico = Ui.iconChip(this, "▧", Ui.ACCENT, 58, 18, 26);
        card.addView(ico);
        TextView title = Ui.text(this, "需要访问图库", 17, Ui.TEXT, true);
        title.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
        card.addView(title);
        TextView desc = Ui.text(this,
                "更换背景图需要读取图库中的图片。这里只申请图片访问权限，不会读取视频或修改图库内容；选择后会先进入预览，确认后才保存为应用背景。",
                12.5f, Ui.SUB, false);
        desc.setGravity(Gravity.CENTER);
        desc.setLineSpacing(Ui.dp(this, 3), 1f);
        card.addView(desc);
        if (note != null) {
            TextView n = Ui.text(this, note, 12, Ui.ORANGE, false);
            n.setGravity(Gravity.CENTER);
            n.setPadding(0, Ui.dp(this, 8), 0, 0);
            card.addView(n);
        }
        TextView allow = Ui.pill(this, "授权访问图片", Ui.ACCENT, 0xFFFFFFFF, 14);
        allow.setTextSize(14);
        allow.setPadding(Ui.dp(this, 22), Ui.dp(this, 12), Ui.dp(this, 22), Ui.dp(this, 12));
        LinearLayout.LayoutParams alp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 46));
        alp.topMargin = Ui.dp(this, 18);
        allow.setOnClickListener(v -> requestMedia());
        card.addView(allow, alp);

        TextView settings = Ui.text(this, "去系统设置开启权限", 13, Ui.SUB, true);
        settings.setGravity(Gravity.CENTER);
        settings.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
        settings.setBackground(Ui.rippleOnly());
        settings.setOnClickListener(v -> {
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                Toast.makeText(this, "无法打开系统设置", Toast.LENGTH_SHORT).show();
            }
        });
        card.addView(settings, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = Ui.dp(this, 8);
        content.addView(card, cp);
    }

    private void load() {
        if (loading) {
            return;
        }
        loading = true;
        loaded = true;
        showBusy("正在读取图库…");
        worker.execute(() -> {
            final List<Item> items = new ArrayList<Item>();
            String error = null;
            Cursor cur = null;
            try {
                String[] proj = new String[]{MediaStore.Images.Media._ID};
                cur = getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        proj, null, null, MediaStore.Images.Media.DATE_MODIFIED + " DESC");
                if (cur != null) {
                    int idCol = cur.getColumnIndexOrThrow(MediaStore.Images.Media._ID);
                    while (cur.moveToNext() && items.size() < MAX_ITEMS) {
                        long id = cur.getLong(idCol);
                        items.add(new Item(ContentUris.withAppendedId(
                                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)));
                    }
                }
            } catch (Throwable t) {
                error = t.getClass().getSimpleName();
            } finally {
                if (cur != null) {
                    try {
                        cur.close();
                    } catch (Exception ignored) {
                    }
                }
            }
            final String err = error;
            main.post(() -> {
                loading = false;
                hideBusy();
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                buildGrid(items, err);
            });
        });
    }

    private void buildGrid(List<Item> items, String error) {
        clearThumbs();
        content.removeAllViews();

        LinearLayout head = Ui.column(this);
        head.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 12));
        head.addView(Ui.text(this, "选择一张图片作为背景", 15.5f, Ui.TEXT, true));
        TextView sub;
        if (error != null) {
            sub = Ui.text(this, "读取图库失败：" + error, 12, Ui.ERROR_TEXT, false);
        } else {
            sub = Ui.text(this, "仅显示图片（不含视频）· 共 " + items.size()
                    + " 张 · 点击后先预览，确认后才会应用", 11.5f, Ui.DIM, false);
        }
        sub.setPadding(0, Ui.dp(this, 4), 0, 0);
        sub.setLineSpacing(Ui.dp(this, 2), 1f);
        head.addView(sub);
        content.addView(head);

        if (items.isEmpty()) {
            LinearLayout card = Ui.column(this);
            card.setBackground(Ui.round(this, Ui.CARD, 18));
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setPadding(Ui.dp(this, 20), Ui.dp(this, 30), Ui.dp(this, 20), Ui.dp(this, 30));
            card.addView(Ui.iconChip(this, "▧", Ui.ACCENT, 54, 16, 24));
            TextView t = Ui.text(this, "图库里还没有图片", 15, Ui.TEXT, true);
            t.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4));
            card.addView(t);
            TextView s = Ui.text(this, "请先在相册里保存一张图片，再回来选择。", 12, Ui.DIM, false);
            s.setGravity(Gravity.CENTER);
            card.addView(s);
            content.addView(card);
            return;
        }

        int gap = Ui.dp(this, 3);
        LinearLayout grid = Ui.column(this);
        int cols = 5;
        LinearLayout row = null;
        for (int i = 0; i < items.size(); i++) {
            if (i % cols == 0) {
                row = Ui.row(this);
                row.setGravity(Gravity.TOP);
                row.setPadding(0, 0, 0, gap);
                grid.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            final Uri uri = items.get(i).uri;
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackground(Ui.round(this, Ui.CARD2, 9));
            iv.setClipToOutline(true);
            iv.setContentDescription("背景图片");
            iv.setOnClickListener(v -> {
                Intent data = new Intent();
                data.setData(uri);
                setResult(RESULT_OK, data);
                finish();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, cellPx, 1f);
            int side = gap / 2;
            lp.leftMargin = i % cols == 0 ? 0 : side;
            lp.rightMargin = i % cols == cols - 1 || i == items.size() - 1 ? 0 : side;
            row.addView(iv, lp);
            thumbs.add(iv);
            loadThumb(iv, uri);
        }
        // 最后一行不足 5 张时补占位，保持每张缩略图等宽
        if (row != null) {
            int filled = items.size() % cols;
            if (filled != 0) {
                int side = gap / 2;
                for (int k = filled; k < cols; k++) {
                    View spacer = new View(this);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, cellPx, 1f);
                    lp.leftMargin = k == 0 ? 0 : side;
                    lp.rightMargin = k == cols - 1 ? 0 : side;
                    row.addView(spacer, lp);
                }
            }
        }
        content.addView(grid);
    }

    private void loadThumb(final ImageView iv, final Uri uri) {
        if (worker.isShutdown()) {
            return;
        }
        try {
            worker.execute(() -> {
                Bitmap bmp = null;
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        bmp = getContentResolver().loadThumbnail(uri, new Size(cellPx, cellPx), null);
                    } else {
                        bmp = decodeSampled(uri, cellPx);
                    }
                } catch (Throwable ignored) {
                }
                final Bitmap b = bmp;
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        if (b != null && !b.isRecycled()) {
                            b.recycle();
                        }
                        return;
                    }
                    if (b != null && !b.isRecycled()) {
                        iv.setImageBitmap(b);
                    }
                });
            });
        } catch (Throwable ignored) {
        }
    }

    private Bitmap decodeSampled(Uri uri, int target) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) {
                return null;
            }
            BitmapFactory.decodeStream(in, null, bounds);
            in.close();
            int sample = 1;
            int maxSide = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxSide / sample > target * 2) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            in = getContentResolver().openInputStream(uri);
            if (in == null) {
                return null;
            }
            Bitmap bmp = BitmapFactory.decodeStream(in, null, opts);
            in.close();
            return bmp;
        } catch (Throwable t) {
            return null;
        }
    }

    private void showBusy(String msg) {
        if (busy == null) {
            busy = new AppLoading(this);
        }
        busy.setMessage(msg);
        if (!busy.isShowing()) {
            busy.show();
        }
    }

    private void hideBusy() {
        if (busy != null && busy.isShowing()) {
            busy.dismiss();
        }
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        clearThumbs();
        if (busy != null && busy.isShowing()) {
            busy.dismiss();
        }
        super.onDestroy();
    }
}