package cn.lanweb.mobile;


import cn.lanweb.app.R;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 设置：主页按目录分组，进入目录后再调具体选项 */
public class SettingsActivity extends BaseActivity {
    private static final int REQ_BG = 51;
    private static final String EXTRA_CATEGORY = "category";
    private static final String CAT_TRANSFER = "transfer";
    private static final String CAT_BROWSE = "browse";
    private static final String CAT_APPEARANCE = "appearance";
    private static final String CAT_PRIVACY = "privacy";
    private static final String CAT_ABOUT = "about";
    private static final String CAT_SERVER = "server";
    private static final String[] CAT_KEYS = {CAT_TRANSFER, CAT_BROWSE, CAT_APPEARANCE, CAT_PRIVACY, CAT_ABOUT, CAT_SERVER};
    private static final int[] CAT_ICONS = {
            R.drawable.ic_set_transfer, R.drawable.ic_set_browse, R.drawable.ic_set_appearance,
            R.drawable.ic_set_privacy, R.drawable.ic_set_about, R.drawable.ic_tab_settings
    };
    private static final String[] CAT_NAMES = {"传输与存储", "浏览与列表", "外观与个性化", "连接与隐私", "关于与维护", "服务端设置"};

    private LinearLayout content;
    private ScrollView scrollView;
    private TextView titleView;
    private String category = "";
    private boolean land = false;
    private final FrameLayout[] sideCircles = new FrameLayout[CAT_KEYS.length];
    private final ImageView[] sideIcons = new ImageView[CAT_KEYS.length];
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private AppLoading busy;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b != null) {
            category = b.getString("settings_cat", "");
        } else if (getIntent() != null) {
            String c = getIntent().getStringExtra(EXTRA_CATEGORY);
            if (c != null) {
                category = c;
            }
        }
        land = isLandscape();
        if (land) {
            // 横屏左侧圆形图标栏直接展示 5 个分类，默认选中第一个分类
            if (!isValidCategory(category)) {
                category = CAT_TRANSFER;
            }
        }
        buildUi();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("settings_cat", category);
    }

    private boolean isLandscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private boolean isValidCategory(String key) {
        if (key == null) {
            return false;
        }
        for (String k : CAT_KEYS) {
            if (k.equals(key)) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        fill();
    }

private void buildUi() {
        boolean landscape = isLandscape();
        land = landscape;
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.bg(this));

        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 6));
        root.addView(top, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 左上角大图标：点击弹出服务端 / 客户端选项菜单
        ImageView modeIcon = ModeSwitch.appIcon(this, false);
        LinearLayout.LayoutParams mlp = Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36));
        mlp.rightMargin = Ui.dp(this, 2);
        top.addView(modeIcon, mlp);

        TextView back = Ui.text(this, "‹", 26, Ui.TEXT, false);
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> goBack());
        top.addView(back, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));

        titleView = Ui.text(this, "设置", 17, Ui.TEXT, true);
        titleView.setPadding(Ui.dp(this, 6), 0, 0, 0);
        top.addView(titleView, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        if (landscape) {
            // 横屏（平板横放）：5 个设置分类移到左侧圆形图标栏，右侧显示当前分类内容
            LinearLayout body = Ui.row(this);
            body.setGravity(Gravity.TOP);
            LinearLayout.LayoutParams blp = Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1);
            blp.setMargins(Ui.dp(this, 14), Ui.dp(this, 2), 0, Ui.dp(this, 14));
            root.addView(body, blp);

            LinearLayout sidebar = Ui.column(this);
            sidebar.setGravity(Gravity.CENTER);
            sidebar.setBackground(Ui.round(this, Ui.CARD, 36));
            int sp = Ui.dp(this, 6);
            sidebar.setPadding(sp, sp, sp, sp);
            for (int i = 0; i < CAT_KEYS.length; i++) {
                final int idx = i;
                final String key = CAT_KEYS[i];
                FrameLayout circle = new FrameLayout(this);
                circle.setClickable(true);
                circle.setFocusable(true);
                circle.setContentDescription(CAT_NAMES[i]);
                ImageView icon = new ImageView(this);
                icon.setImageResource(CAT_ICONS[i]);
                FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                        Ui.dp(this, 22), Ui.dp(this, 22), Gravity.CENTER);
                circle.addView(icon, ilp);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        Ui.dp(this, 42), Ui.dp(this, 42));
                if (i > 0) {
                    clp.topMargin = Ui.dp(this, 6);
                }
                sidebar.addView(circle, clp);
                circle.setOnClickListener(v -> selectSideCategory(key, idx));
                sideCircles[i] = circle;
                sideIcons[i] = icon;
            }
            LinearLayout.LayoutParams sideLp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 72), ViewGroup.LayoutParams.MATCH_PARENT);
            body.addView(sidebar, sideLp);

            scrollView = new ScrollView(this);
            body.addView(scrollView, Ui.lpm(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
            content = Ui.column(this);
            content.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 28));
            scrollView.addView(content, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            scrollView = new ScrollView(this);
            root.addView(scrollView, Ui.lpm(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
            content = Ui.column(this);
            content.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 28));
            scrollView.addView(content, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        setContentView(root);
        fill();
    }

    private void goBack() {
        if (!land && isValidCategory(category)) {
            // 竖屏设置子页：返回上一级分类菜单
            selectCategory("", -1);
            return;
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        if (!land && isValidCategory(category)) {
            selectCategory("", -1);
            return;
        }
        super.onBackPressed();
    }

    /** 统一在设置页内逐级进入分类子页；横屏则对应左侧图标栏切换 */
    private void openCategory(String key) {
        if (key == null || key.isEmpty()) {
            return;
        }
        selectCategory(key, 1);
    }

    private void selectSideCategory(String key, int idx) {
        if (key.equals(category)) {
            return;
        }
        int oldIdx = 0;
        for (int i = 0; i < CAT_KEYS.length; i++) {
            if (CAT_KEYS[i].equals(category)) {
                oldIdx = i;
                break;
            }
        }
        selectCategory(key, idx >= oldIdx ? 1 : -1);
    }

    private void selectCategory(String key, int direction) {
        if (key.equals(category)) {
            return;
        }
        category = key;
        render(true, direction);
        scrollTop();
    }

    private void scrollTop() {
        if (scrollView != null) {
            scrollView.post(() -> scrollView.scrollTo(0, 0));
        }
    }

    private Drawable sideCircleBg(boolean selected) {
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

    private void styleSideIcons(boolean animate) {
        for (int i = 0; i < sideCircles.length; i++) {
            FrameLayout circle = sideCircles[i];
            if (circle == null) {
                continue;
            }
            boolean on = CAT_KEYS[i].equals(category);
            ImageView icon = sideIcons[i];
            circle.animate().cancel();
            circle.setBackground(sideCircleBg(on));
            circle.setAlpha(on ? 1f : 0.86f);
            if (icon != null) {
                icon.setColorFilter(on ? 0xFFFFFFFF : Ui.SUB);
            }
            if (on && animate) {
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

    private void fill() {
        render(false, 0);
    }

    private void render(boolean animate, int direction) {
        content.animate().cancel();
        content.setAlpha(1f);
        content.setTranslationX(0f);
        content.removeAllViews();
        if (land) {
            if (!isValidCategory(category)) {
                category = CAT_TRANSFER;
            }
            titleView.setText(titleFor(category));
            styleSideIcons(animate);
            buildCategory(category);
        } else {
            titleView.setText(titleFor(category));
            if (isValidCategory(category)) {
                buildCategory(category);
            } else {
                category = "";
                buildHome();
            }
        }
        if (animate && direction != 0) {
            content.setAlpha(0f);
            content.setTranslationX(direction * Ui.dp(this, 30));
            content.animate().alpha(1f).translationX(0f)
                    .setDuration(250)
                    .setInterpolator(new DecelerateInterpolator(1.6f))
                    .start();
        }
    }

    private void buildCategory(String key) {
        if (CAT_TRANSFER.equals(key)) {
            buildTransfer();
        } else if (CAT_BROWSE.equals(key)) {
            buildBrowse();
        } else if (CAT_APPEARANCE.equals(key)) {
            buildAppearance();
        } else if (CAT_PRIVACY.equals(key)) {
            buildPrivacy();
        } else if (CAT_ABOUT.equals(key)) {
            buildAbout();
        } else if (CAT_SERVER.equals(key)) {
            buildServerSettings();
        }
    }

    private String titleFor(String key) {
        if (CAT_TRANSFER.equals(key)) {
            return "传输与存储";
        }
        if (CAT_BROWSE.equals(key)) {
            return "浏览与列表";
        }
        if (CAT_APPEARANCE.equals(key)) {
            return "外观与个性化";
        }
        if (CAT_PRIVACY.equals(key)) {
            return "连接与隐私";
        }
        if (CAT_ABOUT.equals(key)) {
            return "关于与维护";
        }
        if (CAT_SERVER.equals(key)) {
            return "服务端设置";
        }
        return "设置";
    }

    private void buildHome() {
        addSection("设置目录");

        addDirectory("📦", "传输与存储", "并发、分片、网络、保存目录与归档", CAT_TRANSFER, Ui.ACCENT);
        addDirectory("📑", "浏览与列表", "文件排序、字号与文件信息", CAT_BROWSE, Ui.GREEN);
        addDirectory("🎨", "外观与个性化", "主题、背景、玻璃透明度与光感", CAT_APPEARANCE, Ui.ORANGE);
        addDirectory("🔒", "连接与隐私", "最近连接、口令记忆与记录清理", CAT_PRIVACY, Ui.ACCENT);
        addDirectory("ℹ", "关于与维护", "版本信息、组件与传输记录维护", CAT_ABOUT, Ui.SUB);
        addDirectory("🖥", "服务端设置", "网络地址、访问上传、访问口令与共享外观", CAT_SERVER, Ui.GREEN);

        TextView note = Ui.text(this, "设置会自动保存；点进目录后，返回键回到上一级。", 11.5f, Ui.DIM, false);
        note.setPadding(Ui.dp(this, 26), Ui.dp(this, 14), Ui.dp(this, 26), 0);
        content.addView(note);
    }

    private void buildTransfer() {
        addSection("下载队列");

        addRow("同时传输任务", "下载和上传队列里同时跑几个文件；下载还会再乘「多线程下载」的段数",
                valueText(threadsText()), () -> pickThreads());

        addRow("多线程下载（单个文件）", "把大文件切成几段同时拉；1 段 = 关闭，小于 1MB 的文件自动不切",
                valueText(partsText()), () -> pickParts());

        addToggle("仅 Wi-Fi 下下载", "用流量时先拦住，避免意外耗流量",
                Settings.wifiOnly(this), v -> Settings.setWifiOnly(this, v));

        addSection("保存方式");

        addToggle("按站点分文件夹", "开：下载/局域网文件服务/<站点名>/…；关：全部平铺在一层",
                Settings.siteFolder(this), v -> Settings.setSiteFolder(this, v));

        addToggle("下载按日期归档", "开：在当前保存目录下按日期建一层；关：沿用当前的站点和目录结构",
                Settings.dateFolder(this), v -> Settings.setDateFolder(this, v));

        addToggle("下载完成提示", "全部任务结束时弹一条提示",
                Settings.doneToast(this), v -> Settings.setDoneToast(this, v));

        addInfo("保存位置", "手机「下载 / 局域网文件服务」，按服务端上的目录结构还原");
    }

    private void buildBrowse() {
        addSection("文件列表");

        addRow("文件排序", "文件夹始终排在最前",
                valueText(sortText()), this::pickSort);

        addToggle("大字号", "列表里的文件名更大一些，适合小屏或长辈",
                Settings.bigFont(this), v -> {
                    Settings.setBigFont(this, v);
                    content.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (!isFinishing()) {
                                fill();
                            }
                        }
                    }, 300);
                });

        addToggle("显示文件详情", "列表中显示文件大小和修改时间；关闭后只显示文件名",
                Settings.fileDetails(this), v -> Settings.setFileDetails(this, v));

        addInfo("排序规则", "文件夹始终显示在文件前面；文件按上面选择的规则排序");
    }

    private void buildAppearance() {
        addSection("主题");

        addToggle("浅色模式", "打开后使用浅色背景和深色文字；关闭恢复深色",
                Settings.light(this), v -> {
                    Settings.setLight(this, v);
                    recreateWithCategory();
                });

        addSection("背景与材质");

        addRow("应用背景", "在自绘图库中选一张图片，先预览、确认后再应用，不包含视频；选「恢复默认」可清除",
                valueText(Background.has(this) ? "自定义" : "默认"), this::pickBackground);

        addRow("玻璃透明度", "越低卡片越透；配合「沉浸光感」和自定义背景效果更明显",
                valueText(Settings.glassAlpha(this) + "%"), this::pickGlassAlpha);

        addRow("背景图模糊", "只对自定义背景图做柔化；0 为关闭",
                valueText(Settings.blur(this) == 0 ? "关闭" : Settings.blur(this) + " 档"),
                this::pickBlur);

        addRow("弹窗模糊", "模糊所有自绘弹窗、加载框和上传选择层背后的页面；0 为关闭，确认后重新打开弹窗生效",
                valueText(Settings.dialogBlur(this) == 0 ? "关闭" : Settings.dialogBlur(this) + " 档"),
                this::pickDialogBlur);

        addToggle("沉浸光感特效", "玻璃质感卡片 + 缓慢流动的光晕与粒子；关掉回到纯色界面",
                Settings.aura(this), v -> {
                    Settings.setAura(this, v);
                    refreshBackdrop();
                });
    }

    private void buildPrivacy() {
        addSection("最近连接");

        addToggle("记住最近连接口令", "关闭后只记住服务端地址，不保存访问口令；下次连接需要重新输入",
                Settings.rememberPin(this), v -> {
                    Settings.setRememberPin(this, v);
                    if (!v) {
                        Recent.dropPins(this);
                    }
                    Toast.makeText(this, v ? "之后连接会记住口令" : "已清除保存的口令",
                            Toast.LENGTH_SHORT).show();
                    fill();
                });

        addRow("清除最近连接", "把首页记住的服务端清空", null, () ->
                AppDialog.confirm(this, "清除最近连接？", "只是清掉首页的记忆，不影响已下载的文件。", "清除", () -> {
                    Recent.clear(this);
                    Toast.makeText(this, "已清除", Toast.LENGTH_SHORT).show();
                }).show());

        addInfo("口令存储", "口令只保存在本机应用私有存储；关闭上面的开关会立即清除已保存的口令");
    }

    private void buildAbout() {
        addSection("版本");

        addInfo("Android 统一端版本", appVersion());
        addInfo("合并模式", "服务端 + 客户端，点左上角大图标切换");
        addInfo("配套服务端", "需要「局域网文件服务」v1.4.0 及以上；上传 2 GB 大文件和保留文件夹层级需 v2.1.0 及以上");
        addInfo("二维码识别", "ZXing 3.5.3（Apache-2.0）");
        addInfo("构建方式", "JDK + Android SDK 命令行，无 Gradle / AndroidX");

        addSection("维护");

        addRow("清理传输记录", "清除下载/上传列表里已结束的任务记录，不删除已下载文件", null, () ->
                AppDialog.confirm(this, "清理传输记录？",
                        "只清理已完成、失败和已取消的任务记录；已下载到手机里的文件不会被删除。", "清理", () -> {
                            Downloads.get(this).clearFinished();
                            Uploads.get(this).clearFinished();
                            Toast.makeText(this, "传输记录已清理", Toast.LENGTH_SHORT).show();
                        }).show());

        addInfo("卸载说明", "卸载应用会删除设置、背景图和最近连接；下载目录中的文件会保留");
    }

    /** 统一端：服务端设置入口（切换至服务端设置标签页；外观与弹窗设置在服务端/客户端间共享）。 */
    private void buildServerSettings() {
        addSection("服务端设置");

        addRow("打开服务端设置", "网络与地址、访问与上传、访问口令、外观与弹窗与关于",
                null, () -> {
                    if (!isFinishing()) {
                        ModeSwitch.toServerSettings(this);
                    }
                });

        addInfo("已合并服务端与客户端", "本应用已合并服务端与客户端：点左上角大图标可随时切换模式，外观、背景、模糊与光感设置在两种模式下共享");
        addInfo("服务端运行状态", "在服务端模式下启动或停止文件服务；切回客户端后服务会继续在后台运行");
    }

    // ===================== 组件 =====================

    private void addDirectory(String glyph, String name, String sub, String key, int tint) {
        LinearLayout card = card();
        card.setBackground(Ui.ripple(this, Ui.round(this, Ui.CARD, 16)));
        card.setOnClickListener(v -> openCategory(key));

        TextView icon = Ui.iconChip(this, glyph, tint, 40, 12, 18);
        card.addView(icon);

        LinearLayout col = Ui.column(this);
        LinearLayout.LayoutParams cp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        cp.leftMargin = Ui.dp(this, 12);
        card.addView(col, cp);
        col.addView(Ui.text(this, name, 14.5f, Ui.TEXT, true));
        TextView s = Ui.text(this, sub, 11, Ui.DIM, false);
        s.setPadding(0, Ui.dp(this, 3), 0, 0);
        col.addView(s);

        card.addView(Ui.text(this, "›", 20, Ui.DIM, false));
        content.addView(card);
    }

    private void addSection(String name) {
        TextView t = Ui.text(this, name, 11.5f, Ui.DIM, true);
        t.setPadding(Ui.dp(this, 26), Ui.dp(this, 16), 0, Ui.dp(this, 7));
        content.addView(t);
    }

    private void addInfo(String title, String value) {
        LinearLayout card = card();
        LinearLayout col = Ui.column(this);
        card.addView(col, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        col.addView(Ui.text(this, title, 13.5f, Ui.TEXT, false));
        TextView v = Ui.text(this, value, 11.5f, Ui.DIM, false);
        v.setPadding(0, Ui.dp(this, 4), 0, 0);
        col.addView(v);
        content.addView(card);
    }

    private void addRow(String title, String sub, TextView value, Runnable onClick) {
        LinearLayout card = card();
        card.setOnClickListener(v -> onClick.run());
        card.setBackground(Ui.ripple(this, Ui.round(this, Ui.CARD, 16)));

        LinearLayout col = Ui.column(this);
        card.addView(col, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        col.addView(Ui.text(this, title, 13.5f, Ui.TEXT, false));
        TextView s = Ui.text(this, sub, 11, Ui.DIM, false);
        s.setPadding(0, Ui.dp(this, 3), 0, 0);
        col.addView(s);

        if (value != null) {
            card.addView(value);
        } else {
            TextView chev = Ui.text(this, "›", 18, Ui.DIM, false);
            card.addView(chev);
        }
        content.addView(card);
    }

    private void addToggle(String title, String sub, boolean on, Toggle cb) {
        LinearLayout card = card();
        final CapsuleSwitch sw = new CapsuleSwitch(this);
        sw.setOn(on, false);
        card.setOnClickListener(v -> {
            boolean next = !sw.isOn();
            sw.setOn(next, true);
            cb.onChange(next);
        });

        LinearLayout col = Ui.column(this);
        card.addView(col, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        col.addView(Ui.text(this, title, 13.5f, Ui.TEXT, false));
        TextView s = Ui.text(this, sub, 11, Ui.DIM, false);
        s.setPadding(0, Ui.dp(this, 3), 0, 0);
        col.addView(s);

        LinearLayout.LayoutParams lp = Ui.lp(Ui.dp(this, 46), Ui.dp(this, 26));
        lp.leftMargin = Ui.dp(this, 10);
        card.addView(sw, lp);
        content.addView(card);
    }

    private LinearLayout card() {
        LinearLayout card = Ui.row(this);
        card.setBackground(Ui.round(this, Ui.CARD, 16));
        card.setPadding(Ui.dp(this, 15), Ui.dp(this, 13), Ui.dp(this, 14), Ui.dp(this, 13));
        LinearLayout.LayoutParams lp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.dp(this, 14), 0, Ui.dp(this, 14), Ui.dp(this, 8));
        card.setLayoutParams(lp);
        return card;
    }

    private TextView valueText(String s) {
        TextView t = Ui.text(this, s, 12.5f, Ui.SUB, false);
        t.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 6), 0);
        return t;
    }

    private void recreateWithCategory() {
        Intent i = getIntent();
        if (i != null) {
            i.putExtra(EXTRA_CATEGORY, category);
        }
        recreate();
    }

    // ===================== 选项 =====================

    private String threadsText() {
        return Settings.threads(this) + " 个";
    }

    private String partsText() {
        int n = Settings.parts(this);
        return n + " 段";
    }

    private String sortText() {
        String s = Settings.sort(this);
        if (Settings.SORT_TIME.equals(s)) {
            return "修改时间";
        }
        if (Settings.SORT_SIZE.equals(s)) {
            return "文件大小";
        }
        return "名称";
    }

    private void pickThreads() {
        final String[] items = new String[]{"1 个（最省事）", "2 个（推荐）", "3 个（最快）"};
        AppDialog.choice(this, "同时传输任务", items, Settings.threads(this) - 1, which -> {
            Settings.setThreads(this, which + 1);
            fill();
        }).show();
    }

    private void pickParts() {
        final int[] opts = new int[]{1, 2, 4, 8};
        final String[] items = new String[]{"1 段（关闭多线程）", "2 段", "4 段（推荐）", "8 段（最快，路由器弱就别选）"};
        int cur = 2;
        for (int i = 0; i < opts.length; i++) {
            if (opts[i] == Settings.parts(this)) {
                cur = i;
            }
        }
        AppDialog.choice(this, "多线程下载（单个文件）", items, cur, which -> {
            Settings.setParts(this, opts[which]);
            fill();
        }).show();
    }

    private void pickSort() {
        final String[] items = new String[]{"名称", "修改时间", "文件大小"};
        int cur = 0;
        if (Settings.SORT_TIME.equals(Settings.sort(this))) {
            cur = 1;
        } else if (Settings.SORT_SIZE.equals(Settings.sort(this))) {
            cur = 2;
        }
        AppDialog.choice(this, "文件排序", items, cur, which -> {
            Settings.setSort(this, which == 1 ? Settings.SORT_TIME : which == 2 ? Settings.SORT_SIZE : Settings.SORT_NAME);
            fill();
        }).show();
    }

    private void pickBackground() {
        final boolean has = Background.has(this);
        final String[] items = has
                ? new String[]{"更换图片（先预览）", "恢复默认背景"}
                : new String[]{"从自绘图库选择（先预览）"};
        AppDialog.choice(this, "应用背景", items, -1, which -> {
            if (has && which == 1) {
                Background.clear(this);
                refreshBackdrop();
                fill();
                Toast.makeText(this, "已恢复默认背景", Toast.LENGTH_SHORT).show();
            } else {
                pickImage();
            }
        }).show();
    }

    private void pickGlassAlpha() {
        AppDialog.slider(this, "玻璃透明度", 30, 100, 5,
                Settings.glassAlpha(this), "%", v -> {
                    Settings.setGlassAlpha(this, v);
                    refreshBackdrop();
                    fill();
                }).show();
    }

    private void pickBlur() {
        AppDialog.slider(this, "背景图模糊", 0, 24, 1,
                Settings.blur(this), " 档", v -> {
                    Settings.setBlur(this, v);
                    refreshBackdrop();
                    fill();
                    if (v > 0 && !Background.has(this)) {
                        Toast.makeText(this, "先设置一张自定义背景图，模糊才会生效",
                                Toast.LENGTH_SHORT).show();
                    }
                }).show();
    }

    private void pickDialogBlur() {
        AppDialog.slider(this, "弹窗模糊", 0, 24, 1,
                Settings.dialogBlur(this), " 档", v -> {
                    Settings.setDialogBlur(this, v);
                    fill();
                }).show();
    }

    private void pickImage() {
        Intent i = new Intent(this, ImagePickerActivity.class);
        i.putExtra("single", true);
        i.putExtra("imagesOnly", true);
        try {
            startActivityForResult(i, REQ_BG);
        } catch (Exception e) {
            Toast.makeText(this, "打不开自绘图库", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_BG || res != RESULT_OK || data == null) {
            return;
        }
        Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
        }
        previewBackground(uri);
    }

    /** 选图后先解码一张预览图；用户点「使用这张图片」才真正保存并替换背景 */
    private void previewBackground(final Uri uri) {
        showBusy("正在生成预览…");
        final Context app = getApplicationContext();
        worker.execute(() -> {
            Bitmap preview = null;
            String error = null;
            try {
                preview = Background.preview(app, uri, 1600);
            } catch (Exception e) {
                error = ConnectActivity.msgOf(e);
            }
            final Bitmap bitmap = preview;
            final String err = error;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) {
                    if (bitmap != null) {
                        bitmap.recycle();
                    }
                    return;
                }
                hideBusy();
                if (bitmap == null) {
                    Toast.makeText(this, "图片读取失败：" + (err == null ? "未知错误" : err),
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                AppDialog.imagePreview(this, "预览背景",
                        "确认使用这张图片作为应用背景吗？实际会铺满屏幕并按比例裁切。",
                        bitmap, "取消", "使用这张图片", () -> saveBackground(uri)).show();
            });
        });
    }

    private void saveBackground(final Uri uri) {
        showBusy("正在保存背景…");
        final Context app = getApplicationContext();
        worker.execute(() -> {
            try {
                Background.save(app, uri);
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    hideBusy();
                    refreshBackdrop();
                    fill();
                    Toast.makeText(this, "背景已更新", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    hideBusy();
                    Toast.makeText(this, "图片保存失败：" + ConnectActivity.msgOf(e),
                            Toast.LENGTH_SHORT).show();
                });
            }
        });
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
        if (busy != null && busy.isShowing()) {
            busy.dismiss();
        }
        super.onDestroy();
    }

    private String appVersion() {
        try {
            return "v" + getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "v2.1.0";
        }
    }

    private interface Toggle {
        void onChange(boolean v);
    }
}

