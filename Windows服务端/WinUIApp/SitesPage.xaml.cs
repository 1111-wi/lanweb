using System;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace LanWebDeploy_WinUI;

public sealed partial class SitesPage : Page
{
    public SitesPage()
    {
        InitializeComponent();
        DataContext = AppState.Current;
    }

    private async Task ApplyAsync(Task<BackendState> task)
    {
        var state = await task;
        AppState.Current.Apply(state);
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

    private void SitesList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        RemoveButton.IsEnabled = SitesList.SelectedItem is SiteState;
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

    private async void Up_Click(object sender, RoutedEventArgs e)
    {
        if (SitesList.SelectedIndex <= 0) return;
        var i = SitesList.SelectedIndex;
        await ApplyAsync(BackendClient.CommandAsync("move_site", new { index = i, dir = -1 }));
        SitesList.SelectedIndex = i - 1;
    }

    private async void Down_Click(object sender, RoutedEventArgs e)
    {
        if (SitesList.SelectedIndex < 0 || SitesList.SelectedIndex >= AppState.Current.Sites.Count - 1) return;
        var i = SitesList.SelectedIndex;
        await ApplyAsync(BackendClient.CommandAsync("move_site", new { index = i, dir = 1 }));
        SitesList.SelectedIndex = i + 1;
    }

    private async void Rename_Click(object sender, RoutedEventArgs e)
    {
        if (SitesList.SelectedItem is not SiteState site) return;
        var box = new TextBox { Text = site.Name, SelectionStart = site.Name.Length };
        var dlg = new ContentDialog
        {
            Title = "自定义显示名称",
            Content = box,
            PrimaryButtonText = "保存",
            CloseButtonText = "取消",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = XamlRoot,
        };
        if (await dlg.ShowAsync() == ContentDialogResult.Primary && box.Text.Trim().Length > 0)
        {
            await ApplyAsync(BackendClient.CommandAsync("rename_site", new { index = SitesList.SelectedIndex, name = box.Text.Trim() }));
        }
    }

    private async void Remove_Click(object sender, RoutedEventArgs e)
    {
        if (SitesList.SelectedIndex < 0) return;
        var index = SitesList.SelectedIndex;
        await ApplyAsync(BackendClient.CommandAsync("remove", new { index }));
        RemoveButton.IsEnabled = false;
    }
}
