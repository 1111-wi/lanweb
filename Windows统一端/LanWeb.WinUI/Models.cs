using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Globalization;
using System.Runtime.CompilerServices;
using System.Text.Json;
using System.Text.Json.Serialization;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Media;

namespace LanWebClient.WinUI;

public sealed class ServerConfig
{
    public string Host { get; set; } = "";
    public int Port { get; set; } = 8897;
    public string Pin { get; set; } = "";
    public string Label { get; set; } = "";
    /// <summary>服务端平台：windows / android；旧版服务端为空时按电脑处理</summary>
    public string Platform { get; set; } = "";
    public DateTime LastUsed { get; set; } = DateTime.Now;

    [JsonIgnore]
    public bool IsAndroid => string.Equals(Platform, "android", StringComparison.OrdinalIgnoreCase);

    [JsonIgnore]
    public string KindName => IsAndroid ? "安卓设备" : "电脑";

    public static string LabelFor(string host, string platform)
        => (string.Equals(platform, "android", StringComparison.OrdinalIgnoreCase) ? "安卓设备 " : "电脑 ") + host;

    [JsonIgnore]
    public string Display => $"{Host}:{Port}";

    public override string ToString() => $"{KindName} · {Host}:{Port}";

    [JsonIgnore]
    public string BaseUrl => $"http://{Host}:{Port}";

    [JsonIgnore]
    public string PinDisplay => string.IsNullOrWhiteSpace(Pin) ? "无需口令" : "需要口令";

    public string Url(string path)
    {
        if (string.IsNullOrEmpty(path)) path = "/";
        if (!path.StartsWith('/')) path = "/" + path;
        var url = BaseUrl + path;
        if (!string.IsNullOrEmpty(Pin))
            url += (path.Contains('?') ? "&" : "?") + "k=" + Uri.EscapeDataString(Pin);
        return url;
    }

    public static ServerConfig? Parse(string raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return null;
        var s = raw.Trim();
        if (!s.Contains("://", StringComparison.Ordinal)) s = "http://" + s;
        if (!Uri.TryCreate(s, UriKind.Absolute, out var uri)) return null;
        if (string.IsNullOrWhiteSpace(uri.Host)) return null;
        var pin = "";
        try
        {
            var query = uri.Query.TrimStart('?');
            foreach (var pair in query.Split('&', StringSplitOptions.RemoveEmptyEntries))
            {
                var i = pair.IndexOf('=');
                if (i > 0 && pair[..i] == "k")
                    pin = Uri.UnescapeDataString(pair[(i + 1)..]);
            }
        }
        catch { /* 保持空口令 */ }
        return new ServerConfig
        {
            Host = uri.Host,
            Port = uri.Port > 0 ? uri.Port : 8897,
            Pin = pin,
            Label = uri.Host
        };
    }

    public ServerConfig Clone() => new()
    {
        Host = Host,
        Port = Port,
        Pin = Pin,
        Label = Label,
        Platform = Platform,
        LastUsed = LastUsed
    };
}

public sealed class ServerInfo
{
    public string App { get; set; } = "";
    public string Version { get; set; } = "";
    public string Platform { get; set; } = "";
    public bool Manage { get; set; }
    public List<string> Features { get; set; } = new();
    public bool Upload { get; set; }
    public bool ReadOnly { get; set; }
    public bool Multi { get; set; }
    public List<SiteInfo> Sites { get; set; } = new();
}

public sealed class SiteInfo
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string Kind { get; set; } = "";
    public string Url { get; set; } = "";
}

public sealed class RemoteEntry : INotifyPropertyChanged
{
    private bool _selected;
    private ImageSource? _thumb;

