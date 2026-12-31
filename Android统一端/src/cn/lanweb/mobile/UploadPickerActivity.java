package cn.lanweb.mobile;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 自绘上传页：直接浏览手机存储，长按多选文件和文件夹，递归上传到服务端。
 *
 * 不调用系统 ACTION_GET_CONTENT，文件列表、路径、多选、上传进度都在本页完成。
 * Android 11+ 使用「所有文件访问」权限；Android 6-10 使用读取存储权限。
 */
public class UploadPickerActivity extends BaseActivity {
    private static final int REQ_READ = 41;
    private static final int REQ_MANAGE = 42;
    private static final int REQ_SYSTEM = 43;

    static class Entry {
        File file;
        boolean dir;
        long size;
        long mtime;
    }

    /** 待上传文件及其相对接收目录的路径，例如 照片/2026/a.jpg。 */
    static final class UploadEntry {
        final File file;
        final String relativePath;

        UploadEntry(File file, String relativePath) {
            this.file = file;
            this.relativePath = relativePath;
        }
    }

    private static final class DirNode {
        final File dir;
        final String relativePath;

        DirNode(File dir, String relativePath) {
            this.dir = dir;
            this.relativePath = relativePath;
        }
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<Entry> items = new ArrayList<>();
    private final LinkedHashMap<String, File> selected = new LinkedHashMap<>();

    private Cfg cfg;
    private File rootDir;
    private File currentDir;

    private ListView list;
    private EntryAdapter adapter;
    private TextView titleView;
    private TextView crumbView;
    private TextView emptyView;
    private TextView backView;
    private TextView refreshView;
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
    private boolean uploading;
    private boolean checkingUpload;
    private int skippedDirs;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cfg = new Cfg(
                getIntent().getStringExtra("host"),
                getIntent().getIntExtra("port", Cfg.DEFAULT_PORT),
                getIntent().getStringExtra("pin"),
                getIntent().getStringExtra("label"));
        rootDir = Environment.getExternalStorageDirectory();
        buildUi();
        lastGranted = hasStoragePermission();
        if (lastGranted) {
            showContent(initialDir());
        } else {
            showPermission();
        }
    }

    @Override
    protected void onDestroy() {
        uploading = false;
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        super.onDestroy();
    }

