using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Linq;
using System.Net;
using System.Text;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.ApplicationModel.DataTransfer;

namespace LanWebClient.WinUI;

public sealed partial class DiagnosticsPage : Page
{
    private bool _busy;
    private bool _loaded;
    private string _report = "";

    public DiagnosticsPage()
    {
        InitializeComponent();
        Loaded += (_, _) =>
        {
            if (_loaded) return;
            _loaded = true;
            _ = RefreshAsync();
        };
    }

    private async void Retry_Click(object sender, RoutedEventArgs e) => await RefreshAsync();

    public async Task RefreshAsync()
    {
        if (!_loaded || _busy) return;
        _busy = true;
        RetryButton.IsEnabled = false;
        ResultBar.IsOpen = false;
        InfoGrid.Children.Clear();
        InfoGrid.RowDefinitions.Clear();
        CheckPanel.Children.Clear();
        var report = new StringBuilder();
        report.AppendLine("局域网文件服务 · 连接诊断报告");
        report.AppendLine($"检测时间：{DateTime.Now:yyyy-MM-dd HH:mm:ss}");
        try
        {
            var cfg = AppState.Current.Connection;
            if (cfg is null)
            {
                ResultBar.Severity = InfoBarSeverity.Warning;
                ResultBar.Title = "尚未连接";
                ResultBar.Message = "请先在「连接服务端」页连接一个服务端，再查看诊断。";
                ResultBar.IsOpen = true;
                _report = report.ToString();
                return;
            }
            AddInfoRow("目标地址", $"{cfg.Display}（{cfg.KindName}）");
            report.AppendLine($"目标地址：{cfg.Display}（{cfg.KindName}）");
            var start = Stopwatch.StartNew();
            ServerInfo info;
            try
            {
                info = await LanWebApi.GetInfoAsync(cfg);
                start.Stop();
            }
            catch (Exception ex)
            {
                start.Stop();
                AddInfoRow("接口延迟", "不可达");
                var msg = ex is TaskCanceledException ? "连接超时：请检查 IP、端口、防火墙或是否在同一局域网。"
                    : ex is ApiException api && api.Status == 401 ? "访问口令不正确或已失效。"
                    : ex.Message;
                ResultBar.Severity = InfoBarSeverity.Error;
                ResultBar.Title = "连接失败";
                ResultBar.Message = msg;
                ResultBar.IsOpen = true;
                AddCheck(false, "服务端可达性", msg);
                AddCheck(false, "版本兼容性", "未取得 /__api/info，无法判断。");
                AddCheck(false, "协议能力", "未取得 features 字段。");
                report.AppendLine($"连接结果：失败 · {ex.GetType().Name} · {ex.Message}");
                report.AppendLine($"接口延迟：超过 {start.ElapsedMilliseconds} ms");
                _report = report.ToString();
                return;
            }

            var latency = start.ElapsedMilliseconds;
            AddInfoRow("服务端版本", string.IsNullOrEmpty(info.Version) ? "未知（旧版服务端可能不返回）" : "v" + info.Version);
            AddInfoRow("服务端平台", string.IsNullOrEmpty(info.Platform) ? "windows（旧版默认）" : info.Platform);
            AddInfoRow("站点数量", info.Sites.Count.ToString());
            AddInfoRow("接口延迟", $"{latency} ms");
            AddInfoRow("上传 / 只读", $"{(info.Upload ? "允许上传" : "未开启上传")} / {(info.ReadOnly ? "只读" : "非只读")}");
            AddInfoRow("文件管理接口", info.Manage ? "支持 /__api/fs" : "未启用或版本不支持");
            AddInfoRow("服务端能力", info.Features.Count == 0 ? "未返回 features（旧版）" : string.Join("、", info.Features));
            AddInfoRow("本机地址", LocalSummary());
            report.AppendLine($"服务端版本：{(string.IsNullOrEmpty(info.Version) ? "未知" : info.Version)}");
            report.AppendLine($"服务端平台：{(string.IsNullOrEmpty(info.Platform) ? "windows（旧版默认）" : info.Platform)}");
            report.AppendLine($"站点数量：{info.Sites.Count}");
            report.AppendLine($"接口延迟：{latency} ms");
            report.AppendLine($"上传 / 只读 / 管理：{info.Upload} / {info.ReadOnly} / {info.Manage}");
            report.AppendLine($"features：{string.Join(",", info.Features)}");

            var tooOld = LanWebApi.IsTooOld(info, out _, out var minText);
            if (tooOld)
            {
                AddCheck(false, "版本兼容性", $"服务端 v{info.Version} 低于建议的 {minText}，建议升级服务端；客户端仍可继续连接。");
                report.AppendLine($"版本兼容性：过旧（最低建议 {minText}）");
            }
            else
            {
                AddCheck(true, "版本兼容性", $"服务端 v{info.Version} 满足最低建议版本 {minText}。");
                report.AppendLine("版本兼容性：通过");
            }

            var hasFs = info.Features.Contains("fs", StringComparer.OrdinalIgnoreCase) || info.Manage;
            var hasResume = info.Features.Contains("resume", StringComparer.OrdinalIgnoreCase);
            var hasSearch = info.Features.Contains("search", StringComparer.OrdinalIgnoreCase);
            AddCheck(hasResume, "断点续传", hasResume
                ? "服务端已声明 resume 能力；中断的下载会按已下载字节自动续传（最多重试 3 次）。"
                : "服务端未声明 resume 能力，断点续传可能不可用（客户端仍会尝试 Range 续传）。");
            AddCheck(hasFs, "文件管理", hasFs
                ? "服务端支持 /__api/fs（新建文件夹、重命名、删除）。"
                : "服务端未声明 fs 能力或未开启文件管理，浏览页不显示新建 / 重命名 / 删除。");
            AddCheck(true, "搜索与排序", "当前目录搜索和类型 / 时间倒序在客户端本地完成，不依赖服务端额外接口。");
            AddCheck(true, "上传重名策略", LanWebApi.TryParseVersion(info.Version, out var serverVer) && serverVer >= new Version(2, 4, 0)
                ? "服务端 ≥ 2.4.0，支持自动重命名 / 跳过 / 覆盖（X-Lan-Conflict）。"
                : "服务端低于 2.4.0，重名时会退回自动重命名。");
            report.AppendLine($"fs={hasFs} resume={hasResume} search={hasSearch}");

            if (info.Upload)
            {
                AddCheck(true, "上传入口", info.ReadOnly ? "已开启允许上传（服务端处于只读模式，仅收件上传可用）。" : "已开启允许上传。");
            }
            else
            {
                AddCheck(false, "上传入口", "服务端未开启「允许上传」，浏览页的上传按钮和拖入上传会提示不可用。");
            }

            if (IsPrivateHost(cfg.Host))
            {
                AddCheck(true, "局域网环境", "目标地址属于本机或私有局域网网段；若扫描不到，多为防火墙或 AP 隔离导致，可直接用 IP:端口连接。");
            }
            else
            {
                AddCheck(false, "局域网环境", "目标地址不在常见局域网网段（192.168.x.x / 10.x.x.x / 172.16-31.x.x），请确认是否为公网或热点地址。");
            }
            if (latency > 1500)
                AddCheck(false, "接口延迟", $"本次 /__api/info 耗时 {latency} ms，网络较慢，可能存在 Wi-Fi 信号弱或拥塞。");
            else
                AddCheck(true, "接口延迟", $"{latency} ms，连接正常。");

            var okCount = tooOld ? 1 : 0;
            ResultBar.Severity = tooOld ? InfoBarSeverity.Warning : InfoBarSeverity.Success;
            ResultBar.Title = tooOld ? "服务端版本较旧" : "连接正常";
            ResultBar.Message = tooOld
                ? $"服务端 v{info.Version} 低于建议版本 {minText}，部分功能可能缺失；建议升级服务端。"
                : $"已连接到 {info.Platform ?? "windows"} 服务端 v{info.Version}，端口 {cfg.Port} 可达。";
            ResultBar.IsOpen = true;
            _report = report.ToString();
        }
        finally
        {
            _busy = false;
            RetryButton.IsEnabled = true;
        }
    }