    public string Name { get; set; } = "";
    public string Url { get; set; } = "";
    public string Id { get; set; } = "";
    public bool Dir { get; set; }
    public bool Site { get; set; }
    public long Size { get; set; }
    public long Mtime { get; set; }
    public string FullPath { get; set; } = "";
    public bool Selected
    {
        get => _selected;
        set
        {
            if (_selected == value) return;
            _selected = value;
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(Selected)));
        }
    }

    public ImageSource? Thumb
    {
        get => _thumb;
        set
        {
            if (ReferenceEquals(_thumb, value)) return;
            _thumb = value;
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(Thumb)));
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(ThumbVisibility)));
            PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(GlyphVisibility)));
        }
    }
    public Visibility ThumbVisibility => _thumb is null ? Visibility.Collapsed : Visibility.Visible;
    public Visibility GlyphVisibility => _thumb is null ? Visibility.Visible : Visibility.Collapsed;
    public string Glyph => Site ? "\uE977" : Dir ? "\uE8B7" : "\uE8A5";
    public double NameFontSize => AppState.Current.Settings.BigFont ? 17 : 14.5;
    public Visibility ChevronVisibility => Site || Dir ? Visibility.Visible : Visibility.Collapsed;
    public string ModifiedText => Mtime > 0
        ? DateTimeOffset.FromUnixTimeSeconds(Mtime).ToLocalTime().ToString("yyyy-MM-dd HH:mm")
        : "";
    public string SizeText => Site || Dir ? "" : Human(Size);
    public string TypeText
    {
        get
        {
            if (Site) return "站点";
            if (Dir) return "文件夹";
            var ext = Path.GetExtension(Name).ToLowerInvariant();
            return ext switch
            {
                ".html" or ".htm" => "HTML 文档",
                ".txt" => "文本文档",
                ".md" => "Markdown 文档",
                ".pdf" => "PDF 文档",
                ".png" => "PNG 图像",
                ".jpg" or ".jpeg" => "JPEG 图像",
                ".gif" => "GIF 图像",
                ".webp" => "WebP 图像",
                ".bmp" => "BMP 图像",
                ".svg" => "SVG 图像",
                ".mp4" => "MP4 视频",
                ".mp3" => "MP3 音频",
                ".zip" => "压缩文件夹",
                ".json" => "JSON 文件",
                "" => "文件",
                _ => ext.TrimStart('.').ToUpperInvariant() + " 文件",
            };
        }
    }
    public string Meta
    {
        get
        {
            if (Site) return "点击浏览这个站点";
            if (Dir) return "文件夹";
            if (!AppState.Current.Settings.FileDetails) return "文件";
            var s = Human(Size);
            if (Mtime > 0)
                s += " · " + DateTimeOffset.FromUnixTimeSeconds(Mtime).ToLocalTime().ToString("MM-dd HH:mm");
            return s;
        }
    }

    public event PropertyChangedEventHandler? PropertyChanged;

    public static string Human(long bytes)
    {
        if (bytes < 1024) return bytes + " B";
        double k = bytes / 1024.0;
        if (k < 1024) return k.ToString("0.0", CultureInfo.InvariantCulture) + " KB";
        double m = k / 1024.0;
        if (m < 1024) return m.ToString("0.0", CultureInfo.InvariantCulture) + " MB";
        return (m / 1024.0).ToString("0.00", CultureInfo.InvariantCulture) + " GB";
    }
}

public sealed class ListPage
{
    public string Kind { get; set; } = "dir";
    public string Prefix { get; set; } = "/";
    public string Path { get; set; } = "";
    public string SiteId { get; set; } = "";
    public string SiteName { get; set; } = "";
    public string SiteKind { get; set; } = "";
    public List<SiteInfo> Sites { get; set; } = new();
    public List<RemoteEntry> Entries { get; set; } = new();
}

public sealed class AppSettings
{
    public int MaxParallel { get; set; } = 2;
    public int DownloadThreads { get; set; } = 4;
    public string DownloadFolder { get; set; } = "";
    public bool SiteFolder { get; set; } = true;
    public bool DateFolder { get; set; }
    public string Sort { get; set; } = "name";
    public bool SortDesc { get; set; }
    public bool BigFont { get; set; }
    public bool FileDetails { get; set; } = true;
    public bool RememberPin { get; set; } = true;
    public string Theme { get; set; } = "system";
    public bool DoneNotification { get; set; } = true;
    /// <summary>单任务下载限速（KB/s），0 表示不限速</summary>
    public int DownloadLimitKBps { get; set; }
    /// <summary>单任务上传限速（KB/s），0 表示不限速</summary>
    public int UploadLimitKBps { get; set; }
    /// <summary>上传重名处理：rename 自动重命名 / skip 跳过 / overwrite 覆盖</summary>
    public string UploadConflict { get; set; } = "rename";
    /// <summary>浏览页视图：list 列表 / grid 网格缩略图</summary>
    public string ViewMode { get; set; } = "list";

