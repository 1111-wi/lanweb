using System;
using System.Diagnostics;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace LanWebDeploy_WinUI;

public sealed partial class ServicePage : Page
{
    private bool _loading = true;

    public ServicePage()
    {
        InitializeComponent();
        DataContext = AppState.Current;
        Loaded += (_, _) =>
        {
            if (PortBox.Text != AppState.Current.PortText)
            {
                PortBox.Text = AppState.Current.PortText;
            }
            if (IpCombo.Items.Count > 0 && IpCombo.SelectedIndex < 0)
            {
                IpCombo.SelectedIndex = Math.Clamp(AppState.Current.SelectedIp, 0, IpCombo.Items.Count - 1);
            }
            DispatcherQueue.TryEnqueue(() => _loading = false);
        };
    }

    private void ApplyState(BackendState state)
    {
        _loading = true;
        AppState.Current.Apply(state);
        if (PortBox.FocusState == FocusState.Unfocused && PortBox.Text != AppState.Current.PortText)
        {
            PortBox.Text = AppState.Current.PortText;
        }
        DispatcherQueue.TryEnqueue(() =>
        {
            if (IpCombo.Items.Count > 0 && IpCombo.SelectedIndex < 0)
            {
                IpCombo.SelectedIndex = Math.Clamp(AppState.Current.SelectedIp, 0, IpCombo.Items.Count - 1);
            }
            _loading = false;
        });
    }

    private async Task SendConfigAsync(object config)
    {
        if (_loading) return;
        var state = await BackendClient.SetConfigAsync(config);
        ApplyState(state);
    }

    private object CurrentConfig() => new
    {
        port = int.TryParse(PortBox.Text, out var p) && p is > 0 and <= 65535 ? p : AppState.Current.Port,
        ip = IpCombo.SelectedIndex >= 0 ? IpCombo.SelectedIndex : AppState.Current.SelectedIp,
        read_only = ReadOnlyToggle.IsOn,
        live = LiveToggle.IsOn,
        auth = AuthToggle.IsOn,
        auth_ttl = TtlCombo.SelectedIndex >= 0 ? TtlCombo.SelectedIndex : AppState.Current.AuthTtl,
        upload = UploadToggle.IsOn,
        inbox = AppState.Current.Inbox,
    };

    private async void PortBox_LostFocus(object sender, RoutedEventArgs e)
    {
        if (_loading) return;
        if (!int.TryParse(PortBox.Text, out var port) || port is < 1 or > 65535)
        {
            PortBox.Text = AppState.Current.PortText;
            return;
        }
        await SendConfigAsync(CurrentConfig());
    }

    private async void IpCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_loading) return;
        await SendConfigAsync(CurrentConfig());
    }

    private async void TtlCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_loading) return;
        await SendConfigAsync(CurrentConfig());
    }

    private async void ReadOnlyToggle_Toggled(object sender, RoutedEventArgs e)
        => await SendConfigAsync(CurrentConfig());

    private async void LiveToggle_Toggled(object sender, RoutedEventArgs e)
        => await SendConfigAsync(CurrentConfig());

    private async void AuthToggle_Toggled(object sender, RoutedEventArgs e)
        => await SendConfigAsync(CurrentConfig());

    private async void UploadToggle_Toggled(object sender, RoutedEventArgs e)
        => await SendConfigAsync(CurrentConfig());

    private async void RegenPin_Click(object sender, RoutedEventArgs e)
    {
        ApplyState(await BackendClient.CommandAsync("regen"));
    }

    private async void RefreshIp_Click(object sender, RoutedEventArgs e)
    {
        _loading = true;
        ApplyState(await BackendClient.CommandAsync("refresh_ip"));
        _loading = false;
    }

    private async void ChooseInbox_Click(object sender, RoutedEventArgs e)
    {
        var picker = new FolderPicker();
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(App.MainWindow!));
        picker.FileTypeFilter.Add("*");
        var folder = await picker.PickSingleFolderAsync();
        if (folder is null) return;

        var state = await BackendClient.SetConfigAsync(new
        {
            port = AppState.Current.Port,
            ip = AppState.Current.SelectedIp,
            read_only = ReadOnlyToggle.IsOn,
            live = LiveToggle.IsOn,
            auth = AuthToggle.IsOn,
            auth_ttl = TtlCombo.SelectedIndex,
            upload = UploadToggle.IsOn,
            inbox = folder.Path,
        });
        ApplyState(state);
    }

    private void OpenInbox_Click(object sender, RoutedEventArgs e)
    {
        try
        {
            Process.Start(new ProcessStartInfo(AppState.Current.Inbox) { UseShellExecute = true });
        }
        catch
        {
        }
    }
}
