package cn.lanweb.server;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** 自绘文件选择页：站点模式选择 HTML 文件或文件夹，接收目录模式选择文件夹。 */
public class FilePickerActivity extends BaseActivity {
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_PATH = "path";
    public static final String MODE_SITE = "site";
    public static final String MODE_INBOX = "inbox";
    private static final int REQ_PERM = 81;

    private String mode;
    private boolean siteMode;
    private boolean browserBuilt;
    private File current;
    private File storageRoot;

    private LinearLayout listBox;
    private ScrollView scroll;
    private TextView pathView;
    private TextView countView;
    private TextView upBtn;
    private TextView primaryBtn;
    private TextView subTitleView;
    private LinearLayout quickRow;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        mode = getIntent() == null ? MODE_SITE : getIntent().getStringExtra(EXTRA_MODE);
        if (mode == null) {
            mode = MODE_SITE;
        }
        siteMode = !MODE_INBOX.equals(mode);
        storageRoot = Environment.getExternalStorageDirectory();
        if (Storage.canBrowse(this)) {
            initBrowser();
        } else {
            showPermission(null);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Storage.canBrowse(this) && !browserBuilt) {
            initBrowser();
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req != REQ_PERM) {
            return;
        }
        if (Storage.canBrowse(this)) {
            initBrowser();
        } else {
            showPermission("没有获得存储读取权限，暂时无法浏览文件。");
        }
    }

    // ===================== 公共外壳 =====================

    private LinearLayout baseRoot() {
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.bg(this));
        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 4));
        root.addView(top, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView back = Ui.text(this, "‹", 26, Ui.TEXT, false);
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> finish());
        top.addView(back, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));

        LinearLayout col = Ui.column(this);
        col.setPadding(Ui.dp(this, 6), 0, 0, 0);
        col.addView(Ui.text(this, siteMode ? "添加站点" : "选择接收目录", 17, Ui.TEXT, true));
        subTitleView = Ui.text(this, siteMode
                        ? "点 HTML 文件直接添加；或进入文件夹后点底部按钮添加整个文件夹"
                        : "进入要接收上传文件的文件夹，点底部按钮设为接收目录",
                11.5f, Ui.DIM, false);
        subTitleView.setPadding(0, Ui.dp(this, 2), 0, 0);
        col.addView(subTitleView);
        top.addView(col, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        LinearLayout body = Ui.column(this);
        body.setTag("body");
        root.addView(body, Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        return body;
    }

    // ===================== 权限引导 =====================

    private void showPermission(String note) {
        browserBuilt = false;
        LinearLayout body = baseRoot();
        body.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 16));
        ScrollView pv = new ScrollView(this);
        body.addView(pv, Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        LinearLayout holder = Ui.column(this);
        pv.addView(holder, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.round(this, Ui.CARD, 20));
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        int p = Ui.dp(this, 22);
        card.setPadding(p, Ui.dp(this, 26), p, Ui.dp(this, 22));
        card.addView(Ui.iconChip(this, "▤", Ui.ACCENT, 58, 18, 26));
        TextView title = Ui.text(this, "需要访问手机存储", 17, Ui.TEXT, true);
        title.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
        card.addView(title);

        TextView desc = Ui.text(this, siteMode
                ? "添加站点需要浏览内部存储里的 HTML 文件和文件夹。授权「所有文件访问权限」后即可在自绘文件页里选择站点；该权限只用于读取你选择的站点文件，不会上传或修改其他内容。"
                : "设置接收目录需要浏览内部存储并让上传的文件保存到系统「文件管理」可见的位置。授权「所有文件访问权限」后即可在自绘文件页里选择文件夹。",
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

        TextView allow = Ui.pill(this, "授权访问文件", Ui.ACCENT, 0xFFFFFFFF, 14);
        allow.setTextSize(14);
        allow.setPadding(Ui.dp(this, 22), Ui.dp(this, 12), Ui.dp(this, 22), Ui.dp(this, 12));
        LinearLayout.LayoutParams alp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 46));
        alp.topMargin = Ui.dp(this, 18);
        allow.setOnClickListener(v -> requestAccess());
        card.addView(allow, alp);

        TextView useDefault = Ui.text(this, siteMode
                ? "使用默认站点文件夹（应用专属，无需授权）"
                : "使用默认接收目录（应用专属，无需授权）", 13, Ui.ACCENT, true);
        useDefault.setGravity(Gravity.CENTER);
        useDefault.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 8));
        useDefault.setBackground(Ui.rippleOnly());
        useDefault.setOnClickListener(v -> useDefaultDir());
        card.addView(useDefault, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView hint = Ui.text(this, "提示：不授权也可以完整使用服务；授权后默认工作目录会自动迁移到「内部存储/局域网文件服务」，方便在文件管理器中直接放文件。",
                11, Ui.DIM, false);
        hint.setGravity(Gravity.CENTER);
        hint.setLineSpacing(Ui.dp(this, 2), 1f);
        hint.setPadding(Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6), 0);
        card.addView(hint);

        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.topMargin = Ui.dp(this, 6);
        holder.addView(card, cp);
    }

    private void requestAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Exception e2) {
                    Toast.makeText(this, "无法打开所有文件访问权限设置", Toast.LENGTH_SHORT).show();
                }
            }
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, REQ_PERM);
        }
    }

    private void useDefaultDir() {
        File root = Storage.fallbackRoot(this);
        Storage.prepareWorkspace(root);
        File target = siteMode ? Storage.sampleDir(root) : Storage.inboxDir(root);
        if (!target.exists()) {
            target.mkdirs();
        }
        if (target.exists()) {
            returnPath(target);
        } else {
            Toast.makeText(this, "默认目录创建失败", Toast.LENGTH_SHORT).show();
        }
    }

    // ===================== 文件浏览 =====================

    private void initBrowser() {
        browserBuilt = true;
        File ws = Storage.workspace(this);
        if (ws == null || !ws.isDirectory() || !ws.canRead()) {
            ws = Storage.fallbackRoot(this);
            Storage.prepareWorkspace(ws);
        }
        if (ws != null && ws.isDirectory() && ws.canRead()) {
            current = ws;
        } else if (storageRoot != null && storageRoot.isDirectory()) {
            current = storageRoot;
        } else {
            current = null;
        }
        buildBrowserUi();
        loadDir(current);
    }

    private void buildBrowserUi() {
        LinearLayout body = baseRoot();

        // 路径卡片 + 快捷入口
        LinearLayout pathCard = Ui.column(this);
        pathCard.setBackground(Ui.round(this, Ui.CARD, 16));
        int p = Ui.dp(this, 12);
        pathCard.setPadding(p, Ui.dp(this, 10), p, Ui.dp(this, 10));
        TextView pathLabel = Ui.text(this, "当前文件夹", 10.5f, Ui.DIM, false);
        pathCard.addView(pathLabel);
        pathView = Ui.text(this, "", 12.5f, Ui.TEXT, true);
        pathView.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 8));
        pathView.setLineSpacing(Ui.dp(this, 2), 1f);
        pathCard.addView(pathView);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        quickRow = Ui.row(this);
        hs.addView(quickRow, new HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        pathCard.addView(hs, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams pcp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pcp.setMargins(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 8));
        body.addView(pathCard, pcp);

        // 计数 + 上一级
        LinearLayout meta = Ui.row(this);
        meta.setPadding(Ui.dp(this, 20), Ui.dp(this, 2), Ui.dp(this, 20), Ui.dp(this, 6));
        countView = Ui.text(this, "", 11.5f, Ui.DIM, false);
        meta.addView(countView, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        upBtn = Ui.text(this, "↑ 上一级", 12, Ui.ACCENT, true);
        upBtn.setPadding(Ui.dp(this, 10), Ui.dp(this, 5), Ui.dp(this, 8), Ui.dp(this, 5));
        upBtn.setBackground(Ui.rippleOnly());
        upBtn.setOnClickListener(v -> {
            File parent = parentOf(current);
            if (parent != null) {
                enter(parent);
            }
        });
        meta.addView(upBtn);
        body.addView(meta);

        // 列表
        scroll = new ScrollView(this);
        body.addView(scroll, Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        listBox = Ui.column(this);
        listBox.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), Ui.dp(this, 12));
        scroll.addView(listBox, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 底部主按钮
        LinearLayout bottom = Ui.column(this);
        bottom.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 16));
        primaryBtn = Ui.text(this, siteMode ? "添加当前文件夹" : "设为接收目录", 15, 0xFFFFFFFF, true);
        primaryBtn.setGravity(Gravity.CENTER);
        primaryBtn.setBackground(Ui.ripple(this, Ui.round(this, Ui.ACCENT, 14)));
        primaryBtn.setOnClickListener(v -> {
            if (current != null && current.isDirectory()) {
                returnPath(current);
            } else {
                Toast.makeText(this, "当前没有可用的文件夹", Toast.LENGTH_SHORT).show();
            }
        });
        bottom.addView(primaryBtn, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48)));
        TextView tip = Ui.text(this, siteMode
                        ? "也可以直接点击列表里的 .html / .htm 文件，只添加单个页面"
                        : "上传的文件会直接保存到这个文件夹里，同名文件会自动改名保留",
                11, Ui.DIM, false);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(0, Ui.dp(this, 8), 0, 0);
        bottom.addView(tip);
        body.addView(bottom, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void rebuildQuickRow() {
        if (quickRow == null) {
            return;
        }
        quickRow.removeAllViews();
        File ws = Storage.workspace(this);
        addQuick("工作目录", ws);
        addQuick("站点", ws == null ? null : Storage.sitesDir(ws));
        addQuick("内部存储", storageRoot);
        addQuick("下载", Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS));
        if (ws != null) {
            File inbox = Storage.inboxDir(ws);
            addQuick("接收文件", inbox);
        }
    }

    private void addQuick(String label, final File dir) {
        if (dir == null || current == null) {
            return;
        }
        if (dir.getAbsolutePath().equals(current.getAbsolutePath())) {
            return;
        }
        TextView pill = Ui.pill(this, label, Ui.CARD2, Ui.SUB, 12);
        pill.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Ui.dp(this, 6);
        pill.setLayoutParams(lp);
        pill.setOnClickListener(v -> {
            if (dir.isDirectory() && dir.canRead()) {
                enter(dir);
            } else {
                Toast.makeText(this, "文件夹不存在：" + dir.getAbsolutePath(), Toast.LENGTH_SHORT).show();
            }
        });
        quickRow.addView(pill);
    }

    private File parentOf(File dir) {
        if (dir == null || storageRoot == null) {
            return null;
        }
        String root = storageRoot.getAbsolutePath();
        String p = dir.getAbsolutePath();
        if (p.equals(root) || !p.startsWith(root)) {
            return null;
        }
        File parent = dir.getParentFile();
        if (parent == null) {
            return null;
        }
        String pp = parent.getAbsolutePath();
        if (pp.length() < root.length() || !pp.startsWith(root)) {
            return null;
        }
        return parent;
    }

    private void enter(File dir) {
        if (dir == null || !dir.isDirectory()) {
            Toast.makeText(this, "无法打开这个文件夹", Toast.LENGTH_SHORT).show();
            return;
        }
        File[] test = dir.listFiles();
        if (test == null && !dir.canRead()) {
            Toast.makeText(this, "无法读取这个文件夹，可能没有权限", Toast.LENGTH_SHORT).show();
            return;
        }
        current = dir;
        loadDir(dir);
        if (scroll != null) {
            scroll.post(new Runnable() {
                @Override
                public void run() {
                    scroll.scrollTo(0, 0);
                }
            });
        }
    }

    private static boolean isHtml(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".html") || n.endsWith(".htm");
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024f);
        }
        return String.format(Locale.US, "%.2f MB", bytes / 1024f / 1024f);
    }

    private void loadDir(File dir) {
        if (listBox == null) {
            return;
        }
        listBox.removeAllViews();
        if (pathView != null) {
            pathView.setText(dir == null ? "（无可用目录）" : dir.getAbsolutePath());
        }
        if (primaryBtn != null) {
            primaryBtn.setAlpha(dir != null && dir.isDirectory() ? 1f : 0.4f);
        }
        rebuildQuickRow();
        if (upBtn != null) {
            boolean hasParent = parentOf(dir) != null;
            upBtn.setVisibility(hasParent ? View.VISIBLE : View.GONE);
        }
        if (dir == null || !dir.isDirectory()) {
            if (countView != null) {
                countView.setText("没有可浏览的目录");
            }
            addEmptyCard("无法访问当前目录", "请返回上一级或重新授权存储权限。");
            return;
        }

        File[] files;
        try {
            files = dir.listFiles();
        } catch (Throwable t) {
            files = null;
        }
        if (files == null) {
            if (countView != null) {
                countView.setText("文件夹不可读");
            }
            addEmptyCard("无法读取这个文件夹", "可能没有访问权限，或文件夹已被移动、删除。");
            return;
        }

        List<File> dirs = new ArrayList<File>();
        List<File> htmls = new ArrayList<File>();
        for (File f : files) {
            if (f == null) {
                continue;
            }
            String name = f.getName();
            if (name == null || name.isEmpty() || name.startsWith(".")) {
                continue;
            }
            if (f.isDirectory()) {
                dirs.add(f);
            } else if (siteMode && f.isFile() && isHtml(name)) {
                htmls.add(f);
            }
        }
        Comparator<File> cmp = new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return String.CASE_INSENSITIVE_ORDER.compare(a.getName(), b.getName());
            }
        };
        Collections.sort(dirs, cmp);
        Collections.sort(htmls, cmp);

        if (countView != null) {
            countView.setText(siteMode
                    ? dirs.size() + " 个文件夹 · " + htmls.size() + " 个 HTML 文件"
                    : dirs.size() + " 个文件夹");
        }
        if (dirs.isEmpty() && htmls.isEmpty()) {
            addEmptyCard(siteMode ? "这个文件夹里没有子文件夹或 HTML 文件" : "这个文件夹里没有子文件夹",
                    siteMode ? "可以直接点底部按钮「添加当前文件夹」，如果里面有 index.html 会被直接展示。"
                            : "可以直接点底部按钮「设为接收目录」，上传的文件会保存到当前文件夹。");
            return;
        }

        for (int i = 0; i < dirs.size(); i++) {
            final File d = dirs.get(i);
            listBox.addView(fileRow("▤", Ui.ACCENT, d.getName(), "文件夹 · 点击进入", "›", 20, Ui.DIM,
                    v -> enter(d)));
            addGap();
        }
        for (int i = 0; i < htmls.size(); i++) {
            final File f = htmls.get(i);
            int idx = i;
            listBox.addView(fileRow("◇", Ui.GREEN, f.getName(), "HTML 文件 · " + formatSize(f.length()),
                    "选择", 12.5f, Ui.ACCENT, v -> returnPath(f)));
            if (idx != htmls.size() - 1) {
                addGap();
            }
        }
    }

    private void addGap() {
        View gap = new View(this);
        gap.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 8)));
        listBox.addView(gap);
    }

    private LinearLayout fileRow(String glyph, int glyphColor, String name, String sub,
                                 String rightText, float rightSp, int rightColor,
                                 View.OnClickListener click) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.ripple(this, Ui.round(this, Ui.CARD, 14)));
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        row.addView(Ui.iconChip(this, glyph, glyphColor, 40, 12, 19));
        LinearLayout col = Ui.column(this);
        LinearLayout.LayoutParams clp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        clp.leftMargin = Ui.dp(this, 12);
        TextView nameView = Ui.text(this, name, 14.5f, Ui.TEXT, true);
        nameView.setSingleLine(true);
        nameView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        col.addView(nameView);
        TextView subView = Ui.text(this, sub, 11.5f, Ui.DIM, false);
        subView.setPadding(0, Ui.dp(this, 2), 0, 0);
        col.addView(subView);
        row.addView(col, clp);
        TextView right = Ui.text(this, rightText, rightSp, rightColor, true);
        right.setPadding(Ui.dp(this, 8), 0, 0, 0);
        row.addView(right);
        row.setOnClickListener(click);
        return row;
    }

    private void addEmptyCard(String title, String desc) {
        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.round(this, Ui.CARD, 16));
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(Ui.dp(this, 20), Ui.dp(this, 24), Ui.dp(this, 20), Ui.dp(this, 24));
        card.addView(Ui.iconChip(this, "▤", Ui.ACCENT, 48, 14, 22));
        TextView t = Ui.text(this, title, 14, Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4));
        card.addView(t);
        TextView s = Ui.text(this, desc, 12, Ui.DIM, false);
        s.setGravity(Gravity.CENTER);
        s.setLineSpacing(Ui.dp(this, 2), 1f);
        card.addView(s);
        listBox.addView(card);
    }

    private void returnPath(File f) {
        Intent data = new Intent();
        data.putExtra(EXTRA_PATH, f.getAbsolutePath());
        setResult(RESULT_OK, data);
        finish();
    }
}