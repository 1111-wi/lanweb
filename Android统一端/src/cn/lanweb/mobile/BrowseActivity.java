package cn.lanweb.mobile;


import cn.lanweb.app.R;
import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 站点浏览：看文件、下载、上传 */
public class BrowseActivity extends BaseActivity {
    private static final int REQ_PICK = 21;
    private static final int REQ_WRITE = 22;

    static class Entry {
        String name = "";
        String url = "";
        String id = "";
        boolean dir = false;
        boolean site = false;
        boolean selected = false;
        long size = 0;
        long mtime = 0;
    }

    static class Task {
        final String url;
        final String relDir;
        final String name;

        Task(String url, String relDir, String name) {
            this.url = url == null ? "" : url;
            this.relDir = relDir == null ? "" : relDir;
            this.name = name == null ? "file" : name;
        }
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private Cfg cfg;
    private boolean multi = false;
    private boolean canUpload = false;
    private boolean canManage = false;
    private boolean readOnly = false;
    private boolean checkingUpload = false;

    private String kind = "";
    private String siteId = "";
    private String siteName = "";
    private String path = "";
    private String prefix = "/";

    private final ArrayList<Entry> items = new ArrayList<>();
    private EntryAdapter adapter;
    private ListView list;
    private TextView titleView;
    private TextView crumbView;
    private TextView emptyView;
    private TextView backView;
    private LinearLayout normalBar;
    private LinearLayout selectBar;
    private TextView selectAllBtn;
    private FrameLayout pageRoot;
    private FrameLayout uploadOverlay;

    private boolean selecting = false;
    private Runnable pendingAction;
    private int lastActive = 0;

    /** 下载全部结束时提示一次；按钮已移到首页，这里只负责提示 */
    private final Runnable dlWatch = new Runnable() {
        @Override
        public void run() {
            int act = Downloads.get(BrowseActivity.this).activeCount()
                    + Uploads.get(BrowseActivity.this).activeCount();
            if (lastActive > 0 && act == 0 && Settings.doneToast(BrowseActivity.this)) {
                toast("传输任务已全部结束");
            }
            lastActive = act;
            main.postDelayed(this, 1200);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        if (adapter != null) {
            sortItems();
            adapter.notifyDataSetChanged();
        }
        lastActive = Downloads.get(this).activeCount() + Uploads.get(this).activeCount();
        main.postDelayed(dlWatch, 1200);
    }

    @Override
    protected void onPause() {
        main.removeCallbacks(dlWatch);
        super.onPause();
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cfg = new Cfg(
                getIntent().getStringExtra("host"),
                getIntent().getIntExtra("port", Cfg.DEFAULT_PORT),
                getIntent().getStringExtra("pin"),
                getIntent().getStringExtra("label"));
        buildUi();
        if (b != null) {
            // 旋转屏幕 / 横竖屏切换后回到原目录，而不是跳回站点根目录
            String savedPrefix = b.getString("browse_prefix", "/");
            String savedPath = b.getString("browse_path", "");
            boolean inSite = savedPrefix != null && !savedPrefix.isEmpty() && !"/".equals(savedPrefix);
            if (inSite || (savedPath != null && !savedPath.isEmpty())) {
                load(Paths.listParam(savedPrefix, savedPath));
            } else {
                load("");
            }
        } else {
            load("");
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("browse_prefix", prefix);
        out.putString("browse_path", path);
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private void buildUi() {
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.bg(this));

        pageRoot = new FrameLayout(this);
        pageRoot.setBackgroundColor(Ui.bg(this));
        pageRoot.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶栏
        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 8));
        root.addView(top, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 左上角大图标：点击弹出服务端 / 客户端选项菜单
        ImageView modeIcon = ModeSwitch.appIcon(this, false);
        LinearLayout.LayoutParams mlp = Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36));
        mlp.rightMargin = Ui.dp(this, 2);
        top.addView(modeIcon, mlp);

        backView = Ui.text(this, "‹", 26, Ui.TEXT, false);
        backView.setGravity(Gravity.CENTER);
        backView.setOnClickListener(v -> {
            if (selecting) {
                exitSelection();
            } else {
                goUp();
            }
        });
        top.addView(backView, Ui.lp(Ui.dp(this, 38), Ui.dp(this, 38)));