    private void AddInfoRow(string label, string value)
    {
        var row = InfoGrid.RowDefinitions.Count;
        InfoGrid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        var l = new TextBlock { Text = label, Style = Application.Current.Resources["CaptionStyle"] as Style, VerticalAlignment = VerticalAlignment.Top };
        var v = new TextBlock { Text = value, TextWrapping = TextWrapping.Wrap, IsTextSelectionEnabled = true };
        Grid.SetRow(l, row);
        Grid.SetRow(v, row);
        Grid.SetColumn(v, 1);
        InfoGrid.Children.Add(l);
        InfoGrid.Children.Add(v);
    }

    private void AddCheck(bool pass, string title, string detail)
    {
        var icon = new FontIcon
        {
            Glyph = pass ? "\uE73E" : "\uE7BA",
            FontSize = 16,
            Foreground = (Brush)Application.Current.Resources[pass ? "SystemFillColorSuccessBrush" : "SystemFillColorCautionBrush"],
            VerticalAlignment = VerticalAlignment.Top,
            Margin = new Thickness(0, 2, 0, 0)
        };
        var text = new StackPanel { Spacing = 2 };
        text.Children.Add(new TextBlock { Text = title, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        text.Children.Add(new TextBlock { Text = detail, TextWrapping = TextWrapping.Wrap, Style = Application.Current.Resources["CaptionStyle"] as Style });
        var grid = new Grid { ColumnSpacing = 10 };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.Children.Add(icon);
        Grid.SetColumn(text, 1);
        grid.Children.Add(text);
        CheckPanel.Children.Add(grid);
    }

    private void Copy_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            var dp = new DataPackage();
            dp.SetText(string.IsNullOrEmpty(_report) ? "尚未生成诊断报告，请先等待检测完成。" : _report);
            Clipboard.SetContent(dp);
            Clipboard.Flush();
            ResultBar.Severity = InfoBarSeverity.Success;
            ResultBar.Title = "已复制";
            ResultBar.Message = "诊断报告已复制到剪贴板。";
            ResultBar.IsOpen = true;
        }
        catch (Exception ex)
        {
            ResultBar.Severity = InfoBarSeverity.Error;
            ResultBar.Title = "复制失败";
            ResultBar.Message = ex.Message;
            ResultBar.IsOpen = true;
        }
    }

