using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;

namespace LanWebClient.WinUI;

public sealed class ApiException : Exception
{
    public int Status { get; }
    public string Code { get; }
    public ApiException(int status, string code) : base(code)
    {
        Status = status;
        Code = code;
    }
}

public sealed class DiscoveredServer
{
    public ServerConfig Config { get; init; } = new();
    public string Version { get; init; } = "";
    public bool NeedPin { get; init; }
    public string Display => $"{Config.Host}:{Config.Port}";
}

public static class LanWebApi
{
    private static readonly HttpClient Http = CreateClient();

    private static HttpClient CreateClient()
    {
        var handler = new SocketsHttpHandler
        {
            ConnectTimeout = TimeSpan.FromSeconds(4),
            PooledConnectionLifetime = TimeSpan.FromMinutes(10),
            AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate
        };
        var c = new HttpClient(handler)
        {
            Timeout = Timeout.InfiniteTimeSpan
        };
        c.DefaultRequestHeaders.UserAgent.ParseAdd("LanWebDeploy-Windows/1.1");
        return c;
    }

    public static async Task<ServerInfo> GetInfoAsync(ServerConfig cfg, CancellationToken ct = default)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeout.CancelAfter(TimeSpan.FromSeconds(8));
        using var req = new HttpRequestMessage(HttpMethod.Get, cfg.Url("/__api/info"));
        using var resp = await Http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, timeout.Token);
        var body = await resp.Content.ReadAsStringAsync(timeout.Token);
        if ((int)resp.StatusCode == 401)
            throw new ApiException(401, ErrorOf(body, "need_pin"));
        if (!resp.IsSuccessStatusCode)
            throw new ApiException((int)resp.StatusCode, ErrorOf(body, "http_" + (int)resp.StatusCode));
        using var doc = JsonDocument.Parse(body);
        var root = doc.RootElement;
        if (root.TryGetProperty("app", out var app) && app.GetString() != "LanWebDeploy")
            throw new ApiException(200, "这不是局域网文件服务");
        var info = new ServerInfo
        {
            App = GetString(root, "app"),
            Version = GetString(root, "version"),
            Platform = GetString(root, "platform"),
            Upload = GetBool(root, "upload"),
            ReadOnly = GetBool(root, "readOnly"),
            Manage = GetBool(root, "manage"),
            Multi = GetBool(root, "multi")
        };
        if (root.TryGetProperty("features", out var feats) && feats.ValueKind == JsonValueKind.Array)
        {
            foreach (var f in feats.EnumerateArray())
                if (f.ValueKind == JsonValueKind.String && f.GetString() is { Length: > 0 } s)
                    info.Features.Add(s);
        }
        if (root.TryGetProperty("sites", out var sites) && sites.ValueKind == JsonValueKind.Array)
        {
            foreach (var s in sites.EnumerateArray())
            {
                info.Sites.Add(new SiteInfo
                {
                    Id = GetString(s, "id"),
                    Name = GetString(s, "name", "站点"),
                    Kind = GetString(s, "kind"),
                    Url = GetString(s, "url")
                });
            }
        }
        return info;
    }

    public static async Task<ListPage> ListAsync(ServerConfig cfg, string listParam, CancellationToken ct = default)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeout.CancelAfter(TimeSpan.FromSeconds(20));
        using var req = new HttpRequestMessage(HttpMethod.Get,
            cfg.Url("/__api/list?p=" + Uri.EscapeDataString(listParam ?? "")));
        using var resp = await Http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, timeout.Token);
        var body = await resp.Content.ReadAsStringAsync(timeout.Token);
        if ((int)resp.StatusCode == 401)
            throw new ApiException(401, ErrorOf(body, "need_pin"));
        if (!resp.IsSuccessStatusCode)
            throw new ApiException((int)resp.StatusCode, ErrorOf(body, "http_" + (int)resp.StatusCode));
        using var doc = JsonDocument.Parse(body);
        var root = doc.RootElement;
        var page = new ListPage
        {
            Kind = GetString(root, "kind", "dir"),
            Prefix = GetString(root, "prefix", "/"),
            Path = GetString(root, "path"),
            SiteId = "",
            SiteName = "",
            SiteKind = ""
        };
        if (root.TryGetProperty("site", out var site) && site.ValueKind == JsonValueKind.Object)
        {
            page.SiteId = GetString(site, "id");
            page.SiteName = GetString(site, "name", "站点");
            page.SiteKind = GetString(site, "kind");
        }
        if (root.TryGetProperty("sites", out var sites) && sites.ValueKind == JsonValueKind.Array)
        {
            foreach (var s in sites.EnumerateArray())
            {
                page.Sites.Add(new SiteInfo
                {
                    Id = GetString(s, "id"),
                    Name = GetString(s, "name", "站点"),
                    Kind = GetString(s, "kind"),
                    Url = GetString(s, "url")
                });
            }
        }
        if (root.TryGetProperty("entries", out var entries) && entries.ValueKind == JsonValueKind.Array)
        {
            foreach (var e in entries.EnumerateArray())
            {
                var entry = new RemoteEntry
                {
                    Name = GetString(e, "name", "未命名"),
                    Url = GetString(e, "url"),
                    Dir = GetBool(e, "dir"),
                    Size = GetLong(e, "size"),
                    Mtime = GetLong(e, "mtime")
                };
                entry.FullPath = JoinPath(page.Path, entry.Name);
                page.Entries.Add(entry);
            }
        }
        return page;
    }

