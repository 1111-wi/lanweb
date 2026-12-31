package cn.lanweb.server;

/** 首次启动时自动创建的默认欢迎站点（纯内联样式，不依赖外部资源）。 */
final class SampleSite {
    private SampleSite() {
    }

    static final String INDEX_HTML = "<!doctype html>\n"
            + "<html lang=\"zh-CN\"><head><meta charset=\"utf-8\">\n"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n"
            + "<title>欢迎使用局域网文件服务</title>\n"
            + "<style>\n"
            + "*{box-sizing:border-box}\n"
            + "body{margin:0;min-height:100vh;padding:42px 20px;color:#e8ecf5;\n"
            + "font-family:-apple-system,'Segoe UI','Microsoft YaHei',sans-serif;\n"
            + "background:radial-gradient(1100px 620px at 15% 0%,#1d2a4d 0%,#0d1018 56%,#090a10 100%)}\n"
            + ".wrap{max-width:760px;margin:0 auto}\n"
            + ".badge{display:inline-flex;align-items:center;gap:8px;padding:7px 13px;border-radius:999px;\n"
            + "background:rgba(52,199,123,.12);border:1px solid rgba(52,199,123,.28);color:#7fe0aa;font-size:12px;font-weight:600}\n"
            + ".dot{width:8px;height:8px;border-radius:50%;background:#34c77b;box-shadow:0 0 12px #34c77b}\n"
            + "h1{font-size:30px;line-height:1.3;margin:18px 0 10px;letter-spacing:.5px}\n"
            + ".lead{color:#9aa5ba;font-size:14px;line-height:1.8;margin:0 0 26px}\n"
            + ".grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(210px,1fr));gap:12px}\n"
            + ".card{background:rgba(255,255,255,.045);border:1px solid rgba(255,255,255,.09);border-radius:18px;padding:18px 18px 16px}\n"
            + ".ico{width:40px;height:40px;border-radius:12px;display:flex;align-items:center;justify-content:center;\n"
            + "background:rgba(72,128,255,.16);color:#8fb0ff;font-size:19px;margin-bottom:12px}\n"
            + ".card b{display:block;font-size:14px;margin-bottom:6px}\n"
            + ".card span{color:#8b94aa;font-size:12.5px;line-height:1.7;display:block}\n"
            + ".tip{margin-top:22px;padding:14px 16px;border-radius:14px;background:rgba(72,128,255,.10);\n"
            + "border:1px solid rgba(72,128,255,.22);color:#b9c8ec;font-size:12.5px;line-height:1.75}\n"
            + ".foot{margin-top:28px;color:#5d6579;font-size:12px;text-align:center}\n"
            + "</style></head>\n"
            + "<body><div class=\"wrap\">\n"
            + "  <div class=\"badge\"><span class=\"dot\"></span>服务运行中 · Android 服务端</div>\n"
            + "  <h1>局域网文件服务</h1>\n"
            + "  <p class=\"lead\">这是首次启动自动生成的欢迎站点。现在手机、平板或电脑和这台设备连在同一个 Wi-Fi 下，就能通过浏览器打开这个页面、浏览目录并上传文件。</p>\n"
            + "  <div class=\"grid\">\n"
            + "    <div class=\"card\"><div class=\"ico\">▤</div><b>发布自己的站点</b><span>在 App 的「发布站点」里添加单个 HTML 文件或整个文件夹，最多 8 个站点，运行中的服务会自动重启生效。</span></div>\n"
            + "    <div class=\"card\"><div class=\"ico\">⬆</div><b>接收手机上传</b><span>开启「允许上传」后，页面右下角会出现上传入口，支持多选、文件夹层级保留与 2 GB 大文件。</span></div>\n"
            + "    <div class=\"card\"><div class=\"ico\">◎</div><b>扫码直达</b><span>在 App 概览页展示二维码，同一 Wi-Fi 下的手机扫码即可打开；开启访问口令时二维码会带上令牌。</span></div>\n"
            + "  </div>\n"
            + "  <div class=\"tip\">想替换这个页面？把 App 的「接收文件」或「站点 / 欢迎 / index.html」替换成自己的内容，或者在「发布站点」里添加新的 HTML / 文件夹即可。</div>\n"
            + "  <p class=\"foot\">由「局域网文件服务」提供 · 仅限本地网络访问</p>\n"
            + "</div></body></html>";
}