    [JsonIgnore]
    public string EffectiveDownloadFolder =>
        string.IsNullOrWhiteSpace(DownloadFolder)
            ? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "局域网文件服务")
            : DownloadFolder;
}

public sealed class TransferTask : INotifyPropertyChanged
{
    private string _state = "排队中";
    private long _bytes;
    private long _total = -1;
    private double _speed;
    private string _error = "";
    private string _savedPath = "";

    public int Id { get; init; }
    public string Name { get; init; } = "";
    public string Direction { get; init; } = "下载";
    public string RemoteUrl { get; init; } = "";
    public string LocalPath { get; init; } = "";
    public string RelativePath { get; init; } = "";
    public string RootFolder { get; init; } = "";
    public CancellationTokenSource Cancellation { get; } = new();

    public string State
    {
        get => _state;
        set { _state = value; OnPropertyChanged(); OnPropertyChanged(nameof(Progress)); OnPropertyChanged(nameof(StateText)); }
    }
    public long Bytes
    {
        get => _bytes;
        set { _bytes = value; OnPropertyChanged(); OnPropertyChanged(nameof(Progress)); OnPropertyChanged(nameof(SizeText)); }
    }
    public long Total
    {
        get => _total;
        set { _total = value; OnPropertyChanged(); OnPropertyChanged(nameof(Progress)); OnPropertyChanged(nameof(SizeText)); OnPropertyChanged(nameof(IsIndeterminate)); }
    }
    public double Speed
    {
        get => _speed;
        set { _speed = value; OnPropertyChanged(); OnPropertyChanged(nameof(SpeedText)); }
    }
    public string Error
    {
        get => _error;
        set { _error = value; OnPropertyChanged(); OnPropertyChanged(nameof(StateText)); }
    }
    public string SavedPath
    {
        get => _savedPath;
        set { _savedPath = value; OnPropertyChanged(); }
    }

    [JsonIgnore] public bool IsActive => State is "排队中" or "下载中" or "上传中" or "重试中";
    [JsonIgnore] public bool IsDone => State == "已完成";
    [JsonIgnore] public double Progress => Total > 0 ? Math.Min(100, Bytes * 100.0 / Total) : 0;
    [JsonIgnore] public bool IsIndeterminate => Total <= 0 && IsActive;
    [JsonIgnore] public string SizeText => Total > 0 ? $"{RemoteEntry.Human(Bytes)} / {RemoteEntry.Human(Total)}" : RemoteEntry.Human(Bytes);
    [JsonIgnore] public string SpeedText => Speed > 0 ? RemoteEntry.Human((long)Speed) + "/s" : "";
    [JsonIgnore] public string StateText => string.IsNullOrEmpty(Error) ? State : $"{State} · {Error}";
    [JsonIgnore] public string SubText => string.IsNullOrEmpty(RelativePath) ? Direction : $"{Direction} · {RelativePath}";

    public event PropertyChangedEventHandler? PropertyChanged;

    private void OnPropertyChanged([CallerMemberName] string? name = null)
        => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
}

public sealed class SettingsCategory
{
    public string Key { get; init; } = "";
    public string Title { get; init; } = "";
    public string Subtitle { get; init; } = "";
    public string Glyph { get; init; } = "";
    public override string ToString() => Title;
}