    // ===================== 页面 =====================
    private void buildUi() {
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.bg(this));

        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 4));
        root.addView(top, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        backView = Ui.text(this, "‹", 26, Ui.TEXT, false);
        backView.setGravity(Gravity.CENTER);
        backView.setOnClickListener(v -> handleBack());
        top.addView(backView, Ui.lp(Ui.dp(this, 38), Ui.dp(this, 38)));

        LinearLayout titles = Ui.column(this);
        LinearLayout.LayoutParams tlp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tlp.leftMargin = Ui.dp(this, 6);
        top.addView(titles, tlp);

        titleView = Ui.text(this, "选择上传内容", 18, Ui.TEXT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(titleView);

        TextView dest = Ui.text(this, "上传到 " + cfg.display(), 10.5f, Ui.DIM, false);
        dest.setSingleLine(true);
        dest.setEllipsize(TextUtils.TruncateAt.END);
        dest.setPadding(0, Ui.dp(this, 2), 0, 0);
        titles.addView(dest);

        refreshView = Ui.text(this, "⟳", 21, Ui.TEXT, true);
        refreshView.setGravity(Gravity.CENTER);
        refreshView.setContentDescription("刷新");
        refreshView.setOnClickListener(v -> {
            if (uploading) {
                toast("正在上传，请稍候");
            } else if (hasStoragePermission()) {
                loadDir(currentDir == null ? initialDir() : currentDir);
            } else {
                showPermission();
            }
        });
        top.addView(refreshView, Ui.lp(Ui.dp(this, 42), Ui.dp(this, 38)));

        crumbView = Ui.text(this, "", 11.5f, Ui.SUB, false);
        crumbView.setPadding(Ui.dp(this, 18), 0, Ui.dp(this, 18), Ui.dp(this, 8));
        crumbView.setSingleLine(true);
        crumbView.setEllipsize(TextUtils.TruncateAt.START);
        root.addView(crumbView, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout listBox = new FrameLayout(this);
        root.addView(listBox, Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        list = new ListView(this);
        list.setBackgroundColor(0x00000000);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new android.graphics.drawable.ColorDrawable(0x00000000));
        list.setCacheColorHint(0x00000000);
        list.setPadding(0, 0, 0, Ui.dp(this, 8));
        list.setClipToPadding(false);
        adapter = new EntryAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(this::onRowClick);
        list.setOnItemLongClickListener((parent, view, pos, id) -> {
            onRowLongClick(pos);
            return true;
        });
        listBox.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = Ui.text(this, "", 13, Ui.DIM, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(Ui.dp(this, 28), 0, Ui.dp(this, 28), 0);
        emptyView.setVisibility(View.GONE);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.gravity = Gravity.CENTER;
        listBox.addView(emptyView, elp);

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
        bottomBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams blp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 12));
        root.addView(bottomBar, blp);

        countView = Ui.text(this, "长按文件或文件夹多选", 12.5f, Ui.DIM, false);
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

        uploadView = Ui.text(this, "上传", 13.5f, 0xFFFFFFFF, true);
        uploadView.setGravity(Gravity.CENTER);
        uploadView.setBackground(Ui.ripple(this,
                Ui.gradient(this, 0xFF5B8CFF, 0xFF3C6BF0, 13)));
        uploadView.setOnClickListener(v -> startUpload());
        bottomBar.addView(uploadView, Ui.lp(Ui.dp(this, 82), Ui.dp(this, 40)));

        setContentView(root);
    }

    private LinearLayout buildPermissionCard() {
        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.roundStroke(this, Ui.CARD, 22, Ui.LINE, 1));
        card.setPadding(Ui.dp(this, 22), Ui.dp(this, 24), Ui.dp(this, 22), Ui.dp(this, 20));

        LinearLayout iconRow = Ui.row(this);
        iconRow.setGravity(Gravity.CENTER);
        iconRow.addView(Ui.iconChip(this, "📂", Ui.ACCENT, 58, 18, 26));
        card.addView(iconRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        permTitle = Ui.text(this, "允许访问手机存储", 19, Ui.TEXT, true);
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
        addPermissionLine(why, "浏览 Download、DCIM、Documents 等目录");
        addPermissionLine(why, "一次选择多个文件，或选择整个文件夹");
        addPermissionLine(why, "只读取你选中的内容，不修改手机文件");

        permGrant = actionButton("允许访问存储", true);
        permGrant.setOnClickListener(v -> requestStoragePermission());
        LinearLayout.LayoutParams glp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 46));
        glp.topMargin = Ui.dp(this, 16);
        card.addView(permGrant, glp);

        TextView fallback = Ui.text(this, "不想授权？改用系统文件选择器", 12, Ui.ACCENT, true);
        fallback.setGravity(Gravity.CENTER);
        fallback.setPadding(0, Ui.dp(this, 13), 0, 0);
        fallback.setOnClickListener(v -> pickWithSystem());
        card.addView(fallback, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView appSettings = Ui.text(this, "打开应用设置", 11.5f, Ui.DIM, false);
        appSettings.setGravity(Gravity.CENTER);
        appSettings.setPadding(0, Ui.dp(this, 9), 0, 0);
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
        list.setVisibility(View.GONE);
        emptyView.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        backView.setText("‹");
        titleView.setText("选择上传内容");
        crumbView.setText("需要存储权限才能浏览手机文件");

        if (Build.VERSION.SDK_INT >= 30) {
            permTitle.setText("允许访问所有文件");
            permBody.setText("Android 11 及以上需要「所有文件访问」权限，才能浏览手机里的任意文件夹并上传。");
            permGrant.setText("去系统设置允许");
        } else {
            permTitle.setText("允许读取手机存储");
            permBody.setText("需要读取存储权限，才能浏览 Download、DCIM、Documents 等目录并上传。");
            permGrant.setText("允许读取存储");
        }

        if (Build.VERSION.SDK_INT < 30
                && getSharedPreferences("upload_picker", MODE_PRIVATE).getBoolean("read_asked", false)
                && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
                && !shouldShowRequestPermissionRationale(Manifest.permission.READ_EXTERNAL_STORAGE)) {
            permBody.setText(permBody.getText() + "\n如果之前拒绝过，请到「应用设置 → 权限」里手动打开存储权限。");
        }
    }

    private void showContent(File dir) {
        permissionWrap.setVisibility(View.GONE);
        list.setVisibility(View.VISIBLE);
        emptyView.setVisibility(View.GONE);
        bottomBar.setVisibility(View.VISIBLE);
        loadDir(dir == null ? initialDir() : dir);
    }

    // ===================== 权限 =====================
    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivityForResult(i, REQ_MANAGE);
                return;
            } catch (Exception ignored) {
            }
            try {
                startActivityForResult(
                        new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), REQ_MANAGE);
                return;
            } catch (Exception ignored) {
            }
            toast("请在系统设置里允许本应用访问所有文件");
            openAppSettings();
            return;
        }
        getSharedPreferences("upload_picker", MODE_PRIVATE)
                .edit().putBoolean("read_asked", true).apply();
        requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_READ);
    }

    private void openAppSettings() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            toast("打不开应用设置");
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != REQ_READ) {
            return;
        }
        boolean granted = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            lastGranted = true;
            showContent(currentDir == null ? initialDir() : currentDir);
            toast("已获得存储权限");
        } else {
            lastGranted = false;
            showPermission();
            toast("没有存储权限，无法浏览手机文件");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_MANAGE) {
            refreshPermission();
            return;
        }
        if (req == REQ_SYSTEM) {
            if (res == RESULT_OK && data != null) {
                setResult(RESULT_OK, data);
                finish();
            }
            return;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (uploading) {
            return;
        }
        boolean now = hasStoragePermission();
        if (now != lastGranted) {
            lastGranted = now;
            if (now) {
                showContent(currentDir == null ? initialDir() : currentDir);
            } else {
                showPermission();
            }
        }
    }

    private void refreshPermission() {
        boolean now = hasStoragePermission();
        lastGranted = now;
        if (now) {
            showContent(currentDir == null ? initialDir() : currentDir);
            toast("已获得存储权限");
        } else {
            showPermission();
            toast("仍未获得存储权限");
        }
    }

    private void pickWithSystem() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(i, "选择要上传的文件"), REQ_SYSTEM);
        } catch (Exception e) {
            try {
                Intent old = new Intent(Intent.ACTION_GET_CONTENT);
                old.setType("*/*");
                old.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                old.addCategory(Intent.CATEGORY_OPENABLE);
                startActivityForResult(Intent.createChooser(old, "选择要上传的文件"), REQ_SYSTEM);
            } catch (Exception e2) {
                toast("打不开系统文件选择器");
            }
        }
    }

    // ===================== 文件列表 =====================
    private File initialDir() {
        SharedPreferences sp = getSharedPreferences("upload_picker", MODE_PRIVATE);
        String last = sp.getString("last_dir", "");
        if (!last.isEmpty()) {
            File f = new File(last);
            if (f.isDirectory() && f.canRead()) {
                return f;
            }
        }
        return rootDir;
    }

    private void loadDir(File dir) {
        if (dir == null) {
            dir = rootDir;
        }
        if (dir == null || !dir.isDirectory()) {
            toast("这个文件夹打不开");
            return;
        }
        currentDir = dir;
        saveLastDir(dir);

        items.clear();
        File[] files = null;
        try {
            files = dir.listFiles();
        } catch (Exception ignored) {
        }
        if (files != null) {
            for (File f : files) {
                Entry e = new Entry();
                e.file = f;
                try {
                    e.dir = f.isDirectory();
                    e.size = e.dir ? 0 : f.length();
                    e.mtime = f.lastModified();
                } catch (Exception ex) {
                    e.dir = false;
                    e.size = 0;
                    e.mtime = 0;
                }
                items.add(e);
            }
        }
        sortItems();
        adapter.notifyDataSetChanged();
        list.setSelection(0);

        if (files == null) {
            emptyView.setText("无法读取这个文件夹\n系统限制或权限不足\n点这里改用系统文件选择器");
            emptyView.setOnClickListener(v -> pickWithSystem());
            emptyView.setVisibility(View.VISIBLE);
        } else if (items.isEmpty()) {
            emptyView.setText("这个文件夹是空的");
            emptyView.setOnClickListener(null);
            emptyView.setVisibility(View.VISIBLE);
        } else {
            emptyView.setVisibility(View.GONE);
        }
        updatePath();
        updateSelectionUi();
    }

    private void saveLastDir(File dir) {
        try {
            getSharedPreferences("upload_picker", MODE_PRIVATE)
                    .edit().putString("last_dir", dir.getAbsolutePath()).apply();
        } catch (Exception ignored) {
        }
    }

    private void sortItems() {
        java.util.Collections.sort(items, (a, b) -> {
            if (a.dir != b.dir) {
                return a.dir ? -1 : 1;
            }
            return a.file.getName().compareToIgnoreCase(b.file.getName());
        });
    }

    private void updatePath() {
        String path = currentDir == null ? "" : currentDir.getAbsolutePath();
        String root = rootDir == null ? "" : rootDir.getAbsolutePath();
        if (!root.isEmpty() && path.equals(root)) {
            path = "手机存储";
        } else if (!root.isEmpty() && path.startsWith(root + File.separator)) {
            path = "手机存储" + path.substring(root.length());
            path = path.replace(File.separator, " › ");
        }
        if (!items.isEmpty()) {
            path += "  ·  " + items.size() + " 项";
        }
        crumbView.setText(path);
    }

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
        if (currentDir != null && rootDir != null && !currentDir.equals(rootDir)) {
            loadDir(currentDir.getParentFile());
            return;
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    // ===================== 选择 =====================
    private void onRowClick(AdapterView<?> parent, View view, int pos, long id) {
        if (pos < 0 || pos >= items.size()) {
            return;
        }
        Entry e = items.get(pos);
        String path = e.file.getAbsolutePath();
        if (selected.isEmpty()) {
            if (e.dir) {
                loadDir(e.file);
                return;
            }
            selected.put(path, e.file);
        } else if (selected.containsKey(path)) {
            selected.remove(path);
        } else {
            selected.put(path, e.file);
        }
        adapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private void onRowLongClick(int pos) {
        if (pos < 0 || pos >= items.size()) {
            return;
        }
        Entry e = items.get(pos);
        String path = e.file.getAbsolutePath();
        if (selected.containsKey(path)) {
            selected.remove(path);
        } else {
            selected.put(path, e.file);
        }
        adapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private boolean allCurrentSelected() {
        if (items.isEmpty()) {
            return false;
        }
        for (Entry e : items) {
            if (!selected.containsKey(e.file.getAbsolutePath())) {
                return false;
            }
        }
        return true;
    }

    private void selectAllCurrent() {
        if (items.isEmpty() || uploading) {
            return;
        }
        boolean all = allCurrentSelected();
        for (Entry e : items) {
            String path = e.file.getAbsolutePath();
            if (all) {
                selected.remove(path);
            } else {
                selected.put(path, e.file);
            }
        }
        adapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private void updateSelectionUi() {
        int n = selected.size();
        boolean has = n > 0;
        backView.setText(has ? "✕" : "‹");
        titleView.setText(has ? "已选 " + n + " 项" : "选择上传内容");
        String count = has ? "已选 " + n + " 项" : "长按文件或文件夹多选";
        if (has && hasSelectedFolder()) {
            count += " · 含文件夹";
        }
        countView.setText(uploading ? "正在整理…" : count);
        boolean all = allCurrentSelected();
        selectAllView.setText(all ? "取消全选" : "全选");
        selectAllView.setEnabled(!items.isEmpty() && !uploading);
        selectAllView.setAlpha(items.isEmpty() ? 0.45f : 1f);
        uploadView.setEnabled(has && !uploading);
        uploadView.setAlpha(has && !uploading ? 1f : 0.45f);
    }

    private boolean hasSelectedFolder() {
        for (File f : selected.values()) {
            if (f.isDirectory()) {
                return true;
            }
        }
        return false;
    }

    // ===================== 上传 =====================
    private void startUpload() {
        if (uploading || checkingUpload) {
            return;
        }
        if (selected.isEmpty()) {
            toast("先选择要上传的文件或文件夹");
            return;
        }
        if (!hasStoragePermission()) {
            showPermission();
            return;
        }

        checkingUpload = true;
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
        skippedDirs = 0;
        updateSelectionUi();

        final List<File> roots = new ArrayList<>(selected.values());
        worker.execute(() -> {
            final List<UploadEntry> files = new ArrayList<>();
            final Set<String> seenFiles = new LinkedHashSet<>();
            final Set<String> seenDirs = new LinkedHashSet<>();
            for (File f : roots) {
                try {
                    if (f.isDirectory()) {
                        collectFiles(f, files, seenFiles, seenDirs);
                    } else if (f.isFile()) {
                        String p = canonical(f);
                        if (seenFiles.add(p)) {
                            files.add(new UploadEntry(f, f.getName()));
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            main.post(() -> {
                if (!alive()) {
                    return;
                }
                uploading = false;
                updateSelectionUi();
                if (files.isEmpty()) {
                    toast(skippedDirs > 0 ? "没有可上传的文件（部分文件夹无法读取）" : "没有可上传的文件");
                    return;
                }
                ensureNotificationPermission();
                Uploads up = Uploads.get(UploadPickerActivity.this);
                List<Uploads.Job> batch = new ArrayList<>();
                for (UploadEntry entry : files) {
                    batch.add(up.newJob(entry.file, entry.relativePath));
                }
                up.enqueue(cfg, batch);
                String msg = "已加入上传列表 " + batch.size() + " 个";
                if (skippedDirs > 0) {
                    msg += "，跳过 " + skippedDirs + " 个无法读取的文件夹";
                }
                toast(msg);
                Intent result = new Intent().putExtra("queued", true);
                setResult(RESULT_OK, result);
                finish();
            });
        });
    }

    private void collectFiles(File root, List<UploadEntry> out, Set<String> seenFiles, Set<String> seenDirs) {
        String rootName = root.getName();
        if (TextUtils.isEmpty(rootName)) {
            rootName = "手机存储";
        }
        try {
            if (canonical(root).equals(canonical(Environment.getExternalStorageDirectory()))) {
                rootName = "手机存储";
            }
        } catch (Exception ignored) {
        }
        ArrayDeque<DirNode> stack = new ArrayDeque<>();
        stack.push(new DirNode(root, rootName));
        while (!stack.isEmpty()) {
            DirNode node = stack.pop();
            File d = node.dir;
            String dp = canonical(d);
            if (!seenDirs.add(dp)) {
                continue;
            }
            File[] fs = null;
            try {
                fs = d.listFiles();
            } catch (Exception ignored) {
            }
            if (fs == null) {
                skippedDirs++;
                continue;
            }
            Arrays.sort(fs, FILE_ORDER);
            for (File f : fs) {
                try {
                    String rel = node.relativePath + "/" + f.getName();
                    if (f.isDirectory()) {
                        stack.push(new DirNode(f, rel));
                    } else if (f.isFile()) {
                        String p = canonical(f);
                        if (seenFiles.add(p)) {
                            out.add(new UploadEntry(f, rel));
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static final Comparator<File> FILE_ORDER = (a, b) -> {
        boolean ad = a.isDirectory();
        boolean bd = b.isDirectory();
        if (ad != bd) {
            return ad ? -1 : 1;
        }
        return a.getName().compareToIgnoreCase(b.getName());
    };

    private static String canonical(File f) {
        try {
            return f.getCanonicalPath();
        } catch (Exception e) {
            return f.getAbsolutePath();
        }
    }

    private boolean alive() {
        return !isFinishing() && !isDestroyed();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ===================== 列表行 =====================
    class EntryAdapter extends BaseAdapter {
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
            Entry e = items.get(pos);
            boolean hasSelection = !selected.isEmpty();
            boolean checked = selected.containsKey(e.file.getAbsolutePath());
            boolean big = Settings.bigFont(UploadPickerActivity.this);

            LinearLayout wrap = Ui.column(UploadPickerActivity.this);
            wrap.setPadding(Ui.dp(UploadPickerActivity.this, 12), Ui.dp(UploadPickerActivity.this, 3),
                    Ui.dp(UploadPickerActivity.this, 12), Ui.dp(UploadPickerActivity.this, 3));

            LinearLayout row = Ui.row(UploadPickerActivity.this);
            GradientDrawable bg;
            if (checked) {
                bg = Ui.roundStroke(UploadPickerActivity.this,
                        Ui.withAlpha(Ui.ACCENT, 0.13f), 15, Ui.ACCENT, 1.4f);
            } else if (e.dir) {
                bg = Ui.roundStroke(UploadPickerActivity.this, Ui.CARD, 15,
                        Ui.withAlpha(Ui.ACCENT, 0.20f), 1);
            } else {
                bg = Ui.round(UploadPickerActivity.this, Ui.CARD, 15);
            }
            row.setBackground(Ui.ripple(UploadPickerActivity.this, bg));
            row.setPadding(Ui.dp(UploadPickerActivity.this, 11), Ui.dp(UploadPickerActivity.this, 10),
                    Ui.dp(UploadPickerActivity.this, 12), Ui.dp(UploadPickerActivity.this, 10));
            wrap.addView(row);

            int tint = checked ? Ui.ACCENT : (e.dir ? Ui.ACCENT : Ui.SUB);
            TextView icon = Ui.iconChip(UploadPickerActivity.this, e.dir ? "📁" : "📄",
                    tint, 40, 13, 19);
            row.addView(icon);

            LinearLayout col = Ui.column(UploadPickerActivity.this);
            LinearLayout.LayoutParams cp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            cp.leftMargin = Ui.dp(UploadPickerActivity.this, 11);
            row.addView(col, cp);

            TextView name = Ui.text(UploadPickerActivity.this,
                    e.file.getName(), big ? 16f : 14.5f, Ui.TEXT, e.dir);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            col.addView(name);

            String sub;
            if (e.dir) {
                sub = "文件夹";
            } else {
                sub = Http.human(e.size);
                if (e.mtime > 0) {
                    SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
                    sub += " · " + f.format(new Date(e.mtime));
                }
            }
            TextView meta = Ui.text(UploadPickerActivity.this, sub,
                    big ? 12.5f : 11.5f, Ui.DIM, false);
            meta.setPadding(0, Ui.dp(UploadPickerActivity.this, 3), 0, 0);
            col.addView(meta);

            if (hasSelection) {
                TextView mark = Ui.text(UploadPickerActivity.this, checked ? "✓" : "",
                        13, 0xFFFFFFFF, true);
                mark.setGravity(Gravity.CENTER);
                mark.setBackground(checked
                        ? Ui.round(UploadPickerActivity.this, Ui.ACCENT, 11)
                        : Ui.roundStroke(UploadPickerActivity.this, 0x00000000, 11, Ui.DIM, 1.2f));
                LinearLayout.LayoutParams mp = Ui.lp(Ui.dp(UploadPickerActivity.this, 23),
                        Ui.dp(UploadPickerActivity.this, 23));
                mp.leftMargin = Ui.dp(UploadPickerActivity.this, 8);
                row.addView(mark, mp);
            } else if (e.dir) {
                TextView chev = Ui.text(UploadPickerActivity.this, "›", 18, Ui.DIM, false);
                chev.setPadding(Ui.dp(UploadPickerActivity.this, 6), 0, 0, 0);
                row.addView(chev);
            }
            return wrap;
        }
    }
}
