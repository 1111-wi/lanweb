package cn.lanweb.mobile;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 首页：扫码 / 手动连接 / 最近连接 */
public class ConnectActivity extends BaseActivity {
    private static final int REQ_SCAN = 41;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private LinearLayout recentBox;
    private EditText addrInput;
    private EditText pinInput;
    private AppLoading busy;
    private TextView dlBtn;
    private int lastActive = 0;

    private final Runnable dlWatch = new Runnable() {
        @Override
        public void run() {
            updateDlBadge();
            int act = Downloads.get(ConnectActivity.this).activeCount()
                    + Uploads.get(ConnectActivity.this).activeCount();
            if (lastActive > 0 && act == 0 && Settings.doneToast(ConnectActivity.this)) {
                toast("传输任务已全部结束");
            }
            lastActive = act;
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
        if (b != null) {
            addrInput.setText(b.getString("connect_addr", ""));
            pinInput.setText(b.getString("connect_pin", ""));
        } else {
            handleShareIntent(getIntent());
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    /** 系统分享进来的文件 / 图片：直接上传到最近一次连接的服务端并打开传输任务页。 */
    private void handleShareIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            return;
        }
        java.util.ArrayList<android.net.Uri> uris = new java.util.ArrayList<>();
        if (Intent.ACTION_SEND.equals(action)) {
            android.net.Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) {
                uris.add(u);
            }
        } else {
            java.util.ArrayList<android.net.Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) {
                uris.addAll(list);
            }
        }
        intent.removeExtra(Intent.EXTRA_STREAM);
        intent.setAction(Intent.ACTION_MAIN);
        if (uris.isEmpty()) {
            return;
        }
        List<Cfg> recent = Recent.load(this);
        if (recent.isEmpty()) {
            toast("还没有连接过服务端，请先扫码或手动连接一次");
            return;
        }
        Cfg cfg = recent.get(0);
        Uploads up = Uploads.get(this);
        java.util.List<Uploads.Job> batch = new java.util.ArrayList<>();
        for (android.net.Uri uri : uris) {
            String name = shareDisplayName(uri);
            long size = shareSize(uri);
            batch.add(up.newUriJob(uri, name, size, name));
        }
        up.enqueue(cfg, batch);
        toast("已添加到上传队列：" + cfg.kindName() + " " + cfg.host + "，共 " + batch.size() + " 个文件");
        Intent i = new Intent(this, DownloadsActivity.class);
        i.putExtra("mode", "upload");
        startActivity(i);
    }

    private String shareDisplayName(android.net.Uri uri) {
        String name = null;
        android.database.Cursor c = null;
        try {
            c = getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    name = c.getString(idx);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Exception ignored) {
                }
            }
        }
        if (name == null || name.trim().isEmpty()) {
            name = uri.getLastPathSegment();
        }
        if (name == null || name.trim().isEmpty()) {
            name = "shared_file";
        }
        int slash = name.lastIndexOf('/');
        return slash >= 0 ? name.substring(slash + 1) : name;
    }

    private long shareSize(android.net.Uri uri) {
        android.database.Cursor c = null;
        try {
            c = getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) {
                    return c.getLong(idx);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Exception ignored) {
                }
            }
        }
        return -1;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (addrInput != null) {
            out.putString("connect_addr", addrInput.getText().toString());
        }
        if (pinInput != null) {
            out.putString("connect_pin", pinInput.getText().toString());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderRecent();
        updateDlBadge();
        lastActive = Downloads.get(this).activeCount() + Uploads.get(this).activeCount();
        main.postDelayed(dlWatch, 1200);
    }

    @Override
    protected void onPause() {
        main.removeCallbacks(dlWatch);
        super.onPause();
    }

    private void updateDlBadge() {
        if (dlBtn == null) {
            return;
        }
        int n = Downloads.get(this).activeCount() + Uploads.get(this).activeCount();
        dlBtn.setText(n > 0 ? "⬇" + n : "⬇");
        dlBtn.setTextColor(n > 0 ? Ui.ACCENT : Ui.SUB);
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        if (busy != null && busy.isShowing()) {
            busy.dismiss();
        }
        super.onDestroy();
    }

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Ui.bg(this));
        sv.setFillViewport(true);

        LinearLayout root = Ui.column(this);
        int p = Ui.dp(this, 20);
        root.setPadding(p, Ui.dp(this, 28), p, Ui.dp(this, 28));
        sv.addView(root, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 标题：左上角大图标点击弹出服务端 / 客户端选项菜单
        LinearLayout brandRow = Ui.row(this);
        ImageView modeIcon = ModeSwitch.appIcon(this, false);
        LinearLayout.LayoutParams ilp = Ui.lp(Ui.dp(this, 42), Ui.dp(this, 42));
        ilp.rightMargin = Ui.dp(this, 10);
        brandRow.addView(modeIcon, ilp);
        TextView title = Ui.text(this, "局域网文件服务", 23, Ui.TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        brandRow.addView(title, tp);

        // 右上角：下载任务 + 设置（圆角胶囊）
        dlBtn = Ui.pill(this, "⬇", Ui.CARD2, Ui.SUB, 14);
        dlBtn.setBackground(Ui.ripple(this, Ui.roundStroke(this, Ui.CARD2, 14, Ui.LINE, 1)));
        dlBtn.setGravity(Gravity.CENTER);
        dlBtn.setPadding(0, 0, 0, 0);
        dlBtn.setMinWidth(Ui.dp(this, 36));
        dlBtn.setOnClickListener(v -> {
            Intent i = new Intent(this, DownloadsActivity.class);
            if (Downloads.get(this).activeCount() == 0 && Uploads.get(this).activeCount() > 0) {
                i.putExtra("mode", "upload");
            }
            startActivity(i);
        });
        LinearLayout.LayoutParams dlp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 31));
        dlp.rightMargin = Ui.dp(this, 6);
        brandRow.addView(dlBtn, dlp);

        TextView setBtn = Ui.pill(this, "⚙", Ui.CARD2, Ui.SUB, 14);
        setBtn.setBackground(Ui.ripple(this, Ui.roundStroke(this, Ui.CARD2, 14, Ui.LINE, 1)));
        setBtn.setGravity(Gravity.CENTER);
        setBtn.setPadding(0, 0, 0, 0);
        setBtn.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        brandRow.addView(setBtn, Ui.lp(Ui.dp(this, 36), Ui.dp(this, 31)));

        root.addView(brandRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView sub = Ui.text(this, "客户端 · 扫码连接设备，点左上角图标选择模式", 13, Ui.SUB, false);
        sub.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), 0, 0);
        root.addView(sub);

        // 扫码卡片
        LinearLayout scanCard = Ui.column(this);
        scanCard.setBackground(Ui.roundStroke(this, Ui.CARD, 18, Ui.LINE, 1));
        int cp = Ui.dp(this, 18);
        scanCard.setPadding(cp, cp, cp, cp);
        LinearLayout.LayoutParams scp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scp.topMargin = Ui.dp(this, 22);

        Button scanBtn = new Button(this);
        scanBtn.setText("扫描电脑或安卓设备上的二维码");
        scanBtn.setTextSize(16);
        scanBtn.setAllCaps(false);
        scanBtn.setTextColor(0xFFFFFFFF);
        scanBtn.setTypeface(Typeface.DEFAULT_BOLD);
        scanBtn.setBackground(Ui.ripple(this, Ui.gradient(this, 0xFF5B8CFF, 0xFF3C6BF0, 16)));
        scanBtn.setOnClickListener(v -> startActivityForResult(new Intent(this, ScanActivity.class), REQ_SCAN));
        scanCard.addView(scanBtn, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 54)));

        TextView scanHint = Ui.text(this, "在服务端点「二维码」，手机对准即可自动连上", 12, Ui.DIM, false);
        scanHint.setGravity(Gravity.CENTER);
        scanHint.setPadding(0, Ui.dp(this, 12), 0, 0);
        scanCard.addView(scanHint);

        TextView lanBtn = Ui.text(this, "🔍 扫描同一 Wi-Fi 下的电脑 / 安卓设备", 13.5f, Ui.TEXT, false);
        lanBtn.setGravity(Gravity.CENTER);
        lanBtn.setBackground(Ui.ripple(this, Ui.roundStroke(this, Ui.CARD2, 12, Ui.LINE, 1)));
        lanBtn.setOnClickListener(v -> scanLan());
        LinearLayout.LayoutParams lbp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 44));
        lbp.topMargin = Ui.dp(this, 12);
        scanCard.addView(lanBtn, lbp);

        // 手动连接
        LinearLayout manualCard = Ui.column(this);
        manualCard.setBackground(Ui.roundStroke(this, Ui.CARD, 18, Ui.LINE, 1));
        manualCard.setPadding(cp, cp, cp, cp);
        LinearLayout.LayoutParams mcp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mcp.topMargin = Ui.dp(this, 16);

        TextView manualTitle = Ui.text(this, "手动连接", 14, Ui.TEXT, true);
        manualCard.addView(manualTitle);

        addrInput = new EditText(this);
        addrInput.setHint("服务端地址，如 192.168.1.5:8897");
        addrInput.setHintTextColor(Ui.DIM);
        addrInput.setTextColor(Ui.TEXT);
        addrInput.setTextSize(14);
        addrInput.setSingleLine(true);
        addrInput.setBackground(Ui.roundStroke(this, Ui.CARD2, 12, Ui.LINE, 1));
        addrInput.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        LinearLayout.LayoutParams ap = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ap.topMargin = Ui.dp(this, 12);
        manualCard.addView(addrInput, ap);

        pinInput = new EditText(this);
        pinInput.setHint("访问口令，没开就留空");
        pinInput.setHintTextColor(Ui.DIM);
        pinInput.setTextColor(Ui.TEXT);
        pinInput.setTextSize(14);
        pinInput.setSingleLine(true);
        pinInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        pinInput.setBackground(Ui.roundStroke(this, Ui.CARD2, 12, Ui.LINE, 1));
        pinInput.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        LinearLayout.LayoutParams pp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.topMargin = Ui.dp(this, 10);
        manualCard.addView(pinInput, pp);

        Button connBtn = new Button(this);
        connBtn.setText("连接");
        connBtn.setTextSize(15);
        connBtn.setAllCaps(false);
        connBtn.setTextColor(Ui.TEXT);
        connBtn.setBackground(Ui.ripple(this, Ui.roundStroke(this, Ui.CARD2, 12, Ui.LINE, 1)));
        connBtn.setOnClickListener(v -> doManual());
        LinearLayout.LayoutParams cbp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 46));
        cbp.topMargin = Ui.dp(this, 14);
        manualCard.addView(connBtn, cbp);

        // 最近连接
        LinearLayout recentHead = Ui.row(this);
        LinearLayout.LayoutParams rhp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rhp.topMargin = Ui.dp(this, 24);

        TextView recentTitle = Ui.text(this, "最近连接", 13, Ui.SUB, false);
        recentHead.addView(recentTitle, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView clearBtn = Ui.text(this, "清空", 13, Ui.DIM, false);
        clearBtn.setOnClickListener(v -> {
            Recent.clear(this);
            renderRecent();
        });
        recentHead.addView(clearBtn);

        recentBox = Ui.column(this);

        TextView foot = Ui.text(this, "手机与服务端需连同一个 Wi-Fi", 11.5f, Ui.DIM, false);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams fp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fp.topMargin = Ui.dp(this, 26);

        if (getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            // 横屏 / 平板：左侧扫码卡片，右侧手动连接与最近连接并排显示
            LinearLayout cols = Ui.row(this);
            cols.setGravity(Gravity.TOP);
            LinearLayout leftCol = Ui.column(this);
            leftCol.addView(scanCard, scp);
            cols.addView(leftCol, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            LinearLayout rightCol = Ui.column(this);
            rightCol.addView(manualCard, mcp);
            rightCol.addView(recentHead, rhp);
            rightCol.addView(recentBox, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            rightCol.addView(foot, fp);
            LinearLayout.LayoutParams rlp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            rlp.leftMargin = Ui.dp(this, 16);
            cols.addView(rightCol, rlp);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.topMargin = Ui.dp(this, 6);
            root.addView(cols, clp);
        } else {
            root.addView(scanCard, scp);
            root.addView(manualCard, mcp);
            root.addView(recentHead, rhp);
            root.addView(recentBox, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(foot, fp);
        }

        renderRecent();
        setContentView(sv);
    }

    private void renderRecent() {
        if (recentBox == null) {
            return;
        }
        recentBox.removeAllViews();
        List<Cfg> list = Recent.load(this);
        if (list.isEmpty()) {
            TextView empty = Ui.text(this, "还没有连接记录", 12.5f, Ui.DIM, false);
            empty.setPadding(0, Ui.dp(this, 12), 0, 0);
            recentBox.addView(empty);
            return;
        }
        for (Cfg cfg : list) {
            LinearLayout item = Ui.row(this);
            item.setBackground(Ui.ripple(this, Ui.round(this, Ui.CARD, 14)));
            int ip = Ui.dp(this, 14);
            item.setPadding(ip, ip, ip, ip);
            LinearLayout.LayoutParams ilp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.topMargin = Ui.dp(this, 10);
            recentBox.addView(item, ilp);

            TextView icon = Ui.text(this, cfg.kindIcon(), 20, Ui.ACCENT, false);
            icon.setGravity(Gravity.CENTER);
            item.addView(icon, Ui.lp(Ui.dp(this, 34), ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout col = Ui.column(this);
            item.addView(col, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            col.addView(Ui.text(this, cfg.label, 14.5f, Ui.TEXT, true));
            String metaLine = cfg.display() + (cfg.pin.isEmpty() ? "" : " · 需口令");
            col.addView(Ui.text(this, metaLine, 11.5f, Ui.DIM, false));

            TextView arrow = Ui.text(this, "›", 22, Ui.DIM, false);
            item.addView(arrow);

            item.setOnClickListener(v -> connect(cfg, false));
        }
    }

    private void scanLan() {
        if (!Settings.onWifi(this)) {
            toast("先连上和服务端同一个 Wi-Fi");
            return;
        }
        if (busy != null && busy.isShowing()) {
            return;
        }
        showBusy("正在搜索局域网里的电脑与安卓设备…");
        LanScan.scanWithProgress(this, text -> {
            if (busy != null && busy.isShowing()) {
                busy.setMessage(text);
            }
        }, servers -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            hideBusy();
            boolean cached = false;
            if (servers == null || servers.isEmpty()) {
                servers = LanScan.loadCache(this);
                cached = !servers.isEmpty();
            }
            if (servers.isEmpty()) {
                AppDialog.confirm(this, "没有发现设备",
                        "请确认手机和电脑或安卓设备连的是同一个 Wi-Fi，电脑服务端或安卓服务端已经启动。"
                                + "也可以关掉这个窗口，在下面手动输入服务端地址。",
                        "手动输入", "重新扫描", this::scanLan).show();
                return;
            }
            // 按「电脑 / 安卓设备」分组：安卓设备 0，电脑 1？按需求先电脑后安卓，再按延迟升序
            java.util.List<LanScan.Server> ordered = new java.util.ArrayList<>(servers);
            java.util.Collections.sort(ordered, (a, b) -> {
                int ga = a.cfg.isAndroid() ? 1 : 0;
                int gb = b.cfg.isAndroid() ? 1 : 0;
                if (ga != gb) {
                    return ga - gb;
                }
                long ra = a.rttMs <= 0 ? 99999 : a.rttMs;
                long rb = b.rttMs <= 0 ? 99999 : b.rttMs;
                return Long.compare(ra, rb);
            });
            String[] titles = new String[ordered.size()];
            String[] subs = new String[ordered.size()];
            for (int i = 0; i < ordered.size(); i++) {
                LanScan.Server s = ordered.get(i);
                String group = s.cfg.isAndroid() ? "📱 安卓设备" : "🖥 电脑";
                titles[i] = group + " · " + s.cfg.label;
                String ver = s.version.isEmpty() ? "需要访问口令" : "v" + s.version;
                String latency = s.rttMs > 0 ? ("延迟 " + s.rttMs + " ms") : "延迟未知";
                String way = s.via.isEmpty() ? "" : " · " + s.via;
                subs[i] = s.cfg.host + ":" + s.cfg.port + " · " + ver + " · " + latency + way;
            }
            AppDialog.list(this, (cached ? "上次发现 " : "发现 ") + ordered.size() + " 个服务端",
                    titles, subs, which -> connect(ordered.get(which).cfg, false)).show();
        });
    }

    private static boolean versionTooOld(String version, String platform) {
        if (version == null || version.isEmpty()) {
            return false;
        }
        int[] v = parseVer(version);
        int[] min = Cfg.PLATFORM_ANDROID.equalsIgnoreCase(platform) ? new int[]{1, 4, 0} : new int[]{2, 2, 0};
        for (int i = 0; i < 3; i++) {
            if (v[i] != min[i]) {
                return v[i] < min[i];
            }
        }
        return false;
    }

    private static int[] parseVer(String s) {
        int[] out = new int[]{0, 0, 0};
        try {
            String clean = s.trim();
            if (clean.startsWith("v") || clean.startsWith("V")) {
                clean = clean.substring(1);
            }
            int cut = clean.indexOf('-');
            if (cut >= 0) {
                clean = clean.substring(0, cut);
            }
            String[] parts = clean.split("\\.");
            for (int i = 0; i < 3 && i < parts.length; i++) {
                out[i] = Integer.parseInt(parts[i]);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private void doManual() {
        String raw = addrInput.getText().toString().trim();
        if (raw.isEmpty()) {
            toast("先填服务端地址，或直接扫码");
            return;
        }
        Cfg cfg = Cfg.parse(raw);
        if (cfg == null) {
            toast("地址格式不对，试试 192.168.1.5:8897");
            return;
        }
        String pin = pinInput.getText().toString().trim();
        if (!pin.isEmpty()) {
            cfg.pin = pin;
        }
        connect(cfg, false);
    }

    private void connect(Cfg cfg, boolean retried) {
        showBusy("正在连接 " + cfg.display());
        worker.execute(() -> {
            try {
                JSONObject info = Http.getJson(cfg, "/__api/info");
                String ver = info.optString("version", "");
                if (info.optString("app", "").isEmpty()) {
                    throw new Http.ApiException(0, "old_version");
                }
                String platform = info.optString("platform", "");
                cfg.platform = platform;
                cfg.label = Cfg.labelFor(cfg.host, platform);
                Recent.add(this, cfg);
                final boolean old = versionTooOld(ver, platform);
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    hideBusy();
                    renderRecent();
                    if (old) {
                        String need = Cfg.PLATFORM_ANDROID.equalsIgnoreCase(platform) ? "v1.4.0" : "v2.2.0";
                        AppDialog.confirm(this, "服务端版本过旧",
                                "当前服务端是 v" + ver + "，建议升级到 " + need
                                        + " 及以上，否则文件管理、续传等新功能无法使用。",
                                "取消", "仍然连接", () -> openBrowse(cfg, ver)).show();
                    } else {
                        openBrowse(cfg, ver);
                    }
                });            } catch (Http.ApiException e) {
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    hideBusy();
                    if (e.status == 401) {
                        askPin(cfg);
                    } else if ("old_version".equals(e.code)) {
                        AppDialog.confirm(this, "服务端版本过旧",
                                "对方服务端不是新版局域网文件服务，建议升级到 v1.4.0（安卓服务端）或 v2.2.0（Windows 服务端）以上。",
                                "取消", "重试", () -> connect(cfg, false)).show();
                    } else {
                        AppDialog.confirm(this, "连接被拒绝",
                                "服务端返回错误：" + e.code + "（可能是版本不匹配或服务端拒绝访问）",
                                "取消", "重试", () -> connect(cfg, false)).show();
                    }
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    hideBusy();
                    String reason;
                    if (e instanceof java.net.SocketTimeoutException) {
                        reason = "连接超时：服务端未启动、防火墙拦截，或两台设备不在同一 Wi-Fi";
                    } else if (e instanceof java.net.ConnectException) {
                        reason = "连接被拒绝：服务端未启动，或地址 / 端口不对";
                    } else if (e instanceof java.net.UnknownHostException) {
                        reason = "找不到这个地址，请检查 IP 是否写对";
                    } else {
                        reason = "网络错误：" + msgOf(e);
                    }
                    AppDialog.confirm(this, "连接失败", reason, "取消", "重试",
                            () -> connect(cfg, false)).show();
                });
            }
        });
    }

    private void openBrowse(Cfg cfg, String version) {
        Intent i = new Intent(this, BrowseActivity.class);
        i.putExtra("host", cfg.host);
        i.putExtra("port", cfg.port);
        i.putExtra("pin", cfg.pin);
        i.putExtra("label", cfg.label);
        i.putExtra("version", version);
        startActivity(i);
    }

    private void askPin(final Cfg cfg) {
        AppDialog.input(this, "需要访问口令", "在服务端的「局域网文件服务」里可以看到本次口令（电脑看窗口，安卓设备看概览页）",
                "6 位口令", InputType.TYPE_CLASS_NUMBER, "连接", v -> {
                    if (v.isEmpty()) {
                        toast("口令不能为空");
                        return false;
                    }
                    Cfg next = new Cfg(cfg.host, cfg.port, v, cfg.label, cfg.platform);
                    connect(next, true);
                    return true;
                }).show();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_SCAN && res == RESULT_OK && data != null) {
            String text = data.getStringExtra("text");
            Cfg cfg = Cfg.parse(text);
            if (cfg == null) {
                toast("这个二维码不是局域网文件服务生成的");
                return;
            }
            connect(cfg, false);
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

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    static String msgOf(Exception e) {
        String m = e.getMessage();
        if (m == null || m.isEmpty()) {
            return e.getClass().getSimpleName();
        }
        return m;
    }
}
