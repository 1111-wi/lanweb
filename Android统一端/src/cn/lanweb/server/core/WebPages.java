package cn.lanweb.server.core;


import cn.lanweb.app.R;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Web 页面模板：目录页、站点导航、上传页、口令页与错误页，风格与 Windows 服务端一致。 */
final class WebPages {
    private WebPages() {
    }

    static final class Row {
        final String name;
        final boolean dir;
        final long size;

        Row(String name, boolean dir, long size) {
            this.name = name;
            this.dir = dir;
            this.size = size;
        }
    }

    static final class MountInfo {
        final String id;
        final String name;
        final String rootPath;

        MountInfo(String id, String name, String rootPath) {
            this.id = id;
            this.name = name;
            this.rootPath = rootPath;
        }
    }

    static String htmlEscape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String jsQuote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\':
                    sb.append("\\\\");
                    break;
                case '"':
                    sb.append("\\\"");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /** 与 Windows 服务端一致的 URL 路径编码：保留字母数字与 - _ . ~ /，其余按 UTF-8 百分号编码。 */
    static String urlSegment(String s) {
        StringBuilder out = new StringBuilder();
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        for (byte raw : bytes) {
            int b = raw & 0xFF;
            if (b == ' ') {
                out.append("%20");
            } else if (b == '#') {
                out.append("%23");
            } else if (b == '?') {
                out.append("%3F");
            } else if (b == '%') {
                out.append("%25");
            } else if (b == '&') {
                out.append("%26");
            } else if (b == '+') {
                out.append("%2B");
            } else if ((b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9')
                    || b == '-' || b == '_' || b == '.' || b == '~') {
                out.append((char) b);
            } else {
                out.append(String.format("%%%02X", b));
            }
        }
        return out.toString();
    }

    static String joinUrl(String prefix, String rel, String name, boolean isDir) {
        StringBuilder url = new StringBuilder();
        appendSegments(url, prefix);
        appendSegments(url, rel);
        appendSegments(url, name);
        if (url.length() == 0) {
            url.append('/');
        }
        if (isDir && !(url.length() > 0 && url.charAt(url.length() - 1) == '/')) {
            url.append('/');
        }
        return url.toString();
    }

    private static void appendSegments(StringBuilder url, String path) {
        if (path == null || path.isEmpty()) {
            return;
        }
        for (String seg : path.split("/", -1)) {
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            url.append('/').append(urlSegment(seg));
        }
    }

    private static String pageShell(String title, String body) {
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">\n"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>" + htmlEscape(title) + "</title>\n"
                + "<style>\n"
                + "*{box-sizing:border-box}\n"
                + "body{margin:0;min-height:100vh;background:radial-gradient(1200px 600px at 10% 0%,#1d2745 0%,#0d1018 55%,#090a10 100%);\n"
                + "color:#e8ecf5;font-family:-apple-system,\"Segoe UI\",\"Microsoft YaHei\",sans-serif;padding:38px 20px}\n"
                + ".wrap{max-width:860px;margin:0 auto}\n"
                + ".head{display:flex;align-items:center;gap:14px;margin-bottom:8px}\n"
                + ".dot{width:10px;height:10px;border-radius:50%;background:#34c77b;box-shadow:0 0 12px #34c77b}\n"
                + "h1{font-size:20px;margin:0;font-weight:600;letter-spacing:.5px}\n"
                + ".sub{color:#8b94aa;font-size:13px;margin:0 0 24px 24px}\n"
                + ".list{background:rgba(255,255,255,.035);border:1px solid rgba(255,255,255,.08);border-radius:16px;overflow:hidden;backdrop-filter:blur(8px)}\n"
                + ".row{display:flex;align-items:center;gap:12px;padding:15px 20px;text-decoration:none;color:#e8ecf5;\n"
                + "border-bottom:1px solid rgba(255,255,255,.05);transition:background .18s}\n"
                + ".row:last-child{border-bottom:none}\n"
                + ".row:hover{background:rgba(72,128,255,.14)}\n"
                + ".ico{font-size:18px;width:22px;text-align:center}\n"
                + ".name{flex:1;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}\n"
                + ".size{color:#7c869c;font-size:12px}\n"
                + ".foot{margin-top:18px;color:#5d6579;font-size:12px;text-align:center}\n"
                + ".cards{display:grid;gap:12px}\n"
                + ".card{background:rgba(255,255,255,.04);border:1px solid rgba(255,255,255,.08);border-radius:16px;padding:18px 20px;\n"
                + "text-decoration:none;color:#e8ecf5;display:flex;align-items:center;justify-content:space-between;gap:12px}\n"
                + ".card:hover{border-color:#4880ff;background:rgba(72,128,255,.1)}\n"
                + ".card b{font-size:15px}\n"
                + ".card span{color:#8b94aa;font-size:12px;word-break:break-all}\n"
                + ".tag{color:#4880ff;font-size:12px;white-space:nowrap}\n"
                + "</style></head><body><div class=\"wrap\">" + body + "\n"
                + "<p class=\"foot\">由「局域网文件服务」提供 · 仅限本地网络访问</p></div></body></html>";
    }

    static String uploadFab() {
        return "<a id=\"lan-upload-fab\" href=\"/__upload\" style=\"position:fixed;right:16px;bottom:16px;z-index:2147483647;display:flex;align-items:center;gap:6px;padding:11px 18px;border-radius:999px;background:#4880ff;color:#fff;font:600 13px/1 -apple-system,'Segoe UI','Microsoft YaHei',sans-serif;text-decoration:none;box-shadow:0 6px 20px rgba(72,128,255,.45)\">⬆ 上传文件</a>";
    }

    static String dirListing(String prefix, String rel, List<Row> entries, boolean upload) {
        StringBuilder rows = new StringBuilder();
        if (upload) {
            rows.append("<a class=\"row\" href=\"/__upload\"><span class=\"ico\">⬆</span><span class=\"name\">上传文件到这台设备</span><span class=\"size\">去上传 ›</span></a>");
        }
        if (!rel.isEmpty()) {
            int cut = rel.lastIndexOf('/');
            String parent = cut >= 0 ? rel.substring(0, cut) : "";
            String href = joinUrl(prefix, parent, "", true);
            rows.append("<a class=\"row\" href=\"").append(href)
                    .append("\"><span class=\"ico\">↩</span><span class=\"name\">返回上一级</span></a>");
        }
        for (Row e : entries) {
            String icon = e.dir ? "📁" : "📄";
            String sizeTxt;
            if (e.dir) {
                sizeTxt = "文件夹";
            } else if (e.size >= 1024L * 1024L) {
                sizeTxt = String.format(java.util.Locale.US, "%.1f MB", e.size / 1048576.0);
            } else if (e.size >= 1024L) {
                sizeTxt = String.format(java.util.Locale.US, "%.0f KB", e.size / 1024.0);
            } else {
                sizeTxt = e.size + " B";
            }
            String href = joinUrl(prefix, rel, e.name, e.dir);
            rows.append("<a class=\"row\" href=\"").append(href).append("\"><span class=\"ico\">")
                    .append(icon).append("</span><span class=\"name\">").append(htmlEscape(e.name))
                    .append("</span><span class=\"size\">").append(sizeTxt).append("</span></a>");
        }
        String body = "<div class=\"head\"><div class=\"dot\"></div><h1>局域网文件服务</h1></div><p class=\"sub\">"
                + (rel.isEmpty() ? "根目录" : "/" + htmlEscape(rel))
                + "</p><div class=\"list\">" + rows + "</div>"
                + (upload ? uploadFab() : "");
        return pageShell("局域网文件服务", body);
    }

    static String landingPage(List<MountInfo> mounts, boolean upload) {
        StringBuilder cards = new StringBuilder();
        for (MountInfo m : mounts) {
            cards.append("<a class=\"card\" href=\"/").append(urlSegment(m.id)).append("/\"><div><b>")
                    .append(htmlEscape(m.name)).append("</b><br><span>").append(htmlEscape(m.rootPath))
                    .append("</span></div><div class=\"tag\">打开 ›</div></a>");
        }
        String uploadCard = upload
                ? "<a class=\"card\" href=\"/__upload\"><div><b>上传文件</b><br><span>手机把照片 / 作业传到这台设备</span></div><div class=\"tag\">去上传 ›</div></a>"
                : "";
        String body = "<div class=\"head\"><div class=\"dot\"></div><h1>局域网文件服务</h1></div><p class=\"sub\">共 "
                + mounts.size() + " 个站点</p><div class=\"cards\">" + cards + uploadCard + "</div>"
                + (upload ? uploadFab() : "");
        return pageShell("局域网文件服务", body);
    }

    static String uploadPageHtml() {
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">\n"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>上传文件</title>\n"
                + "<style>\n"
                + "*{box-sizing:border-box}\n"
                + "body{margin:0;min-height:100vh;background:radial-gradient(1000px 600px at 30% 0%,#1b2440,#0d1018 60%,#090a10);\n"
                + "color:#e8ecf5;font-family:-apple-system,\"Segoe UI\",\"Microsoft YaHei\",sans-serif;padding:30px 18px}\n"
                + ".wrap{max-width:620px;margin:0 auto}\n"
                + "h1{font-size:20px;margin:0 0 6px}p.sub{color:#8b94aa;font-size:13px;margin:0 0 22px}\n"
                + ".drop{border:1.5px dashed #3a4257;border-radius:18px;padding:46px 20px;text-align:center;background:rgba(255,255,255,.03);\n"
                + "transition:.2s;cursor:pointer}\n"
                + ".drop.hot{border-color:#4880ff;background:rgba(72,128,255,.12)}\n"
                + ".icon{font-size:34px;display:block;margin-bottom:10px}\n"
                + ".drop b{font-size:15px}.drop span{display:block;color:#8b94aa;font-size:12.5px;margin-top:6px}\n"
                + "input[type=file]{display:none}\n"
                + ".btn{margin-top:18px;width:100%;height:46px;border:0;border-radius:12px;background:#4880ff;color:#fff;font-size:15px;font-weight:600;display:none}\n"
                + ".list{margin-top:18px}\n"
                + ".item{display:flex;justify-content:space-between;background:rgba(255,255,255,.04);border:1px solid rgba(255,255,255,.07);\n"
                + "border-radius:12px;padding:12px 14px;margin-bottom:8px;font-size:13px}\n"
                + ".item .ok{color:#34c77b}.item .bad{color:#f0646e}\n"
                + ".foot{color:#5d6579;font-size:12px;text-align:center;margin-top:24px}\n"
                + "</style></head><body><div class=\"wrap\">\n"
                + "<h1>上传文件到这台设备</h1><p class=\"sub\">文件会保存到发布者指定的接收目录 · 单个文件最大 2 GB</p>\n"
                + "<div class=\"drop\" id=\"drop\"><span class=\"icon\">⬆</span>\n"
                + "<b>点这里选择文件</b><span>也可以把文件拖进来 · 支持多选</span></div>\n"
                + "<input type=\"file\" id=\"f\" multiple>\n"
                + "<button class=\"btn\" id=\"btn\" onclick=\"send()\">开始上传</button>\n"
                + "<div class=\"list\" id=\"list\"></div>\n"
                + "<p class=\"foot\">仅限同一局域网内使用</p>\n"
                + "<script>\n"
                + "var files=[];var drop=document.getElementById('drop');\n"
                + "var inp=document.getElementById('f');var btn=document.getElementById('btn');\n"
                + "drop.addEventListener('click',function(){inp.click();});\n"
                + "['dragenter','dragover'].forEach(function(t){drop.addEventListener(t,function(e){e.preventDefault();drop.classList.add('hot');});});\n"
                + "['dragleave','drop'].forEach(function(t){drop.addEventListener(t,function(e){e.preventDefault();drop.classList.remove('hot');});});\n"
                + "drop.addEventListener('drop',function(e){pick(e.dataTransfer.files);});\n"
                + "inp.addEventListener('change',function(){pick(inp.files);});\n"
                + "function pick(fs){ if(!fs||!fs.length) return; files=Array.prototype.slice.call(fs); btn.style.display='block';\n"
                + " drop.querySelector('b').textContent='已选择 '+files.length+' 个文件'; }\n"
                + "function send(){\n"
                + "  if(!files.length) return;\n"
                + "  var list=document.getElementById('list'); list.innerHTML='';\n"
                + "  btn.disabled=true;btn.textContent='上传中…';\n"
                + "  var done=0, failed=0;\n"
                + "  function addRow(name, ok, note){\n"
                + "    var row=document.createElement('div'); row.className='item';\n"
                + "    var a=document.createElement('span'); a.textContent=name;\n"
                + "    var b=document.createElement('span'); b.className=ok?'ok':'bad'; b.textContent=note;\n"
                + "    row.appendChild(a); row.appendChild(b); list.appendChild(row);\n"
                + "  }\n"
                + "  var i=0;\n"
                + "  function next(){\n"
                + "    if(i>=files.length){\n"
                + "      btn.textContent=failed?'重试':'上传完成';\n"
                + "      btn.disabled=false;\n"
                + "      if(!failed) btn.style.display='none';\n"
                + "      if(failed) addRow('', false, '失败 '+failed+' 个');\n"
                + "      return;\n"
                + "    }\n"
                + "    var f=files[i++];\n"
                + "    var rel=(f.webkitRelativePath&&f.webkitRelativePath.length)?f.webkitRelativePath:f.name;\n"
                + "    fetch('/__upload',{method:'POST',headers:{'Content-Type':f.type||'application/octet-stream','X-Lan-Rel-Path':encodeURIComponent(rel)},body:f})\n"
                + "      .then(function(r){return r.json().then(function(j){return {ok:r.ok,status:r.status,j:j};});})\n"
                + "      .then(function(x){\n"
                + "        if(!x.ok||!x.j||!x.j.ok) throw new Error((x.j&&x.j.error)||('HTTP '+x.status));\n"
                + "        done++; addRow((x.j.files&&x.j.files[0])||rel, true, '已保存');\n"
                + "        next();\n"
                + "      })\n"
                + "      .catch(function(e){failed++;addRow(rel,'失败',e&&e.message?e.message:'上传失败');next();});\n"
                + "  }\n"
                + "  next();\n"
                + "}\n"
                + "</script></div></body></html>";
    }

    static String loginPage(String loginPath, boolean expired, String pinLabel) {
        String msg = expired ? "口令已过期，请在设备端重新生成" : "请输入设备端显示的访问口令";
        String pinHint = pinLabel == null || pinLabel.isEmpty() ? "" : "本次口令有效期：" + pinLabel;
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">\n"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>需要访问口令</title>\n"
                + "<style>\n"
                + "*{box-sizing:border-box}body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;\n"
                + "background:radial-gradient(1000px 600px at 20% 0%,#1b2440 0%,#0e1119 55%,#090a10 100%);\n"
                + "font-family:-apple-system,\"Segoe UI\",\"Microsoft YaHei\",sans-serif;color:#e8ecf5;padding:24px}\n"
                + ".card{width:100%;max-width:380px;background:#181b26;border:1px solid #2c3142;border-radius:18px;padding:28px;\n"
                + "box-shadow:0 20px 50px rgba(0,0,0,.45)}\n"
                + ".brand{display:flex;align-items:center;gap:10px;margin-bottom:18px}\n"
                + ".dot{width:10px;height:10px;border-radius:50%;background:#4880ff;box-shadow:0 0 12px #4880ff}\n"
                + "h1{font-size:19px;margin:0;font-weight:600}\n"
                + "p{color:#8b94aa;font-size:13px;line-height:1.7;margin:0 0 18px}\n"
                + "input{width:100%;height:46px;border-radius:12px;border:1px solid #333a4e;background:#11141d;color:#e8ecf5;\n"
                + "font-size:20px;letter-spacing:4px;text-align:center;outline:none}\n"
                + "input:focus{border-color:#4880ff}\n"
                + "button{width:100%;height:44px;margin-top:12px;border:0;border-radius:12px;background:#4880ff;color:#fff;\n"
                + "font-size:15px;font-weight:600;cursor:pointer}\n"
                + "button:active{background:#3a6fe0}\n"
                + ".tip{color:#6d768c;font-size:11.5px;margin-top:14px;text-align:center}\n"
                + "</style></head><body>\n"
                + "<div class=\"card\">\n"
                + "<div class=\"brand\"><div class=\"dot\"></div><h1>需要访问口令</h1></div>\n"
                + "<p>" + htmlEscape(msg) + "<br><span style=\"color:#6d768c\">" + htmlEscape(pinHint) + "</span></p>\n"
                + "<input id=\"k\" inputmode=\"numeric\" autocomplete=\"one-time-code\" placeholder=\"● ● ● ● ● ●\" autofocus>\n"
                + "<button onclick=\"go()\">进入</button>\n"
                + "<p class=\"tip\">口令由设备端「局域网文件服务」生成</p>\n"
                + "</div>\n"
                + "<script>\n"
                + "function go(){\n"
                + "  var v=document.getElementById('k').value.trim();\n"
                + "  if(!v){return;}\n"
                + "  var base=" + jsQuote(loginPath) + ";\n"
                + "  location.href=base+(base.indexOf('?')>=0?'&':'?')+'k='+encodeURIComponent(v);\n"
                + "}\n"
                + "document.getElementById('k').addEventListener('keydown',function(e){if(e.key==='Enter')go();});\n"
                + "</script></body></html>";
    }

    static String errorPage(int code, String msg) {
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n"
                + "<title>" + code + "</title><style>body{margin:0;height:100vh;display:flex;align-items:center;justify-content:center;\n"
                + "background:#0f121c;color:#e8ecf5;font-family:-apple-system,\"Segoe UI\",\"Microsoft YaHei\",sans-serif}\n"
                + ".box{text-align:center}h1{font-size:64px;margin:0;color:#4880ff}p{color:#8b94aa;margin:14px 0 0}</style></head>\n"
                + "<body><div class=\"box\"><h1>" + code + "</h1><p>" + htmlEscape(msg) + "</p></div></body></html>";
    }
}