using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace LanWebClient.WinUI;

public sealed partial class ConnectPage : Page
{
    private bool _busy;

    public ConnectPage()
    {
        InitializeComponent();
        Loaded += (_, _) => RefreshRecent();
    }

    private void RefreshRecent()
    {
        RecentList.ItemsSource = null;
        RecentList.ItemsSource = AppState.Current.Recent;
        RecentEmpty.Visibility = AppState.Current.Recent.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void SetBusy(bool busy, string message = "")
    {
        _busy = busy;
        ConnectButton.IsEnabled = !busy;
        BusyRing.IsActive = busy;
        BusyRing.Visibility = busy ? Visibility.Visible : Visibility.Collapsed;
        if (!string.IsNullOrEmpty(message)) StatusText.Text = message;
    }

    private ServerConfig? ReadManual()
    {
        var raw = HostBox.Text.Trim();
        if (string.IsNullOrEmpty(raw))
        {
            StatusText.Text = "先填写服务端地址。";
            return null;
        }
        if (raw.Contains("://") || raw.Contains('/') || raw.Contains('?') || raw.Count(c => c == ':') == 1)
        {
            var parsed = ServerConfig.Parse(raw);
            if (parsed is null)
            {
                StatusText.Text = "地址格式不正确，例如 192.168.1.5:8899。";
                return null;
            }
            if (parsed.Port == 8897 && PortBox.Value is > 0 and <= 65535 && !raw.Contains(':'))
                parsed.Port = (int)PortBox.Value;
            return parsed;
        }
        return new ServerConfig
        {
            Host = raw,
            Port = PortBox.Value is > 0 and <= 65535 ? (int)PortBox.Value : 8897,
            Pin = PinBox.Password,
            Label = raw
        };
    }

    private async void Connect_Click(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        var cfg = ReadManual();
        if (cfg is null) return;
        await ConnectAsync(cfg);
    }

    private async Task ConnectAsync(ServerConfig cfg)
    {
        if (_busy) return;
        SetBusy(true, "正在连接 " + cfg.Display + " …");
        try
        {
            var info = await LanWebApi.GetInfoAsync(cfg);
            cfg.Platform = info.Platform;
            cfg.Label = ServerConfig.LabelFor(cfg.Host, info.Platform);
            if (LanWebApi.IsTooOld(info, out _, out var minText))
            {
                var dlg = new ContentDialog
                {
                    XamlRoot = App.MainWindow?.Content?.XamlRoot ?? XamlRoot,
                    Title = "服务端版本过旧",
                    Content = $"当前服务端版本为 {info.Version}，本客户端建议至少使用 {minText}（{info.Platform ?? "windows"}）。\n\n" +
                              "可以继续连接，但搜索、断点续传、上传冲突处理等新功能可能不可用。建议同时升级服务端。",
                    PrimaryButtonText = "仍然连接",
                    CloseButtonText = "取消",
                    DefaultButton = ContentDialogButton.Primary
                };
                var choice = await dlg.ShowAsync();
                if (choice != ContentDialogResult.Primary)
                {
                    StatusText.Text = $"已取消：服务端版本过旧（{info.Version}，最低建议 {minText}）。";
                    return;
                }
            }
            var saved = AppState.Current.AddOpenConnection(cfg);
            AppState.Current.Connection = saved;
            AppState.Current.AddRecent(saved);
            HostBox.Text = saved.Display;
            PortBox.Value = saved.Port;
            PinBox.Password = saved.Pin;
            var oldNote = LanWebApi.IsTooOld(info, out _, out _) ? " · 服务端版本较旧" : "";
            StatusText.Text = $"已连接 · v{info.Version} · {info.Sites.Count} 个站点 · 上传{(info.Upload ? "已开启" : "未开启")}{oldNote}";
            App.MainWindow?.RefreshConnections();
            App.MainWindow?.GoTo("browse");
        }
        catch (ApiException ex) when (ex.Status == 401)
        {
            StatusText.Text = "需要访问口令，请在口令框输入后重试。";
            PinBox.Focus(FocusState.Programmatic);
        }
        catch (Exception ex)
        {
            StatusText.Text = "连接失败：" + Friendly(ex);
        }
        finally
        {
            SetBusy(false);
        }
    }

    private void UseRecent_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: ServerConfig cfg }) return;
        HostBox.Text = cfg.Display;
        PortBox.Value = cfg.Port;
        PinBox.Password = cfg.Pin;
        _ = ConnectAsync(cfg.Clone());
    }

    private void UseDiscovered_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: DiscoveredServer found }) return;
        HostBox.Text = found.Config.Display;
        PortBox.Value = found.Config.Port;
        PinBox.Password = "";
        _ = ConnectAsync(found.Config.Clone());
    }

    private async void Discover_Click(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        SetBusy(true, "正在扫描局域网，请稍候…");
        DiscoveryCard.Visibility = Visibility.Visible;
        DiscoveryList.ItemsSource = null;
        try
        {
            var list = await LanDiscovery.ScanAsync();
            DiscoveryList.ItemsSource = list;
            StatusText.Text = list.Count == 0 ? "没有发现运行服务的设备。" : $"发现 {list.Count} 个服务端。";
        }
        catch (Exception ex)
        {
            StatusText.Text = "扫描失败：" + ex.Message;
        }
        finally
        {
            SetBusy(false);
        }
    }

    private async void ScanQr_Click(object sender, RoutedEventArgs e)
    {
        if (_busy) return;
        var dialog = new QrScanDialog { XamlRoot = XamlRoot };
        await dialog.ShowAsync();
        if (string.IsNullOrWhiteSpace(dialog.QrText)) return;
        var cfg = ServerConfig.Parse(dialog.QrText);
        if (cfg is null)
        {
            StatusText.Text = "二维码内容不是有效的连接地址。";
            return;
        }
        HostBox.Text = cfg.Display;
        PortBox.Value = cfg.Port;
        PinBox.Password = cfg.Pin;
        await ConnectAsync(cfg);
    }

    private static string Friendly(Exception ex) => ex switch
    {
        ApiException api when api.Status == 401 => "口令不正确或已过期",
        ApiException api => api.Code,
        TaskCanceledException => "连接超时",
        _ when ex.InnerException is not null => ex.InnerException.Message,
        _ => ex.Message
    };
}
