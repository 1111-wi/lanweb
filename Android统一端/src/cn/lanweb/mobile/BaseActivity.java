package cn.lanweb.mobile;


import cn.lanweb.app.R;
import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;

/**
 * 所有页面的基类，只负责「沉浸光感」的窗口底色：
 * 开 = 光晕 + 粒子，关 = 纯色。
 * 页面进出交回安卓原生转场，不再自绘缩放/淡入。
 */
public class BaseActivity extends Activity {
    protected static final int REQ_NOTIFY = 91;

    private boolean auraApplied;
    private boolean lightApplied;
    private String bgSig = "";
    private AppBackdrop backdrop;

    @Override
    protected void onCreate(Bundle b) {
        setTheme(Settings.light(this) && !forceDarkChrome()
                ? R.style.AppTheme_Light : R.style.AppTheme);
        super.onCreate(b);
        Ui.apply(this);
        lightApplied = Settings.light(this);
        setupBackdrop();
        applySystemBars();
    }

    /** 按当前设置铺窗口底色：自定义背景 / 光晕 / 纯色 */
    private void setupBackdrop() {
        if (forceDarkChrome()) {
            if (backdrop != null) {
                backdrop.stop();
                backdrop = null;
            }
            getWindow().setBackgroundDrawable(new ColorDrawable(0xFF000000));
            getWindow().setStatusBarColor(0xFF000000);
            getWindow().setNavigationBarColor(0xFF000000);
            return;
        }
        boolean on = Settings.aura(this);
        String sig = Background.signature(this);
        auraApplied = on;
        bgSig = sig;
        if (backdrop != null) {
            backdrop.stop();
            backdrop = null;
        }
        if (!on && sig.isEmpty()) {
            getWindow().setBackgroundDrawable(new ColorDrawable(Ui.BG));
            getWindow().setStatusBarColor(Ui.BG);
            getWindow().setNavigationBarColor(navBarColor());
        } else {
            backdrop = new AppBackdrop(this);
            getWindow().setBackgroundDrawable(backdrop);
            // 图片或光晕铺到状态栏后面
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarColor(navBarColor());
        }
    }

    /** Android 8.0 以下没有浅色导航栏图标，宁可保持深色导航栏 */
    private int navBarColor() {
        if (Settings.light(this) && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return 0xFF1B2432;
        }
        return Ui.BG;
    }

    /** 浅色界面用深色状态栏/导航栏图标；扫码页强制保持深色相机界面 */
    private void applySystemBars() {
        int flags = 0;
        if (!forceDarkChrome() && Settings.light(this)) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        }
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    /** 相机扫码页需要黑底白字，不能被浅色主题翻成白底 */
    protected boolean forceDarkChrome() {
        return false;
    }

    /** 设置页切换光感、透明度、模糊或换背景后调用：底色和所有玻璃卡片立即跟着变 */
    protected void refreshBackdrop() {
        if (auraApplied != Settings.aura(this) || !bgSig.equals(Background.signature(this))) {
            setupBackdrop();
        }
        invalidateTree(getWindow().getDecorView());
        if (backdrop != null) {
            // 只在页面已经挂到窗口后启动：onCreate 阶段窗口背景还没拿到回调，scheduleSelf 会丢
            backdrop.start();
        }
    }

    private static void invalidateTree(View v) {
        if (v == null) {
            return;
        }
        v.invalidate();
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                invalidateTree(g.getChildAt(i));
            }
        }
    }

    /** 后台传输通知在 Android 13 及以上需要运行时权限；拒绝也不阻断任务，只是不显示通知。 */
    protected boolean notificationAllowed() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    protected void ensureNotificationPermission() {
        if (!notificationAllowed()) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Settings.light(this) != lightApplied) {
            // 从设置页返回时，整页按新主题重建，避免旧控件保留深色配色
            recreate();
            return;
        }
        applySystemBars();
        refreshBackdrop();
    }

    @Override
    protected void onPause() {
        if (backdrop != null) {
            backdrop.stop();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (backdrop != null) {
            backdrop.stop();
        }
        super.onDestroy();
    }
}
