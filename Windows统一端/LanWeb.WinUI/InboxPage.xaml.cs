using System;
using System.Diagnostics;
using System.IO;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace LanWebDeploy_WinUI;

public sealed partial class InboxPage : Page
{
    public InboxPage()
    {
        InitializeComponent();
        DataContext = AppState.Current;
    }

    private async void OpenFolder_Click(object sender, RoutedEventArgs e)
    {
        var state = await BackendClient.CommandAsync("inbox_open");
        AppState.Current.Apply(state);
    }

    private void OpenFile_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: InboxFileState file }) return;
        var path = Path.Combine(AppState.Current.InboxDir, file.Name);
        try
        {
            if (!File.Exists(path)) return;
            Process.Start(new ProcessStartInfo(path) { UseShellExecute = true });
        }
        catch
        {
        }
    }

    private async void DeleteFile_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: InboxFileState file }) return;
        var state = await BackendClient.CommandAsync("inbox_delete", new { name = file.Name });
        AppState.Current.Apply(state);
    }

    private async void Clear_Click(object sender, RoutedEventArgs e)
    {
        var dialog = new ContentDialog
        {
            Title = "清空上传收件箱？",
            Content = "收件箱里的文件会被全部删除，且无法恢复。",
            PrimaryButtonText = "清空",
            CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Close,
            XamlRoot = XamlRoot,
        };
        if (await dialog.ShowAsync() != ContentDialogResult.Primary) return;
        var state = await BackendClient.CommandAsync("inbox_clear");
        AppState.Current.Apply(state);
    }
}