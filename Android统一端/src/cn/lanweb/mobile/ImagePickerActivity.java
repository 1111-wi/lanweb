package cn.lanweb.mobile;


import cn.lanweb.app.R;
import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.AdapterView;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 自绘图库选择页：每行 5 张。上传模式支持照片和视频、长按多选后加入统一上传队列；
 * 设置背景模式只显示照片，单张选择后把图片 URI 返回给设置页，由设置页先预览、确认后再保存，
 * 不进入上传队列。
 * Android 13+ 使用 READ_MEDIA_IMAGES / READ_MEDIA_VIDEO；旧版本回退到存储读取权限。
 */
public class ImagePickerActivity extends BaseActivity {
    private static final int REQ_MEDIA = 51;
    private static final int REQ_SETTINGS = 52;

    static final class Item {
        Uri uri;
        String name;
        String mime;
        long size;
        long date;
        boolean video;
        long duration;
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService thumbs = Executors.newFixedThreadPool(3);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<Item> items = new ArrayList<>();
    private final LinkedHashMap<String, Item> selected = new LinkedHashMap<>();
    private final Set<String> thumbsLoading = new HashSet<>();
    private final LruCache<String, Bitmap> thumbCache = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value == null ? 0 : value.getByteCount();
        }
    };

    private Cfg cfg;
    private GridView grid;
    private MediaAdapter adapter;
    private TextView titleView;
    private TextView crumbView;
    private TextView emptyView;
    private TextView loadingView;
    private TextView backView;
    private TextView countView;
    private TextView selectAllView;
    private TextView uploadView;
    private LinearLayout bottomBar;
    private FrameLayout permissionWrap;
    private LinearLayout permissionCard;
    private TextView permTitle;
    private TextView permBody;
    private TextView permGrant;

    private boolean lastGranted;
    private boolean checkingUpload;
    private boolean uploading;
    private boolean singleChoice;
    private boolean imagesOnly;
    private int cellSize;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        singleChoice = getIntent().getBooleanExtra("single", false);
        imagesOnly = singleChoice || getIntent().getBooleanExtra("imagesOnly", false);
        cfg = new Cfg(
                getIntent().getStringExtra("host"),
                getIntent().getIntExtra("port", Cfg.DEFAULT_PORT),
                getIntent().getStringExtra("pin"),
                getIntent().getStringExtra("label"));
        buildUi();
        lastGranted = hasAnyMediaAccess();
        if (lastGranted) {
            loadMedia();
        } else {
            showPermission();
        }
    }

    @Override
    protected void onDestroy() {
        uploading = false;
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        thumbs.shutdownNow();
        super.onDestroy();
    }

    // ===================== 页面 =====================
    private void buildUi() {
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.bg(this));

        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 4));
        root.addView(top, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        backView = Ui.text(this, "‹", 26, Ui.TEXT, false);
        backView.setGravity(Gravity.CENTER);
        backView.setOnClickListener(v -> handleBack());
        top.addView(backView, Ui.lp(Ui.dp(this, 38), Ui.dp(this, 38)));

        LinearLayout titles = Ui.column(this);
        LinearLayout.LayoutParams tlp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tlp.leftMargin = Ui.dp(this, 6);
        top.addView(titles, tlp);

        titleView = Ui.text(this, singleChoice ? "选择背景图" : "选择照片和视频", 18, Ui.TEXT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(titleView);

        TextView dest = Ui.text(this, singleChoice
                ? "仅选择一张图片，不包含视频"
                : "上传到 " + cfg.display(), 10.5f, Ui.DIM, false);
        dest.setSingleLine(true);
        dest.setEllipsize(TextUtils.TruncateAt.END);
        dest.setPadding(0, Ui.dp(this, 2), 0, 0);
        titles.addView(dest);

        TextView refresh = Ui.text(this, "⟳", 21, Ui.TEXT, true);
        refresh.setGravity(Gravity.CENTER);
        refresh.setContentDescription("刷新相册");
        refresh.setOnClickListener(v -> {
            if (uploading || checkingUpload) {
                toast("正在处理，请稍候");
            } else if (hasAnyMediaAccess()) {
                loadMedia();
            } else {
                showPermission();
            }
        });
        top.addView(refresh, Ui.lp(Ui.dp(this, 42), Ui.dp(this, 38)));

        crumbView = Ui.text(this, singleChoice
                ? "照片 · 每行 5 张 · 点击选择"
                : "照片和视频 · 每行 5 张", 11.5f, Ui.SUB, false);
        crumbView.setPadding(Ui.dp(this, 18), 0, Ui.dp(this, 18), Ui.dp(this, 8));
        crumbView.setSingleLine(true);
        crumbView.setEllipsize(TextUtils.TruncateAt.END);
        root.addView(crumbView, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout listBox = new FrameLayout(this);
        root.addView(listBox, Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        grid = new GridView(this);
        grid.setNumColumns(5);
        grid.setHorizontalSpacing(Ui.dp(this, 2));
        grid.setVerticalSpacing(Ui.dp(this, 2));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setPadding(Ui.dp(this, 2), 0, Ui.dp(this, 2), Ui.dp(this, 8));
        grid.setClipToPadding(false);
        grid.setBackgroundColor(Color.TRANSPARENT);
        grid.setSelector(new ColorDrawable(Color.TRANSPARENT));
        grid.setCacheColorHint(Color.TRANSPARENT);
        int gaps = Ui.dp(this, 2) * 4;
        cellSize = Math.max(Ui.dp(this, 48),
                (getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 4) - gaps) / 5);
        adapter = new MediaAdapter();
        grid.setAdapter(adapter);
        listBox.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = Ui.text(this, "", 13, Ui.DIM, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(Ui.dp(this, 24), 0, Ui.dp(this, 24), 0);
        emptyView.setVisibility(View.GONE);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.gravity = Gravity.CENTER;
        listBox.addView(emptyView, elp);

        loadingView = Ui.text(this, "正在读取相册…", 13, Ui.DIM, false);
        loadingView.setGravity(Gravity.CENTER);
        loadingView.setVisibility(View.GONE);
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.gravity = Gravity.CENTER;
        listBox.addView(loadingView, llp);

        permissionWrap = new FrameLayout(this);
        permissionWrap.setVisibility(View.GONE);
        listBox.addView(permissionWrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ScrollView permissionScroll = new ScrollView(this);
        permissionScroll.setFillViewport(true);
        permissionScroll.setVerticalScrollBarEnabled(false);
        permissionWrap.addView(permissionScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout permissionHolder = Ui.column(this);
        permissionHolder.setGravity(Gravity.CENTER_HORIZONTAL);
        permissionHolder.setPadding(Ui.dp(this, 20), Ui.dp(this, 18),
                Ui.dp(this, 20), Ui.dp(this, 18));
        permissionScroll.addView(permissionHolder, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        permissionCard = buildPermissionCard();
        permissionHolder.addView(permissionCard, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        bottomBar = Ui.row(this);
        bottomBar.setBackground(Ui.roundStroke(this, Ui.CARD, 18, Ui.LINE, 1));
        bottomBar.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        LinearLayout.LayoutParams blp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 12));
        root.addView(bottomBar, blp);

        countView = Ui.text(this, singleChoice
                ? "点击一张图片，下一步预览"
                : "长按照片或视频多选", 12.5f, Ui.DIM, false);
        countView.setSingleLine(true);
        countView.setEllipsize(TextUtils.TruncateAt.END);
        bottomBar.addView(countView, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        selectAllView = Ui.text(this, "全选", 12.5f, Ui.TEXT, true);
        selectAllView.setGravity(Gravity.CENTER);
        selectAllView.setBackground(Ui.ripple(this,
                Ui.roundStroke(this, Ui.CARD2, 12, Ui.LINE, 1)));
        selectAllView.setOnClickListener(v -> selectAllCurrent());
        LinearLayout.LayoutParams slp = Ui.lp(Ui.dp(this, 64), Ui.dp(this, 38));
        slp.rightMargin = Ui.dp(this, 8);
        bottomBar.addView(selectAllView, slp);
        if (singleChoice) {
            selectAllView.setVisibility(View.GONE);
        }

        uploadView = Ui.text(this, singleChoice ? "使用这张图片" : "上传",
                13.5f, 0xFFFFFFFF, true);
        uploadView.setGravity(Gravity.CENTER);
        uploadView.setBackground(Ui.ripple(this,
                Ui.gradient(this, 0xFF5B8CFF, 0xFF3C6BF0, 13)));
        uploadView.setOnClickListener(v -> startUpload());
        bottomBar.addView(uploadView, Ui.lp(Ui.dp(this, 82), Ui.dp(this, 40)));
        if (singleChoice) {
            uploadView.setVisibility(View.GONE);
            bottomBar.setVisibility(View.GONE);
        }

        setContentView(root);
        updateSelectionUi();
    }

    private LinearLayout buildPermissionCard() {
        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.roundStroke(this, Ui.CARD, 22, Ui.LINE, 1));
        card.setPadding(Ui.dp(this, 22), Ui.dp(this, 24), Ui.dp(this, 22), Ui.dp(this, 20));

        LinearLayout iconRow = Ui.row(this);
        iconRow.setGravity(Gravity.CENTER);
        iconRow.addView(Ui.iconChip(this, "🖼", Ui.ACCENT, 58, 18, 26));
        card.addView(iconRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        permTitle = Ui.text(this, "允许访问照片和视频", 19, Ui.TEXT, true);
        permTitle.setGravity(Gravity.CENTER);
        permTitle.setPadding(0, Ui.dp(this, 14), 0, 0);
        card.addView(permTitle, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        permBody = Ui.text(this, "", 12.8f, Ui.SUB, false);
        permBody.setGravity(Gravity.CENTER);
        permBody.setLineSpacing(Ui.dp(this, 3), 1.05f);
        permBody.setPadding(0, Ui.dp(this, 8), 0, 0);
        card.addView(permBody, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout why = Ui.column(this);
        why.setBackground(Ui.round(this, Ui.CARD2, 14));
        why.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        LinearLayout.LayoutParams wlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = Ui.dp(this, 16);
        card.addView(why, wlp);
        addPermissionLine(why, imagesOnly ? "显示手机相册里的照片" : "显示手机相册里的照片和视频");
        addPermissionLine(why, imagesOnly ? "点击一张图片，设为应用背景" : "长按多选，一次加入上传队列");
        addPermissionLine(why, "只读取你选中的内容，不修改相册");

        permGrant = actionButton("允许访问图库", true);
        permGrant.setOnClickListener(v -> requestMediaPermission());
        LinearLayout.LayoutParams glp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 46));
        glp.topMargin = Ui.dp(this, 16);
        card.addView(permGrant, glp);

        TextView appSettings = Ui.text(this, "打开应用设置", 11.5f, Ui.DIM, false);
        appSettings.setGravity(Gravity.CENTER);
        appSettings.setPadding(0, Ui.dp(this, 12), 0, 0);
        appSettings.setOnClickListener(v -> openAppSettings());
        card.addView(appSettings, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        return card;
    }

    private void addPermissionLine(LinearLayout parent, String text) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 3));
        TextView check = Ui.text(this, "✓", 12, Ui.ACCENT, true);
        check.setGravity(Gravity.CENTER);
        row.addView(check, Ui.lp(Ui.dp(this, 20), Ui.dp(this, 20)));
        TextView t = Ui.text(this, text, 11.8f, Ui.SUB, false);
        t.setSingleLine(false);
        row.addView(t, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        parent.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private TextView actionButton(String label, boolean primary) {
        TextView v = Ui.text(this, label, 14, primary ? 0xFFFFFFFF : Ui.TEXT, true);
        v.setGravity(Gravity.CENTER);
        v.setClickable(true);
        v.setFocusable(true);
        v.setBackground(primary
                ? Ui.ripple(this, Ui.gradient(this, 0xFF5B8CFF, 0xFF3C6BF0, 14))
                : Ui.ripple(this, Ui.roundStroke(this, Ui.CARD2, 14, Ui.LINE, 1)));
        return v;
    }

    private void showPermission() {
        permissionWrap.setVisibility(View.VISIBLE);
        grid.setVisibility(View.GONE);
        emptyView.setVisibility(View.GONE);
        loadingView.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        backView.setText("‹");
        titleView.setText(singleChoice ? "选择背景图" : "选择照片和视频");
        crumbView.setText(imagesOnly ? "需要照片权限才能显示图片" : "需要图库权限才能显示照片和视频");

        String body;
        if (Build.VERSION.SDK_INT >= 33) {
            permTitle.setText(imagesOnly ? "允许访问照片" : "允许访问照片和视频");
            body = imagesOnly
                    ? "Android 13 及以上需要照片权限，才能读取相册并选择背景图。"
                    : "Android 13 及以上需要照片和视频权限，才能读取相册并上传。";
            permGrant.setText(imagesOnly ? "允许访问照片" : "允许访问图库");
        } else {
            permTitle.setText("允许读取手机相册");
            body = imagesOnly
                    ? "需要读取存储权限，才能读取相册并选择背景图。"
                    : "需要读取存储权限，才能读取相册里的照片和视频并上传。";
            permGrant.setText("允许读取相册");
        }

        if (Build.VERSION.SDK_INT < 33 && !hasAnyMediaAccess()
                && getSharedPreferences("image_picker", MODE_PRIVATE).getBoolean("asked", false)
                && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
                && !shouldShowRequestPermissionRationale(Manifest.permission.READ_EXTERNAL_STORAGE)) {
            body += "\n如果之前拒绝过，请到「应用设置 → 权限」里手动打开。";
        }
        permBody.setText(body);
    }

    private void showLoading() {
        permissionWrap.setVisibility(View.GONE);
        grid.setVisibility(View.GONE);
        emptyView.setVisibility(View.GONE);
        loadingView.setVisibility(View.VISIBLE);
        bottomBar.setVisibility(singleChoice ? View.GONE : View.VISIBLE);
    }

    private void showContent() {
        permissionWrap.setVisibility(View.GONE);
        loadingView.setVisibility(View.GONE);
        grid.setVisibility(View.VISIBLE);
        bottomBar.setVisibility(singleChoice ? View.GONE : View.VISIBLE);
    }

    // ===================== 权限 =====================
    private boolean canReadImages() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)
                    == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
            if (Build.VERSION.SDK_INT >= 34
                    && checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                    == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
            return Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager();
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED
                || (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager());
    }

    private boolean canReadVideos() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)
                    == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
            if (Build.VERSION.SDK_INT >= 34
                    && checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                    == PackageManager.PERMISSION_GRANTED) {
                return true;
            }
            return Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager();
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED
                || (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager());
    }

    private boolean hasAnyMediaAccess() {
        return imagesOnly ? canReadImages() : canReadImages() || canReadVideos();
    }

    private void requestMediaPermission() {
        getSharedPreferences("image_picker", MODE_PRIVATE)
                .edit().putBoolean("asked", true).apply();
        if (Build.VERSION.SDK_INT >= 33) {
            ArrayList<String> perms = new ArrayList<>();
            perms.add(Manifest.permission.READ_MEDIA_IMAGES);
            if (!imagesOnly) {
                perms.add(Manifest.permission.READ_MEDIA_VIDEO);
            }
            requestPermissions(perms.toArray(new String[0]), REQ_MEDIA);
            return;
        }
        if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) {
            lastGranted = true;
            loadMedia();
            return;
        }
        requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_MEDIA);
    }

    private void openAppSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivityForResult(i, REQ_SETTINGS);
        } catch (Exception e) {
            toast("打不开应用设置");
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != REQ_MEDIA) {
            return;
        }
        lastGranted = hasAnyMediaAccess();
        if (lastGranted) {
            loadMedia();
            if (!imagesOnly && !canReadVideos()) {
                toast("视频权限未开启，仅显示照片");
            }
        } else {
            showPermission();
            toast(imagesOnly ? "没有照片权限，无法选择背景图" : "没有图库权限，无法显示照片和视频");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_SETTINGS) {
            lastGranted = hasAnyMediaAccess();
            if (lastGranted) {
                loadMedia();
            } else {
                showPermission();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (uploading || checkingUpload) {
            return;
        }
        boolean now = hasAnyMediaAccess();
        if (now != lastGranted) {
            lastGranted = now;
            if (now) {
                loadMedia();
            } else {
                showPermission();
            }
        }
    }

    // ===================== 读取相册 =====================
    private void loadMedia() {
        if (!hasAnyMediaAccess()) {
            showPermission();
            return;
        }
        showLoading();
        worker.execute(() -> {
            final ArrayList<Item> found = new ArrayList<>();
            final StringBuilder warning = new StringBuilder();
            if (canReadImages()) {
                try {
                    queryImages(found);
                } catch (Exception e) {
                    warning.append("照片读取失败");
                }
            }
            if (!imagesOnly && canReadVideos()) {
                try {
                    queryVideos(found);
                } catch (Exception e) {
                    if (warning.length() > 0) {
                        warning.append("；");
                    }
                    warning.append("视频读取失败");
                }
            }
            if (!imagesOnly) {
                if (canReadImages() && !canReadVideos()) {
                    warning.append("视频权限未开启，仅显示照片");
                } else if (!canReadImages() && canReadVideos()) {
                    warning.append("照片权限未开启，仅显示视频");
                }
            }
            Collections.sort(found, MediaOrder.INSTANCE);
            main.post(() -> render(found, warning.toString()));
        });
    }

    private void queryImages(List<Item> out) {
        String[] projection = {
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.MIME_TYPE
        };
        ContentResolver cr = getContentResolver();
        try (Cursor c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection, null, null, MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
            if (c == null) {
                return;
            }
            int idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
            int nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME);
            int sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE);
            int dateCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED);
            int mimeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE);
            while (c.moveToNext()) {
                long id = c.getLong(idCol);
                Item item = new Item();
                item.uri = ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
                item.name = c.getString(nameCol);
                if (TextUtils.isEmpty(item.name)) {
                    item.name = "photo_" + id + ".jpg";
                }
                item.mime = c.getString(mimeCol);
                item.size = c.getLong(sizeCol);
                item.date = c.getLong(dateCol);
                item.video = false;
                out.add(item);
            }
        }
    }

    private void queryVideos(List<Item> out) {
        String[] projection = {
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.MIME_TYPE,
                MediaStore.Video.Media.DURATION
        };
        ContentResolver cr = getContentResolver();
        try (Cursor c = cr.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection, null, null, MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
            if (c == null) {
                return;
            }
            int idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
            int nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME);
            int sizeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE);
            int dateCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED);
            int mimeCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE);
            int durationCol = c.getColumnIndex(MediaStore.Video.Media.DURATION);
            while (c.moveToNext()) {
                long id = c.getLong(idCol);
                Item item = new Item();
                item.uri = ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
                item.name = c.getString(nameCol);
                if (TextUtils.isEmpty(item.name)) {
                    item.name = "video_" + id + ".mp4";
                }
                item.mime = c.getString(mimeCol);
                item.size = c.getLong(sizeCol);
                item.date = c.getLong(dateCol);
                item.video = true;
                item.duration = durationCol >= 0 ? c.getLong(durationCol) : 0;
                out.add(item);
            }
        }
    }

    private void render(ArrayList<Item> found, String warning) {
        if (!alive()) {
            return;
        }
        items.clear();
        items.addAll(found);
        adapter.notifyDataSetChanged();
        showContent();
        if (items.isEmpty()) {
            emptyView.setText(imagesOnly
                    ? "相册里还没有可选的照片"
                    : "相册里还没有可上传的照片或视频");
            emptyView.setVisibility(View.VISIBLE);
        } else {
            emptyView.setVisibility(View.GONE);
        }
        crumbView.setText((imagesOnly ? "照片" : "照片和视频") + " · " + items.size()
                + " 项" + (singleChoice ? " · 点击选择" : " · 每行 5 张"));
        if (!TextUtils.isEmpty(warning)) {
            toast(warning);
        }
        updateSelectionUi();
    }

    private static final class MediaOrder implements Comparator<Item> {
        static final MediaOrder INSTANCE = new MediaOrder();

        @Override
        public int compare(Item a, Item b) {
            if (a.date == b.date) {
                return 0;
            }
            return a.date > b.date ? -1 : 1;
        }
    }

    // ===================== 选择 =====================
    private void handleBack() {
        if (uploading) {
            toast("正在上传，请稍候");
            return;
        }
        if (permissionWrap.getVisibility() == View.VISIBLE) {
            finish();
            return;
        }
        if (!selected.isEmpty()) {
            selected.clear();
            adapter.notifyDataSetChanged();
            updateSelectionUi();
            return;
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    private void toggle(Item item) {
        if (uploading) {
            return;
        }
        String key = item.uri.toString();
        if (singleChoice) {
            finishWith(item);
            return;
        } else if (selected.containsKey(key)) {
            selected.remove(key);
        } else {
            selected.put(key, item);
        }
        adapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private void finishWith(Item item) {
        if (uploading || item == null) {
            return;
        }
        selected.clear();
        selected.put(item.uri.toString(), item);
        adapter.notifyDataSetChanged();
        Intent result = new Intent();
        result.setData(item.uri);
        setResult(RESULT_OK, result);
        finish();
    }

    private void longSelect(Item item) {
        if (uploading) {
            return;
        }
        if (singleChoice) {
            finishWith(item);
            return;
        }
        String key = item.uri.toString();
        if (!selected.containsKey(key)) {
            selected.put(key, item);
        }
        adapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private boolean allSelected() {
        if (items.isEmpty()) {
            return false;
        }
        for (Item item : items) {
            if (!selected.containsKey(item.uri.toString())) {
                return false;
            }
        }
        return true;
    }

    private void selectAllCurrent() {
        if (singleChoice || items.isEmpty() || uploading || checkingUpload) {
            return;
        }
        boolean all = allSelected();
        for (Item item : items) {
            String key = item.uri.toString();
            if (all) {
                selected.remove(key);
            } else {
                selected.put(key, item);
            }
        }
        adapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private void updateSelectionUi() {
        int n = selected.size();
        boolean has = n > 0;
        backView.setText(has ? "✕" : "‹");
        if (singleChoice) {
            titleView.setText("选择背景图");
            countView.setText("点击一张图片，下一步预览");
            selectAllView.setVisibility(View.GONE);
            uploadView.setVisibility(View.GONE);
            bottomBar.setVisibility(View.GONE);
        } else {
            titleView.setText(has ? "已选 " + n + " 项" : "选择照片和视频");
            countView.setText(checkingUpload ? "正在检查服务端…"
                    : uploading ? "正在加入上传列表…"
                    : has ? "已选 " + n + " 项"
                    : "长按照片或视频多选 · 每行 5 张");
            boolean all = allSelected();
            selectAllView.setText(all ? "取消全选" : "全选");
            selectAllView.setEnabled(!items.isEmpty() && !uploading && !checkingUpload);
            selectAllView.setAlpha(items.isEmpty() || uploading || checkingUpload ? 0.45f : 1f);
        }
        uploadView.setEnabled(has && !uploading && !checkingUpload);
        uploadView.setAlpha(has && !uploading && !checkingUpload ? 1f : 0.45f);
    }

    // ===================== 上传 =====================
    private void startUpload() {
        if (uploading || checkingUpload) {
            return;
        }
        if (selected.isEmpty()) {
            toast(singleChoice ? "先选择一张图片" : "先选择要上传的照片或视频");
            return;
        }
        if (singleChoice) {
            Item item = selected.values().iterator().next();
            Intent result = new Intent();
            result.setData(item.uri);
            setResult(RESULT_OK, result);
            finish();
            return;
        }
        checkingUpload = true;
        updateSelectionUi();
        worker.execute(() -> {
            boolean enabled = false;
            String err = "";
            try {
                enabled = Http.uploadEnabled(cfg);
            } catch (Exception e) {
                err = ConnectActivity.msgOf(e);
            }
            final boolean ok = enabled;
            final String error = err;
            main.post(() -> {
                checkingUpload = false;
                if (!alive()) {
                    return;
                }
                if (!ok) {
                    updateSelectionUi();
                    toast(error.isEmpty() ? "请在服务端开启上传功能"
                            : "无法检测服务端上传开关：" + error);
                    return;
                }
                beginUpload();
            });
        });
    }

    private void beginUpload() {
        uploading = true;
        updateSelectionUi();
        final ArrayList<Item> chosen = new ArrayList<>(selected.values());
        worker.execute(() -> {
            final ArrayList<Uploads.Job> batch = new ArrayList<>();
            Uploads up = Uploads.get(ImagePickerActivity.this);
            for (Item item : chosen) {
                batch.add(up.newUriJob(item.uri, item.name, item.size, item.name));
            }
            main.post(() -> {
                if (!alive()) {
                    return;
                }
                uploading = false;
                ensureNotificationPermission();
                up.enqueue(cfg, batch);
                toast("已加入上传列表 " + batch.size() + " 个");
                Intent result = new Intent().putExtra("queued", true);
                setResult(RESULT_OK, result);
                finish();
            });
        });
    }

    private boolean alive() {
        return !isFinishing() && !isDestroyed();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ===================== 缩略图 =====================
    private Bitmap loadThumb(Item item) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                return getContentResolver().loadThumbnail(item.uri,
                        new Size(Ui.dp(this, 180), Ui.dp(this, 180)), null);
            }
            long id = ContentUris.parseId(item.uri);
            if (item.video) {
                return MediaStore.Video.Thumbnails.getThumbnail(getContentResolver(), id,
                        MediaStore.Video.Thumbnails.MINI_KIND, null);
            }
            return MediaStore.Images.Thumbnails.getThumbnail(getContentResolver(), id,
                    MediaStore.Images.Thumbnails.MINI_KIND, null);
        } catch (Exception e) {
            return null;
        }
    }

    private String durationText(long ms) {
        if (ms <= 0) {
            return "视频";
        }
        long total = ms / 1000;
        long m = total / 60;
        long s = total % 60;
        return String.format(Locale.CHINA, "%d:%02d", m, s);
    }

    // ===================== 网格 =====================
    private final class MediaAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int i) {
            return items.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            ViewHolder h;
            if (convert == null) {
                FrameLayout cell = new FrameLayout(ImagePickerActivity.this);
                cell.setLayoutParams(new AbsListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, cellSize));
                cell.setPadding(Ui.dp(ImagePickerActivity.this, 1.5f),
                        Ui.dp(ImagePickerActivity.this, 1.5f),
                        Ui.dp(ImagePickerActivity.this, 1.5f),
                        Ui.dp(ImagePickerActivity.this, 1.5f));

                h = new ViewHolder();
                h.image = new ImageView(ImagePickerActivity.this);
                h.image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                h.image.setBackground(Ui.round(ImagePickerActivity.this, Ui.CARD2, 9));
                h.image.setClipToOutline(true);
                h.image.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(),
                                Ui.dp(ImagePickerActivity.this, 9));
                    }
                });
                cell.addView(h.image, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                h.border = new View(ImagePickerActivity.this);
                h.border.setBackground(Ui.roundStroke(ImagePickerActivity.this,
                        Color.TRANSPARENT, 9, Ui.ACCENT, 2.2f));
                h.border.setVisibility(View.GONE);
                cell.addView(h.border, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                h.mark = Ui.text(ImagePickerActivity.this, "✓", 11,
                        0xFFFFFFFF, true);
                h.mark.setGravity(Gravity.CENTER);
                h.mark.setVisibility(View.GONE);
                FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(
                        Ui.dp(ImagePickerActivity.this, 20), Ui.dp(ImagePickerActivity.this, 20),
                        Gravity.TOP | Gravity.END);
                mlp.topMargin = Ui.dp(ImagePickerActivity.this, 5);
                mlp.rightMargin = Ui.dp(ImagePickerActivity.this, 5);
                cell.addView(h.mark, mlp);

                h.badge = Ui.text(ImagePickerActivity.this, "", 9,
                        0xFFFFFFFF, true);
                h.badge.setGravity(Gravity.CENTER);
                h.badge.setBackground(Ui.round(ImagePickerActivity.this, 0xB3000000, 6));
                h.badge.setPadding(Ui.dp(ImagePickerActivity.this, 4),
                        Ui.dp(ImagePickerActivity.this, 2),
                        Ui.dp(ImagePickerActivity.this, 4),
                        Ui.dp(ImagePickerActivity.this, 2));
                h.badge.setVisibility(View.GONE);
                FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.START);
                blp.leftMargin = Ui.dp(ImagePickerActivity.this, 4);
                blp.bottomMargin = Ui.dp(ImagePickerActivity.this, 4);
                cell.addView(h.badge, blp);

                cell.setTag(h);
                convert = cell;
            } else {
                h = (ViewHolder) convert.getTag();
            }

            final Item item = items.get(pos);
            final String key = item.uri.toString();
            final ImageView target = h.image;
            target.setTag(key);
            target.clearColorFilter();

            Bitmap bmp = thumbCache.get(key);
            if (bmp != null) {
                target.setImageBitmap(bmp);
            } else {
                target.setImageResource(R.drawable.ic_image);
                target.setColorFilter(Ui.DIM);
                if (thumbsLoading.add(key)) {
                    thumbs.execute(() -> {
                        final Bitmap loaded = loadThumb(item);
                        if (loaded != null) {
                            thumbCache.put(key, loaded);
                        }
                        main.post(() -> {
                            thumbsLoading.remove(key);
                            if (!alive()) {
                                return;
                            }
                            if (loaded != null && key.equals(target.getTag())) {
                                target.clearColorFilter();
                                target.setImageBitmap(loaded);
                            }
                        });
                    });
                }
            }

            boolean checked = selected.containsKey(key);
            boolean choosing = checked || !selected.isEmpty();
            h.border.setVisibility(checked ? View.VISIBLE : View.GONE);
            h.mark.setVisibility(choosing ? View.VISIBLE : View.GONE);
            h.mark.setText(checked ? "✓" : "");
            h.mark.setBackground(checked
                    ? Ui.round(ImagePickerActivity.this, Ui.ACCENT, 10)
                    : Ui.roundStroke(ImagePickerActivity.this, 0x66000000, 10,
                    0xFFFFFFFF, 1.2f));

            if (item.video) {
                h.badge.setText("▶ " + durationText(item.duration));
                h.badge.setVisibility(View.VISIBLE);
            } else {
                h.badge.setVisibility(View.GONE);
            }

            final Item current = item;
            convert.setOnClickListener(v -> toggle(current));
            convert.setOnLongClickListener(v -> {
                longSelect(current);
                return true;
            });
            convert.setContentDescription(item.name + (item.video ? "，视频" : "，照片")
                    + (checked ? "，已选中" : ""));
            return convert;
        }
    }

    private static final class ViewHolder {
        ImageView image;
        View border;
        TextView mark;
        TextView badge;
    }
}
