using System;
using System.IO;
using System.Runtime.InteropServices.WindowsRuntime;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;
using QRCoder;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage;
using Windows.Storage.Pickers;
using Windows.System;
using WinRT.Interop;

namespace LanWebDeploy_WinUI;

public sealed partial class OverviewPage : Page
{
    private string _qrUrl = "";

    public OverviewPage()
    {
        InitializeComponent();
        DataContext = AppState.Current;
        Loaded += (_, _) =>
        {
            AppState.Current.StateChanged += OnStateChanged;
            UpdateQr();
        };
        Unloaded += (_, _) => AppState.Current.StateChanged -= OnStateChanged;
    }

    private void OnStateChanged(object? sender, EventArgs e) => UpdateQr();

    private async Task ApplyAsync(Task<BackendState> task)
    {
        var state = await task;
        AppState.Current.Apply(state);
    }

    private async void StartStop_Click(object sender, RoutedEventArgs e)
    {
        var stopping = AppState.Current.Running;
        var cmd = stopping ? "stop" : "start";
        if (stopping)
        {
            AppState.Current.SetStopping(true);
            // 先让界面绘制出“正在停止”状态，再发起停止请求。
            await Task.Delay(30);
        }

        try
        {
            await ApplyAsync(BackendClient.CommandAsync(cmd));
        }
        finally
        {
            if (stopping) AppState.Current.SetStopping(false);
        }
    }

    private async void Open_Click(object sender, RoutedEventArgs e)
    {
        if (AppState.Current.CanOpen)
        {
            await Launcher.LaunchUriAsync(new Uri(AppState.Current.UrlDisplay));
        }
    }

    private void Copy_Click(object sender, RoutedEventArgs e)
    {
        var package = new DataPackage();
        package.SetText(AppState.Current.UrlDisplay);
        Clipboard.SetContent(package);
    }

    private async void AddHtml_Click(object sender, RoutedEventArgs e)
    {
        var picker = new FileOpenPicker();
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(App.MainWindow!));
        picker.FileTypeFilter.Add(".html");
        picker.FileTypeFilter.Add(".htm");
        var file = await picker.PickSingleFileAsync();
        if (file is not null)
        {
            await ApplyAsync(BackendClient.CommandAsync("add", new { path = file.Path }));
        }
    }

    private async void AddFolder_Click(object sender, RoutedEventArgs e)
    {
        var picker = new FolderPicker();
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(App.MainWindow!));
        picker.FileTypeFilter.Add("*");
        var folder = await picker.PickSingleFolderAsync();
        if (folder is not null)
        {
            await ApplyAsync(BackendClient.CommandAsync("add", new { path = folder.Path }));
        }
    }

    private void OpenSettings_Click(object sender, RoutedEventArgs e)
    {
        App.MainWindow?.GoTo("settings");
    }

    private void Page_DragOver(object sender, DragEventArgs e)
    {
        if (!e.DataView.Contains(StandardDataFormats.StorageItems)) return;
        e.AcceptedOperation = DataPackageOperation.Copy;
        e.DragUIOverride.Caption = "添加到发布站点";
    }

    private async void Page_Drop(object sender, DragEventArgs e)
    {
        if (!e.DataView.Contains(StandardDataFormats.StorageItems)) return;
        e.Handled = true;
        var items = await e.DataView.GetStorageItemsAsync();
        foreach (var item in items)
        {
            await ApplyAsync(BackendClient.CommandAsync("add", new { path = item.Path }));
        }
    }

    private void UpdateQr()
    {
        if (!AppState.Current.Running)
        {
            QrImage.Source = null;
            _qrUrl = "";
            return;
        }

        var url = AppState.Current.UrlDisplay;
        if (url == _qrUrl && QrImage.Source is not null)
        {
            return;
        }

        try
        {
            using var generator = new QRCodeGenerator();
            using var data = generator.CreateQrCode(url, QRCodeGenerator.ECCLevel.M, true);
            var matrix = data.ModuleMatrix;
            const int scale = 7;
            var side = matrix.Count * scale;
            var bitmap = new WriteableBitmap(side, side);
            using var stream = bitmap.PixelBuffer.AsStream();
            var pixels = new byte[side * side * 4];
            for (var i = 0; i < pixels.Length; i += 4)
            {
                pixels[i] = 255;
                pixels[i + 1] = 255;
                pixels[i + 2] = 255;
                pixels[i + 3] = 255;
            }
            for (var y = 0; y < matrix.Count; y++)
            {
                for (var x = 0; x < matrix[y].Count; x++)
                {
                    if (!matrix[y][x]) continue;
                    for (var dy = 0; dy < scale; dy++)
                    {
                        var row = (y * scale + dy) * side;
                        for (var dx = 0; dx < scale; dx++)
                        {
                            var idx = (row + x * scale + dx) * 4;
                            pixels[idx] = 0;
                            pixels[idx + 1] = 0;
                            pixels[idx + 2] = 0;
                            pixels[idx + 3] = 255;
                        }
                    }
                }
            }
            stream.Write(pixels, 0, pixels.Length);
            bitmap.Invalidate();
            QrImage.Source = bitmap;
            _qrUrl = url;
        }
        catch
        {
            QrImage.Source = null;
        }
    }
}