        titleView = Ui.text(this, "站点", 17, Ui.TEXT, true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        tp.leftMargin = Ui.dp(this, 6);
        top.addView(titleView, tp);

        TextView more = Ui.text(this, "⋮", 22, Ui.TEXT, true);
        more.setGravity(Gravity.CENTER);
        more.setOnClickListener(this::showMenu);
        top.addView(more, Ui.lp(Ui.dp(this, 42), Ui.dp(this, 38)));

        crumbView = Ui.text(this, "", 11.5f, Ui.DIM, false);
        crumbView.setPadding(Ui.dp(this, 18), 0, Ui.dp(this, 18), Ui.dp(this, 8));
        crumbView.setSingleLine(true);
        crumbView.setEllipsize(android.text.TextUtils.TruncateAt.START);
        root.addView(crumbView);

        // 列表
        android.widget.FrameLayout listBox = new android.widget.FrameLayout(this);
        root.addView(listBox, Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        list = new ListView(this);
        list.setBackgroundColor(0x00000000);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new ColorDrawable(0x00000000));
        list.setCacheColorHint(0x00000000);
        list.setPadding(0, 0, 0, Ui.dp(this, 96));
        list.setClipToPadding(false);
        adapter = new EntryAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(this::onRowClick);
        list.setOnItemLongClickListener((parent, view, pos, id) -> {
            onRowLongClick(parent, view, pos, id);
            return true;
        });
        listBox.addView(list, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyView = Ui.text(this, "这里还没有内容", 13, Ui.DIM, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setVisibility(View.GONE);
        android.widget.FrameLayout.LayoutParams elp = new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.gravity = Gravity.CENTER;
        listBox.addView(emptyView, elp);

        // 右下角悬浮操作：上传文件 / 打开网页
        normalBar = Ui.row(this);
        normalBar.setGravity(Gravity.END);
        normalBar.setClipChildren(false);
        normalBar.setClipToPadding(false);

        ImageView upload = circleAction(R.drawable.ic_upload, true, "上传文件、照片或视频",
                v -> showUploadMenu(v));
        LinearLayout.LayoutParams up = new LinearLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 56));
        up.rightMargin = Ui.dp(this, 12);
        normalBar.addView(upload, up);

        ImageView openPage = circleAction(R.drawable.ic_globe, false, "打开网页",
                v -> openWeb(cfg.url(prefix), siteName));
        normalBar.addView(openPage, new LinearLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 56)));

        android.widget.FrameLayout.LayoutParams nlp = new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        nlp.rightMargin = Ui.dp(this, 18);
        nlp.bottomMargin = Ui.dp(this, 18);
        listBox.setClipChildren(false);
        listBox.addView(normalBar, nlp);

