package cn.lanweb.server;


import cn.lanweb.app.R;
import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.lanweb.server.core.LanServerEngine;
import cn.lanweb.mobile.ModeSwitch;

/** 统一端主界面：服务端（概览 / 站点 / 设置 / 设备 / 日志）与客户端通过左上角大图标切换。 */
public class MainActivity extends BaseActivity {
    private static final int REQ_PICK_SITE = 101;
    private static final int REQ_PICK_INBOX = 102;
    private static final int REQ_STORAGE = 103;
    private static final int REQ_APPEARANCE_BG = 104;
    private static final String[] TAB_NAMES = {"概览", "站点", "设置", "设备", "日志"};
    private static final int[] TAB_ICONS = {
            R.drawable.ic_tab_overview, R.drawable.ic_tab_sites, R.drawable.ic_tab_settings,
            R.drawable.ic_tab_devices, R.drawable.ic_tab_logs
    };
    private static final int SETTINGS_ROOT = 0;
    private static final int SETTINGS_NETWORK = 1;
    private static final int SETTINGS_ACCESS = 2;
    private static final int SETTINGS_AUTH = 3;
    private static final int SETTINGS_ABOUT = 4;
    private static final int SETTINGS_APPEARANCE = 5;

    private ServerController ctl;
    private final Handler ticker = new Handler(Looper.getMainLooper());
    private boolean appliedLight;

    private LinearLayout headerStatus;
    private final TextView[] tabViews = new TextView[TAB_NAMES.length];
    private final FrameLayout[] tabCircles = new FrameLayout[TAB_NAMES.length];
    private final ImageView[] tabIcons = new ImageView[TAB_NAMES.length];
    private ScrollView scroll;
    private LinearLayout content;
    private int tab = 0;
    /** 设置页当前层级：0 为分类菜单，1 网络与地址，2 访问与上传，3 访问口令，4 关于，5 外观与弹窗 */
    private int settingsPage = SETTINGS_ROOT;
    private final ExecutorService appearanceWorker = Executors.newSingleThreadExecutor();
    private final Handler appearanceMain = new Handler(Looper.getMainLooper());
    private AppLoading appearanceBusy;

    // 概览页动态控件
    private TextView ovStatusText;
    private View ovStatusDot;
    private TextView ovStatusSub;
    private TextView ovUrl;
    private TextView ovUrlCaption;
    private TextView ovQrCaption;
    private ImageView ovQr;
    private TextView ovStatHits;
    private TextView ovStatDevices;
    private TextView ovStatUptime;
    private TextView ovPrimary;
    private String lastQrUrl = "";
    private String lastPrimaryState = "";

    private String lastDevicesSig = "";
    private String lastLogsSig = "";

    private final ServerController.Listener ctlListener = new ServerController.Listener() {
        @Override
        public void onServerChanged() {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            renderHeader();
            renderTab();
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            if (tab == 0) {
                updateOverviewLive();
            } else if (tab == 3) {
                maybeUpdateDevices();
            } else if (tab == 4) {
                maybeUpdateLogs();
            }
            ticker.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        appliedLight = Settings.light(this);
        super.onCreate(b);
        ctl = ServerController.get(this);
        buildRoot();
        ctl.addListener(ctlListener);
        renderHeader();
        int startTab = b == null
                ? (getIntent() == null ? 0 : getIntent().getIntExtra("lanweb_start_tab", 0))
                : b.getInt("lanweb_tab", 0);
        settingsPage = b == null ? SETTINGS_ROOT : b.getInt("lanweb_settings_page", SETTINGS_ROOT);
        if (settingsPage < SETTINGS_ROOT || settingsPage > SETTINGS_APPEARANCE) {
            settingsPage = SETTINGS_ROOT;
        }
        tab = startTab;
        selectTab(startTab);
        if (b == null) {
            handleShareIntent(getIntent());
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    /** 接收系统分享：HTML 导入为站点；图片/其它文件转发给客户端上传；多文件分享转发给客户端。 */
    private void handleShareIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list == null || list.isEmpty()) {
                return;
            }
            ModeSwitch.toClientShare(this, intent);
            return;
        }
        Uri uri = null;
        if (Intent.ACTION_SEND.equals(action)) {
            uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        } else if (Intent.ACTION_VIEW.equals(action)) {
            uri = intent.getData();
        } else {
            return;
        }
        if (uri == null) {
            return;
        }
        String mime = intent.getType();
        if (mime == null && Intent.ACTION_SEND.equals(action)) {
            mime = getContentResolver().getType(uri);
        }
        boolean html = false;
        if (mime != null) {
            String m = mime.toLowerCase(Locale.ROOT);
            html = m.startsWith("text/html") || m.contains("xhtml");
            if (!html && (m.equals("*/*") || m.equals("application/octet-stream"))) {
                String s = uri.toString().toLowerCase(Locale.ROOT);
                int q = s.indexOf('?');
                if (q >= 0) {
                    s = s.substring(0, q);
                }
                html = s.endsWith(".html") || s.endsWith(".htm") || s.endsWith(".xhtml");
            }
        }
        if (!html) {
            if (Intent.ACTION_SEND.equals(action)) {
                ModeSwitch.toClientShare(this, intent);
            }
            return;
        }
        intent.removeExtra(Intent.EXTRA_STREAM);
        intent.setAction(Intent.ACTION_MAIN);
        String result = ctl.addSharedHtml(uri, null);
        Toast.makeText(this, "分享导入：" + result, Toast.LENGTH_LONG).show();
        selectTab(1);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("lanweb_tab", tab);
        out.putInt("lanweb_settings_page", settingsPage);
    }

    @Override
    public void onBackPressed() {
        if (tab == 2 && settingsPage != SETTINGS_ROOT) {
            settingsGo(SETTINGS_ROOT, -1);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Settings.light(this) != appliedLight) {
            return;
        }
        ctl.onStoragePermissionChanged();
        ctl.refreshNetwork();
        renderHeader();
        renderTab();
        if (ctl.isDesiredRunning() && !ctl.isRunning()) {
            // 进程被系统回收后重新打开界面：按上次运行状态恢复前台服务
            ServerService.requestStart(this);
        } else if (ctl.isRunning()) {
            // 网络切换后同步刷新通知栏里的访问地址
            ServerService.requestRefresh(this);
        }
        ticker.removeCallbacks(tick);
        ticker.postDelayed(tick, 1000);
    }

    @Override
    protected void onPause() {
        ticker.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ticker.removeCallbacks(tick);
        if (ctl != null) {
            ctl.removeListener(ctlListener);
        }
        appearanceWorker.shutdownNow();
        appearanceMain.removeCallbacksAndMessages(null);
        if (appearanceBusy != null && appearanceBusy.isShowing()) {
            appearanceBusy.dismiss();
        }
        recycleQr();
        super.onDestroy();
    }

    // ===================== 外壳 =====================

    private boolean isLandscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private void buildRoot() {
        boolean land = isLandscape();
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.bg(this));

        LinearLayout header = Ui.row(this);
        header.setPadding(Ui.dp(this, 14), Ui.dp(this, land ? 12 : 16), Ui.dp(this, 18), Ui.dp(this, 8));
        // 左上角大图标：点击弹出服务端 / 客户端选项菜单
        ImageView modeIcon = new ImageView(this);
        modeIcon.setImageResource(R.mipmap.ic_launcher);
        modeIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        modeIcon.setBackground(Ui.rippleOnly());
        modeIcon.setClickable(true);
        modeIcon.setFocusable(true);
        modeIcon.setContentDescription("点击选择服务端或客户端");
        modeIcon.setOnClickListener(v -> ModeSwitch.showModeMenu(this, v, true));
        LinearLayout.LayoutParams iconLp = Ui.lp(Ui.dp(this, 46), Ui.dp(this, 46));
        iconLp.rightMargin = Ui.dp(this, 10);
        header.addView(modeIcon, iconLp);
        LinearLayout hcol = Ui.column(this);
        hcol.addView(Ui.text(this, "局域网文件服务", 21, Ui.TEXT, true));
        TextView sub = Ui.text(this, "服务端 · v" + ServerController.VERSION_NAME, 11.5f, Ui.DIM, false);
        sub.setPadding(0, Ui.dp(this, 2), 0, 0);
        hcol.addView(sub);
        header.addView(hcol, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        headerStatus = Ui.row(this);
        headerStatus.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
        header.addView(headerStatus);
        root.addView(header, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (land) {
            // 横屏（平板横放）：顶部 5 个标签移入左侧圆形图标侧边栏，内容区占满右侧
            LinearLayout body = Ui.row(this);
            body.setGravity(Gravity.TOP);
            LinearLayout.LayoutParams blp = Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
            blp.setMargins(Ui.dp(this, 14), Ui.dp(this, 2), 0, Ui.dp(this, 16));
            root.addView(body, blp);

            LinearLayout sidebar = Ui.column(this);
            buildTabWrap(sidebar, false);
            LinearLayout.LayoutParams sideLp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 72), ViewGroup.LayoutParams.MATCH_PARENT);
            body.addView(sidebar, sideLp);

            scroll = new ScrollView(this);
            body.addView(scroll, Ui.lpm(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            content = Ui.column(this);
            content.setPadding(Ui.dp(this, 14), Ui.dp(this, 6), Ui.dp(this, 20), Ui.dp(this, 28));
            scroll.addView(content, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            LinearLayout tabWrap = Ui.row(this);
            buildTabWrap(tabWrap, true);
            LinearLayout.LayoutParams twp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            twp.setMargins(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 6));
            root.addView(tabWrap, twp);

            scroll = new ScrollView(this);
            root.addView(scroll, Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            content = Ui.column(this);
            content.setPadding(Ui.dp(this, 16), Ui.dp(this, 6), Ui.dp(this, 16), Ui.dp(this, 28));
            scroll.addView(content, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        setContentView(root);
    }

    /** 竖屏为顶部横向文字胶囊条；横屏为左侧竖向圆形图标栏。 */
    private void buildTabWrap(LinearLayout wrap, boolean horizontal) {
        wrap.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (horizontal) {
            wrap.setBackground(Ui.round(this, Ui.CARD, 18));
            int p = Ui.dp(this, 4);
            wrap.setPadding(p, p, p, p);
            for (int i = 0; i < TAB_NAMES.length; i++) {
                final int idx = i;
                TextView t = Ui.text(this, TAB_NAMES[i], 13f, Ui.SUB, true);
                t.setGravity(Gravity.CENTER);
                t.setSingleLine(true);
                t.setPadding(0, Ui.dp(this, 9), 0, Ui.dp(this, 9));
                LinearLayout.LayoutParams lp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                if (i > 0) {
                    lp.leftMargin = Ui.dp(this, 2);
                }
                wrap.addView(t, lp);
                t.setOnClickListener(v -> selectTab(idx));
                tabViews[i] = t;
            }
        } else {
            // 左侧边栏：圆角胶囊轨道，内部 5 个圆形图标按钮垂直居中
            wrap.setBackground(Ui.round(this, Ui.CARD, 36));
            wrap.setGravity(Gravity.CENTER);
            int p = Ui.dp(this, 6);
            wrap.setPadding(p, p, p, p);
            for (int i = 0; i < TAB_NAMES.length; i++) {
                final int idx = i;
                FrameLayout circle = new FrameLayout(this);
                circle.setClickable(true);
                circle.setFocusable(true);
                circle.setContentDescription(TAB_NAMES[i]);
                ImageView icon = new ImageView(this);
                icon.setImageResource(TAB_ICONS[i]);
                FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                        Ui.dp(this, 22), Ui.dp(this, 22), Gravity.CENTER);
                circle.addView(icon, ilp);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        Ui.dp(this, 44), Ui.dp(this, 44));
                if (i > 0) {
                    lp.topMargin = Ui.dp(this, 8);
                }
                wrap.addView(circle, lp);
                circle.setOnClickListener(v -> selectTab(idx));
                tabCircles[i] = circle;
                tabIcons[i] = icon;
            }
        }
    }

    /** 横屏圆形图标按钮背景：选中为强调色渐变圆，未选中为半透明卡片圆 + 细描边 */
    private Drawable circleTabBg(boolean selected) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        if (selected) {
            g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{Ui.ACCENT, Ui.ACCENT_DARK});
            g.setShape(GradientDrawable.OVAL);
        } else {
            g.setColor(Ui.withAlpha(Ui.CARD2, 0.88f));
            g.setStroke(Ui.dp(this, 1), Ui.withAlpha(Ui.LINE, 0.95f));
        }
        return Ui.ripple(this, g);
    }