/// <summary>可选文件管理（/__api/fs）：op=mkdir|rename|delete，p 与 /__api/list 的 p 语义一致。</summary>
    public static async Task FsAsync(ServerConfig cfg, string op, string path, string? name = null,
        CancellationToken ct = default)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeout.CancelAfter(TimeSpan.FromSeconds(20));
        var url = "/__api/fs?op=" + Uri.EscapeDataString(op) + "&p=" + Uri.EscapeDataString(path ?? "");
        if (name is not null) url += "&name=" + Uri.EscapeDataString(name);
        using var req = new HttpRequestMessage(HttpMethod.Get, cfg.Url(url));
        using var resp = await Http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, timeout.Token);
        var body = await resp.Content.ReadAsStringAsync(timeout.Token);
        if ((int)resp.StatusCode == 401)
            throw new ApiException(401, ErrorOf(body, "need_pin"));
        if (!resp.IsSuccessStatusCode)
            throw new ApiException((int)resp.StatusCode, ErrorOf(body, "http_" + (int)resp.StatusCode));
        try
        {
            using var doc = JsonDocument.Parse(body);
            if (doc.RootElement.TryGetProperty("ok", out var ok) && ok.ValueKind == JsonValueKind.False)
                throw new ApiException((int)resp.StatusCode, ErrorOf(body, "fs_failed"));
        }
        catch (JsonException) { }
    }

    public static async Task<string> DownloadAsync(ServerConfig cfg, string remoteUrl, string savePath,
        IProgress<(long bytes, long total, double speed)>? progress, CancellationToken ct, int threads = 1, int limitKBps = 0)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(savePath) ?? cfg.Host);
        var temp = savePath + ".part";
        var limiter = new AsyncRateLimiter(limitKBps * 1024.0);
        var segmented = false;
        if (threads > 1)
            segmented = await TrySegmentedDownloadAsync(cfg, remoteUrl, temp, progress, ct, threads, limiter);
        if (!segmented)
            await DownloadSingleAsync(cfg, remoteUrl, temp, progress, ct, limiter, true);
        File.Move(temp, savePath, true);
        CleanupParts(temp);
        return savePath;
    }

    private static void CleanupParts(string temp)
    {
        try
        {
            if (File.Exists(temp + ".meta")) File.Delete(temp + ".meta");
            for (var i = 0; i < 16; i++)
            {
                var p = temp + ".part" + i;
                if (File.Exists(p)) File.Delete(p);
            }
        }
        catch { }
    }

    private static async Task DownloadSingleAsync(ServerConfig cfg, string remoteUrl, string temp,
        IProgress<(long bytes, long total, double speed)>? progress, CancellationToken ct, AsyncRateLimiter limiter,
        bool allowRestart)
    {
        var existing = File.Exists(temp) ? new FileInfo(temp).Length : 0;
        using var req = new HttpRequestMessage(HttpMethod.Get, cfg.Url(remoteUrl));
        if (existing > 0) req.Headers.Range = new RangeHeaderValue(existing, null);
        using var resp = await Http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
        if ((int)resp.StatusCode == 416 && existing > 0 && allowRestart)
        {
            // 临时文件长度超出服务端当前文件：丢弃后从头下载一次
            try { File.Delete(temp); } catch { }
            await DownloadSingleAsync(cfg, remoteUrl, temp, progress, ct, limiter, false);
            return;
        }
        if (!resp.IsSuccessStatusCode)
        {
            var body = await resp.Content.ReadAsStringAsync(ct);
            throw new ApiException((int)resp.StatusCode, ErrorOf(body, "http_" + (int)resp.StatusCode));
        }
        var append = existing > 0 && (int)resp.StatusCode == 206;
        var total = resp.Content.Headers.ContentRange?.Length
                    ?? (append ? existing + (resp.Content.Headers.ContentLength ?? 0) : resp.Content.Headers.ContentLength ?? -1);
        if (!append) existing = 0;
        await using var input = await resp.Content.ReadAsStreamAsync(ct);
        await using var output = new FileStream(temp, append ? FileMode.Append : FileMode.Create, FileAccess.Write,
            FileShare.None, 65536, true);
        var buffer = new byte[65536];
        long read = existing;
        var last = DateTime.UtcNow;
        long lastBytes = existing;
        while (true)
        {
            var n = await input.ReadAsync(buffer, ct);
            if (n <= 0) break;
            await output.WriteAsync(buffer.AsMemory(0, n), ct);
            await limiter.AcquireAsync(n, ct);
            read += n;
            var now = DateTime.UtcNow;
            if ((now - last).TotalMilliseconds >= 300)
            {
                var speed = (read - lastBytes) / Math.Max(0.001, (now - last).TotalSeconds);
                progress?.Report((read, total, speed));
                last = now;
                lastBytes = read;
            }
        }
        await output.FlushAsync(ct);
        progress?.Report((read, total > 0 ? total : read, 0));
    }

    private sealed class RangeNotSupportedException : Exception { }

    private static async Task<bool> TrySegmentedDownloadAsync(ServerConfig cfg, string remoteUrl, string temp,
        IProgress<(long bytes, long total, double speed)>? progress, CancellationToken ct, int threads,
        AsyncRateLimiter limiter)
    {
        long total;
        using (var probeReq = new HttpRequestMessage(HttpMethod.Get, cfg.Url(remoteUrl)))
        {
            probeReq.Headers.Range = new RangeHeaderValue(0, 0);
            using var probe = await Http.SendAsync(probeReq, HttpCompletionOption.ResponseHeadersRead, ct);
            if ((int)probe.StatusCode != 206) return false;
            total = probe.Content.Headers.ContentRange?.Length ?? -1;
        }
        if (total <= 1024 * 1024 || total <= 0) return false;

        var meta = temp + ".meta";
        var oldTotal = -1L;
        try
        {
            if (File.Exists(meta) && long.TryParse(File.ReadAllText(meta), out var parsed)) oldTotal = parsed;
        }
        catch { }
        if (oldTotal != total)
        {
            for (var i = 0; i < 16; i++)
            {
                var p0 = temp + ".part" + i;
                if (File.Exists(p0)) File.Delete(p0);
            }
            File.WriteAllText(meta, total.ToString());
        }

        var parts = Math.Clamp(threads, 2, 8);
        if (parts > total) parts = (int)Math.Max(1, total);
        var chunk = total / parts;
        long initial = 0;
        var ranges = new List<(int index, string path, long start, long end)>();
        for (var i = 0; i < parts; i++)
        {
            var start = i * chunk;
            var end = i == parts - 1 ? total - 1 : (start + chunk - 1);
            var part = temp + ".part" + i;
            var have = File.Exists(part) ? new FileInfo(part).Length : 0;
            var expected = end - start + 1;
            if (have > expected)
            {
                try { File.Delete(part); } catch { }
                have = 0;
            }
            initial += have;
            if (have < expected)
                ranges.Add((i, part, start + have, end));
        }
        if (ranges.Count == 0)
        {
            MergeParts(temp, parts);
            progress?.Report((total, total, 0));
            return true;
        }
        var reporter = new SegmentProgress(total, initial, progress);
        try
        {
            var tasks = ranges.Select(r =>
                DownloadRangeAsync(cfg, remoteUrl, r.path, r.start, r.end, reporter, limiter, ct)).ToList();
            await Task.WhenAll(tasks);
            MergeParts(temp, parts);
            CleanupParts(temp);
            reporter.Finish();
            return true;
        }
        catch (RangeNotSupportedException)
        {
            CleanupParts(temp);
            return false;
        }
    }

    private static void MergeParts(string temp, int parts)
    {
        using (var output = new FileStream(temp, FileMode.Create, FileAccess.Write, FileShare.None, 262144))
        {
            for (var i = 0; i < parts; i++)
            {
                var part = temp + ".part" + i;
                using var input = new FileStream(part, FileMode.Open, FileAccess.Read, FileShare.Read, 262144);
                input.CopyTo(output);
            }
        }
        for (var i = 0; i < parts; i++)
        {
            try { File.Delete(temp + ".part" + i); } catch { }
        }
    }

    private static async Task DownloadRangeAsync(ServerConfig cfg, string remoteUrl, string partPath,
        long start, long end, SegmentProgress reporter, AsyncRateLimiter limiter, CancellationToken ct)
    {
        using var req = new HttpRequestMessage(HttpMethod.Get, cfg.Url(remoteUrl));
        req.Headers.Range = new RangeHeaderValue(start, end);
        using var resp = await Http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
        if ((int)resp.StatusCode != 206)
            throw new RangeNotSupportedException();
        await using var input = await resp.Content.ReadAsStreamAsync(ct);
        await using var output = new FileStream(partPath, FileMode.Append, FileAccess.Write, FileShare.ReadWrite,
            65536, true);
        var buffer = new byte[65536];
        long read = 0;
        var expected = end - start + 1;
        while (true)
        {
            var n = await input.ReadAsync(buffer, ct);
            if (n <= 0) break;
            await output.WriteAsync(buffer.AsMemory(0, n), ct);
            await limiter.AcquireAsync(n, ct);
            read += n;
            reporter.Add(n);
        }
        await output.FlushAsync(ct);
        if (read != expected)
            throw new IOException("分段下载长度不完整");
    }

    private sealed class SegmentProgress
    {
        private readonly long _total;
        private readonly IProgress<(long bytes, long total, double speed)>? _progress;
        private readonly object _sync = new();
        private long _done;
        private long _lastBytes;
        private DateTime _last = DateTime.UtcNow;

        public SegmentProgress(long total, long initial, IProgress<(long bytes, long total, double speed)>? progress)
        {
            _total = total;
            _done = initial;
            _lastBytes = initial;
            _progress = progress;
        }

        public void Add(int n)
        {
            var done = Interlocked.Add(ref _done, n);
            lock (_sync)
            {
                var now = DateTime.UtcNow;
                if ((now - _last).TotalMilliseconds < 300) return;
                var speed = (done - _lastBytes) / Math.Max(0.001, (now - _last).TotalSeconds);
                _progress?.Report((Math.Min(done, _total), _total, speed));
                _last = now;
                _lastBytes = done;
            }
        }

        public void Finish()
        {
            _progress?.Report((_total, _total, 0));
        }
    }

    public static async Task<(string saved, bool skipped)> UploadAsync(ServerConfig cfg, string localPath, string relativePath,
        IProgress<(long bytes, long total, double speed)>? progress, CancellationToken ct, int limitKBps = 0,
        string conflict = "rename")
    {
        var info = new FileInfo(localPath);
        if (!info.Exists) throw new FileNotFoundException("找不到本地文件", localPath);
        var limiter = new AsyncRateLimiter(limitKBps * 1024.0);
        using var file = new FileStream(localPath, FileMode.Open, FileAccess.Read, FileShare.Read, 65536, true);
        using var content = new StreamContent(new ProgressReadStream(file, info.Length, progress, limiter));
        content.Headers.ContentType = new MediaTypeHeaderValue(MimeOf(localPath));
        content.Headers.ContentLength = info.Length;
        using var req = new HttpRequestMessage(HttpMethod.Post, cfg.Url("/__upload"));
        req.Content = content;
        req.Headers.TryAddWithoutValidation("X-Lan-Rel-Path", Uri.EscapeDataString(relativePath.Replace('\\', '/')));
        req.Headers.TryAddWithoutValidation("X-Lan-Conflict", string.IsNullOrEmpty(conflict) ? "rename" : conflict);
        using var resp = await Http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
        var body = await resp.Content.ReadAsStringAsync(ct);
        if ((int)resp.StatusCode == 401)
            throw new ApiException(401, ErrorOf(body, "need_pin"));
        if (!resp.IsSuccessStatusCode)
            throw new ApiException((int)resp.StatusCode, ErrorOf(body, "http_" + (int)resp.StatusCode));
        using var doc = JsonDocument.Parse(body);
        if (!doc.RootElement.TryGetProperty("ok", out var ok) || !ok.GetBoolean())
            throw new ApiException((int)resp.StatusCode, ErrorOf(body, "upload_failed"));
        if (doc.RootElement.TryGetProperty("skipped", out var sk) && sk.ValueKind == JsonValueKind.True)
            return ("", true);
        if (doc.RootElement.TryGetProperty("files", out var files) && files.ValueKind == JsonValueKind.Array &&
            files.GetArrayLength() > 0)
            return (files[0].GetString() ?? relativePath, false);
        return (relativePath, false);
    }

    public static async Task<DiscoveredServer?> ProbeAsync(string host, int port, CancellationToken ct)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct);
        timeout.CancelAfter(TimeSpan.FromMilliseconds(280));
        try
        {
            using var req = new HttpRequestMessage(HttpMethod.Get, $"http://{host}:{port}/__api/info");
            using var resp = await Http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, timeout.Token);
            var body = await resp.Content.ReadAsStringAsync(timeout.Token);
            if (resp.StatusCode == HttpStatusCode.Unauthorized &&
                (body.Contains("need_pin") || body.Contains("pin_expired")))
            {
                var platform = "";
                try
                {
                    using var doc401 = JsonDocument.Parse(body);
                    platform = GetString(doc401.RootElement, "platform");
                }
                catch { /* 旧版服务端 401 不带 platform，按电脑处理 */ }
                return new DiscoveredServer
                {
                    Config = new ServerConfig
                    {
                        Host = host,
                        Port = port,
                        Platform = platform,
                        Label = ServerConfig.LabelFor(host, platform)
                    },
                    NeedPin = true
                };
            }
            if (!resp.IsSuccessStatusCode) return null;
            using var doc = JsonDocument.Parse(body);
            var root = doc.RootElement;
            if (GetString(root, "app") != "LanWebDeploy") return null;
            var serverPlatform = GetString(root, "platform");
            return new DiscoveredServer
            {
                Config = new ServerConfig
                {
                    Host = host,
                    Port = port,
                    Platform = serverPlatform,
                    Label = ServerConfig.LabelFor(host, serverPlatform)
                },
                Version = GetString(root, "version")
            };
        }
        catch { return null; }
    }

    public static readonly Version MinimumWindowsServer = new(2, 3, 0);
    public static readonly Version MinimumAndroidServer = new(1, 6, 0);

    public static bool TryParseVersion(string text, out Version version)
    {
        version = new Version(0, 0);
        if (string.IsNullOrWhiteSpace(text)) return false;
        var s = text.Trim().TrimStart('v', 'V');
        var dash = s.IndexOfAny(new[] { '-', '+', ' ' });
        if (dash >= 0) s = s[..dash];
        return Version.TryParse(s, out version!);
    }

    /// <summary>返回服务端版本是否低于当前客户端支持的最低版本。</summary>
    public static bool IsTooOld(ServerInfo info, out Version min, out string minText)
    {
        var android = string.Equals(info.Platform, "android", StringComparison.OrdinalIgnoreCase);
        min = android ? MinimumAndroidServer : MinimumWindowsServer;
        minText = min.ToString(3);
        if (!TryParseVersion(info.Version, out var ver)) return false;
        return ver < min;
    }

    public static string ErrorOf(string body, string fallback)
    {
        try
        {
            using var doc = JsonDocument.Parse(body);
            var e = GetString(doc.RootElement, "error");
            return string.IsNullOrEmpty(e) ? fallback : e;
        }
        catch { return fallback; }
    }

    private static string GetString(JsonElement e, string name, string fallback = "")
        => e.TryGetProperty(name, out var p) && p.ValueKind == JsonValueKind.String ? p.GetString() ?? fallback : fallback;

    private static bool GetBool(JsonElement e, string name)
        => e.TryGetProperty(name, out var p) && p.ValueKind == JsonValueKind.True;

    private static long GetLong(JsonElement e, string name)
        => e.TryGetProperty(name, out var p) && p.TryGetInt64(out var n) ? n : 0;

    private static string JoinPath(string a, string b)
        => string.IsNullOrEmpty(a) ? b : a.TrimEnd('/') + "/" + b;

    public static string MimeOf(string name)
    {
        var n = name.ToLowerInvariant();
        if (n.EndsWith(".html") || n.EndsWith(".htm")) return "text/html";
        if (n.EndsWith(".css")) return "text/css";
        if (n.EndsWith(".js")) return "text/javascript";
        if (n.EndsWith(".json")) return "application/json";
        if (n.EndsWith(".png")) return "image/png";
        if (n.EndsWith(".jpg") || n.EndsWith(".jpeg")) return "image/jpeg";
        if (n.EndsWith(".gif")) return "image/gif";
        if (n.EndsWith(".webp")) return "image/webp";
        if (n.EndsWith(".svg")) return "image/svg+xml";
        if (n.EndsWith(".pdf")) return "application/pdf";
        if (n.EndsWith(".mp4")) return "video/mp4";
        if (n.EndsWith(".mp3")) return "audio/mpeg";
        if (n.EndsWith(".txt") || n.EndsWith(".md")) return "text/plain";
        if (n.EndsWith(".zip")) return "application/zip";
        return "application/octet-stream";
    }

    private sealed class ProgressReadStream : Stream
    {
        private readonly Stream _inner;
        private readonly long _total;
        private readonly IProgress<(long bytes, long total, double speed)>? _progress;
        private readonly AsyncRateLimiter _limiter;
        private long _read;
        private DateTime _last = DateTime.UtcNow;
        private long _lastRead;

        public ProgressReadStream(Stream inner, long total,
            IProgress<(long bytes, long total, double speed)>? progress, AsyncRateLimiter? limiter = null)
        {
            _inner = inner;
            _total = total;
            _progress = progress;
            _limiter = limiter ?? new AsyncRateLimiter(0);
        }

        public override bool CanRead => _inner.CanRead;
        public override bool CanSeek => _inner.CanSeek;
        public override bool CanWrite => false;
        public override long Length => _inner.Length;
        public override long Position { get => _inner.Position; set => _inner.Position = value; }
        public override void Flush() => _inner.Flush();
        public override int Read(byte[] buffer, int offset, int count)
        {
            var n = _inner.Read(buffer, offset, count);
            if (n > 0) _limiter.Wait(n, CancellationToken.None);
            Advance(n);
            return n;
        }
        public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default)
        {
            var n = await _inner.ReadAsync(buffer, cancellationToken);
            if (n > 0)
            {
                await _limiter.AcquireAsync(n, cancellationToken);
                Advance(n);
            }
            return n;
        }
        public override long Seek(long offset, SeekOrigin origin) => _inner.Seek(offset, origin);
        public override void SetLength(long value) => throw new NotSupportedException();
        public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
        protected override void Dispose(bool disposing)
        {
            if (disposing) _inner.Dispose();
            base.Dispose(disposing);
        }
        private void Advance(int n)
        {
            if (n <= 0) return;
            _read += n;
            var now = DateTime.UtcNow;
            if ((now - _last).TotalMilliseconds >= 300)
            {
                var speed = (_read - _lastRead) / Math.Max(0.001, (now - _last).TotalSeconds);
                _progress?.Report((_read, _total, speed));
                _last = now;
                _lastRead = _read;
            }
        }
    }
}