public sealed class AppState
{
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        WriteIndented = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase
    };

    public static AppState Current { get; } = new();

    public string DataFolder { get; }
    public AppSettings Settings { get; private set; }
    public ObservableCollection<ServerConfig> Recent { get; } = new();
    public ObservableCollection<ServerConfig> Connections { get; } = new();
    public ServerConfig? Connection { get; set; }

    public event EventHandler? ThemeChanged;

    private AppState()
    {
        DataFolder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "LanWebClient");
        Directory.CreateDirectory(DataFolder);
        Settings = LoadSettings();
        LoadRecent();
        LoadConnections();
    }

    private string SettingsPath => Path.Combine(DataFolder, "settings.json");
    private string RecentPath => Path.Combine(DataFolder, "recent.json");
    private string ConnectionsPath => Path.Combine(DataFolder, "connections.json");

    public static string KeyOf(ServerConfig c) => $"{c.Host.ToLowerInvariant()}:{c.Port}";

    private void LoadConnections()
    {
        try
        {
            if (!File.Exists(ConnectionsPath)) return;
            var data = JsonSerializer.Deserialize<ConnectionsFile>(File.ReadAllText(ConnectionsPath), JsonOptions);
            if (data is null) return;
            foreach (var c in data.Items ?? new())
            {
                if (string.IsNullOrWhiteSpace(c.Host)) continue;
                if (Connections.Any(x => KeyOf(x) == KeyOf(c))) continue;
                Connections.Add(c);
            }
            if (!string.IsNullOrEmpty(data.Active))
            {
                var active = Connections.FirstOrDefault(x => KeyOf(x) == data.Active);
                if (active is not null) Connection = active;
            }
        }
        catch { }
    }

    public void SaveConnections()
    {
        try
        {
            var data = new ConnectionsFile
            {
                Active = Connection is null ? "" : KeyOf(Connection),
                Items = Connections.ToList()
            };
            File.WriteAllText(ConnectionsPath, JsonSerializer.Serialize(data, JsonOptions));
        }
        catch { }
    }

    public ServerConfig AddOpenConnection(ServerConfig cfg)
    {
        var copy = cfg.Clone();
        if (!Settings.RememberPin) copy.Pin = "";
        var old = Connections.FirstOrDefault(x => KeyOf(x) == KeyOf(copy));
        if (old is not null) Connections.Remove(old);
        Connections.Insert(0, copy);
        while (Connections.Count > 6) Connections.RemoveAt(Connections.Count - 1);
        Connection = copy;
        SaveConnections();
        return copy;
    }

    public void RemoveOpenConnection(ServerConfig cfg)
    {
        var old = Connections.FirstOrDefault(x => KeyOf(x) == KeyOf(cfg));
        if (old is null) return;
        Connections.Remove(old);
        if (Connection is not null && KeyOf(Connection) == KeyOf(cfg))
        {
            Connection = Connections.FirstOrDefault();
        }
        SaveConnections();
    }

    public void SelectConnection(ServerConfig cfg)
    {
        Connection = cfg;
        SaveConnections();
    }

    public sealed class ConnectionsFile
    {
        public string Active { get; set; } = "";
        public List<ServerConfig> Items { get; set; } = new();
    }

    private AppSettings LoadSettings()
    {
        try
        {
            if (File.Exists(SettingsPath))
                return JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(SettingsPath), JsonOptions) ?? new AppSettings();
        }
        catch { }
        return new AppSettings();
    }

    public void SaveSettings()
    {
        try { File.WriteAllText(SettingsPath, JsonSerializer.Serialize(Settings, JsonOptions)); }
        catch { }
    }

    public void ApplyTheme()
    {
        if (App.MainWindow?.RootGridControl is null) return;
        App.MainWindow.RootGridControl.RequestedTheme = Settings.Theme switch
        {
            "light" => ElementTheme.Light,
            "dark" => ElementTheme.Dark,
            _ => ElementTheme.Default
        };
        ThemeChanged?.Invoke(this, EventArgs.Empty);
    }

    private void LoadRecent()
    {
        try
        {
            if (!File.Exists(RecentPath)) return;
            var list = JsonSerializer.Deserialize<List<ServerConfig>>(File.ReadAllText(RecentPath), JsonOptions);
            if (list is null) return;
            foreach (var c in list.Take(5))
                if (!string.IsNullOrWhiteSpace(c.Host)) Recent.Add(c);
        }
        catch { }
    }

    private void SaveRecent()
    {
        try { File.WriteAllText(RecentPath, JsonSerializer.Serialize(Recent.ToList(), JsonOptions)); }
        catch { }
    }

    public void AddRecent(ServerConfig cfg)
    {
        var copy = cfg.Clone();
        copy.LastUsed = DateTime.Now;
        if (!Settings.RememberPin) copy.Pin = "";
        var old = Recent.FirstOrDefault(x => x.Host == copy.Host && x.Port == copy.Port);
        if (old is not null) Recent.Remove(old);
        Recent.Insert(0, copy);
        while (Recent.Count > 5) Recent.RemoveAt(Recent.Count - 1);
        SaveRecent();
    }

    public void DropPins()
    {
        foreach (var x in Recent) x.Pin = "";
        SaveRecent();
    }

    public void ClearRecent()
    {
        Recent.Clear();
        SaveRecent();
    }
}