        selectBar = Ui.row(this);
        selectBar.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 18));
        selectBar.setVisibility(View.GONE);
        root.addView(selectBar);

        selectAllBtn = new Button(this);
        selectAllBtn.setText("全选");
        selectAllBtn.setAllCaps(false);
        selectAllBtn.setTextSize(14.5f);
        selectAllBtn.setTextColor(Ui.TEXT);
        selectAllBtn.setBackground(Ui.ripple(this, Ui.roundStroke(this, Ui.CARD2, 13, Ui.LINE, 1)));
        selectAllBtn.setOnClickListener(v -> toggleSelectAll());
        LinearLayout.LayoutParams slp = Ui.lpm(0, Ui.dp(this, 46), 1);
        slp.rightMargin = Ui.dp(this, 10);
        selectBar.addView(selectAllBtn, slp);

        Button downloadSel = new Button(this);
        downloadSel.setText("下载选中");
        downloadSel.setAllCaps(false);
        downloadSel.setTextSize(14.5f);
        downloadSel.setTextColor(0xFFFFFFFF);
        downloadSel.setBackground(Ui.ripple(this, Ui.gradient(this, 0xFF5B8CFF, 0xFF3C6BF0, 13)));
        downloadSel.setOnClickListener(v -> downloadSelection());
        selectBar.addView(downloadSel, Ui.lpm(0, Ui.dp(this, 46), 1.4f));

        setContentView(pageRoot);
    }

    private ImageView circleAction(int iconRes, boolean primary, String desc, View.OnClickListener click) {
        ImageView b = new ImageView(this);
        b.setImageResource(iconRes);
        b.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        b.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));
        b.setColorFilter(primary ? 0xFFFFFFFF : Ui.TEXT);
        b.setBackground(primary
                ? Ui.ripple(this, Ui.gradient(this, 0xFF5B8CFF, 0xFF3C6BF0, 28))
                : Ui.ripple(this, Ui.roundStroke(this, Ui.CARD2, 28, Ui.LINE, 1)));
        b.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        b.setClipToOutline(true);
        b.setElevation(Ui.dp(this, primary ? 6 : 3));
        b.setContentDescription(desc);
        b.setFocusable(true);
        b.setOnClickListener(click);
        return b;
    }

    private void showUploadMenu(View anchor) {
        if (selecting || uploadOverlay != null && uploadOverlay.getParent() != null) {
            return;
        }
        uploadOverlay = UploadChoice.show(this, anchor, pageRoot,
                () -> checkUploadThen(this::pickFiles),
                () -> checkUploadThen(this::pickImages));
    }

    private void pickImages() {
        Intent i = new Intent(this, ImagePickerActivity.class);
        i.putExtra("host", cfg.host);
        i.putExtra("port", cfg.port);
        i.putExtra("pin", cfg.pin);
        i.putExtra("label", cfg.label);
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            toast("打不开图库选择页");
        }
    }

    // ===================== 数据 =====================
    private void load(String p) {
        final String target = p == null ? "" : p;
        crumbView.setText("正在加载…");
        worker.execute(() -> {
            try {
                JSONObject j = Http.getJson(cfg, "/__api/list?p=" + Cfg.enc(target));
                main.post(() -> render(j));
            } catch (Http.ApiException e) {
                main.post(() -> {
                    if (e.status == 401) {
                        toast("口令已过期，请回首页重新扫码");
                    } else {
                        crumbView.setText("加载失败：" + e.code);
                    }
                });
            } catch (Exception e) {
                main.post(() -> crumbView.setText("连不上服务端：" + ConnectActivity.msgOf(e)));
            }
        });
    }

    private void render(JSONObject j) {
        if (selecting) {
            selecting = false;
            backView.setText("‹");
            normalBar.setVisibility(View.VISIBLE);
            selectBar.setVisibility(View.GONE);
        }
        kind = j.optString("kind", "dir");
        canManage = j.optBoolean("manage", false) && !"root".equals(kind);
        JSONObject site = j.optJSONObject("site");
        if (site != null) {
            siteId = site.optString("id", "");
            siteName = site.optString("name", "站点");
        }
        prefix = j.optString("prefix", "/");
        if ("root".equals(j.optString("kind", ""))) {
            multi = true;
        }

        items.clear();
        if ("root".equals(kind)) {
            path = "";
            prefix = "/";
            siteId = "";
            siteName = "站点";
            titleView.setText("选择站点");
            JSONArray arr = j.optJSONArray("sites");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) {
                        continue;
                    }
                    Entry e = new Entry();
                    e.name = o.optString("name", "站点");
                    e.id = o.optString("id", "");
                    e.site = true;
                    e.dir = true;
                    items.add(e);
                }
            }
            crumbView.setText("共 " + items.size() + " 个站点");
        } else {
            path = j.optString("path", "");
            titleView.setText(siteName.isEmpty() ? "站点" : siteName);
            JSONArray arr = j.optJSONArray("entries");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) {
                        continue;
                    }
                    Entry e = new Entry();
                    e.name = o.optString("name", "");
                    e.url = o.optString("url", "");
                    e.dir = o.optBoolean("dir", false);
                    e.size = o.optLong("size", 0);
                    e.mtime = o.optLong("mtime", 0);
                    items.add(e);
                }
            }
            if ("page".equals(kind)) {
                crumbView.setText(siteName + " · 单页站点");
            } else {
                crumbView.setText(siteName + (path.isEmpty() ? " / 根目录" : " / " + path.replace('/', '›')));
            }
        }
        sortItems();
        adapter.notifyDataSetChanged();
        emptyView.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        if (items.isEmpty()) {
            emptyView.setText("这个文件夹是空的");
        }
        backView.setVisibility(View.VISIBLE);
    }

    /** 文件夹优先，其余按设置里的排序方式 */
    private void sortItems() {
        final String mode = Settings.sort(this);
        java.util.Collections.sort(items, (a, b) -> {
            if (a.site != b.site) {
                return a.site ? -1 : 1;
            }
            if (a.dir != b.dir) {
                return a.dir ? -1 : 1;
            }
            if (Settings.SORT_TIME.equals(mode)) {
                return Long.compare(b.mtime, a.mtime);
            }
            if (Settings.SORT_SIZE.equals(mode)) {
                return Long.compare(b.size, a.size);
            }
            return a.name.compareToIgnoreCase(b.name);
        });
    }

    private void goUp() {
        if (selecting) {
            exitSelection();
            return;
        }
        if ("root".equals(kind)) {
            finish();
            return;
        }
        if (!path.isEmpty()) {
            int i = path.lastIndexOf('/');
            load(Paths.listParam(prefix, i > 0 ? path.substring(0, i) : ""));
            return;
        }
        if (multi) {
            load("");
            return;
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        if (uploadOverlay != null && uploadOverlay.getParent() != null) {
            UploadChoice.dismiss(uploadOverlay);
            uploadOverlay = null;
            return;
        }
        if (selecting) {
            exitSelection();
            return;
        }
        if (!"root".equals(kind) && (!path.isEmpty() || multi)) {
            goUp();
        } else {
            super.onBackPressed();
        }
    }

    // ===================== 点击 =====================
    private void onRowClick(AdapterView<?> parent, View view, int pos, long id) {
        if (pos < 0 || pos >= items.size()) {
            return;
        }
        Entry e = items.get(pos);
        if (selecting) {
            if (!e.site) {
                e.selected = !e.selected;
                adapter.notifyDataSetChanged();
                updateSelectionUi();
            }
            return;
        }
        if (e.site) {
            load(e.id);
            return;
        }
        if (e.dir) {
            String rel = path.isEmpty() ? e.name : path + "/" + e.name;
            load(Paths.listParam(prefix, rel));
            return;
        }
        showFileSheet(e);
    }

    private void onRowLongClick(AdapterView<?> parent, View view, int pos, long id) {
        if (pos < 0 || pos >= items.size()) {
            return;
        }
        Entry e = items.get(pos);
        if (e.site) {
            return;
        }
        if (!selecting) {
            enterSelection();
        }
        e.selected = true;
        adapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private void enterSelection() {
        selecting = true;
        backView.setText("✕");
        normalBar.setVisibility(View.GONE);
        selectBar.setVisibility(View.VISIBLE);
        for (Entry e : items) {
            e.selected = false;
        }
        adapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private void exitSelection() {
        selecting = false;
        backView.setText("‹");
        normalBar.setVisibility(View.VISIBLE);
        selectBar.setVisibility(View.GONE);
        for (Entry e : items) {
            e.selected = false;
        }
        adapter.notifyDataSetChanged();
        restoreTitle();
    }

    private int selectedCount() {
        int n = 0;
        for (Entry e : items) {
            if (e.selected && !e.site) {
                n++;
            }
        }
        return n;
    }

    private int selectableCount() {
        int n = 0;
        for (Entry e : items) {
            if (!e.site) {
                n++;
            }
        }
        return n;
    }

    private void toggleSelectAll() {
        boolean all = selectedCount() == selectableCount() && selectableCount() > 0;
        for (Entry e : items) {
            if (!e.site) {
                e.selected = !all;
            }
        }
        adapter.notifyDataSetChanged();
        updateSelectionUi();
    }

    private void updateSelectionUi() {
        int n = selectedCount();
        titleView.setText("已选 " + n + " 项");
        selectAllBtn.setText(n >= selectableCount() && n > 0 ? "取消全选" : "全选");
    }

    private void restoreTitle() {
        if ("root".equals(kind)) {
            titleView.setText("选择站点");
        } else {
            titleView.setText(siteName.isEmpty() ? "站点" : siteName);
        }
    }

    private void downloadSelection() {
        List<Entry> picked = new ArrayList<>();
        for (Entry e : items) {
            if (e.selected && !e.site) {
                picked.add(e);
            }
        }
        if (picked.isEmpty()) {
            toast("先选要下载的文件或文件夹");
            return;
        }
        downloadEntries(picked);
    }

    // ===================== 可选文件管理（新建 / 重命名 / 删除） =====================

    private String entryRel(Entry e) {
        return path.isEmpty() ? e.name : path + "/" + e.name;
    }

    private void newFolder() {
        AppDialog.input(this, "新建文件夹", path.isEmpty() ? "在站点根目录创建" : "在 " + path + " 下创建",
                "文件夹名称", android.text.InputType.TYPE_CLASS_TEXT, "创建", value -> {
                    if (value.isEmpty()) {
                        toast("请输入文件夹名称");
                        return false;
                    }
                    fsCall("mkdir", Paths.listParam(prefix, path), value);
                    return true;
                }).show();
    }

    private void showManageEntries() {
        if (items.isEmpty()) {
            toast("当前目录没有文件");
            return;
        }
        final java.util.List<Entry> list = new ArrayList<>(items);
        String[] titles = new String[list.size()];
        String[] subs = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            Entry e = list.get(i);
            titles[i] = (e.dir ? "📁 " : "📄 ") + e.name;
            subs[i] = e.dir ? "文件夹 · 点击管理" : "文件 · " + Http.human(e.size);
        }
        AppDialog.list(this, "管理当前目录文件", titles, subs, which -> {
            final Entry e = list.get(which);
            AppDialog.choice(this, e.name, new String[]{"重命名", "删除"}, -1, op -> {
                if (op == 0) {
                    renameEntry(e);
                } else {
                    deleteEntry(e);
                }
            }).show();
        }).show();
    }

    private void renameEntry(final Entry e) {
        AppDialog.input(this, "重命名", e.dir ? "文件夹" : "文件",
                e.name, android.text.InputType.TYPE_CLASS_TEXT, "重命名", value -> {
                    if (value.isEmpty()) {
                        toast("请输入新名称");
                        return false;
                    }
                    if (value.equals(e.name)) {
                        return true;
                    }
                    fsCall("rename", Paths.listParam(prefix, entryRel(e)), value);
                    return true;
                }).show();
    }

    private void deleteEntry(final Entry e) {
        AppDialog.confirm(this, "删除" + (e.dir ? "文件夹" : "文件"),
                "确定删除「" + e.name + "」吗？" + (e.dir ? "文件夹内的所有内容会一起删除，" : "") + "此操作不可恢复。",
                "删除", () -> fsCall("delete", Paths.listParam(prefix, entryRel(e)), null)).show();
    }

    private void fsCall(final String op, final String rel, final String name) {
        worker.execute(() -> {
            try {
                Http.fsOp(cfg, op, rel, name);
                final String msg = "mkdir".equals(op) ? "已创建文件夹"
                        : "rename".equals(op) ? "已重命名" : "已删除";
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    toast(msg);
                    load(Paths.listParam(prefix, path));
                });
            } catch (Http.ApiException ex) {
                main.post(() -> {
                    if (ex.status == 401) {
                        toast("口令已过期，请回首页重新扫码");
                    } else if (ex.status == 403) {
                        toast("服务端未开启可写管理（需允许上传且非只读）");
                    } else if ("exists".equals(ex.code)) {
                        toast("同名文件或文件夹已存在");
                    } else {
                        toast("操作失败：" + ex.code);
                    }
                });
            } catch (Exception ex) {
                main.post(() -> toast("操作失败：" + ConnectActivity.msgOf(ex)));
            }
        });
    }

    private void showFileSheet(final Entry e) {
        String[] ops = canManage
                ? new String[]{"在手机上查看", "下载到手机", "复制下载链接", "多选下载", "重命名", "删除"}
                : new String[]{"在手机上查看", "下载到手机", "复制下载链接", "多选下载"};
        AppDialog.choice(this, e.name, ops, -1, which -> {
            if (which == 0) {
                openWeb(cfg.url(e.url), e.name);
            } else if (which == 1) {
                downloadEntries(java.util.Collections.singletonList(e));
            } else if (which == 2) {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("url", cfg.url(e.url)));
                toast("链接已复制");
            } else if (which == 3) {
                enterSelection();
                e.selected = true;
                adapter.notifyDataSetChanged();
                updateSelectionUi();
            } else if (which == 4) {
                renameEntry(e);
            } else if (which == 5) {
                deleteEntry(e);
            }
        }).show();
    }

    private void showMenu(View anchor) {
        final java.util.List<String> labels = new ArrayList<>();
        if (selecting) {
            labels.add("全选 / 取消全选");
            labels.add("退出多选");
        } else {
            labels.add("多选下载");
            int active = Downloads.get(this).activeCount() + Uploads.get(this).activeCount();
            labels.add(active > 0 ? "传输任务 (" + active + ")" : "传输任务");
            labels.add("刷新列表");
            labels.add("在浏览器打开站点");
            if (multi && !"root".equals(kind)) {
                labels.add("切换站点");
            }
            labels.add("上传文件 / 图片");
            if (canManage && "dir".equals(kind)) {
                labels.add("新建文件夹");
                labels.add("管理当前目录文件");
            }
            labels.add("设置");
            labels.add("断开连接");
        }
        AppDialog.choice(this, "更多操作", labels.toArray(new String[0]), -1, which -> {
            String t = labels.get(which);
            if (t.contains("退出多选")) {
                exitSelection();
            } else if (t.contains("全选")) {
                toggleSelectAll();
            } else if (t.contains("多选")) {
                enterSelection();
            } else if (t.contains("传输任务")) {
                Intent i = new Intent(this, DownloadsActivity.class);
                if (Downloads.get(this).activeCount() == 0 && Uploads.get(this).activeCount() > 0) {
                    i.putExtra("mode", "upload");
                }
                startActivity(i);
            } else if (t.contains("设置")) {
                startActivity(new Intent(this, SettingsActivity.class));
            } else if (t.contains("刷新")) {
                load(Paths.listParam(prefix, path));
            } else if (t.contains("打开站点")) {
                openWeb(cfg.url(prefix), siteName);
            } else if (t.contains("切换站点")) {
                load("");
            } else if (t.contains("上传")) {
                showUploadMenu(normalBar);
            } else if (t.contains("新建文件夹")) {
                newFolder();
            } else if (t.contains("管理当前目录")) {
                showManageEntries();
            } else if (t.contains("断开")) {
                finish();
            }
        }).show();
    }

    private void openWeb(String url, String title) {
        Intent i = new Intent(this, WebActivity.class);
        i.putExtra("url", url);
        i.putExtra("title", title == null ? "预览" : title);
        startActivity(i);
    }

    // ===================== 上传 =====================
    /** 点击上传时先问电脑端；关闭上传就只提示，不打开手机文件选择器。 */
    private void checkUploadThen(final Runnable action) {
        if (checkingUpload) {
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
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (ok) {
                    action.run();
                } else if (error.isEmpty()) {
                    toast("请在服务端开启上传功能");
                } else {
                    toast("无法检测服务端上传开关：" + error);
                }
            });
        });
    }

    private void pickFiles() {
        Intent i = new Intent(this, UploadPickerActivity.class);
        i.putExtra("host", cfg.host);
        i.putExtra("port", cfg.port);
        i.putExtra("pin", cfg.pin);
        i.putExtra("label", cfg.label);
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            // 自绘上传页异常时，退回系统选择器，至少不阻断上传
            pickFilesSystem();
        }
    }

    private void pickFilesSystem() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(i, "选择要上传到服务端的文件"), REQ_PICK);
        } catch (Exception e) {
            toast("打不开文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK && res == RESULT_OK && data != null) {
            // 上传页已经把文件加入全局队列，这里不刷新/不等待
            if (data.getBooleanExtra("queued", false)) {
                toast("已加入上传列表，可在传输任务查看进度");
                return;
            }
            // 兼容旧版上传页的完成结果
            if (data.getBooleanExtra("uploaded", false)) {
                load(Paths.listParam(prefix, path));
                return;
            }
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                int n = data.getClipData().getItemCount();
                for (int i = 0; i < n; i++) {
                    uris.add(data.getClipData().getItemAt(i).getUri());
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (!uris.isEmpty()) {
                uploadAll(uris);
            }
        }
    }

    private void uploadAll(final List<Uri> uris) {
        checkUploadThen(() -> enqueueUriUploads(uris));
    }

    private void enqueueUriUploads(List<Uri> uris) {
        if (uris == null || uris.isEmpty()) {
            return;
        }
        ensureNotificationPermission();
        Uploads up = Uploads.get(this);
        List<Uploads.Job> batch = new ArrayList<>();
        for (Uri uri : uris) {
            String name = displayName(uri);
            long size = sizeOf(uri);
            batch.add(up.newUriJob(uri, name, size, name));
        }
        up.enqueue(cfg, batch);
        toast("已加入上传列表 " + batch.size() + " 个，可在传输任务查看进度");
    }

    private String displayName(Uri uri) {
        String name = null;
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) {
                    name = c.getString(i);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        if (name == null || name.isEmpty()) {
            name = uri.getLastPathSegment();
            if (name == null || name.isEmpty()) {
                name = "upload_" + System.currentTimeMillis() + ".bin";
            } else {
                int s = name.lastIndexOf('/');
                if (s >= 0) {
                    name = name.substring(s + 1);
                }
            }
        }
        return name;
    }

    private long sizeOf(Uri uri) {
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.SIZE);
                if (i >= 0 && !c.isNull(i)) {
                    return c.getLong(i);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
        return -1;
    }

    // ===================== 下载 =====================
    private void needStorage(Runnable action) {
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingAction = action;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_WRITE);
            return;
        }
        action.run();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_WRITE) {
            boolean granted = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
            Runnable action = pendingAction;
            pendingAction = null;
            if (granted && action != null) {
                action.run();
            } else if (!granted) {
                toast("没有存储权限，无法保存到下载目录");
            }
        }
    }

    /** 下载入口：一个文件、多个文件或整个文件夹都走这里 */
    private void downloadEntries(final List<Entry> picked) {
        if (picked == null || picked.isEmpty()) {
            toast("先选要下载的文件或文件夹");
            return;
        }
        needStorage(() -> prepareDownload(picked));
    }

    private void prepareDownload(final List<Entry> picked) {
        final AppLoading pd = new AppLoading(this);
        pd.setMessage("正在整理文件列表…");
        pd.show();
        worker.execute(() -> {
            List<Task> tasks = new ArrayList<>();
            String err = null;
            try {
                for (Entry e : picked) {
                    if (e.dir) {
                        List<Tree.Item> found = new ArrayList<>();
                        Tree.walk(cfg, Paths.listParam(prefix, joinPath(path, e.name)), e.name, found, 3000);
                        for (Tree.Item it : found) {
                            tasks.add(new Task(it.url, it.relDir, it.name));
                        }
                    } else {
                        tasks.add(new Task(e.url, "", e.name));
                    }
                }
            } catch (Exception ex) {
                err = ConnectActivity.msgOf(ex);
            }
            final List<Task> list = tasks;
            final String errFinal = err;
            main.post(() -> {
                pd.dismiss();
                if (errFinal != null) {
                    toast("整理文件列表失败：" + errFinal);
                    return;
                }
                if (list.isEmpty()) {
                    toast("这里面没有可下载的文件");
                    return;
                }
                enqueueDownloads(list);
            });
        });
    }

    /** 交给全局下载队列，浏览页只管入队，进度在下载列表里看 */
    private void enqueueDownloads(final List<Task> tasks) {
        if (Settings.wifiOnly(this) && !Settings.onWifi(this)) {
            toast("已开启「仅 Wi-Fi 下下载」，当前不是 Wi-Fi");
            return;
        }
        ensureNotificationPermission();
        Downloads dm = Downloads.get(this);
        String root = buildRootRel();
        List<Downloads.Job> batch = new ArrayList<>();
        for (Task t : tasks) {
            batch.add(dm.newJob(t.url, t.relDir, t.name, root));
        }
        dm.enqueue(cfg, batch);
        toast("已加入下载队列 " + batch.size() + " 个，回首页点右上角 ⬇ 看进度");
    }

    /** 保存根目录：下载/局域网文件服务[/站点]/当前路径 */
    private String buildRootRel() {
        StringBuilder sb = new StringBuilder("局域网文件服务");
        if (Settings.siteFolder(this) && siteName != null && !siteName.isEmpty() && !"站点".equals(siteName)) {
            sb.append('/').append(safeName(siteName));
        }
        if (!path.isEmpty()) {
            sb.append('/').append(path);
        }
        return sb.toString();
    }

    private static String safeName(String s) {
        return s.replace('/', '_').replace('\\', '_').replace(':', '_').replace('*', '_')
                .replace('?', '_').replace('"', '_').replace('<', '_').replace('>', '_').replace('|', '_');
    }

    private String joinPath(String a, String b) {
        return (a == null || a.isEmpty()) ? b : a + "/" + b;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ===================== 适配器 =====================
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
            boolean big = Settings.bigFont(BrowseActivity.this);

            LinearLayout wrap = Ui.column(BrowseActivity.this);
            wrap.setPadding(Ui.dp(BrowseActivity.this, 12), Ui.dp(BrowseActivity.this, 3),
                    Ui.dp(BrowseActivity.this, 12), Ui.dp(BrowseActivity.this, 3));

            LinearLayout row = Ui.row(BrowseActivity.this);
            android.graphics.drawable.GradientDrawable bg;
            if (e.site) {
                bg = Ui.roundStroke(BrowseActivity.this, Ui.CARD, 15, Ui.withAlpha(Ui.GREEN, 0.32f), 1);
            } else if (e.dir) {
                bg = Ui.roundStroke(BrowseActivity.this, Ui.CARD, 15, Ui.withAlpha(Ui.ACCENT, 0.20f), 1);
            } else {
                bg = Ui.round(BrowseActivity.this, Ui.CARD, 15);
            }
            row.setBackground(Ui.ripple(BrowseActivity.this, bg));
            row.setPadding(Ui.dp(BrowseActivity.this, 11), Ui.dp(BrowseActivity.this, 10),
                    Ui.dp(BrowseActivity.this, 12), Ui.dp(BrowseActivity.this, 10));
            wrap.addView(row);

            int tint = e.site ? Ui.GREEN : (e.dir ? Ui.ACCENT : Ui.SUB);
            TextView icon = Ui.iconChip(BrowseActivity.this, e.site ? "🖥" : (e.dir ? "📁" : "📄"),
                    tint, 38, 12, 18);
            row.addView(icon);

            LinearLayout col = Ui.column(BrowseActivity.this);
            LinearLayout.LayoutParams cp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            cp.leftMargin = Ui.dp(BrowseActivity.this, 11);
            row.addView(col, cp);

            TextView name = Ui.text(BrowseActivity.this, e.name, big ? 16f : 14.5f, Ui.TEXT, e.dir);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            col.addView(name);

            String sub;
            if (e.site) {
                sub = "点击浏览这个站点";
            } else if (e.dir) {
                sub = "文件夹";
            } else if (!Settings.fileDetails(BrowseActivity.this)) {
                sub = "文件";
            } else {
                sub = Http.human(e.size);
                if (e.mtime > 0) {
                    java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA);
                    sub += " · " + f.format(new java.util.Date(e.mtime * 1000L));
                }
            }
            TextView meta = Ui.text(BrowseActivity.this, sub, big ? 12.5f : 11.5f, Ui.DIM, false);
            meta.setPadding(0, Ui.dp(BrowseActivity.this, 3), 0, 0);
            col.addView(meta);

            if (selecting && !e.site) {
                TextView mark = Ui.text(BrowseActivity.this, e.selected ? "✓" : "", 13, 0xFFFFFFFF, true);
                mark.setGravity(Gravity.CENTER);
                mark.setBackground(e.selected
                        ? Ui.round(BrowseActivity.this, Ui.ACCENT, 11)
                        : Ui.roundStroke(BrowseActivity.this, 0x00000000, 11, Ui.DIM, 1.2f));
                LinearLayout.LayoutParams mp = Ui.lp(Ui.dp(BrowseActivity.this, 23), Ui.dp(BrowseActivity.this, 23));
                mp.leftMargin = Ui.dp(BrowseActivity.this, 8);
                row.addView(mark, mp);
            } else if (e.dir) {
                TextView chev = Ui.text(BrowseActivity.this, "›", 18, Ui.DIM, false);
                chev.setPadding(Ui.dp(BrowseActivity.this, 6), 0, 0, 0);
                row.addView(chev);
            }
            return wrap;
        }
    }
}
