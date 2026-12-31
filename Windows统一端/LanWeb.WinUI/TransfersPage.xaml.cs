using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace LanWebClient.WinUI;

public sealed partial class TransfersPage : Page
{
    private readonly DispatcherTimer _timer = new() { Interval = TimeSpan.FromMilliseconds(500) };

    public TransfersPage()
    {
        InitializeComponent();
        Loaded += (_, _) =>
        {
            TaskList.ItemsSource = TransferManager.Current.Tasks;
            RefreshSummary();
            _timer.Tick += (_, _) => RefreshSummary();
            _timer.Start();
        };
        Unloaded += (_, _) => _timer.Stop();
    }

    private void RefreshSummary()
    {
        var tasks = TransferManager.Current.Tasks;
        var active = tasks.Count(x => x.IsActive);
        ActiveText.Text = active.ToString();
        TotalText.Text = tasks.Count.ToString();
        var downloads = tasks.Count(x => x.Direction == "下载");
        var uploads = tasks.Count(x => x.Direction == "上传");
        SummaryText.Text = $"下载 {downloads} · 上传 {uploads}";
        EmptyPanel.Visibility = tasks.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void Cancel_Click(object sender, RoutedEventArgs e)
    {
        if (sender is Button { Tag: TransferTask task })
            TransferManager.Current.Cancel(task);
    }

    private void ClearFinished_Click(object sender, RoutedEventArgs e)
    {
        TransferManager.Current.ClearFinished();
        RefreshSummary();
    }

    private void OpenFolder_Click(object sender, RoutedEventArgs e)
    {
        var folder = AppState.Current.Settings.EffectiveDownloadFolder;
        try
        {
            Directory.CreateDirectory(folder);
            Process.Start(new ProcessStartInfo("explorer.exe", folder) { UseShellExecute = true });
        }
        catch { }
    }

    private void OpenTaskFolder_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: TransferTask task }) return;
        var path = task.Direction == "下载"
            ? (string.IsNullOrEmpty(task.SavedPath) ? task.LocalPath : task.SavedPath)
            : task.LocalPath;
        try
        {
            var folder = Directory.Exists(path) ? path : Path.GetDirectoryName(path);
            if (!string.IsNullOrEmpty(folder) && Directory.Exists(folder))
                Process.Start(new ProcessStartInfo("explorer.exe", folder) { UseShellExecute = true });
        }
        catch { }
    }
}