    private void renderHeader() {
        if (headerStatus == null || ctl == null) {
            return;
        }
        boolean running = ctl.isRunning();
        boolean starting = !running && ctl.isDesiredRunning();
        String text = running ? "运行中" : starting ? "启动中" : "已停止";
        int color = running ? Ui.GREEN : starting ? Ui.ORANGE : Ui.DIM;
        headerStatus.removeAllViews();
        headerStatus.setBackground(Ui.round(this, Ui.withAlpha(color, 0.15f), 99));

        View dot = new View(this);
        GradientDrawable oval = new GradientDrawable();
        oval.setShape(GradientDrawable.OVAL);
        oval.setColor(color);
        dot.setBackground(oval);
        LinearLayout.LayoutParams dlp = Ui.lp(Ui.dp(this, 8), Ui.dp(this, 8));
        dlp.rightMargin = Ui.dp(this, 6);
        headerStatus.addView(dot, dlp);

        TextView t = Ui.text(this, text, 12, color, true);
        headerStatus.addView(t);
    }

    private void selectTab(int index) {
        if (index < 0 || index >= TAB_NAMES.length) {
            index = 0;
        }
        int old = tab;
        boolean changed = old != index;
        if (index == 2) {
            // 从其它标签进入设置时回到分类菜单；标签内切换子页不重置
            if (changed || settingsPage < SETTINGS_ROOT || settingsPage > SETTINGS_APPEARANCE) {
                settingsPage = SETTINGS_ROOT;
            }
        }
        tab = index;
        for (int i = 0; i < TAB_NAMES.length; i++) {
            boolean on = i == tab;
            TextView t = tabViews[i];
            if (t != null) {
                t.setTextColor(on ? 0xFFFFFFFF : Ui.SUB);
                if (on) {
                    t.setBackground(Ui.ripple(this, Ui.round(this, Ui.ACCENT, 14)));
                } else {
                    t.setBackground(Ui.rippleOnly());
                }
            }
            FrameLayout circle = tabCircles[i];
            if (circle != null) {
                ImageView ic = tabIcons[i];
                circle.animate().cancel();
                circle.setBackground(circleTabBg(on));
                circle.setAlpha(on ? 1f : 0.86f);
                if (ic != null) {
                    ic.setColorFilter(on ? 0xFFFFFFFF : Ui.SUB);
                }
                if (on && changed) {
                    circle.setScaleX(0.8f);
                    circle.setScaleY(0.8f);
                    circle.animate().scaleX(1f).scaleY(1f)
                            .setDuration(260)
                            .setInterpolator(new OvershootInterpolator(1.8f))
                            .start();
                } else {
                    circle.setScaleX(on ? 1f : 0.92f);
                    circle.setScaleY(on ? 1f : 0.92f);
                }
            }
        }
        lastDevicesSig = "";
        lastLogsSig = "";
        if (changed) {
            renderTabAnimated(index > old ? 1 : -1);
        } else {
            renderTab();
        }
        if (scroll != null) {
            scroll.post(new Runnable() {
                @Override
                public void run() {
                    scroll.scrollTo(0, 0);
                }
            });
        }
    }

    /** 设置页层级跳转：page 为目标层级，direction 为内容滑入方向（1 向右进、-1 向左退）。 */
    private void settingsGo(int page, int direction) {
        if (page == settingsPage) {
            return;
        }
        settingsPage = page;
        renderTabAnimated(direction);
        if (scroll != null) {
            scroll.post(new Runnable() {
                @Override
                public void run() {
                    scroll.scrollTo(0, 0);
                }
            });
        }
    }

    private void renderTab() {
        renderTabInternal(0);
    }

    private void renderTabAnimated(int direction) {
        renderTabInternal(direction);
    }

    private void renderTabInternal(int direction) {
        if (content == null || ctl == null) {
            return;
        }
        // 数据定时刷新或服务状态变化会重建内容，先复位动画状态，避免残留位移/透明
        content.animate().cancel();
        content.setAlpha(1f);
        content.setTranslationX(0f);
        recycleQr();
        clearOverviewRefs();
        content.removeAllViews();
        switch (tab) {
            case 0:
                buildOverview();
                break;
            case 1:
                buildSites();
                break;
            case 2:
                buildSettings();
                break;
            case 3:
                buildDevices();
                break;
            case 4:
                buildLogs();
                break;
            default:
                buildOverview();
                break;
        }
        if (direction != 0) {
            content.setAlpha(0f);
            content.setTranslationX(direction * Ui.dp(this, 30));
            content.animate().alpha(1f).translationX(0f)
                    .setDuration(250)
                    .setInterpolator(new DecelerateInterpolator(1.6f))
                    .start();
        }
    }

    private void clearOverviewRefs() {
        ovStatusText = null;
        ovStatusDot = null;
        ovStatusSub = null;
        ovUrl = null;
        ovUrlCaption = null;
        ovQrCaption = null;
        ovQr = null;
        ovStatHits = null;
        ovStatDevices = null;
        ovStatUptime = null;
        ovPrimary = null;
        lastQrUrl = "";
        lastPrimaryState = "";
    }

    // ===================== 通用控件 =====================

    private TextView sectionTitle(String s) {
        TextView t = Ui.text(this, s, 12.5f, Ui.SUB, true);
        t.setPadding(Ui.dp(this, 6), Ui.dp(this, 16), Ui.dp(this, 6), Ui.dp(this, 8));
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = Ui.column(this);
        c.setBackground(Ui.round(this, Ui.CARD, 18));
        int p = Ui.dp(this, 14);
        c.setPadding(p, p, p, p);
        return c;
    }

