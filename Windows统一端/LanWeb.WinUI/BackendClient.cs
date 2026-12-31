using System;
using System.Collections.Generic;
using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Linq;
using System.Runtime.CompilerServices;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Media;
using Windows.UI;

namespace LanWebDeploy_WinUI;

internal static class BackendClient
{
    private static readonly object Gate = new();
    private static IntPtr _handle;
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNameCaseInsensitive = true,
    };

    [DllImport("lanweb_backend.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr lanweb_create();

    [DllImport("lanweb_backend.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern IntPtr lanweb_call(IntPtr handle, byte[] request);

    [DllImport("lanweb_backend.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern void lanweb_free(IntPtr ptr);

    [DllImport("lanweb_backend.dll", CallingConvention = CallingConvention.Cdecl)]
    private static extern void lanweb_destroy(IntPtr handle);

    private static IntPtr Handle
    {
        get
        {
            if (_handle == IntPtr.Zero)
            {
                _handle = lanweb_create();
                AppDomain.CurrentDomain.ProcessExit += (_, _) => Shutdown();
            }
            return _handle;
        }
    }

    public static BackendState Call(string requestJson)
    {
        lock (Gate)
        {
            var bytes = Encoding.UTF8.GetBytes(requestJson + "\0");
            var ptr = lanweb_call(Handle, bytes);
            if (ptr == IntPtr.Zero)
            {
                return new BackendState { Ok = false, Error = "后端无响应" };
            }
            try
            {
                var json = Marshal.PtrToStringUTF8(ptr) ?? "";
                return JsonSerializer.Deserialize<BackendState>(json, JsonOptions)
                       ?? new BackendState { Ok = false, Error = "状态解析失败" };
            }
            finally
            {
                lanweb_free(ptr);
            }
        }
    }

    public static Task<BackendState> CallAsync(string requestJson)
        => Task.Run(() => Call(requestJson));

    public static Task<BackendState> CommandAsync(string cmd, object? extra = null)
    {
        var dict = new Dictionary<string, object?> { ["cmd"] = cmd };
        if (extra is not null)
        {
            foreach (var prop in extra.GetType().GetProperties())
            {
                dict[prop.Name] = prop.GetValue(extra);
            }
        }
        return CallAsync(JsonSerializer.Serialize(dict, JsonOptions));
    }

    public static Task<BackendState> SetConfigAsync(object config)
        => CallAsync(JsonSerializer.Serialize(new { cmd = "config", config }, JsonOptions));

    public static BackendState GetState() => Call("{\"cmd\":\"state\"}");

    public static void Shutdown()
    {
        lock (Gate)
        {
            if (_handle != IntPtr.Zero)
            {
                lanweb_destroy(_handle);
                _handle = IntPtr.Zero;
            }
        }
    }
}

public sealed class BackendState
{
    public bool Ok { get; set; }
    public string? Error { get; set; }
    public bool Running { get; set; }
    public int Port { get; set; }
    public string Url { get; set; } = "";
    public string Ip { get; set; } = "";
    public string? Alias { get; set; }
    public long Hits { get; set; }
    public long Uptime { get; set; }
    public string Status { get; set; } = "";
    public ConfigState Config { get; set; } = new();
    public List<AddrState> Addrs { get; set; } = new();
    public List<SiteState> Sites { get; set; } = new();
    public List<string> Recent { get; set; } = new();
    public List<LogState> Logs { get; set; } = new();
    public List<DeviceState> Devices { get; set; } = new();
    public string Pin { get; set; } = "";
    [JsonPropertyName("auth_alive")]
    public bool AuthAlive { get; set; }
    [JsonPropertyName("auth_label")]
    public string AuthLabel { get; set; } = "";
    [JsonPropertyName("upload_seq")]
    public long UploadSeq { get; set; }
    [JsonPropertyName("last_upload")]
    public string LastUpload { get; set; } = "";
    [JsonPropertyName("inbox_files")]
    public List<InboxFileState> InboxFiles { get; set; } = new();
    [JsonPropertyName("inbox_dir")]
    public string InboxDir { get; set; } = "";
}

public sealed class InboxFileState : IEquatable<InboxFileState>
{
    public string Name { get; set; } = "";
    public long Size { get; set; }
    public string Mtime { get; set; } = "";
    public string SizeText => Size < 1024 ? Size + " B" : Size < 1024 * 1024 ? (Size / 1024.0).ToString("0.0") + " KB" : (Size / 1024.0 / 1024.0).ToString("0.00") + " MB";
    public bool Equals(InboxFileState? other) => other is not null && Name == other.Name && Size == other.Size && Mtime == other.Mtime;
    public override bool Equals(object? obj) => Equals(obj as InboxFileState);
    public override int GetHashCode() => HashCode.Combine(Name, Size, Mtime);
}

public sealed class ConfigState
{
    public int Port { get; set; }
    public int Ip { get; set; }
    [JsonPropertyName("read_only")]
    public bool ReadOnly { get; set; }
    public bool Live { get; set; }
    public bool Auth { get; set; }
    [JsonPropertyName("auth_ttl")]
    public int AuthTtl { get; set; }
    public bool Upload { get; set; }
    public string Inbox { get; set; } = "";
}

public sealed class AddrState : IEquatable<AddrState>
{
    public string Ip { get; set; } = "";
    public string Label { get; set; } = "";
    public override string ToString() => Label;
    public bool Equals(AddrState? other) => other is not null && Ip == other.Ip && Label == other.Label;
    public override bool Equals(object? obj) => Equals(obj as AddrState);
    public override int GetHashCode() => HashCode.Combine(Ip, Label);
}

public sealed class SiteState : IEquatable<SiteState>
{
    public string Name { get; set; } = "";
    public string Path { get; set; } = "";
    public string Kind { get; set; } = "";
    public bool Alive { get; set; }
    public string Preview { get; set; } = "";
    public string Thumb { get; set; } = "";
    public long Visits { get; set; }
    [JsonPropertyName("last_visit")]
    public string LastVisit { get; set; } = "";
    private BitmapImage? _thumbImage;
    private string _thumbImageFor = "";
    public BitmapImage? ThumbImage
    {
        get
        {
            if (_thumbImageFor != Thumb)
            {
                _thumbImageFor = Thumb;
                try
                {
                    _thumbImage = !string.IsNullOrWhiteSpace(Thumb) && System.IO.File.Exists(Thumb)
                        ? new BitmapImage(new Uri(Thumb))
                        : null;
                }
                catch { _thumbImage = null; }
            }
            return _thumbImage;
        }
    }
    [JsonIgnore] public Visibility ThumbVisibility => ThumbImage is null ? Visibility.Collapsed : Visibility.Visible;
    [JsonIgnore] public Visibility NoThumbVisibility => ThumbImage is null ? Visibility.Visible : Visibility.Collapsed;
    public string StatusText => Alive ? $"可访问 · 访问 {Visits} 次" : "已丢失";
    public string PreviewText => string.IsNullOrEmpty(Preview) ? Kind : (string.IsNullOrEmpty(LastVisit) ? Preview : $"{Preview} · 最近访问 {LastVisit}");
    public bool Equals(SiteState? other) =>
        other is not null && Name == other.Name && Path == other.Path && Kind == other.Kind && Alive == other.Alive
        && Preview == other.Preview && Thumb == other.Thumb && Visits == other.Visits && LastVisit == other.LastVisit;
    public override bool Equals(object? obj) => Equals(obj as SiteState);
    public override int GetHashCode() => HashCode.Combine(Name, Path, Kind, Alive, Visits, LastVisit, Thumb);
}

public sealed class LogState : IEquatable<LogState>
{
    public string Time { get; set; } = "";
    public string Level { get; set; } = "";
    public string Msg { get; set; } = "";
    public string LevelText => Level switch
    {
        "ok" => "成功",
        "info" => "信息",
        "warn" => "警告",
        "error" => "错误",
        _ => Level,
    };
    public bool Equals(LogState? other) =>
        other is not null && Time == other.Time && Level == other.Level && Msg == other.Msg;
    public override bool Equals(object? obj) => Equals(obj as LogState);
    public override int GetHashCode() => HashCode.Combine(Time, Level, Msg);
}

public sealed class DeviceState : IEquatable<DeviceState>
{
    public string Ip { get; set; } = "";
    public long Count { get; set; }
    public string Last { get; set; } = "";
    public string Agent { get; set; } = "";
    public bool Equals(DeviceState? other) =>
        other is not null && Ip == other.Ip && Count == other.Count && Last == other.Last && Agent == other.Agent;
    public override bool Equals(object? obj) => Equals(obj as DeviceState);
    public override int GetHashCode() => HashCode.Combine(Ip, Count, Last, Agent);
}

public sealed class AppState : INotifyPropertyChanged
{
    public static AppState Current { get; } = new();

    private static readonly SolidColorBrush GreenBrush = new(Color.FromArgb(255, 16, 124, 65));
    private static readonly SolidColorBrush GrayBrush = new(Color.FromArgb(255, 96, 96, 96));
    private static readonly SolidColorBrush OrangeBrush = new(Color.FromArgb(255, 157, 93, 0));

    private bool _running;
    private bool _stopping;
    private int _port = 8899;
    private string _url = "";
    private string _ip = "";
    private string _status = "就绪";
    private long _hits;
    private long _uptime;
    private string _pin = "";
    private bool _authAlive;
    private string _authLabel = "仅本次";
    private bool _readOnly;
    private bool _live;
    private bool _auth;
    private bool _upload;
    private int _authTtl;
    private string _inbox = "";
    private int _selectedIp;
    private string? _alias;

    public event PropertyChangedEventHandler? PropertyChanged;

    public ObservableCollection<SiteState> Sites { get; } = new();
    public ObservableCollection<AddrState> Addrs { get; } = new();
    public ObservableCollection<string> Recent { get; } = new();
    public ObservableCollection<LogState> Logs { get; } = new();
    public ObservableCollection<DeviceState> Devices { get; } = new();
    public ObservableCollection<InboxFileState> InboxFiles { get; } = new();
    private string _inboxDir = "";

    public bool Running => _running;
    public bool IsStopping => _stopping;
    public int Port => _port;
    public string Url => _url;
    public string Ip => _ip;
    public string Status => _status;
    public long Hits => _hits;
    public string Pin => _pin;
    public bool AuthAlive => _authAlive;
    public string AuthLabel => _authLabel;
    public bool ReadOnly => _readOnly;
    public bool Live => _live;
    public bool Auth => _auth;
    public bool Upload => _upload;
    public int AuthTtl => _authTtl;
    public string Inbox => _inbox;
    public int SelectedIp => _selectedIp;
    public string? Alias => _alias;

    public string StatusValue => _running ? "正在运行" : "未启动";
    public string StartButtonText => _stopping ? "正在停止" : (_running ? "停止服务" : "启动服务");
    public double StartButtonOpacity => _stopping ? 0.7 : 1.0;
    public bool StartButtonEnabled => !_stopping;
    public string HeaderStatus => _running ? $"服务运行中 · 端口 {_port}" : "服务未启动";
    public Brush StatusBrush => _running ? GreenBrush : GrayBrush;
    public Brush HeaderBrush => _running ? GreenBrush : GrayBrush;
    public string StatusDetailText
    {
        get
        {
            if (!_running)
            {
                return string.IsNullOrWhiteSpace(_status) || _status == "就绪"
                    ? "启动后显示运行时长与响应次数"
                    : _status;
            }
            var t = TimeSpan.FromSeconds(_uptime);
            return $"运行 {t.Hours:00}:{t.Minutes:00}:{t.Seconds:00}  ·  已响应 {_hits} 次";
        }
    }
    public string UrlDisplay => string.IsNullOrWhiteSpace(_url) ? $"http://{_ip}:{_port}/" : _url;
    public string PortText => _port.ToString();
    public string HitsText => _hits.ToString();
    public string AuthNote => !_auth ? "" : (_authAlive ? "当前口令会随二维码带出，陌生人无法直接进入" : "口令已过期，点「换一个」或重启服务");
    public Brush AuthNoteBrush => _auth && !_authAlive ? OrangeBrush : GrayBrush;
    public string EmptyDevicesText => "还没有设备访问，扫码打开后这里会列出 IP、次数和最近时间";
    public Visibility EmptyDevicesVisibility => Devices.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
    public Visibility QrVisibility => _running ? Visibility.Visible : Visibility.Collapsed;
    public Visibility QrPlaceholderVisibility => _running ? Visibility.Collapsed : Visibility.Visible;
    public Visibility EmptySitesVisibility => Sites.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
    public string SitesCountText => Sites.Count == 0 ? "还没有发布站点" : $"已发布 {Sites.Count} 个站点";
    public Visibility EmptyLogsVisibility => Logs.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
    public string InboxDir => _inboxDir;
    public string InboxCountText => InboxFiles.Count == 0 ? "还没有收到文件" : $"共 {InboxFiles.Count} 个文件";
    public Visibility EmptyInboxVisibility => InboxFiles.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
    public bool CanOpen => _running;
    public bool CanStop => _running;
    public string AuthStateText => !_auth ? "未开启" : (_authAlive ? $"有效 · {_authLabel}" : "已过期");
    public string AliasText => string.IsNullOrWhiteSpace(_alias) ? "" : $"局域网别名：{_alias}";

    public void SetStopping(bool stopping)
    {
        if (!Assign(ref _stopping, stopping)) return;
        OnPropertyChanged(nameof(IsStopping));
        OnPropertyChanged(nameof(StartButtonText));
        OnPropertyChanged(nameof(StartButtonOpacity));
        OnPropertyChanged(nameof(StartButtonEnabled));
    }

    public void Apply(BackendState s)
    {
        var changed = false;
        changed |= Assign(ref _running, s.Running);
        changed |= Assign(ref _port, s.Port);
        changed |= Assign(ref _url, s.Url);
        changed |= Assign(ref _ip, s.Ip);
        changed |= Assign(ref _status, s.Status);
        changed |= Assign(ref _hits, s.Hits);
        changed |= Assign(ref _uptime, s.Uptime);
        changed |= Assign(ref _pin, s.Pin);
        changed |= Assign(ref _authAlive, s.AuthAlive);
        changed |= Assign(ref _authLabel, string.IsNullOrWhiteSpace(s.AuthLabel) ? "仅本次" : s.AuthLabel);
        changed |= Assign(ref _readOnly, s.Config.ReadOnly);
        changed |= Assign(ref _live, s.Config.Live);
        changed |= Assign(ref _auth, s.Config.Auth);
        changed |= Assign(ref _upload, s.Config.Upload);
        changed |= Assign(ref _authTtl, s.Config.AuthTtl);
        changed |= Assign(ref _inbox, s.Config.Inbox);
        changed |= Assign(ref _selectedIp, s.Config.Ip);
        changed |= Assign(ref _alias, s.Alias);

        changed |= ReplaceIfChanged(Addrs, s.Addrs);
        changed |= ReplaceIfChanged(Sites, s.Sites);
        changed |= ReplaceIfChanged(Devices, s.Devices);
        changed |= ReplaceIfChanged(InboxFiles, s.InboxFiles);
        changed |= Assign(ref _inboxDir, s.InboxDir ?? "");
        changed |= SyncLogs(Logs, s.Logs);
        changed |= ReplaceStrings(Recent, s.Recent);

        if (!changed) return;

        foreach (var name in new[]
                 {
                     nameof(Running), nameof(Port), nameof(Url), nameof(Ip), nameof(Status),
                     nameof(Hits), nameof(Pin), nameof(AuthAlive), nameof(AuthLabel),
                     nameof(ReadOnly), nameof(Live), nameof(Auth), nameof(Upload),
                     nameof(AuthTtl), nameof(Inbox), nameof(SelectedIp), nameof(Alias),
                     nameof(StatusValue), nameof(StartButtonText), nameof(StartButtonOpacity),
                     nameof(StartButtonEnabled), nameof(HeaderStatus),
                     nameof(StatusBrush), nameof(HeaderBrush), nameof(StatusDetailText),
                     nameof(UrlDisplay), nameof(PortText), nameof(HitsText),
                     nameof(AuthNote), nameof(AuthNoteBrush), nameof(EmptyDevicesText),
                     nameof(EmptyDevicesVisibility), nameof(QrVisibility),
                     nameof(QrPlaceholderVisibility), nameof(CanOpen), nameof(CanStop),
                     nameof(AuthStateText), nameof(AliasText), nameof(EmptySitesVisibility),
                     nameof(SitesCountText), nameof(EmptyLogsVisibility),
                     nameof(InboxDir), nameof(InboxCountText), nameof(EmptyInboxVisibility),
                 })
        {
            OnPropertyChanged(name);
        }
        StateChanged?.Invoke(this, EventArgs.Empty);
    }

    public event EventHandler? StateChanged;

    private static bool Assign<T>(ref T field, T value)
    {
        if (EqualityComparer<T>.Default.Equals(field, value)) return false;
        field = value;
        return true;
    }

    private static bool ReplaceIfChanged<T>(ObservableCollection<T> target, IReadOnlyList<T> items)
        where T : IEquatable<T>
    {
        if (target.Count == items.Count && target.SequenceEqual(items)) return false;
        target.Clear();
        foreach (var item in items) target.Add(item);
        return true;
    }

    private static bool ReplaceStrings(ObservableCollection<string> target, IReadOnlyList<string> items)
    {
        if (target.Count == items.Count && target.SequenceEqual(items)) return false;
        target.Clear();
        foreach (var item in items) target.Add(item);
        return true;
    }

    private static bool SyncLogs(ObservableCollection<LogState> target, IReadOnlyList<LogState> items)
    {
        if (target.Count == items.Count && target.SequenceEqual(items)) return false;

        // 后端日志只会追加，保留已有行可以避免 ListView 重建和滚动跳动。
        if (target.Count <= items.Count && target.SequenceEqual(items.Take(target.Count)))
        {
            for (var i = target.Count; i < items.Count; i++) target.Add(items[i]);
            return true;
        }

        target.Clear();
        foreach (var item in items) target.Add(item);
        return true;
    }

    private void OnPropertyChanged([CallerMemberName] string? name = null)
        => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
}
