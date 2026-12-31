package cn.lanweb.mobile;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 传输任务：顶栏切换「下载 / 上传」，每种再分「进行中 / 已完成」 */
public class DownloadsActivity extends BaseActivity {
    private Downloads dm;
    private Uploads up;
    private final Handler ticker = new Handler(Looper.getMainLooper());

    private LinearLayout listBox;
    private LinearLayout emptyView;
    private TextView emptyGlyph;
    private TextView emptyTitle;
    private TextView emptySub;
    private TextView metricLabel;
    private TextView metricView;
    private TextView countView;
    private TextView summaryView;
    private Bar totalBar;
    private TextView actionBtn;
    private TextView tabDownload;
    private TextView tabUpload;
    private TextView tabRun;
    private TextView tabDone;
    private LinearLayout notifyTip;

    private final Map<Integer, DownloadHolder> downloadHolders = new HashMap<>();
    private final Map<Integer, UploadHolder> uploadHolders = new HashMap<>();
    private String builtIds = "";
    private int kind = 0; // 0 下载，1 上传
    private int tab = 0;  // 0 进行中，1 已完成
    private int lastDownloadActive = -1;
    private int lastUploadActive = -1;

    private final Runnable refreshUi = new Runnable() {
        @Override
        public void run() {
            render();
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            render();
            ticker.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dm = Downloads.get(this);
        up = Uploads.get(this);
        if (b != null) {
            kind = b.getInt("dl_kind", 0);
            tab = b.getInt("dl_tab", 0);
        } else {
            kind = "upload".equals(getIntent().getStringExtra("mode")) ? 1 : 0;
        }
        buildUi();
        dm.addListener(refreshUi);
        up.addListener(refreshUi);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("dl_kind", kind);
        out.putInt("dl_tab", tab);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null) {
            String mode = intent.getStringExtra("mode");
            if ("upload".equals(mode)) {
                showMode(1);
            } else if ("download".equals(mode)) {
                showMode(0);
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateNotifyTip();
        ticker.post(tick);
    }

    @Override
    protected void onPause() {
        ticker.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        dm.removeListener(refreshUi);
        up.removeListener(refreshUi);
        ticker.removeCallbacks(tick);
        super.onDestroy();
    }

    private void buildUi() {
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.bg(this));

        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 6));
        root.addView(top, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 左上角大图标：点击弹出服务端 / 客户端选项菜单
        ImageView modeIcon = ModeSwitch.appIcon(this, false);
        LinearLayout.LayoutParams mlp = Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36));
        mlp.rightMargin = Ui.dp(this, 2);
        top.addView(modeIcon, mlp);

        TextView back = Ui.text(this, "‹", 26, Ui.TEXT, false);
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> finish());
        top.addView(back, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));

        TextView title = Ui.text(this, "传输任务", 17, Ui.TEXT, true);
        title.setPadding(Ui.dp(this, 6), 0, 0, 0);
        top.addView(title, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        actionBtn = Ui.pill(this, "全部取消", Ui.withAlpha(Ui.ERROR, 0.16f), Ui.ERROR_TEXT, 13);
        actionBtn.setOnClickListener(v -> onAction());
        top.addView(actionBtn);

        // Android 13+ 通知权限被拒时常驻提示，直到用户在系统设置中开启
        notifyTip = Ui.row(this);
        notifyTip.setGravity(Gravity.CENTER_VERTICAL);
        notifyTip.setBackground(Ui.round(this, Ui.withAlpha(Ui.ORANGE, 0.14f), 14));
        notifyTip.setPadding(Ui.dp(this, 14), Ui.dp(this, 9), Ui.dp(this, 10), Ui.dp(this, 9));
        LinearLayout.LayoutParams nlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.setMargins(Ui.dp(this, 14), Ui.dp(this, 2), Ui.dp(this, 14), Ui.dp(this, 6));
        TextView ntxt = Ui.text(this, "通知权限未开启：后台传输时通知栏不会显示进度。", 12, Ui.ORANGE, false);
        ntxt.setLineSpacing(Ui.dp(this, 2), 1f);
        notifyTip.addView(ntxt, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView openNotify = Ui.text(this, "去开启", 12.5f, Ui.ACCENT, true);
        openNotify.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        openNotify.setBackground(Ui.rippleOnly());
        openNotify.setOnClickListener(v -> openNotificationSettings());
        notifyTip.addView(openNotify);
        notifyTip.setVisibility(View.GONE);
        root.addView(notifyTip, nlp);

        // 类型：下载 / 上传
        LinearLayout typeBox = tabBox();
        LinearLayout.LayoutParams tlp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMargins(Ui.dp(this, 14), Ui.dp(this, 2), Ui.dp(this, 14), Ui.dp(this, 4));

        tabDownload = tabButton("下载");
        typeBox.addView(tabDownload, Ui.lpm(0, Ui.dp(this, 32), 1));
        tabUpload = tabButton("上传");
        typeBox.addView(tabUpload, Ui.lpm(0, Ui.dp(this, 32), 1));

        tabDownload.setOnClickListener(v -> switchKind(0));
        tabUpload.setOnClickListener(v -> switchKind(1));
        styleTab(tabDownload, kind == 0);
        styleTab(tabUpload, kind == 1);

        // 状态：进行中 / 已完成
        LinearLayout statusBox = tabBox();
        LinearLayout.LayoutParams slp0 = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp0.setMargins(Ui.dp(this, 14), 0, Ui.dp(this, 14), Ui.dp(this, 8));

        tabRun = tabButton("进行中");
        statusBox.addView(tabRun, Ui.lpm(0, Ui.dp(this, 32), 1));
        tabDone = tabButton("已完成");
        statusBox.addView(tabDone, Ui.lpm(0, Ui.dp(this, 32), 1));

        tabRun.setOnClickListener(v -> switchTab(0));
        tabDone.setOnClickListener(v -> switchTab(1));
        styleTab(tabRun, tab == 0);
        styleTab(tabDone, tab == 1);

        // 汇总卡片
        LinearLayout sum = Ui.column(this);
        sum.setBackground(Ui.round(this, Ui.CARD, 18));
        sum.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        LinearLayout.LayoutParams slp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(Ui.dp(this, 14), 0, Ui.dp(this, 14), Ui.dp(this, 6));

        LinearLayout head = Ui.row(this);
        sum.addView(head, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout left = Ui.column(this);
        head.addView(left, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        metricLabel = Ui.text(this, "当前速度", 11.5f, Ui.DIM, false);
        left.addView(metricLabel);

        metricView = Ui.text(this, "—", 24, Ui.ACCENT, true);
        metricView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        left.addView(metricView);

        countView = Ui.text(this, "进行中 0", 12, Ui.SUB, false);
        countView.setGravity(Gravity.RIGHT);
        head.addView(countView);

        totalBar = new Bar(this).setColors(Ui.BAR_TRACK, Ui.ACCENT);
        LinearLayout.LayoutParams blp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 6));
        blp.topMargin = Ui.dp(this, 12);
        sum.addView(totalBar, blp);

        summaryView = Ui.text(this, "", 11.5f, Ui.DIM, false);
        summaryView.setPadding(0, Ui.dp(this, 8), 0, 0);
        sum.addView(summaryView);

        // 任务列表
        ScrollView sc = new ScrollView(this);
        sc.setFillViewport(true);

        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        sc.addView(box, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        listBox = Ui.column(this);
        listBox.setPadding(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 24));
        box.addView(listBox, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        emptyView = Ui.column(this);
        emptyView.setGravity(Gravity.CENTER);
        emptyGlyph = Ui.text(this, "⬇", 42, Ui.withAlpha(Ui.ACCENT, 0.55f), false);
        emptyGlyph.setGravity(Gravity.CENTER);
        emptyView.addView(emptyGlyph);
        emptyTitle = Ui.text(this, "", 14, Ui.SUB, true);
        emptyTitle.setGravity(Gravity.CENTER);
        emptyTitle.setPadding(0, Ui.dp(this, 10), 0, 0);
        emptyView.addView(emptyTitle);
        emptySub = Ui.text(this, "", 11.5f, Ui.DIM, false);
        emptySub.setGravity(Gravity.CENTER);
        emptySub.setPadding(0, Ui.dp(this, 6), 0, 0);
        emptyView.addView(emptySub);
        android.widget.FrameLayout.LayoutParams elp = new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.gravity = Gravity.CENTER;
        elp.topMargin = Ui.dp(this, 40);
        box.addView(emptyView, elp);

        if (getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            // 横屏 / 平板：左侧固定筛选与汇总面板，右侧任务列表占满剩余宽度
            LinearLayout body = Ui.row(this);
            body.setGravity(Gravity.TOP);
            LinearLayout.LayoutParams bodyLp = Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
            bodyLp.setMargins(Ui.dp(this, 14), Ui.dp(this, 2), 0, Ui.dp(this, 12));
            root.addView(body, bodyLp);

            int sw = getResources().getConfiguration().screenWidthDp;
            int leftW = Math.max(240, Math.min(300, sw * 34 / 100));
            LinearLayout leftPanel = Ui.column(this);
            LinearLayout.LayoutParams p1 = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            leftPanel.addView(typeBox, p1);
            LinearLayout.LayoutParams p2 = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p2.topMargin = Ui.dp(this, 8);
            leftPanel.addView(statusBox, p2);
            LinearLayout.LayoutParams p3 = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p3.topMargin = Ui.dp(this, 12);
            leftPanel.addView(sum, p3);
            body.addView(leftPanel, new LinearLayout.LayoutParams(Ui.dp(this, leftW), ViewGroup.LayoutParams.MATCH_PARENT));
            body.addView(sc, Ui.lpm(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        } else {
            root.addView(typeBox, tlp);
            root.addView(statusBox, slp0);
            root.addView(sum, slp);
            root.addView(sc, Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        }

        setContentView(root);
        render();
    }

    private void updateNotifyTip() {
        if (notifyTip == null) {
            return;
        }
        boolean denied = Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED;
        notifyTip.setVisibility(denied ? View.VISIBLE : View.GONE);
    }

    private void openNotificationSettings() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try {
                Intent i = new Intent("android.settings.APP_NOTIFICATION_SETTINGS");
                i.putExtra("android.provider.extra.APP_PACKAGE", getPackageName());
                startActivity(i);
                return;
            } catch (Throwable ignored) {
            }
            try {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 92);
                return;
            } catch (Throwable ignored) {
            }
        }
        try {
            startActivity(new Intent("android.settings.APP_NOTIFICATION_SETTINGS")
                    .putExtra("android.provider.extra.APP_PACKAGE", getPackageName()));
        } catch (Throwable t) {
            try {
                startActivity(new Intent("android.settings.APPLICATION_DETAILS_SETTINGS",
                        Uri.parse("package:" + getPackageName())));
            } catch (Throwable t2) {
                Toast.makeText(this, "无法打开通知设置，请到系统设置 → 应用 → 通知中开启", Toast.LENGTH_LONG).show();
            }
        }
    }

    private LinearLayout tabBox() {
        LinearLayout box = Ui.row(this);
        box.setBackground(Ui.round(this, Ui.CARD, 15));
        box.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        return box;
    }

    private TextView tabButton(String text) {
        TextView t = Ui.text(this, text, 13, Ui.SUB, false);
        t.setGravity(Gravity.CENTER);
        styleTab(t, false);
        return t;
    }

    private void styleTab(TextView t, boolean selected) {
        if (t == null) {
            return;
        }
        if (selected) {
            t.setBackground(Ui.round(this, Ui.withAlpha(Ui.ACCENT, 0.20f), 12));
            t.setTextColor(Ui.TAB_SELECTED);
            t.setTypeface(Typeface.DEFAULT_BOLD);
        } else {
            t.setBackground(null);
            t.setTextColor(Ui.SUB);
            t.setTypeface(Typeface.DEFAULT);
        }
    }

    private void switchKind(int which) {
        if (kind == which) {
            return;
        }
        kind = which;
        tab = 0;
        builtIds = "";
        styleTab(tabDownload, kind == 0);
        styleTab(tabUpload, kind == 1);
        styleTab(tabRun, tab == 0);
        styleTab(tabDone, tab == 1);
        render();
    }

    /** 从通知进来时同时把类型和「进行中」页签切到位 */
    private void showMode(int which) {
        kind = which;
        tab = 0;
        builtIds = "";
        styleTab(tabDownload, kind == 0);
        styleTab(tabUpload, kind == 1);
        styleTab(tabRun, tab == 0);
        styleTab(tabDone, tab == 1);
        render();
    }

    private void switchTab(int which) {
        if (tab == which) {
            return;
        }
        tab = which;
        builtIds = "";
        styleTab(tabRun, tab == 0);
        styleTab(tabDone, tab == 1);
        render();
    }

    private void onAction() {
        if (kind == 0) {
            if (tab == 0) {
                dm.cancelAll();
                render();
                return;
            }
            final int n = dm.finishedCount();
            if (n == 0) {
                return;
            }
            AppDialog.confirm(this, "删除全部已下载任务？",
                    "共 " + n + " 条记录，手机里对应的文件会一起删掉，且无法恢复。", "删除", () -> {
                        int failed = dm.removeAllFinishedWithFiles();
                        if (failed > 0) {
                            Toast.makeText(this, "已删除，其中 " + failed + " 个文件没删掉，请在文件管理器里处理",
                                    Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show();
                        }
                        render();
                    }).show();
            return;
        }

        if (tab == 0) {
            up.cancelAll();
            render();
            return;
        }
        final int n = up.finishedCount();
        if (n == 0) {
            return;
        }
        AppDialog.confirm(this, "清除全部上传记录？",
                "共 " + n + " 条记录，服务端上已经保存的文件不会删除。", "清除", () -> {
                    up.clearFinished();
                    render();
                }).show();
    }

    private List<Downloads.Job> shownDownloads() {
        List<Downloads.Job> out = new ArrayList<>();
        for (Downloads.Job j : dm.snapshot()) {
            if ((tab == 0) == j.active()) {
                out.add(j);
            }
        }
        return out;
    }

    private List<Uploads.Job> shownUploads() {
        List<Uploads.Job> out = new ArrayList<>();
        for (Uploads.Job j : up.snapshot()) {
            if ((tab == 0) == j.active()) {
                out.add(j);
            }
        }
        return out;
    }

    private void render() {
        if (kind == 0) {
            renderDownloads();
        } else {
            renderUploads();
        }
    }

    private void renderTypeLabels() {
        int d = dm.activeCount();
        int u = up.activeCount();
        tabDownload.setText(d > 0 ? "下载 " + d : "下载");
        tabUpload.setText(u > 0 ? "上传 " + u : "上传");
    }

    private void renderDownloads() {
        renderTypeLabels();
        List<Downloads.Job> all = dm.snapshot();
        int active = 0;
        int done = 0;
        int failed = 0;
        int cancelled = 0;
        int queued = 0;
        long activeBytes = 0;
        long activeTotal = 0;
        long doneBytes = 0;
        double speed = 0;
        for (Downloads.Job j : all) {
            if (j.active()) {
                active++;
            } else {
                if (Downloads.DONE.equals(j.state)) {
                    done++;
                    doneBytes += Math.max(j.bytes, 0);
                }
                if (Downloads.FAILED.equals(j.state)) {
                    failed++;
                }
                if (Downloads.CANCELLED.equals(j.state)) {
                    cancelled++;
                }
            }
            if (Downloads.QUEUED.equals(j.state)) {
                queued++;
            }
            if (j.active() && j.bytes > 0) {
                activeBytes += j.bytes;
            }
            if (j.active() && j.total > 0) {
                activeTotal += j.total;
            }
            if (Downloads.RUNNING.equals(j.state)) {
                speed += j.speed;
            }
        }

        tabRun.setText(active > 0 ? "进行中 " + active : "进行中");
        tabDone.setText(done + failed + cancelled > 0 ? "已完成 " + (done + failed + cancelled) : "已完成");

        List<Downloads.Job> list = shownDownloads();
        StringBuilder ids = new StringBuilder("d:");
        for (Downloads.Job j : list) {
            ids.append(j.id).append(',');
        }
        if (!ids.toString().equals(builtIds)) {
            rebuildDownloads(list);
        }
        for (Downloads.Job j : list) {
            DownloadHolder h = downloadHolders.get(j.id);
            if (h != null) {
                h.bind(j);
            }
        }

        if (tab == 0) {
            metricLabel.setText("当前速度");
            metricView.setText(Downloads.speedText(speed));
            metricView.setTextColor(Ui.ACCENT);
            countView.setText(active > 0 ? "进行中 " + active : "空闲");
            countView.setTextColor(active > 0 ? Ui.ACCENT : Ui.DIM);
            totalBar.setVisibility(View.VISIBLE);
            if (activeTotal > 0) {
                totalBar.setSliding(false);
                totalBar.setProgress((float) activeBytes / activeTotal);
            } else if (active > 0) {
                totalBar.setSliding(true);
            } else {
                totalBar.setSliding(false);
                totalBar.setProgress(0);
            }
            String s = "已完成 " + done + " · 失败 " + failed;
            if (queued > 0) {
                s = "排队 " + queued + " · " + s;
            }
            if (activeTotal > 0 && activeBytes > 0 && activeBytes < activeTotal && speed > 1) {
                s += " · 预计剩余 " + Downloads.formatEta((long) ((activeTotal - activeBytes) / speed));
            }
            summaryView.setText(s);
            emptyGlyph.setText("⬇");
            emptyTitle.setText("没有正在下载的任务");
            emptySub.setText("在文件列表里点文件或长按多选，就会出现在这里");
            actionBtn.setText("全部取消");
            actionBtn.setVisibility(active > 0 ? View.VISIBLE : View.GONE);
        } else {
            metricLabel.setText("已下载合计");
            metricView.setText(Http.human(doneBytes));
            metricView.setTextColor(Ui.GREEN);
            countView.setText("共 " + (done + failed + cancelled) + " 个");
            countView.setTextColor(Ui.SUB);
            totalBar.setVisibility(View.GONE);
            String s = "成功 " + done;
            if (failed > 0) {
                s += " · 失败 " + failed;
            }
            if (cancelled > 0) {
                s += " · 已取消 " + cancelled;
            }
            if (activeTotal > 0 && activeBytes > 0 && activeBytes < activeTotal && speed > 1) {
                s += " · 预计剩余 " + Downloads.formatEta((long) ((activeTotal - activeBytes) / speed));
            }
            summaryView.setText(s);
            emptyGlyph.setText("⬇");
            emptyTitle.setText("还没有下载完成的文件");
            emptySub.setText("下载完成后会列在这里，可以打开或连文件一起删除");
            actionBtn.setText("全部删除");
            actionBtn.setVisibility(done + failed + cancelled > 0 ? View.VISIBLE : View.GONE);
        }

        emptyView.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
        listBox.setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);

        if (lastDownloadActive > 0 && active == 0 && Settings.doneToast(this)) {
            Toast.makeText(this, "下载任务已全部结束", Toast.LENGTH_SHORT).show();
        }
        lastDownloadActive = active;
    }

    private void renderUploads() {
        renderTypeLabels();
        List<Uploads.Job> all = up.snapshot();
        int active = 0;
        int done = 0;
        int failed = 0;
        int cancelled = 0;
        int queued = 0;
        long activeBytes = 0;
        long activeTotal = 0;
        long doneBytes = 0;
        double speed = 0;
        for (Uploads.Job j : all) {
            if (j.active()) {
                active++;
            } else {
                if (Uploads.DONE.equals(j.state)) {
                    done++;
                    doneBytes += Math.max(j.bytes, 0);
                }
                if (Uploads.FAILED.equals(j.state)) {
                    failed++;
                }
                if (Uploads.CANCELLED.equals(j.state)) {
                    cancelled++;
                }
            }
            if (Uploads.QUEUED.equals(j.state)) {
                queued++;
            }
            if (j.active() && j.bytes > 0) {
                activeBytes += j.bytes;
            }
            if (j.active() && j.total > 0) {
                activeTotal += j.total;
            }
            if (Uploads.RUNNING.equals(j.state)) {
                speed += j.speed;
            }
        }

        tabRun.setText(active > 0 ? "进行中 " + active : "进行中");
        tabDone.setText(done + failed + cancelled > 0 ? "已完成 " + (done + failed + cancelled) : "已完成");

        List<Uploads.Job> list = shownUploads();
        StringBuilder ids = new StringBuilder("u:");
        for (Uploads.Job j : list) {
            ids.append(j.id).append(',');
        }
        if (!ids.toString().equals(builtIds)) {
            rebuildUploads(list);
        }
        for (Uploads.Job j : list) {
            UploadHolder h = uploadHolders.get(j.id);
            if (h != null) {
                h.bind(j);
            }
        }

        if (tab == 0) {
            metricLabel.setText("当前速度");
            metricView.setText(Uploads.speedText(speed));
            metricView.setTextColor(Ui.ACCENT);
            countView.setText(active > 0 ? "进行中 " + active : "空闲");
            countView.setTextColor(active > 0 ? Ui.ACCENT : Ui.DIM);
            totalBar.setVisibility(View.VISIBLE);
            if (activeTotal > 0) {
                totalBar.setSliding(false);
                totalBar.setProgress((float) activeBytes / activeTotal);
            } else if (active > 0) {
                totalBar.setSliding(true);
            } else {
                totalBar.setSliding(false);
                totalBar.setProgress(0);
            }
            String s = "已完成 " + done + " · 失败 " + failed;
            if (queued > 0) {
                s = "排队 " + queued + " · " + s;
            }
            if (activeTotal > 0 && activeBytes > 0 && activeBytes < activeTotal && speed > 1) {
                s += " · 预计剩余 " + Downloads.formatEta((long) ((activeTotal - activeBytes) / speed));
            }
            summaryView.setText(s);
            emptyGlyph.setText("⬆");
            emptyTitle.setText("没有正在上传的任务");
            emptySub.setText("在文件列表里点上传按钮，选择文件或文件夹后会出现在这里");
            actionBtn.setText("全部取消");
            actionBtn.setVisibility(active > 0 ? View.VISIBLE : View.GONE);
        } else {
            metricLabel.setText("已上传合计");
            metricView.setText(Http.human(doneBytes));
            metricView.setTextColor(Ui.GREEN);
            countView.setText("共 " + (done + failed + cancelled) + " 个");
            countView.setTextColor(Ui.SUB);
            totalBar.setVisibility(View.GONE);
            String s = "成功 " + done;
            if (failed > 0) {
                s += " · 失败 " + failed;
            }
            if (cancelled > 0) {
                s += " · 已取消 " + cancelled;
            }
            if (activeTotal > 0 && activeBytes > 0 && activeBytes < activeTotal && speed > 1) {
                s += " · 预计剩余 " + Downloads.formatEta((long) ((activeTotal - activeBytes) / speed));
            }
            summaryView.setText(s);
            emptyGlyph.setText("⬆");
            emptyTitle.setText("还没有上传完成的文件");
            emptySub.setText("上传完成后会列在这里，可以复制服务端保存路径");
            actionBtn.setText("清空记录");
            actionBtn.setVisibility(done + failed + cancelled > 0 ? View.VISIBLE : View.GONE);
        }

        emptyView.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
        listBox.setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);

        if (lastUploadActive > 0 && active == 0 && Settings.doneToast(this)) {
            Toast.makeText(this, "上传任务已全部结束", Toast.LENGTH_SHORT).show();
        }
        lastUploadActive = active;
    }

    private void rebuildDownloads(List<Downloads.Job> list) {
        StringBuilder ids = new StringBuilder("d:");
        for (Downloads.Job j : list) {
            ids.append(j.id).append(',');
        }
        builtIds = ids.toString();
        downloadHolders.clear();
        uploadHolders.clear();
        listBox.removeAllViews();
        for (Downloads.Job j : list) {
            DownloadHolder h = new DownloadHolder(j);
            downloadHolders.put(j.id, h);
            listBox.addView(h.card);
        }
    }

    private void rebuildUploads(List<Uploads.Job> list) {
        StringBuilder ids = new StringBuilder("u:");
        for (Uploads.Job j : list) {
            ids.append(j.id).append(',');
        }
        builtIds = ids.toString();
        uploadHolders.clear();
        downloadHolders.clear();
        listBox.removeAllViews();
        for (Uploads.Job j : list) {
            UploadHolder h = new UploadHolder(j);
            uploadHolders.put(j.id, h);
            listBox.addView(h.card);
        }
    }

    private void openDownloadJob(Downloads.Job j) {
        if (j.active()) {
            AppDialog.confirm(this, j.name,
                    Downloads.RUNNING.equals(j.state)
                            ? "这个任务还在下载，要取消吗？" : "这个任务还在排队，要取消吗？",
                    "继续下载", "取消任务", () -> {
                        dm.cancel(j);
                        render();
                    }).show();
            return;
        }
        String[] ops = new String[]{"打开文件", "复制保存路径", "删除任务和文件"};
        AppDialog.choice(this, j.name, ops, -1, which -> {
            if (which == 0) {
                openSaved(j);
            } else if (which == 1) {
                copyPath(j.savedPath);
            } else {
                confirmDelete(j);
            }
        }).show();
    }

    private void confirmDelete(final Downloads.Job j) {
        String file = Downloads.DONE.equals(j.state) ? "\n\n手机里的文件也会一起删掉，无法恢复。" : "";
        AppDialog.confirm(this, "删除「" + j.name + "」？",
                "这条任务记录会被移除。" + file, "删除", () -> {
                    boolean ok = dm.removeWithFile(j);
                    if (Downloads.DONE.equals(j.state) && !ok) {
                        Toast.makeText(this, "记录已删除，但文件没删掉，请在文件管理器里处理",
                                Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show();
                    }
                    render();
                }).show();
    }

    private void openSaved(Downloads.Job j) {
        if (!Downloads.DONE.equals(j.state)) {
            Toast.makeText(this, "这个任务没有可打开的文件", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.parse(j.savedUri), Http.mimeOf(j.name));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "打不开，文件在：" + j.savedPath, Toast.LENGTH_LONG).show();
        }
    }

    private void openUploadJob(Uploads.Job j) {
        if (j.active()) {
            AppDialog.confirm(this, j.name,
                    Uploads.RUNNING.equals(j.state)
                            ? "这个任务还在上传，要取消吗？" : "这个任务还在排队，要取消吗？",
                    "继续上传", "取消任务", () -> {
                        up.cancel(j);
                        render();
                    }).show();
            return;
        }
        String[] ops = new String[]{"复制服务端保存路径", "删除记录"};
        AppDialog.choice(this, j.name, ops, -1, which -> {
            if (which == 0) {
                if (j.savedPath == null || j.savedPath.isEmpty()) {
                    Toast.makeText(this, "这条记录没有保存路径", Toast.LENGTH_SHORT).show();
                } else {
                    copyPath(j.savedPath);
                }
            } else {
                up.remove(j);
                render();
            }
        }).show();
    }

    private void copyPath(String path) {
        android.content.ClipboardManager cm =
                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(android.content.ClipData.newPlainText("path", path == null ? "" : path));
        Toast.makeText(this, "路径已复制", Toast.LENGTH_SHORT).show();
    }

    private class DownloadHolder {
        final LinearLayout card;
        final TextView glyph;
        final TextView name;
        final TextView where;
        final TextView state;
        final TextView meta;
        final TextView speed;
        final Bar bar;

        DownloadHolder(final Downloads.Job job) {
            card = Ui.column(DownloadsActivity.this);
            card.setBackground(Ui.ripple(DownloadsActivity.this, Ui.round(DownloadsActivity.this, Ui.CARD, 16)));
            card.setPadding(Ui.dp(DownloadsActivity.this, 13), Ui.dp(DownloadsActivity.this, 12),
                    Ui.dp(DownloadsActivity.this, 13), Ui.dp(DownloadsActivity.this, 12));
            LinearLayout.LayoutParams clp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = Ui.dp(DownloadsActivity.this, 8);
            card.setLayoutParams(clp);
            card.setOnClickListener(v -> openDownloadJob(job));

            LinearLayout head = Ui.row(DownloadsActivity.this);
            card.addView(head);

            glyph = Ui.text(DownloadsActivity.this, "⬇", 15, Ui.ACCENT, false);
            glyph.setGravity(Gravity.CENTER);
            glyph.setBackground(Ui.round(DownloadsActivity.this, Ui.withAlpha(Ui.ACCENT, 0.15f), 11));
            head.addView(glyph, Ui.lp(Ui.dp(DownloadsActivity.this, 32), Ui.dp(DownloadsActivity.this, 32)));

            LinearLayout col = Ui.column(DownloadsActivity.this);
            LinearLayout.LayoutParams cp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            cp.leftMargin = Ui.dp(DownloadsActivity.this, 10);
            head.addView(col, cp);

            name = Ui.text(DownloadsActivity.this, job.name, 13.5f, Ui.TEXT, false);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            col.addView(name);

            where = Ui.text(DownloadsActivity.this, job.where(), 10.5f, Ui.DIM, false);
            where.setSingleLine(true);
            where.setEllipsize(android.text.TextUtils.TruncateAt.START);
            where.setPadding(0, Ui.dp(DownloadsActivity.this, 2), 0, 0);
            col.addView(where);

            state = Ui.text(DownloadsActivity.this, Downloads.QUEUED, 11, Ui.DIM, false);
            state.setGravity(Gravity.RIGHT);
            LinearLayout.LayoutParams stp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stp.leftMargin = Ui.dp(DownloadsActivity.this, 8);
            head.addView(state, stp);

            bar = new Bar(DownloadsActivity.this).setColors(Ui.BAR_TRACK, Ui.ACCENT);
            LinearLayout.LayoutParams blp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(DownloadsActivity.this, 4));
            blp.topMargin = Ui.dp(DownloadsActivity.this, 10);
            card.addView(bar, blp);

            LinearLayout foot = Ui.row(DownloadsActivity.this);
            LinearLayout.LayoutParams flp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            flp.topMargin = Ui.dp(DownloadsActivity.this, 6);
            card.addView(foot, flp);

            meta = Ui.text(DownloadsActivity.this, "", 10.5f, Ui.DIM, false);
            foot.addView(meta, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            speed = Ui.text(DownloadsActivity.this, "", 10.5f, Ui.ACCENT, true);
            speed.setGravity(Gravity.RIGHT);
            foot.addView(speed);
        }

        void bind(Downloads.Job j) {
            name.setText(j.name);
            where.setText(j.where());
            state.setText(j.state);
            boolean running = Downloads.RUNNING.equals(j.state);
            boolean done = Downloads.DONE.equals(j.state);
            boolean failed = Downloads.FAILED.equals(j.state);
            boolean cancelled = Downloads.CANCELLED.equals(j.state);

            int color = running ? Ui.ACCENT : done ? Ui.GREEN : failed ? Ui.ERROR : Ui.DIM;
            state.setTextColor(color);
            glyph.setTextColor(color);
            glyph.setBackground(Ui.round(DownloadsActivity.this, Ui.withAlpha(color, 0.15f), 11));
            glyph.setText(done ? "✓" : failed ? "!" : cancelled ? "×" : running ? "⬇" : "…");
            bar.setColors(Ui.BAR_TRACK, color);

            if (j.total > 0) {
                bar.setSliding(false);
                bar.setProgress((float) j.bytes / j.total);
                meta.setText(Http.human(j.bytes) + " / " + Http.human(j.total));
            } else if (running) {
                bar.setSliding(true);
                meta.setText("已下载 " + Http.human(j.bytes));
            } else {
                bar.setSliding(false);
                bar.setProgress(done ? 1f : 0f);
                meta.setText(done ? Http.human(j.bytes)
                        : Downloads.QUEUED.equals(j.state) ? "等待开始" : "已取消");
            }

            if (running) {
                String eta = j.etaText();
                speed.setText(Downloads.speedText(j.speed) + (eta.isEmpty() ? "" : " · " + eta));
                speed.setTextColor(Ui.ACCENT);
                speed.setVisibility(View.VISIBLE);
            } else if (failed) {
                speed.setText(j.error == null || j.error.isEmpty() ? "下载失败" : j.error);
                speed.setTextColor(Ui.ERROR_TEXT);
                speed.setVisibility(View.VISIBLE);
            } else if (done) {
                speed.setText("已保存");
                speed.setTextColor(Ui.GREEN);
                speed.setVisibility(View.VISIBLE);
            } else {
                speed.setVisibility(View.GONE);
            }
        }
    }

    private class UploadHolder {
        final LinearLayout card;
        final TextView glyph;
        final TextView name;
        final TextView where;
        final TextView state;
        final TextView meta;
        final TextView speed;
        final Bar bar;

        UploadHolder(final Uploads.Job job) {
            card = Ui.column(DownloadsActivity.this);
            card.setBackground(Ui.ripple(DownloadsActivity.this, Ui.round(DownloadsActivity.this, Ui.CARD, 16)));
            card.setPadding(Ui.dp(DownloadsActivity.this, 13), Ui.dp(DownloadsActivity.this, 12),
                    Ui.dp(DownloadsActivity.this, 13), Ui.dp(DownloadsActivity.this, 12));
            LinearLayout.LayoutParams clp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = Ui.dp(DownloadsActivity.this, 8);
            card.setLayoutParams(clp);
            card.setOnClickListener(v -> openUploadJob(job));

            LinearLayout head = Ui.row(DownloadsActivity.this);
            card.addView(head);

            glyph = Ui.text(DownloadsActivity.this, "⬆", 15, Ui.ACCENT, false);
            glyph.setGravity(Gravity.CENTER);
            glyph.setBackground(Ui.round(DownloadsActivity.this, Ui.withAlpha(Ui.ACCENT, 0.15f), 11));
            head.addView(glyph, Ui.lp(Ui.dp(DownloadsActivity.this, 32), Ui.dp(DownloadsActivity.this, 32)));

            LinearLayout col = Ui.column(DownloadsActivity.this);
            LinearLayout.LayoutParams cp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            cp.leftMargin = Ui.dp(DownloadsActivity.this, 10);
            head.addView(col, cp);

            name = Ui.text(DownloadsActivity.this, job.name, 13.5f, Ui.TEXT, false);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            col.addView(name);

            where = Ui.text(DownloadsActivity.this, job.where(), 10.5f, Ui.DIM, false);
            where.setSingleLine(true);
            where.setEllipsize(android.text.TextUtils.TruncateAt.START);
            where.setPadding(0, Ui.dp(DownloadsActivity.this, 2), 0, 0);
            col.addView(where);

            state = Ui.text(DownloadsActivity.this, Uploads.QUEUED, 11, Ui.DIM, false);
            state.setGravity(Gravity.RIGHT);
            LinearLayout.LayoutParams stp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stp.leftMargin = Ui.dp(DownloadsActivity.this, 8);
            head.addView(state, stp);

            bar = new Bar(DownloadsActivity.this).setColors(Ui.BAR_TRACK, Ui.ACCENT);
            LinearLayout.LayoutParams blp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(DownloadsActivity.this, 4));
            blp.topMargin = Ui.dp(DownloadsActivity.this, 10);
            card.addView(bar, blp);

            LinearLayout foot = Ui.row(DownloadsActivity.this);
            LinearLayout.LayoutParams flp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            flp.topMargin = Ui.dp(DownloadsActivity.this, 6);
            card.addView(foot, flp);

            meta = Ui.text(DownloadsActivity.this, "", 10.5f, Ui.DIM, false);
            foot.addView(meta, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            speed = Ui.text(DownloadsActivity.this, "", 10.5f, Ui.ACCENT, true);
            speed.setGravity(Gravity.RIGHT);
            foot.addView(speed);
        }

        void bind(Uploads.Job j) {
            name.setText(j.name);
            where.setText(j.where());
            state.setText(j.state);
            boolean running = Uploads.RUNNING.equals(j.state);
            boolean done = Uploads.DONE.equals(j.state);
            boolean failed = Uploads.FAILED.equals(j.state);
            boolean cancelled = Uploads.CANCELLED.equals(j.state);

            int color = running ? Ui.ACCENT : done ? Ui.GREEN : failed ? Ui.ERROR : Ui.DIM;
            state.setTextColor(color);
            glyph.setTextColor(color);
            glyph.setBackground(Ui.round(DownloadsActivity.this, Ui.withAlpha(color, 0.15f), 11));
            glyph.setText(done ? "✓" : failed ? "!" : cancelled ? "×" : running ? "⬆" : "…");
            bar.setColors(Ui.BAR_TRACK, color);

            if (j.total > 0) {
                bar.setSliding(false);
                bar.setProgress((float) j.bytes / j.total);
                meta.setText(Http.human(j.bytes) + " / " + Http.human(j.total));
            } else if (running) {
                bar.setSliding(true);
                meta.setText("已上传 " + Http.human(j.bytes));
            } else {
                bar.setSliding(false);
                bar.setProgress(done ? 1f : 0f);
                meta.setText(done ? Http.human(j.bytes)
                        : Uploads.QUEUED.equals(j.state) ? "等待开始" : "已取消");
            }

            if (running) {
                String eta = j.etaText();
                speed.setText(Uploads.speedText(j.speed) + (eta.isEmpty() ? "" : " · " + eta));
                speed.setTextColor(Ui.ACCENT);
                speed.setVisibility(View.VISIBLE);
            } else if (failed) {
                speed.setText(j.error == null || j.error.isEmpty() ? "上传失败" : j.error);
                speed.setTextColor(Ui.ERROR_TEXT);
                speed.setVisibility(View.VISIBLE);
            } else if (done) {
                speed.setText("服务端已保存");
                speed.setTextColor(Ui.GREEN);
                speed.setVisibility(View.VISIBLE);
            } else {
                speed.setVisibility(View.GONE);
            }
        }
    }
}