    private TextView softButton(String label, View.OnClickListener click) {
        TextView t = Ui.text(this, label, 13, Ui.ACCENT, true);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10));
        t.setBackground(Ui.ripple(this, Ui.round(this, Ui.withAlpha(Ui.ACCENT, 0.16f), 13)));
        t.setOnClickListener(click);
        return t;
    }

    private TextView primaryButton(String label, View.OnClickListener click) {
        TextView t = Ui.text(this, label, 15, 0xFFFFFFFF, true);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setBackground(Ui.ripple(this, Ui.round(this, Ui.ACCENT, 14)));
        t.setOnClickListener(click);
        return t;
    }

    private LinearLayout.LayoutParams gapLp(int heightDp) {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, heightDp));
    }

    private LinearLayout.LayoutParams margins(LinearLayout.LayoutParams p, int l, int t, int r, int b) {
        p.setMargins(Ui.dp(this, l), Ui.dp(this, t), Ui.dp(this, r), Ui.dp(this, b));
        return p;
    }

    private TextView pillText(String label, int color) {
        TextView t = Ui.text(this, label, 11, color, true);
        t.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        t.setBackground(Ui.round(this, Ui.withAlpha(color, 0.15f), 99));
        return t;
    }

    private LinearLayout toggleRow(String title, String sub, boolean on, String key) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.rippleOnly());
        row.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        LinearLayout col = Ui.column(this);
        col.addView(Ui.text(this, title, 14.5f, Ui.TEXT, true));
        TextView s = Ui.text(this, sub, 11.5f, Ui.DIM, false);
        s.setPadding(0, Ui.dp(this, 3), 0, 0);
        s.setLineSpacing(Ui.dp(this, 2), 1f);
        col.addView(s);
        row.addView(col, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        final CapsuleSwitch sw = new CapsuleSwitch(this);
        sw.setOn(on, false);
        sw.setOnChangeListener(v -> ctl.setToggle(key, v));
        LinearLayout.LayoutParams slp = Ui.lp(Ui.dp(this, 46), Ui.dp(this, 26));
        slp.leftMargin = Ui.dp(this, 12);
        row.addView(sw, slp);
        row.setOnClickListener(v -> sw.toggle());
        return row;
    }

    private LinearLayout settingRow(String title, String sub, String value, View.OnClickListener click) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.rippleOnly());
        row.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        LinearLayout col = Ui.column(this);
        col.addView(Ui.text(this, title, 14.5f, Ui.TEXT, true));
        if (sub != null && !sub.isEmpty()) {
            TextView s = Ui.text(this, sub, 11.5f, Ui.DIM, false);
            s.setPadding(0, Ui.dp(this, 3), 0, 0);
            s.setLineSpacing(Ui.dp(this, 2), 1f);
            col.addView(s);
        }
        row.addView(col, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView v = Ui.text(this, value + "  ›", 13, Ui.ACCENT, true);
        v.setPadding(Ui.dp(this, 10), 0, 0, 0);
        v.setMaxLines(2);
        v.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(v);
        row.setOnClickListener(click);
        return row;
    }

    private LinearLayout emptyState(String glyph, String title, String desc) {
        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.round(this, Ui.CARD, 18));
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(Ui.dp(this, 20), Ui.dp(this, 28), Ui.dp(this, 20), Ui.dp(this, 28));
        card.addView(Ui.iconChip(this, glyph, Ui.ACCENT, 52, 16, 23));
        TextView t = Ui.text(this, title, 15, Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 5));
        card.addView(t);
        TextView s = Ui.text(this, desc, 12, Ui.DIM, false);
        s.setGravity(Gravity.CENTER);
        s.setLineSpacing(Ui.dp(this, 2), 1f);
        card.addView(s);
        return card;
    }

    // ===================== 概览 =====================

    private void buildOverview() {
        final boolean running = ctl.isRunning();
        final boolean starting = !running && ctl.isDesiredRunning();
        ServerConfig cfg = ctl.getConfig();

        LinearLayout hero = card();
        hero.setBackground(Ui.round(this, Ui.CARD, 20));
        int hp = Ui.dp(this, 16);
        hero.setPadding(hp, hp, hp, hp);

        LinearLayout statusRow = Ui.row(this);
        ovStatusDot = new View(this);
        LinearLayout.LayoutParams dlp = Ui.lp(Ui.dp(this, 10), Ui.dp(this, 10));
        dlp.rightMargin = Ui.dp(this, 8);
        statusRow.addView(ovStatusDot, dlp);
        ovStatusText = Ui.text(this, "", 17, Ui.TEXT, true);
        statusRow.addView(ovStatusText);
        TextView portPill = pillText("端口 " + ctl.getPort(), Ui.ACCENT);
        LinearLayout.LayoutParams pplp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pplp.leftMargin = Ui.dp(this, 8);
        statusRow.addView(portPill, pplp);
        View spacer = new View(this);
        statusRow.addView(spacer, Ui.lpm(0, 1, 1));
        hero.addView(statusRow);

        ovStatusSub = Ui.text(this, "", 11.5f, Ui.DIM, false);
        ovStatusSub.setPadding(0, Ui.dp(this, 6), 0, 0);
        ovStatusSub.setLineSpacing(Ui.dp(this, 2), 1f);
        hero.addView(ovStatusSub);

        TextView urlLabel = Ui.text(this, "访问地址 · 同一 Wi-Fi 下的设备用这个地址打开", 11, Ui.DIM, false);
        urlLabel.setPadding(0, Ui.dp(this, 14), 0, 0);
        hero.addView(urlLabel);

        ovUrl = Ui.text(this, "", 15.5f, Ui.ACCENT, true);
        ovUrl.setPadding(0, Ui.dp(this, 4), 0, 0);
        ovUrl.setLineSpacing(Ui.dp(this, 2), 1f);
        hero.addView(ovUrl);

        ovUrlCaption = Ui.text(this, "", 11, Ui.DIM, false);
        ovUrlCaption.setPadding(0, Ui.dp(this, 3), 0, 0);
        ovUrlCaption.setLineSpacing(Ui.dp(this, 2), 1f);
        hero.addView(ovUrlCaption);

        LinearLayout btns = Ui.row(this);
        btns.setPadding(0, Ui.dp(this, 14), 0, 0);
        TextView copy = softButton("复制地址", v -> copyAddress());
        btns.addView(copy, Ui.lpm(0, Ui.dp(this, 42), 1));
        TextView open = softButton("浏览器打开", v -> openInBrowser());
        LinearLayout.LayoutParams olp = Ui.lpm(0, Ui.dp(this, 42), 1);
        olp.leftMargin = Ui.dp(this, 8);
        btns.addView(open, olp);
        hero.addView(btns);

        ovPrimary = Ui.text(this, "", 15, 0xFFFFFFFF, true);
        ovPrimary.setGravity(Gravity.CENTER);
        ovPrimary.setSingleLine(true);
        if (running) {
            ovPrimary.setText("停止服务");
            ovPrimary.setTextColor(Ui.ERROR_TEXT);
            ovPrimary.setBackground(Ui.ripple(this, Ui.round(this, Ui.withAlpha(Ui.ERROR, 0.16f), 14)));
        } else {
            ovPrimary.setText(starting ? "正在启动…" : "启动服务");
            ovPrimary.setTextColor(0xFFFFFFFF);
            ovPrimary.setBackground(Ui.ripple(this, Ui.round(this, Ui.ACCENT, 14)));
        }
        ovPrimary.setAlpha(starting ? 0.6f : 1f);
        ovPrimary.setOnClickListener(v -> onPrimaryClick());
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48));
        plp.topMargin = Ui.dp(this, 12);
        hero.addView(ovPrimary, plp);

        // 统计
        LinearLayout stats = Ui.row(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(this, 12);
        ovStatHits = statCell(stats, 0, "访问次数", slp);
        ovStatDevices = statCell(stats, 1, "访问设备", slp);
        ovStatUptime = statCell(stats, 2, "运行时长", slp);

        // 二维码
        final boolean land = isLandscape();
        final int qrSizeDp = land
                ? (getResources().getConfiguration().screenWidthDp >= 700 ? 204 : 168)
                : 204;
        LinearLayout qrCard = Ui.column(this);
        qrCard.setBackground(Ui.round(this, Ui.CARD, 20));
        qrCard.setGravity(Gravity.CENTER_HORIZONTAL);
        int qp = Ui.dp(this, 16);
        qrCard.setPadding(qp, qp, qp, Ui.dp(this, 14));
        if (land) {
            // 横屏并排布局：二维码卡片自带标题，与左侧主服务卡片顶部对齐
            TextView qrHead = Ui.text(this, "扫码访问", 12.5f, Ui.SUB, true);
            qrHead.setGravity(Gravity.CENTER);
            qrHead.setPadding(0, 0, 0, Ui.dp(this, 8));
            qrCard.addView(qrHead);
        }

        LinearLayout qrBox = Ui.column(this);
        qrBox.setGravity(Gravity.CENTER);
        qrBox.setBackground(Ui.round(this, 0xFFFFFFFF, 20));
        int qbp = Ui.dp(this, 10);
        qrBox.setPadding(qbp, qbp, qbp, qbp);
        ovQr = new ImageView(this);
        ovQr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        ovQr.setBackground(Ui.round(this, 0xFFFFFFFF, 14));
        ovQr.setClipToOutline(true);
        qrBox.addView(ovQr, Ui.lp(Ui.dp(this, qrSizeDp), Ui.dp(this, qrSizeDp)));
        qrCard.addView(qrBox);

        ovQrCaption = Ui.text(this, "", 11.5f, Ui.DIM, false);
        ovQrCaption.setGravity(Gravity.CENTER);
        ovQrCaption.setPadding(0, Ui.dp(this, 10), 0, 0);
        ovQrCaption.setLineSpacing(Ui.dp(this, 2), 1f);
        qrCard.addView(ovQrCaption);

        if (land) {
            // 横屏：服务主卡片与二维码卡片左右并排，统计信息在下方通栏显示
            LinearLayout topRow = Ui.row(this);
            topRow.setGravity(Gravity.TOP);
            topRow.addView(hero, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                    Ui.dp(this, qrSizeDp + 52), ViewGroup.LayoutParams.WRAP_CONTENT);
            qlp.leftMargin = Ui.dp(this, 12);
            topRow.addView(qrCard, qlp);
            content.addView(topRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            content.addView(stats, slp);
        } else {
            content.addView(hero);
            content.addView(stats, slp);
            content.addView(sectionTitle("扫码访问"));
            content.addView(qrCard);
        }

        // 厂商省电策略提示：未忽略电池优化时显示，点击直达系统设置
        if (!isIgnoringBatteryOptimizations()) {
            LinearLayout tip = Ui.column(this);
            tip.setBackground(Ui.round(this, Ui.withAlpha(Ui.ORANGE, 0.12f), 18));
            tip.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = Ui.dp(this, 12);
            LinearLayout tr = Ui.row(this);
            tr.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout tc = Ui.column(this);
            tc.addView(Ui.text(this, "后台运行可能被省电策略限制", 13.5f, Ui.ORANGE, true));
            TextView td = Ui.text(this, "尚未忽略电池优化。华为、小米、OPPO、vivo 等系统可能在熄屏后限制后台网络，导致其他设备打不开服务；建议允许后台运行或忽略电池优化。",
                    11.5f, Ui.DIM, false);
            td.setPadding(0, Ui.dp(this, 3), 0, 0);
            td.setLineSpacing(Ui.dp(this, 2), 1f);
            tc.addView(td);
            tr.addView(tc, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView go = softButton("去设置", v -> openBatterySettings());
            go.setTextSize(12.5f);
            go.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            glp.leftMargin = Ui.dp(this, 8);
            tr.addView(go, glp);
            tip.addView(tr);
            content.addView(tip, tlp);
        }

        // 运行信息
        content.addView(sectionTitle("运行信息"));
        LinearLayout info = Ui.column(this);
        info.setBackground(Ui.round(this, Ui.CARD, 18));
        int ip = Ui.dp(this, 4);
        info.setPadding(0, ip, 0, ip);

        // mDNS
        LinearLayout mdnsRow = Ui.column(this);
        mdnsRow.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11));
        mdnsRow.addView(Ui.text(this, "局域网发现（mDNS）", 14, Ui.TEXT, true));
        String mdns = !running ? "服务启动后自动广播" :
                (ctl.isMdnsOk() ? "已广播「" + ctl.getMdnsName() + "」· _http._tcp"
                        : "正在广播，若失败仍可通过 IP 访问");
        TextView mdnsVal = Ui.text(this, mdns, 11.5f, running && ctl.isMdnsOk() ? Ui.GREEN : Ui.DIM, false);
        mdnsVal.setPadding(0, Ui.dp(this, 3), 0, 0);
        mdnsVal.setLineSpacing(Ui.dp(this, 2), 1f);
        mdnsRow.addView(mdnsVal);
        info.addView(mdnsRow);
        info.addView(Ui.divider(this));

        // 访问口令
        LinearLayout pinRow = Ui.row(this);
        pinRow.setBackground(Ui.rippleOnly());
        pinRow.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11));
        LinearLayout pinCol = Ui.column(this);
        pinCol.addView(Ui.text(this, "访问口令", 14, Ui.TEXT, true));
        String pinText;
        int pinColor = Ui.DIM;
        boolean hasPin = false;
        if (!cfg.auth) {
            pinText = "未开启";
        } else {
            String pin = ctl.getAuthPin();
            if (pin.isEmpty()) {
                pinText = "启动服务后自动生成";
            } else {
                hasPin = true;
                pinText = pin;
                if (ctl.isRunning()) {
                    pinText += ctl.isAuthAlive() ? "  · " + ctl.getAuthLabel() + "有效" : "  · 已过期";
                    pinColor = ctl.isAuthAlive() ? Ui.ACCENT : Ui.ORANGE;
                } else {
                    pinText += "  · 启动服务后生效";
                }
            }
        }
        TextView pinVal = Ui.text(this, pinText, hasPin ? 17 : 11.5f, pinColor, hasPin);
        if (hasPin) {
            pinVal.setLetterSpacing(0.14f);
        }
        pinVal.setPadding(0, Ui.dp(this, 3), 0, 0);
        pinCol.addView(pinVal);
        pinRow.addView(pinCol, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (cfg.auth && !ctl.getAuthPin().isEmpty()) {
            TextView copyPin = Ui.text(this, "复制", 12, Ui.ACCENT, true);
            copyPin.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6));
            copyPin.setBackground(Ui.rippleOnly());
            copyPin.setOnClickListener(v -> {
                copyText("访问口令", ctl.getAuthPin());
                Toast.makeText(this, "已复制访问口令", Toast.LENGTH_SHORT).show();
            });
            pinRow.addView(copyPin);
        }
        pinRow.setOnClickListener(v -> {
            if (cfg.auth && !ctl.getAuthPin().isEmpty()) {
                copyText("访问口令", ctl.getAuthPin());
                Toast.makeText(this, "已复制访问口令", Toast.LENGTH_SHORT).show();
            }
        });
        info.addView(pinRow);
        content.addView(info);

        TextView foot = Ui.text(this,
                "关闭界面后服务会继续在通知栏运行；从「最近任务」划掉界面也不会中断，可在通知栏停止服务。",
                11, Ui.DIM, false);
        foot.setPadding(Ui.dp(this, 6), Ui.dp(this, 14), Ui.dp(this, 6), 0);
        foot.setLineSpacing(Ui.dp(this, 2), 1f);
        content.addView(foot);

        updateOverviewLive();
    }

    private boolean isIgnoringBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true;
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private void openBatterySettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return;
        }
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable t2) {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName())));
                } catch (Throwable t3) {
                    Toast.makeText(this, "无法打开系统设置，请手动在电池设置中允许后台运行", Toast.LENGTH_LONG).show();
                }
            }
        }
    }

    private TextView statCell(LinearLayout row, int index, String label, LinearLayout.LayoutParams unused) {
        LinearLayout cell = Ui.column(this);
        cell.setBackground(Ui.round(this, Ui.CARD, 16));
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(Ui.dp(this, 6), Ui.dp(this, 13), Ui.dp(this, 6), Ui.dp(this, 13));
        TextView val = Ui.text(this, "—", 19, Ui.TEXT, true);
        val.setSingleLine(true);
        val.setGravity(Gravity.CENTER);
        cell.addView(val, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView lab = Ui.text(this, label, 11, Ui.DIM, false);
        lab.setGravity(Gravity.CENTER);
        lab.setPadding(0, Ui.dp(this, 3), 0, 0);
        cell.addView(lab, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        if (index > 0) {
            lp.leftMargin = Ui.dp(this, 8);
        }
        row.addView(cell, lp);
        return val;
    }

    private void updateOverviewLive() {
        if (tab != 0 || ctl == null) {
            return;
        }
        boolean running = ctl.isRunning();
        boolean starting = !running && ctl.isDesiredRunning();
        if (ovStatusDot != null) {
            int color = running ? Ui.GREEN : starting ? Ui.ORANGE : Ui.DIM;
            GradientDrawable oval = new GradientDrawable();
            oval.setShape(GradientDrawable.OVAL);
            oval.setColor(color);
            ovStatusDot.setBackground(oval);
        }
        if (ovStatusText != null) {
            ovStatusText.setText(running ? "服务运行中" : starting ? "正在启动…" : "服务已停止");
        }
        if (ovStatusSub != null) {
            if (running) {
                String st = ctl.getStatus();
                ovStatusSub.setText((st == null || st.isEmpty() ? "服务已启动" : st)
                        + " · " + ctl.getConfig().sites.size() + " 个站点 · 关闭界面后继续在后台运行");
            } else {
                ovStatusSub.setText(starting ? "正在绑定端口并广播 mDNS…" : "点下方按钮启动服务，同一 Wi-Fi 下的设备即可访问");
            }
        }
        if (ovStatHits != null) {
            ovStatHits.setText(String.valueOf(ctl.getHits()));
        }
        if (ovStatDevices != null) {
            ovStatDevices.setText(String.valueOf(ctl.engine().getDevices().size()));
        }
        if (ovStatUptime != null) {
            ovStatUptime.setText(running ? formatUptime(ctl.getUptime()) : "—");
        }
        String url = ctl.accessUrl();
        if (!url.equals(lastQrUrl)) {
            applyQr(url);
        }
        updateLivePrimary();
    }

    private void updateLivePrimary() {
        if (ovPrimary == null || ctl == null) {
            return;
        }
        boolean running = ctl.isRunning();
        boolean starting = !running && ctl.isDesiredRunning();
        ServerConfig cfg = ctl.getConfig();
        String currentUrl = ctl.accessUrl();
        if (ovUrl != null && !currentUrl.equals(ovUrl.getText().toString())) {
            ovUrl.setText(currentUrl);
        }
        String state = running ? (cfg.auth && ctl.isAuthAlive() ? "stop-auth" : "stop") : starting ? "starting" : "start";
        if (state.equals(lastPrimaryState)) {
            return;
        }
        lastPrimaryState = state;
        if (ovUrlCaption != null) {
            if (running && cfg.auth && ctl.isAuthAlive()) {
                ovUrlCaption.setText("已附带访问口令，扫码或复制地址即可直接打开；口令重新生成后地址会自动变化。");
            } else if (running && cfg.auth && !ctl.isAuthAlive()) {
                ovUrlCaption.setText("访问口令已过期，页面需要重新验证；可到「设置」里重新生成口令。");
            } else if (running) {
                ovUrlCaption.setText("未开启访问口令，同一 Wi-Fi 下知道地址的设备均可访问。");
            } else {
                ovUrlCaption.setText("服务当前未启动，以上地址为预览；启动后可直接访问。");
            }
        }
        if (running) {
            ovPrimary.setText("停止服务");
            ovPrimary.setTextColor(Ui.ERROR_TEXT);
            ovPrimary.setBackground(Ui.ripple(this, Ui.round(this, Ui.withAlpha(Ui.ERROR, 0.16f), 14)));
            ovPrimary.setAlpha(1f);
        } else {
            ovPrimary.setText(starting ? "正在启动…" : "启动服务");
            ovPrimary.setTextColor(0xFFFFFFFF);
            ovPrimary.setBackground(Ui.ripple(this, Ui.round(this, Ui.ACCENT, 14)));
            ovPrimary.setAlpha(starting ? 0.6f : 1f);
        }
    }

    private void applyQr(String url) {
        lastQrUrl = url;
        Bitmap bmp = Qr.make(url, 640);
        if (ovQr != null) {
            Drawable old = ovQr.getDrawable();
            ovQr.setImageBitmap(bmp);
            if (old instanceof BitmapDrawable) {
                Bitmap ob = ((BitmapDrawable) old).getBitmap();
                if (ob != null && !ob.isRecycled()) {
                    ob.recycle();
                }
            }
        }
        if (ovUrl != null) {
            ovUrl.setText(url);
        }
        if (ovQrCaption != null) {
            ServerConfig cfg = ctl.getConfig();
            if (ctl.isRunning() && cfg.auth && ctl.isAuthAlive()) {
                ovQrCaption.setText("手机扫码打开 · 已包含访问口令，无需手动输入");
            } else if (ctl.isRunning()) {
                ovQrCaption.setText("手机扫码打开 · 同一 Wi-Fi 下的设备可直接访问");
            } else {
                ovQrCaption.setText("服务未启动，当前二维码仅为地址预览");
            }
        }
        updateLivePrimary();
    }

    private void recycleQr() {
        if (ovQr != null) {
            Drawable d = ovQr.getDrawable();
            ovQr.setImageDrawable(null);
            if (d instanceof BitmapDrawable) {
                Bitmap b = ((BitmapDrawable) d).getBitmap();
                if (b != null && !b.isRecycled()) {
                    b.recycle();
                }
            }
        }
    }

    private void onPrimaryClick() {
        if (ctl.isRunning()) {
            AppDialog.confirm(this, "停止服务",
                    "停止后同一 Wi-Fi 下的设备将无法访问，前台通知也会消失。确定要停止吗？",
                    "停止服务", () -> {
                        ctl.doStop();
                        stopService(new Intent(this, ServerService.class));
                        Toast.makeText(this, "服务已停止", Toast.LENGTH_SHORT).show();
                    }).show();
        } else {
            if (ctl.isDesiredRunning()) {
                return;
            }
            ensureNotificationPermission();
            if (!Net.hasLan(ctl.getAddrs())) {
                Toast.makeText(this, "未检测到局域网 IP，将只能通过 127.0.0.1 在本机访问",
                        Toast.LENGTH_LONG).show();
            }
            ServerService.requestStart(this);
            Toast.makeText(this, "正在启动服务…", Toast.LENGTH_SHORT).show();
        }
    }

    private void copyText(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(label, text));
            }
        } catch (Throwable ignored) {
        }
    }

    private void copyAddress() {
        String url = ctl.accessUrl();
        copyText("访问地址", url);
        Toast.makeText(this, "已复制访问地址", Toast.LENGTH_SHORT).show();
    }

    private void openInBrowser() {
        if (!ctl.isRunning()) {
            Toast.makeText(this, "服务尚未启动", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(ctl.accessUrl()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "没有可用的浏览器", Toast.LENGTH_SHORT).show();
        }
    }

    private static String formatUptime(long sec) {
        if (sec < 0) {
            sec = 0;
        }
        long h = sec / 3600;
        long m = (sec % 3600) / 60;
        long s = sec % 60;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    private static String formatExpiry(long ms) {
        if (ms <= 0) {
            return "";
        }
        return new SimpleDateFormat("HH:mm", Locale.US).format(new Date(ms));
    }

    // ===================== 站点 =====================

    private void buildSites() {
        ServerConfig cfg = ctl.getConfig();

        if (!Storage.canWriteShared(this)) {
            LinearLayout warn = Ui.column(this);
            warn.setBackground(Ui.round(this, Ui.withAlpha(Ui.ORANGE, 0.12f), 16));
            int wp = Ui.dp(this, 14);
            warn.setPadding(wp, Ui.dp(this, 12), wp, Ui.dp(this, 12));
            warn.addView(Ui.text(this, "存储权限未授权 · 使用应用专属目录", 13.5f, Ui.ORANGE, true));
            TextView wt = Ui.text(this,
                    "系统「文件管理」里通常看不到当前工作目录。授权「所有文件访问权限」后，默认工作区会自动迁移到「内部存储/局域网文件服务」，之后可以直接把 HTML 或文件夹放进去。",
                    11.5f, Ui.SUB, false);
            wt.setPadding(0, Ui.dp(this, 5), 0, Ui.dp(this, 10));
            wt.setLineSpacing(Ui.dp(this, 2), 1f);
            warn.addView(wt);
            TextView go = softButton("去授权", v -> requestStorageAccess());
            LinearLayout.LayoutParams glp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 40));
            warn.addView(go, glp);
            content.addView(warn);
        }

        content.addView(sectionTitle("发布站点"));
        LinearLayout addCard = card();
        addCard.addView(Ui.text(this, "添加要分享的网页", 15, Ui.TEXT, true));
        TextView addSub = Ui.text(this,
                "最多 8 个站点。单个 HTML 只开放页面本身和它引用的 src/href 资源；文件夹没有 index.html 时会自动显示目录列表。添加、移除或修改后，运行中的服务会自动重启。",
                11.5f, Ui.DIM, false);
        addSub.setPadding(0, Ui.dp(this, 5), 0, Ui.dp(this, 12));
        addSub.setLineSpacing(Ui.dp(this, 2), 1f);
        addCard.addView(addSub);
        LinearLayout addBtns = Ui.row(this);
        TextView addHtml = softButton("＋ 添加 HTML 文件", v -> openSitePicker());
        addBtns.addView(addHtml, Ui.lpm(0, Ui.dp(this, 42), 1));
        TextView addFolder = softButton("＋ 添加文件夹", v -> openSitePicker());
        LinearLayout.LayoutParams flp = Ui.lpm(0, Ui.dp(this, 42), 1);
        flp.leftMargin = Ui.dp(this, 8);
        addBtns.addView(addFolder, flp);
        addCard.addView(addBtns);
        if (cfg.readOnly) {
            TextView ro = Ui.text(this, "当前已开启只读模式：若接收目录位于站点文件夹内，上传会自动停用并在日志里提示。", 11, Ui.ORANGE, false);
            ro.setPadding(0, Ui.dp(this, 10), 0, 0);
            ro.setLineSpacing(Ui.dp(this, 2), 1f);
            addCard.addView(ro);
        }
        content.addView(addCard);

        content.addView(sectionTitle("已发布（" + cfg.sites.size() + "/" + ServerConfig.MAX_SITES + "）"));
        if (cfg.sites.isEmpty()) {
            content.addView(emptyState("▤", "还没有发布任何站点",
                    "点上面的按钮选择单个 HTML 文件或文件夹。也可以直接放入「内部存储/局域网文件服务/站点」后再添加。"));
        } else {
            for (int i = 0; i < cfg.sites.size(); i++) {
                final int idx = i;
                content.addView(siteCard(cfg.sites.get(i), idx));
            }
        }

        // 最近添加（过滤掉已在列表中的）
        List<String> recent = new ArrayList<String>();
        for (String r : cfg.recent) {
            boolean used = false;
            for (ServerConfig.Site s : cfg.sites) {
                if (s.path != null && s.path.equals(r)) {
                    used = true;
                    break;
                }
            }
            if (!used && !recent.contains(r)) {
                recent.add(r);
            }
        }
        if (!recent.isEmpty()) {
            content.addView(sectionTitle("最近添加"));
            for (final String path : recent) {
                LinearLayout rc = Ui.row(this);
                rc.setBackground(Ui.round(this, Ui.CARD, 14));
                rc.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
                LinearLayout col = Ui.column(this);
                TextView p = Ui.text(this, path, 12, Ui.TEXT, false);
                p.setLineSpacing(Ui.dp(this, 2), 1f);
                p.setMaxLines(2);
                p.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                col.addView(p);
                rc.addView(col, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                TextView add = pillText("添加", Ui.ACCENT);
                add.setPadding(Ui.dp(this, 14), Ui.dp(this, 7), Ui.dp(this, 14), Ui.dp(this, 7));
                add.setOnClickListener(v -> {
                    String msg = ctl.addSite(path);
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                });
                LinearLayout.LayoutParams alp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                alp.leftMargin = Ui.dp(this, 10);
                rc.addView(add, alp);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = Ui.dp(this, 8);
                content.addView(rc, rlp);
            }
        }
    }

    private LinearLayout siteCard(final ServerConfig.Site site, final int idx) {
        File f = new File(site.path == null ? "" : site.path);
        boolean exists = f.exists();
        boolean dir = exists && f.isDirectory();
        boolean hasIndex = dir && new File(f, "index.html").isFile();

        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.round(this, Ui.CARD, 18));
        int p = Ui.dp(this, 14);
        card.setPadding(p, p, p, p);

        LinearLayout row = Ui.row(this);
        row.addView(Ui.iconChip(this, dir ? "▤" : "◇", dir ? Ui.ACCENT : Ui.GREEN, 42, 12, 20));
        LinearLayout col = Ui.column(this);
        LinearLayout.LayoutParams clp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        clp.leftMargin = Ui.dp(this, 12);
        TextView name = Ui.text(this, site.name == null || site.name.isEmpty() ? "未命名站点" : site.name, 15, Ui.TEXT, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(name);
        TextView path = Ui.text(this, site.path == null ? "" : site.path, 11.5f, Ui.DIM, false);
        path.setPadding(0, Ui.dp(this, 3), 0, 0);
        path.setMaxLines(2);
        path.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        path.setLineSpacing(Ui.dp(this, 2), 1f);
        col.addView(path);
        row.addView(col, clp);

        TextView remove = Ui.text(this, "移除", 12.5f, Ui.ERROR_TEXT, true);
        remove.setPadding(Ui.dp(this, 10), Ui.dp(this, 7), Ui.dp(this, 6), Ui.dp(this, 7));
        remove.setBackground(Ui.rippleOnly());
        remove.setOnClickListener(v -> AppDialog.confirm(this, "移除站点",
                "将从发布列表移除「" + (site.name == null || site.name.isEmpty() ? site.path : site.name)
                        + "」，不会删除本地文件。",
                "移除", () -> {
                    ctl.removeSite(idx);
                    Toast.makeText(this, "已移除站点", Toast.LENGTH_SHORT).show();
                }).show());
        row.addView(remove);
        card.addView(row);

        LinearLayout badges = Ui.row(this);
        badges.setPadding(0, Ui.dp(this, 11), 0, 0);
        badges.addView(pillText(dir ? "文件夹" : "HTML 文件", dir ? Ui.ACCENT : Ui.GREEN));
        LinearLayout.LayoutParams blp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = Ui.dp(this, 6);
        if (!exists) {
            badges.addView(pillText("路径不存在", Ui.ERROR_TEXT), blp);
        } else {
            badges.addView(pillText(dir ? (hasIndex ? "含 index.html" : "将生成目录列表") : "单页白名单",
                    dir ? Ui.ACCENT : Ui.GREEN), blp);
        }
        card.addView(badges);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Ui.dp(this, 10);
        card.setLayoutParams(lp);
        return card;
    }

    private void openSitePicker() {
        if (ctl.getConfig().sites.size() >= ServerConfig.MAX_SITES) {
            Toast.makeText(this, "最多 8 个站点，请先移除一个再添加", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(this, FilePickerActivity.class);
        i.putExtra(FilePickerActivity.EXTRA_MODE, FilePickerActivity.MODE_SITE);
        startActivityForResult(i, REQ_PICK_SITE);
    }

    private void openInboxPicker() {
        Intent i = new Intent(this, FilePickerActivity.class);
        i.putExtra(FilePickerActivity.EXTRA_MODE, FilePickerActivity.MODE_INBOX);
        startActivityForResult(i, REQ_PICK_INBOX);
    }

    private void requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Exception e2) {
                    Toast.makeText(this, "无法打开所有文件访问权限设置", Toast.LENGTH_SHORT).show();
                }
            }
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
            }, REQ_STORAGE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == REQ_STORAGE) {
            ctl.onStoragePermissionChanged();
            renderHeader();
            renderTab();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PICK_SITE && res == RESULT_OK && data != null) {
            String path = data.getStringExtra(FilePickerActivity.EXTRA_PATH);
            String msg = ctl.addSite(path);
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
            if (tab != 1) {
                selectTab(1);
            } else {
                renderTab();
            }
        } else if (req == REQ_PICK_INBOX && res == RESULT_OK && data != null) {
            String path = data.getStringExtra(FilePickerActivity.EXTRA_PATH);
            String msg = ctl.setInbox(path);
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
            if (tab != 2) {
                selectTab(2);
            } else {
                renderTab();
            }
        } else if (req == REQ_APPEARANCE_BG && res == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null) {
                try {
                    getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {
                }
                previewAppearanceBackground(uri);
            }
        }
    }

    // ===================== 设置 =====================

