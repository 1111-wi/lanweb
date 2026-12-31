package cn.lanweb.mobile;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import android.widget.ImageView;
import android.widget.PopupMenu;

import cn.lanweb.app.R;

/** 统一端模式切换：点击左上角「局域网文件服务」大图标弹出选项菜单（服务端 / 客户端）。 */
public final class ModeSwitch {
    private static final int ITEM_SERVER = 1;
    private static final int ITEM_CLIENT = 2;

    private ModeSwitch() {
    }

    /** 切换到客户端首页（清空任务栈，服务端/客户端的前台服务不受影响）。 */
    public static void toClient(Activity a) {
        Intent i = new Intent(a, ConnectActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        a.startActivity(i);
    }

    /** 把系统分享意图转交给客户端上传流程。 */
    public static void toClientShare(Activity a, Intent share) {
        Intent i = new Intent(share);
        i.setClass(a, ConnectActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        a.startActivity(i);
    }

    /** 切换到服务端主界面。 */
    public static void toServer(Activity a) {
        toServer(a, 0);
    }

    /** 切换到服务端并直接打开「设置」标签页。 */
    public static void toServerSettings(Activity a) {
        toServer(a, 2);
    }

    private static void toServer(Activity a, int tab) {
        Intent i = new Intent(a, cn.lanweb.server.MainActivity.class);
        if (tab > 0) {
            i.putExtra("lanweb_start_tab", tab);
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        a.startActivity(i);
    }

    /** 切换到客户端设置页（返回键回到客户端首页）。 */
    public static void toClientSettings(Activity a) {
        Intent home = new Intent(a, ConnectActivity.class);
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        Intent settings = new Intent(a, SettingsActivity.class);
        a.startActivities(new Intent[]{home, settings});
    }

    /** 弹出模式选项菜单：显示当前模式，选择另一项后才真正切换。 */
    public static void showModeMenu(Activity a, View anchor, boolean currentIsServer) {
        if (a.isFinishing() || a.isDestroyed()) {
            return;
        }
        PopupMenu menu = new PopupMenu(a, anchor);
        menu.getMenu().add(0, ITEM_SERVER, 0, "服务端").setCheckable(true).setChecked(currentIsServer);
        menu.getMenu().add(0, ITEM_CLIENT, 1, "客户端").setCheckable(true).setChecked(!currentIsServer);
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == ITEM_SERVER) {
                if (!currentIsServer) {
                    toServer(a);
                }
                return true;
            }
            if (item.getItemId() == ITEM_CLIENT) {
                if (currentIsServer) {
                    toClient(a);
                }
                return true;
            }
            return false;
        });
        menu.show();
    }

    /** 统一的左上角大图标：显示应用图标，点击弹出服务端 / 客户端选项菜单。 */
    public static ImageView appIcon(Activity a, boolean currentIsServer) {
        ImageView iv = new ImageView(a);
        iv.setImageResource(R.mipmap.ic_launcher);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setContentDescription("点击选择服务端或客户端");
        iv.setBackground(Ui.rippleOnly());
        iv.setClickable(true);
        iv.setFocusable(true);
        iv.setOnClickListener(v -> showModeMenu(a, v, currentIsServer));
        return iv;
    }
}