    private static bool IsPrivateHost(string host)
    {
        if (string.IsNullOrWhiteSpace(host)) return false;
        if (host.Equals("localhost", StringComparison.OrdinalIgnoreCase)) return true;
        if (!IPAddress.TryParse(host, out var ip)) return true; // 主机名（mDNS / 本地域名）按局域网处理
        if (IPAddress.IsLoopback(ip)) return true;
        if (ip.AddressFamily == System.Net.Sockets.AddressFamily.InterNetwork)
        {
            var b = ip.GetAddressBytes();
            return b[0] == 10 || (b[0] == 172 && b[1] >= 16 && b[1] <= 31) || (b[0] == 192 && b[1] == 168) || (b[0] == 169 && b[1] == 254);
        }
        return ip.IsIPv6LinkLocal || ip.IsIPv6SiteLocal;
    }

    private static string LocalSummary()
    {
        try
        {
            var ips = Dns.GetHostAddresses(Dns.GetHostName())
                .Where(a => a.AddressFamily == System.Net.Sockets.AddressFamily.InterNetwork && !IPAddress.IsLoopback(a))
                .Select(a => a.ToString()).Distinct().Take(3).ToList();
            return ips.Count == 0 ? $"{Environment.MachineName}（未取得局域网 IPv4）" : $"{Environment.MachineName} · {string.Join(" / ", ips)}";
        }
        catch { return Environment.MachineName; }
    }
}