private void buildSettings() {
        ServerConfig cfg = ctl.getConfig();
        switch (settingsPage) {
            case SETTINGS_NETWORK:
                buildSettingsNetwork(cfg);
                break;
            case SETTINGS_ACCESS:
                buildSettingsAccess(cfg);
                break;
            case SETTINGS_AUTH:
                buildSettingsAuth(cfg);
                break;
            case SETTINGS_ABOUT:
                buildSettingsAbout();
                break;
            case SETTINGS_APPEARANCE:
                buildSettingsAppearance();
                break;
            default:
                buildSettingsRoot(cfg);
                break;
        }
    }

    /** 设置子页顶部：左侧返回按钮 + 标题 + 可选说明 */
    private LinearLayout settingsHeader(String title, String subtitle) {
        LinearLayout wrap = Ui.column(this);
        LinearLayout top = Ui.row(this);
        TextView back = Ui.text(this, "‹ 返回", 13, Ui.ACCENT, true);
        back.setGravity(Gravity.CENTER);
        back.setPadding(Ui.dp(this, 12), Ui.dp(this, 7), Ui.dp(this, 12), Ui.dp(this, 7));
        back.setBackground(Ui.ripple(this, Ui.round(this, Ui.withAlpha(Ui.ACCENT, 0.16f), 13)));
        back.setOnClickListener(v -> settingsGo(SETTINGS_ROOT, -1));
        top.addView(back);
        TextView titleView = Ui.text(this, title, 19, Ui.TEXT, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = Ui.dp(this, 12);
        top.addView(titleView, tlp);
        wrap.addView(top);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = Ui.text(this, subtitle, 11.5f, Ui.DIM, false);
            sub.setLineSpacing(Ui.dp(this, 2), 1f);
            sub.setPadding(Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4), 0);
            wrap.addView(sub);
        }
        return wrap;
    }

    private void addSettingsCategory(LinearLayout list, String glyph, String title, String subtitle, Runnable click) {
        LinearLayout r = Ui.row(this);
        r.setBackground(Ui.rippleOnly());
        r.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
        r.addView(Ui.iconChip(this, glyph, Ui.ACCENT, 40, 20, glyph.length() > 1 ? 15 : 17));
        LinearLayout col = Ui.column(this);
        col.addView(Ui.text(this, title, 14.5f, Ui.TEXT, true));
        TextView sub = Ui.text(this, subtitle, 11.5f, Ui.DIM, false);
        sub.setPadding(0, Ui.dp(this, 3), 0, 0);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(sub);
        LinearLayout.LayoutParams clp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        clp.leftMargin = Ui.dp(this, 12);
        r.addView(col, clp);
        r.addView(Ui.text(this, "›", 22, Ui.DIM, false));
        r.setOnClickListener(v -> click.run());
        list.addView(r, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /** 设置根页：分类菜单，点击进入对应子页 */
    private void buildSettingsRoot(ServerConfig cfg) {
        content.addView(sectionTitle("设置"));
        LinearLayout list = Ui.column(this);
        list.setBackground(Ui.round(this, Ui.CARD, 18));
        int p = Ui.dp(this, 4);
        list.setPadding(0, p, 0, p);

        addSettingsCategory(list, "网", "网络与地址",
                "端口 " + cfg.port + " · " + ctl.currentIpLabel(),
                () -> settingsGo(SETTINGS_NETWORK, 1));
        list.addView(Ui.divider(this));

        String accessSummary = (cfg.readOnly ? "只读开" : "只读关")
                + " · 保存即刷新" + (cfg.live ? "开" : "关")
                + " · 上传" + (cfg.upload ? "开" : "关");
        addSettingsCategory(list, "传", "访问与上传",
                accessSummary + " · 接收目录",
                () -> settingsGo(SETTINGS_ACCESS, 1));
        list.addView(Ui.divider(this));

        String authSummary;
        if (!cfg.auth) {
            authSummary = "未开启";
        } else if (ctl.isRunning() && ctl.isAuthAlive()) {
            authSummary = "已开启 · 口令有效";
        } else if (ctl.isRunning()) {
            authSummary = "已开启 · 口令已过期";
        } else {
            authSummary = "已开启 · 启动服务后生效";
        }
        addSettingsCategory(list, "令", "访问口令",
                authSummary + " · 有效期" + ServerController.ttlLabel(cfg.authTtl),
                () -> settingsGo(SETTINGS_AUTH, 1));
        list.addView(Ui.divider(this));

        String lookSummary = (Settings.light(this) ? "浅色模式" : "深色模式")
                + " · " + (Background.has(this) ? "自定义背景" : "默认背景")
                + " · 弹窗模糊 " + Settings.dialogBlur(this) + " 档";
        addSettingsCategory(list, "色", "外观与弹窗",
                lookSummary,
                () -> settingsGo(SETTINGS_APPEARANCE, 1));
        list.addView(Ui.divider(this));

        addSettingsCategory(list, "i", "关于",
                "v" + ServerController.VERSION_NAME + " · 协议兼容 Windows 服务端 v2.2.0",
                () -> settingsGo(SETTINGS_ABOUT, 1));
        list.addView(Ui.divider(this));

        addSettingsCategory(list, "客", "客户端设置",
                "传输与存储、浏览与列表、连接与隐私；外观与弹窗两模式共享",
                () -> ModeSwitch.toClientSettings(this));
        content.addView(list);

        TextView tip = Ui.text(this, "点击分类进入对应设置，子页面左上角可返回本页。", 11.5f, Ui.DIM, false);
        tip.setPadding(Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6), 0);
        content.addView(tip);
    }

    private void buildSettingsNetwork(ServerConfig cfg) {
        content.addView(settingsHeader("网络与地址", "服务监听所有网卡；这里决定展示地址与二维码使用哪个 IP。"));
        content.addView(sectionTitle("网络"));
        LinearLayout netCard = Ui.column(this);
        netCard.setBackground(Ui.round(this, Ui.CARD, 18));
        int np = Ui.dp(this, 4);
        netCard.setPadding(0, np, 0, np);
        final int curPort = cfg.port;
        netCard.addView(settingRow("服务端口",
                "1–65535，默认 8899；被占用时启动会自动顺延（最多 20 个）",
                String.valueOf(cfg.port), v -> pickPort(curPort)));
        netCard.addView(Ui.divider(this));
        netCard.addView(settingRow("访问地址 IP",
                "服务监听所有网卡；这里决定展示地址与二维码使用哪个 IP",
                ctl.currentIpLabel(), v -> pickIp()));
        content.addView(netCard);
    }

    private void buildSettingsAccess(ServerConfig cfg) {
        content.addView(settingsHeader("访问与上传", "控制只读、页面热刷新与上传入口；接收目录用于保存手机上传的文件。"));
        content.addView(sectionTitle("访问与上传"));
        LinearLayout visitCard = Ui.column(this);
        visitCard.setBackground(Ui.round(this, Ui.CARD, 18));
        int vp = Ui.dp(this, 4);
        visitCard.setPadding(0, vp, 0, vp);
        visitCard.addView(toggleRow("只读模式",
                "暂停上传并在页面隐藏上传入口；接收目录位于站点文件夹内时自动停用上传",
                cfg.readOnly, "read_only"));
        visitCard.addView(Ui.divider(this));
        visitCard.addView(toggleRow("保存即刷新（SSE 热刷新）",
                "页面保持打开时，站点文件变化会自动通知页面刷新",
                cfg.live, "live"));
        visitCard.addView(Ui.divider(this));
        visitCard.addView(toggleRow("允许上传",
                "网页右下角注入上传按钮，支持多选、文件夹层级与 2 GB 大文件",
                cfg.upload, "upload"));
        if (cfg.readOnly && cfg.upload) {
            TextView note = Ui.text(this, "只读模式下即使开启「允许上传」也不会提供上传入口。", 11, Ui.ORANGE, false);
            note.setPadding(Ui.dp(this, 14), Ui.dp(this, 2), Ui.dp(this, 14), Ui.dp(this, 12));
            note.setLineSpacing(Ui.dp(this, 2), 1f);
            visitCard.addView(note);
        }
        content.addView(visitCard);

        content.addView(sectionTitle("接收目录"));
        LinearLayout inboxCard = Ui.column(this);
        inboxCard.setBackground(Ui.round(this, Ui.CARD, 18));
        int ip = Ui.dp(this, 14);
        inboxCard.setPadding(ip, Ui.dp(this, 12), ip, Ui.dp(this, 12));
        LinearLayout inboxHead = Ui.row(this);
        inboxHead.addView(Ui.text(this, "接收目录", 14.5f, Ui.TEXT, true),
                Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView change = Ui.text(this, "更改  ›", 13, Ui.ACCENT, true);
        change.setPadding(Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        change.setBackground(Ui.rippleOnly());
        change.setOnClickListener(v -> openInboxPicker());
        inboxHead.addView(change);
        inboxCard.addView(inboxHead);
        TextView path = Ui.text(this, cfg.inbox == null || cfg.inbox.isEmpty() ? "未设置（上传不可用）" : cfg.inbox,
                12.5f, Ui.TEXT, false);
        path.setPadding(0, Ui.dp(this, 6), 0, 0);
        path.setLineSpacing(Ui.dp(this, 2), 1f);
        inboxCard.addView(path);
        TextView inboxNote = Ui.text(this,
                "手机通过网页上传的文件会保存到这里，同名文件会自动改名保留；只读模式下不会接收上传。",
                11, Ui.DIM, false);
        inboxNote.setPadding(0, Ui.dp(this, 6), 0, 0);
        inboxNote.setLineSpacing(Ui.dp(this, 2), 1f);
        inboxCard.addView(inboxNote);
        content.addView(inboxCard);
    }

    private void buildSettingsAuth(ServerConfig cfg) {
        content.addView(settingsHeader("访问口令", "开启后访问页面需要 6 位口令；带口令的二维码会自动通过验证，关闭后立即免口令访问。"));
        content.addView(sectionTitle("访问口令"));
        LinearLayout authCard = Ui.column(this);
        authCard.setBackground(Ui.round(this, Ui.CARD, 18));
        int ap = Ui.dp(this, 4);
        authCard.setPadding(0, ap, 0, ap);
        authCard.addView(toggleRow("访问口令",
                "开启后访问页面需要 6 位口令；带口令的二维码会自动通过验证，关闭后立即免口令访问",
                cfg.auth, "auth"));
        if (cfg.auth) {
            authCard.addView(Ui.divider(this));
            authCard.addView(settingRow("口令有效期",
                    "过期后需要重新输入口令；剩余时间按启动时重新计算",
                    ServerController.ttlLabel(cfg.authTtl),
                    v -> AppDialog.choice(this, "口令有效期", new String[]{"仅本次", "1 小时", "今天"},
                            cfg.authTtl, which -> {
                                ctl.setAuthTtl(which);
                                Toast.makeText(this, "口令有效期：" + ServerController.ttlLabel(which),
                                        Toast.LENGTH_SHORT).show();
                            }).show()));
            authCard.addView(Ui.divider(this));

            String pin = ctl.getAuthPin();
            final String pinToCopy = pin;
            LinearLayout pinRow = Ui.row(this);
            pinRow.setBackground(Ui.rippleOnly());
            pinRow.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
            LinearLayout pinCol = Ui.column(this);
            pinCol.addView(Ui.text(this, "当前口令", 14.5f, Ui.TEXT, true));
            TextView pinView = Ui.text(this, pin.isEmpty() ? "启动服务后生成" : pin,
                    pin.isEmpty() ? 13 : 24, Ui.ACCENT, true);
            if (!pin.isEmpty()) {
                pinView.setLetterSpacing(0.16f);
            }
            pinView.setPadding(0, Ui.dp(this, 4), 0, 0);
            pinCol.addView(pinView);
            String pinStatus;
            int statusColor = Ui.DIM;
            if (pin.isEmpty()) {
                pinStatus = "开启访问口令后会自动生成 6 位数字口令";
            } else if (ctl.isRunning()) {
                if (ctl.isAuthAlive()) {
                    if (cfg.authTtl == 0) {
                        pinStatus = "本次运行期间有效 · 停止服务后失效";
                    } else {
                        pinStatus = "有效期至 " + formatExpiry(ctl.getAuthExpiresAt()) + "（" + ctl.getAuthLabel() + "）";
                    }
                    statusColor = Ui.GREEN;
                } else {
                    pinStatus = "口令已过期，请重新生成";
                    statusColor = Ui.ORANGE;
                }
            } else if (cfg.authTtl == 0) {
                pinStatus = "启动服务后生效 · 仅本次运行有效";
            } else {
                pinStatus = "启动服务后生效 · 有效期：" + ctl.getAuthLabel();
            }
            TextView st = Ui.text(this, pinStatus, 11.5f, statusColor, false);
            st.setPadding(0, Ui.dp(this, 4), 0, 0);
            st.setLineSpacing(Ui.dp(this, 2), 1f);
            pinCol.addView(st);
            pinRow.addView(pinCol, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (!pin.isEmpty()) {
                TextView copy = Ui.text(this, "复制", 12.5f, Ui.ACCENT, true);
                copy.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
                copy.setBackground(Ui.rippleOnly());
                copy.setOnClickListener(v -> {
                    copyText("访问口令", pinToCopy);
                    Toast.makeText(this, "已复制访问口令", Toast.LENGTH_SHORT).show();
                });
                pinRow.addView(copy);
            }
            TextView regen = pillText("重新生成", Ui.ACCENT);
            regen.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
            LinearLayout.LayoutParams rlp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.leftMargin = Ui.dp(this, 4);
            regen.setOnClickListener(v -> AppDialog.confirm(this, "重新生成口令",
                    "正在访问的设备需要使用新口令重新验证，带口令的二维码会自动更新。确定重新生成吗？",
                    "重新生成", () -> {
                        ctl.regenPin();
                        Toast.makeText(this, "已重新生成访问口令", Toast.LENGTH_SHORT).show();
                    }).show());
            pinRow.addView(regen, rlp);
            authCard.addView(pinRow);
        }
        content.addView(authCard);
    }

    private void buildSettingsAbout() {
        content.addView(settingsHeader("关于", null));
        content.addView(sectionTitle("关于"));
        LinearLayout about = Ui.column(this);
        about.setBackground(Ui.round(this, Ui.CARD, 18));
        int abp = Ui.dp(this, 14);
        about.setPadding(abp, Ui.dp(this, 12), abp, Ui.dp(this, 12));
        about.addView(Ui.text(this, "局域网文件服务 · Android 服务端", 14.5f, Ui.TEXT, true));
        TextView aboutSub = Ui.text(this,
                "版本 v" + ServerController.VERSION_NAME + " · 协议兼容 Windows 服务端 v2.2.0（/__api/info 返回 version 2.2.0）\n"
                        + "HTTP 服务内核为纯 Java 实现；页面与弹窗均为自绘，前台服务保活，退出界面后继续运行。",
                11.5f, Ui.DIM, false);
        aboutSub.setPadding(0, Ui.dp(this, 6), 0, 0);
        aboutSub.setLineSpacing(Ui.dp(this, 3), 1f);
        about.addView(aboutSub);
        content.addView(about);
    }

// ===================== 外观与弹窗（设置子页） =====================

    private LinearLayout settingsGroupCard() {
        LinearLayout c = Ui.column(this);
        c.setBackground(Ui.round(this, Ui.CARD, 18));
        int p = Ui.dp(this, 4);
        c.setPadding(0, p, 0, p);
        return c;
    }

    private void buildSettingsAppearance() {
        content.addView(settingsHeader("外观与弹窗", "修改即时生效，并同步到主界面与后续打开的所有弹窗。"));

        // 主题
        content.addView(sectionTitle("主题"));
        LinearLayout themeCard = settingsGroupCard();
        themeCard.addView(appearanceToggleRow("浅色模式", "切换为浅色界面，卡片与文字配色会同步调整",
                Settings.light(this), on -> {
                    Settings.setLight(this, on);
                    appliedLight = on;
                    recreate();
                }));
        themeCard.addView(Ui.divider(this));
        themeCard.addView(appearanceToggleRow("沉浸光感", "关闭后使用纯色底，开启后显示流动光晕和粒子",
                Settings.aura(this), on -> {
                    Settings.setAura(this, on);
                    refreshBackdrop();
                    refreshAppearancePage();
                }));
        content.addView(themeCard);

        // 背景
        content.addView(sectionTitle("背景"));
        LinearLayout bgCard = settingsGroupCard();
        bgCard.addView(settingRow("应用背景",
                "从自绘图库选择图片（仅图片，不含视频），选中后先预览再确认",
                Background.has(this) ? "自定义" : "默认", v -> pickAppearanceBackground()));
        content.addView(bgCard);

        // 玻璃与模糊
        content.addView(sectionTitle("玻璃与模糊"));
        LinearLayout fxCard = settingsGroupCard();
        fxCard.addView(settingRow("玻璃透明度", "卡片玻璃材质的透明度下限为 30%",
                Settings.glassAlpha(this) + "%", v -> pickAppearanceGlassAlpha()));
        fxCard.addView(Ui.divider(this));
        fxCard.addView(settingRow("背景图模糊", "只对自定义背景图生效，不改变卡片文字清晰度",
                Settings.blur(this) + " 档", v -> pickAppearanceBlur()));
        fxCard.addView(Ui.divider(this));
        fxCard.addView(settingRow("弹窗模糊", "应用到所有自绘弹窗与加载框后面的背景",
                Settings.dialogBlur(this) + " 档", v -> pickAppearanceDialogBlur()));
        content.addView(fxCard);

        // 预览
        content.addView(sectionTitle("预览"));
        LinearLayout previewCard = settingsGroupCard();
        LinearLayout previewRow = Ui.row(this);
        previewRow.setBackground(Ui.rippleOnly());
        previewRow.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        TextView previewBtn = Ui.text(this, "打开一个弹窗看看效果", 14, Ui.ACCENT, true);
        previewBtn.setGravity(Gravity.CENTER);
        previewRow.addView(previewBtn, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        previewRow.setOnClickListener(v -> AppDialog.confirm(this, "弹窗预览",
                "这是自绘弹窗在当前玻璃透明度、背景图与弹窗模糊设置下的实际效果。所有弹窗和加载框都统一使用这套样式。",
                "知道了", () -> {
                }).show());
        previewCard.addView(previewRow);
        content.addView(previewCard);

        TextView foot = Ui.text(this, "修改即时生效，并同步到主界面与后续打开的所有弹窗。", 11.5f, Ui.DIM, false);
        foot.setPadding(Ui.dp(this, 6), Ui.dp(this, 16), Ui.dp(this, 6), 0);
        foot.setLineSpacing(Ui.dp(this, 3), 1f);
        content.addView(foot);
    }

    private LinearLayout appearanceToggleRow(String title, String sub, boolean on, CapsuleSwitch.OnChange change) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.rippleOnly());
        row.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        LinearLayout col = Ui.column(this);
        col.addView(Ui.text(this, title, 14.5f, Ui.TEXT, true));
        TextView s = Ui.text(this, sub, 11.5f, Ui.DIM, false);
        s.setPadding(0, Ui.dp(this, 3), 0, 0);
        s.setLineSpacing(Ui.dp(this, 2), 1f);
        col.addView(s);
        row.addView(col, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        final CapsuleSwitch sw = new CapsuleSwitch(this);
        sw.setOn(on, false);
        sw.setOnChangeListener(change);
        LinearLayout.LayoutParams slp = Ui.lp(Ui.dp(this, 46), Ui.dp(this, 26));
        slp.leftMargin = Ui.dp(this, 12);
        row.addView(sw, slp);
        row.setOnClickListener(v -> sw.toggle());
        return row;
    }

    /** 重建外观子页并尽量保持当前滚动位置（拖动滑杆或切换背景时使用） */
    private void refreshAppearancePage() {
        int y = scroll == null ? 0 : scroll.getScrollY();
        renderTab();
        if (scroll != null) {
            scroll.post(() -> scroll.scrollTo(0, y));
        }
    }

    // ---------- 应用背景（自绘图库，先预览再确认） ----------

    private void pickAppearanceBackground() {
        final boolean has = Background.has(this);
        final String[] items = has
                ? new String[]{"更换图片（先预览）", "恢复默认背景"}
                : new String[]{"从自绘图库选择（先预览）"};
        AppDialog.choice(this, "应用背景", items, -1, which -> {
            if (has && which == 1) {
                Background.clear(this);
                refreshBackdrop();
                refreshAppearancePage();
                Toast.makeText(this, "已恢复默认背景", Toast.LENGTH_SHORT).show();
            } else {
                startActivityForResult(new Intent(this, ImagePickActivity.class), REQ_APPEARANCE_BG);
            }
        }).show();
    }

    private void previewAppearanceBackground(final Uri uri) {
        showAppearanceBusy("正在生成预览…");
        final Context app = getApplicationContext();
        appearanceWorker.execute(() -> {
            Bitmap preview = null;
            String error = null;
            try {
                preview = Background.preview(app, uri, 1600);
            } catch (Exception e) {
                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            final Bitmap bitmap = preview;
            final String err = error;
            appearanceMain.post(() -> {
                if (isFinishing() || isDestroyed()) {
                    if (bitmap != null) {
                        bitmap.recycle();
                    }
                    return;
                }
                hideAppearanceBusy();
                if (bitmap == null) {
                    Toast.makeText(this, "图片读取失败：" + (err == null ? "未知错误" : err),
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                AppDialog.imagePreview(this, "预览背景",
                        "确认使用这张图片作为应用背景吗？实际会铺满屏幕并按比例裁切。",
                        bitmap, "取消", "使用这张图片", () -> saveAppearanceBackground(uri)).show();
            });
        });
    }

    private void saveAppearanceBackground(final Uri uri) {
        showAppearanceBusy("正在保存背景…");
        final Context app = getApplicationContext();
        appearanceWorker.execute(() -> {
            try {
                Background.save(app, uri);
                appearanceMain.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    hideAppearanceBusy();
                    refreshBackdrop();
                    refreshAppearancePage();
                    Toast.makeText(this, "背景已更新", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                appearanceMain.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    hideAppearanceBusy();
                    String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    Toast.makeText(this, "图片保存失败：" + msg, Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void showAppearanceBusy(String msg) {
        if (appearanceBusy == null) {
            appearanceBusy = new AppLoading(this);
        }
        appearanceBusy.setMessage(msg);
        if (!appearanceBusy.isShowing()) {
            appearanceBusy.show();
        }
    }

    private void hideAppearanceBusy() {
        if (appearanceBusy != null && appearanceBusy.isShowing()) {
            appearanceBusy.dismiss();
        }
    }

    // ---------- 玻璃透明度与模糊滑杆 ----------

    private void pickAppearanceGlassAlpha() {
        AppDialog.slider(this, "玻璃透明度", 30, 100, 5,
                Settings.glassAlpha(this), "%", v -> {
                    Settings.setGlassAlpha(this, v);
                    refreshBackdrop();
                    refreshAppearancePage();
                }).show();
    }

    private void pickAppearanceBlur() {
        AppDialog.slider(this, "背景图模糊", 0, 24, 1,
                Settings.blur(this), " 档", v -> {
                    Settings.setBlur(this, v);
                    refreshBackdrop();
                    refreshAppearancePage();
                    if (v > 0 && !Background.has(this)) {
                        Toast.makeText(this, "先设置一张自定义背景图，模糊才会生效",
                                Toast.LENGTH_SHORT).show();
                    }
                }).show();
    }

    private void pickAppearanceDialogBlur() {
        AppDialog.slider(this, "弹窗模糊", 0, 24, 1,
                Settings.dialogBlur(this), " 档", v -> {
                    Settings.setDialogBlur(this, v);
                    refreshAppearancePage();
                }).show();
    }

    private void pickPort(final int cur) {
        AppDialog.input(this, "服务端口",
                "范围 1–65535，默认 8899。若端口被占用，启动时会自动顺延到下一个可用端口。",
                String.valueOf(cur), InputType.TYPE_CLASS_NUMBER, "保存", value -> {
                    int p;
                    try {
                        p = Integer.parseInt(value.trim());
                    } catch (Exception e) {
                        Toast.makeText(this, "请输入数字端口", Toast.LENGTH_SHORT).show();
                        return false;
                    }
                    if (p < 1 || p > 65535) {
                        Toast.makeText(this, "端口范围是 1–65535", Toast.LENGTH_SHORT).show();
                        return false;
                    }
                    if (p != cur) {
                        ctl.updatePort(p);
                        Toast.makeText(this, ctl.isRunning() ? "端口已改为 " + p + "，服务正在重启"
                                : "端口已改为 " + p, Toast.LENGTH_SHORT).show();
                    }
                    return true;
                }).show();
    }

    private void pickIp() {
        final List<Net.Addr> list = ctl.getAddrs();
        if (list.isEmpty()) {
            Toast.makeText(this, "没有可用的网络地址", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[list.size()];
        int checked = 0;
        String curIp = ctl.currentIp();
        for (int i = 0; i < list.size(); i++) {
            labels[i] = list.get(i).label;
            if (list.get(i).ip.equals(curIp)) {
                checked = i;
            }
        }
        AppDialog.choice(this, "访问地址 IP", labels, checked, which -> {
            ctl.selectIp(list.get(which).ip);
            Toast.makeText(this, "访问地址 IP 已切换为 " + list.get(which).ip, Toast.LENGTH_SHORT).show();
        }).show();
    }

    // ===================== 访问设备 =====================

    private static String devicesSignature(List<LanServerEngine.DeviceEntry> list) {
        StringBuilder sb = new StringBuilder();
        for (LanServerEngine.DeviceEntry d : list) {
            sb.append(d.ip).append('|').append(d.count).append('|').append(d.last).append('|').append(d.agent).append(';');
        }
        return sb.toString();
    }

    private void buildDevices() {
        final List<LanServerEngine.DeviceEntry> devices = ctl.engine().getDevices();
        lastDevicesSig = devicesSignature(devices);

        LinearLayout head = card();
        LinearLayout hr = Ui.row(this);
        LinearLayout hc = Ui.column(this);
        hc.addView(Ui.text(this, "访问设备", 15, Ui.TEXT, true));
        TextView hs = Ui.text(this, "按请求次数排序，最多显示 50 台；每次访问本机服务都会更新统计。", 11.5f, Ui.DIM, false);
        hs.setPadding(0, Ui.dp(this, 4), 0, 0);
        hs.setLineSpacing(Ui.dp(this, 2), 1f);
        hc.addView(hs);
        hr.addView(hc, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView count = pillText(devices.size() + " 台", Ui.ACCENT);
        hr.addView(count);
        head.addView(hr);

        LinearLayout btns = Ui.row(this);
        btns.setPadding(0, Ui.dp(this, 12), 0, 0);
        TextView export = softButton("导出 CSV", v -> {
            String path = ctl.exportCsv();
            if (path == null) {
                Toast.makeText(this, "导出失败，请检查存储权限", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "已导出：" + path, Toast.LENGTH_LONG).show();
            }
        });
        btns.addView(export, Ui.lpm(0, Ui.dp(this, 40), 1));
        TextView clear = softButton("清空记录", v -> AppDialog.confirm(this, "清空访问记录",
                "将清空所有 IP 的访问次数、最近访问时间与客户端信息，不影响站点和日志。",
                "清空", () -> {
                    ctl.clearStats();
                    Toast.makeText(this, "已清空访问记录", Toast.LENGTH_SHORT).show();
                }).show());
        clear.setTextColor(Ui.ERROR_TEXT);
        clear.setBackground(Ui.ripple(this, Ui.round(this, Ui.withAlpha(Ui.ERROR, 0.14f), 13)));
        clear.setAlpha(devices.isEmpty() ? 0.5f : 1f);
        LinearLayout.LayoutParams clp = Ui.lpm(0, Ui.dp(this, 40), 1);
        clp.leftMargin = Ui.dp(this, 8);
        btns.addView(clear, clp);
        head.addView(btns);
        content.addView(head);

        if (devices.isEmpty()) {
            LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ep.topMargin = Ui.dp(this, 12);
            content.addView(emptyState("◎", "暂无访问记录",
                    "局域网里的设备访问本机发布的页面或接口后，IP、次数、最近时间和客户端会显示在这里。"), ep);
            return;
        }

        for (int i = 0; i < devices.size(); i++) {
            LanServerEngine.DeviceEntry d = devices.get(i);
            LinearLayout card = Ui.column(this);
            card.setBackground(Ui.round(this, Ui.CARD, 16));
            int cp = Ui.dp(this, 12);
            card.setPadding(cp, cp, cp, cp);

            LinearLayout row = Ui.row(this);
            row.addView(Ui.iconChip(this, "▣", Ui.ACCENT, 40, 12, 18));
            row.addView(Ui.text(this, d.ip, 15, Ui.TEXT, true));
            TextView time = Ui.text(this, "最近 " + (d.last == null ? "—" : d.last), 11.5f, Ui.DIM, false);
            time.setGravity(Gravity.END);
            time.setPadding(Ui.dp(this, 8), 0, 0, 0);
            row.addView(time);
            card.addView(row);

            LinearLayout meta = Ui.row(this);
            meta.setPadding(0, Ui.dp(this, 8), 0, 0);
            meta.addView(pillText("请求 " + d.count + " 次", Ui.ACCENT));
            String agent = d.agent == null || d.agent.isEmpty() ? "未知客户端" : d.agent;
            TextView ua = Ui.text(this, agent, 11.5f, Ui.SUB, false);
            ua.setPadding(Ui.dp(this, 8), 0, 0, 0);
            ua.setMaxLines(2);
            ua.setEllipsize(TextUtils.TruncateAt.END);
            meta.addView(ua, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            card.addView(meta);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Ui.dp(this, 10);
            content.addView(card, lp);
        }
    }

    private void maybeUpdateDevices() {
        if (tab != 3 || ctl == null) {
            return;
        }
        List<LanServerEngine.DeviceEntry> devices = ctl.engine().getDevices();
        String sig = devicesSignature(devices);
        if (sig.equals(lastDevicesSig)) {
            return;
        }
        int y = scroll == null ? 0 : scroll.getScrollY();
        renderTab();
        if (scroll != null) {
            scroll.post(new Runnable() {
                @Override
                public void run() {
                    scroll.scrollTo(0, y);
                }
            });
        }
    }

    // ===================== 运行日志 =====================

    private static String logsSignature(List<LanServerEngine.LogEntry> logs) {
        int h = 1;
        for (LanServerEngine.LogEntry e : logs) {
            h = 31 * h + (e == null ? 0 : (e.time + e.level + e.msg).hashCode());
        }
        return logs.size() + ":" + h;
    }

    private void buildLogs() {
        final List<LanServerEngine.LogEntry> logs = ctl.engine().getLogs();
        lastLogsSig = logsSignature(logs);

        LinearLayout head = card();
        LinearLayout hr = Ui.row(this);
        LinearLayout hc = Ui.column(this);
        hc.addView(Ui.text(this, "运行日志", 15, Ui.TEXT, true));
        TextView hs = Ui.text(this, "最新日志在最上面，显示最近 160 条（内核最多保留 400 条），每秒自动刷新。",
                11.5f, Ui.DIM, false);
        hs.setPadding(0, Ui.dp(this, 4), 0, 0);
        hs.setLineSpacing(Ui.dp(this, 2), 1f);
        hc.addView(hs);
        hr.addView(hc, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView export = softButton("导出 txt", v -> {
            String path = ctl.exportLogsText();
            if (path == null) {
                Toast.makeText(this, "导出失败，请检查存储权限", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "已导出：" + path, Toast.LENGTH_LONG).show();
            }
        });
        export.setTextSize(12.5f);
        export.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.leftMargin = Ui.dp(this, 10);
        hr.addView(export, elp);
        TextView clear = softButton("清空", v -> AppDialog.confirm(this, "清空运行日志",
                "将清空当前所有运行日志，不影响站点、访问统计和设置。",
                "清空", () -> {
                    ctl.clearLogs();
                    Toast.makeText(this, "已清空运行日志", Toast.LENGTH_SHORT).show();
                }).show());
        clear.setTextSize(12.5f);
        clear.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dp(this, 10);
        hr.addView(clear, clp);
        head.addView(hr);
        content.addView(head);

        if (logs.isEmpty()) {
            LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ep.topMargin = Ui.dp(this, 12);
            content.addView(emptyState("▤", "暂无运行日志",
                    "启动服务、添加站点或局域网设备访问后，日志会显示在这里。"), ep);
            return;
        }

        for (int i = logs.size() - 1; i >= 0; i--) {
            LanServerEngine.LogEntry e = logs.get(i);
            int color;
            String lv;
            if ("ok".equals(e.level)) {
                color = Ui.GREEN;
                lv = "成功";
            } else if ("warn".equals(e.level)) {
                color = Ui.ORANGE;
                lv = "警告";
            } else if ("error".equals(e.level)) {
                color = Ui.ERROR_TEXT;
                lv = "错误";
            } else {
                color = Ui.SUB;
                lv = "信息";
            }
            LinearLayout row = Ui.row(this);
            row.setGravity(Gravity.TOP);
            row.setBackground(Ui.round(this, Ui.CARD, 12));
            row.setPadding(Ui.dp(this, 10), Ui.dp(this, 9), Ui.dp(this, 10), Ui.dp(this, 9));

            TextView time = Ui.text(this, e.time == null ? "--:--:--" : e.time, 11, Ui.DIM, false);
            row.addView(time);

            TextView badge = pillText(lv, color);
            badge.setTextSize(10);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.leftMargin = Ui.dp(this, 6);
            row.addView(badge, blp);

            TextView msg = Ui.text(this, e.msg == null ? "" : e.msg, 12.5f, Ui.TEXT, false);
            msg.setLineSpacing(Ui.dp(this, 2), 1f);
            LinearLayout.LayoutParams mlp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            mlp.leftMargin = Ui.dp(this, 8);
            row.addView(msg, mlp);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Ui.dp(this, 6);
            content.addView(row, lp);
        }
    }

    private void maybeUpdateLogs() {
        if (tab != 4 || ctl == null) {
            return;
        }
        List<LanServerEngine.LogEntry> logs = ctl.engine().getLogs();
        String sig = logsSignature(logs);
        if (sig.equals(lastLogsSig)) {
            return;
        }
        int y = scroll == null ? 0 : scroll.getScrollY();
        renderTab();
        if (scroll != null) {
            scroll.post(new Runnable() {
                @Override
                public void run() {
                    scroll.scrollTo(0, y);
                }
            });
        }
    }
}