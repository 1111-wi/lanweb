using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage;
using Windows.Storage.Pickers;

namespace LanWebClient.WinUI;

public sealed partial class BrowsePage : Page
{
    private ServerConfig? _cfg;
    private ServerInfo? _info;
    private string _boundKey = "";
    private string _location = "";
    private string _prefix = "/";
    private string _prefixId = "";
    private string _kind = "dir";
    private string _siteName = "";
    private string _siteKind = "";
    private string _pagePath = "";
    private List<RemoteEntry> _allEntries = new();
    private List<RemoteEntry> _filtered = new();
    private bool _ready;
    private bool _multi;
    private bool _canManage;
    private bool _dialogOpen;
    private bool _syncingSettings;
    private int _loadSeq;
    private readonly List<string> _history = new();
    private int _historyIndex = -1;

    private ListViewBase ActiveView => EntryGrid.Visibility == Visibility.Visible ? EntryGrid : EntryList;

    public BrowsePage()
    {
        InitializeComponent();
        MessageBar.Closed += (_, _) => { };
        AddShortcut(Windows.System.VirtualKey.F5, Windows.System.VirtualKeyModifiers.None, () => { _ = ReloadAsync(); });
        AddShortcut(Windows.System.VirtualKey.Left, Windows.System.VirtualKeyModifiers.Menu, () => { _ = GoBackAsync(); });
        AddShortcut(Windows.System.VirtualKey.Right, Windows.System.VirtualKeyModifiers.Menu, () => { _ = GoForwardAsync(); });
        AddShortcut(Windows.System.VirtualKey.Up, Windows.System.VirtualKeyModifiers.Menu, () => { _ = GoUpAsync(); });
        AddShortcut(Windows.System.VirtualKey.A, Windows.System.VirtualKeyModifiers.Control, () =>
        {
            if (_kind == "root") return;
            if (!_multi) EnterSelection();
            SelectAll_Click(this, new RoutedEventArgs());
        });
        AddShortcut(Windows.System.VirtualKey.F2, Windows.System.VirtualKeyModifiers.None, () =>
        {
            if (!_multi || !_canManage || _kind != "dir") return;
            var sel = GetSelectedEntries();
            if (sel.Count == 1) _ = RenameEntryAsync(sel[0]);
        });
        AddShortcut(Windows.System.VirtualKey.Delete, Windows.System.VirtualKeyModifiers.None, () =>
        {
            if (!_multi || !_canManage || _kind != "dir") return;
            var entries = GetSelectedEntries().Where(x => !x.Site).ToList();
            if (entries.Count > 0) _ = DeleteEntriesAsync(entries);
        });
    }

    private void AddShortcut(Windows.System.VirtualKey key, Windows.System.VirtualKeyModifiers mods, Action action)
    {
        var accelerator = new KeyboardAccelerator { Key = key, Modifiers = mods };
        accelerator.Invoked += (_, e) =>
        {
            try
            {
                if (XamlRoot is not null && FocusManager.GetFocusedElement(XamlRoot) is TextBox) return;
            }
            catch { }
            e.Handled = true;
            action();
        };
        KeyboardAccelerators.Add(accelerator);
    }

    private void BrowsePage_Loaded(object sender, RoutedEventArgs e)
    {
        if (!_ready)
        {
            _ready = true;
            ApplySettingsToUi();
        }
        _ = ReloadAsync();
    }

    /// <summary>切换到当前连接或刷新当前目录（不改动导航历史）。</summary>
    public async Task ReloadAsync()
    {
        var cfg = AppState.Current.Connection;
        if (cfg is null)
        {
            App.MainWindow?.GoTo("connect");
            return;
        }
        var key = AppState.KeyOf(cfg);
        var switched = _boundKey != key;
        _cfg = cfg;
        _boundKey = key;
        ApplySettingsToUi();

        if (switched)
        {
            _info = null;
            _canManage = false;
            _location = "";
            _prefix = "/";
            _prefixId = "";
            _kind = "dir";
            _siteName = "";
            _siteKind = "";
            _pagePath = "";
            _history.Clear();
            _historyIndex = -1;
            ExitSelectionInternal();
            _allEntries = new();
            _filtered = new();
            EntryList.ItemsSource = null;
            EntryGrid.ItemsSource = null;
            SearchBox.Text = "";
            BuildBreadcrumb();
        }

        _ = RefreshInfoAsync();
        if (switched) await NavigateAsync("", true);
        else await LoadAsync(_location);
    }

    private async Task RefreshInfoAsync()
    {
        var cfg = _cfg;
        if (cfg is null) return;
        var key = AppState.KeyOf(cfg);
        try
        {
            var info = await LanWebApi.GetInfoAsync(cfg);
            if (_cfg is null || _boundKey != key || AppState.KeyOf(_cfg) != key) return;
            _info = info;
            _canManage = info.Manage;
            ApplyCapabilities();
            UpdateSelectionUi();
        }
        catch { }
    }

    private void ApplyCapabilities()
    {
        if (!_ready) return;
        var upload = _info?.Upload ?? false;
        UploadButton.Visibility = upload ? Visibility.Visible : Visibility.Collapsed;
        UploadButton.IsEnabled = upload;
        var manageVisible = _canManage ? Visibility.Visible : Visibility.Collapsed;
        NewFolderButton.Visibility = manageVisible;
        RenameButton.Visibility = manageVisible;
        DeleteButton.Visibility = manageVisible;
        UpdateSelectionUi();
    }

    private void ApplySettingsToUi()
    {
        if (!_ready) return;
        _syncingSettings = true;
        try
        {
            var s = AppState.Current.Settings;
            var grid = s.ViewMode == "grid";
            EntryGrid.Visibility = grid ? Visibility.Visible : Visibility.Collapsed;
            EntryList.Visibility = grid ? Visibility.Collapsed : Visibility.Visible;
            ListHeader.Visibility = grid ? Visibility.Collapsed : Visibility.Visible;
            ViewButton.Content = grid ? "详细信息" : "大图标";

            var sortIdx = s.Sort switch { "type" => 1, "time" => 2, "size" => 3, _ => 0 };
            if (SortBox.SelectedIndex != sortIdx) SortBox.SelectedIndex = sortIdx;
            SortDirButton.Content = s.SortDesc ? "降序 ↓" : "升序 ↑";
            UpdateHeaderSortIndicators();

            var conflict = s.UploadConflict;
            ConflictRename.IsChecked = conflict == "rename";
            ConflictSkip.IsChecked = conflict == "skip";
            ConflictOverwrite.IsChecked = conflict == "overwrite";
        }
        finally
        {
            _syncingSettings = false;
        }
        UpdateSelectionUi();
    }

    private void UpdateHeaderSortIndicators()
    {
        var s = AppState.Current.Settings;
        var d = s.SortDesc;
        NameHeaderText.Text = "名称" + (s.Sort is "name" or "" ? (d ? " ↓" : " ↑") : "");
        TimeHeaderText.Text = "修改日期" + (s.Sort == "time" ? (d ? " ↓" : " ↑") : "");
        TypeHeaderText.Text = "类型" + (s.Sort == "type" ? (d ? " ↓" : " ↑") : "");
        SizeHeaderText.Text = "大小" + (s.Sort == "size" ? (d ? " ↓" : " ↑") : "");
    }

    // ===== 导航历史：后退 / 前进 / 向上 / 面包屑 =====

    private async Task NavigateAsync(string location, bool recordHistory)
    {
        if (_cfg is null) return;
        location = (location ?? "").Trim('/');
        if (recordHistory)
        {
            var sameCurrent = _historyIndex >= 0 && _historyIndex < _history.Count && _history[_historyIndex] == location;
            if (!sameCurrent)
            {
                if (_historyIndex < _history.Count - 1)
                    _history.RemoveRange(_historyIndex + 1, _history.Count - _historyIndex - 1);
                _history.Add(location);
                _historyIndex = _history.Count - 1;
            }
        }
        await LoadAsync(location);
        UpdateNavButtons();
    }

    private async Task LoadAsync(string location)
    {
        if (_cfg is null) return;
        var cfg = _cfg;
        var cfgKey = AppState.KeyOf(cfg);
        var seq = ++_loadSeq;
        LoadingBar.Visibility = Visibility.Visible;
        MessageBar.IsOpen = false;
        try
        {
            var page = await LanWebApi.ListAsync(cfg, location ?? "");
            if (seq != _loadSeq || _cfg is null || AppState.KeyOf(_cfg) != cfgKey) return;

            _location = (location ?? "").Trim('/');
            _prefix = string.IsNullOrEmpty(page.Prefix) ? "/" : page.Prefix;
            _prefixId = _prefix.Trim('/');
            _kind = page.Kind;
            _siteName = page.SiteName;
            _siteKind = page.SiteKind;
            _pagePath = page.Path ?? "";

            var list = new List<RemoteEntry>();
            if (page.Kind == "root")
            {
                foreach (var site in page.Sites)
                {
                    list.Add(new RemoteEntry
                    {
                        Name = site.Name,
                        Url = string.IsNullOrEmpty(site.Url) ? "/" + site.Id + "/" : site.Url,
                        Site = true,
                        Id = site.Id,
                        FullPath = site.Id,
                    });
                }
            }
            else
            {
                list.AddRange(page.Entries);
            }

            _allEntries = list;
            BuildBreadcrumb();
            UpdateNavButtons();
            RefreshView();
            ApplyCapabilities();
            if (EntryGrid.Visibility == Visibility.Visible) _ = LoadThumbsAsync();
        }
        catch (ApiException ex) when (ex.Status == 401)
        {
            if (seq == _loadSeq) App.MainWindow?.GoTo("connect");
        }
        catch (Exception ex)
        {
            if (seq == _loadSeq)
                ShowMessage("无法访问文件夹", FsErrorText(ex), InfoBarSeverity.Error);
        }
        finally
        {
            if (seq == _loadSeq) LoadingBar.Visibility = Visibility.Collapsed;
        }
    }

    private void BuildBreadcrumb()
    {
        BreadcrumbPanel.Children.Clear();
        var nodes = new List<(string label, string loc)>();
        if (_kind == "root")
        {
            nodes.Add(("全部站点", ""));
        }
        else
        {
            var hasRoot = _prefixId.Length > 0 || _info?.Multi == true;
            if (hasRoot) nodes.Add(("全部站点", ""));
            if (!string.IsNullOrEmpty(_siteName))
                nodes.Add((_siteName, _prefixId));
            else
                nodes.Add(("站点", _prefixId));

            var rel = _pagePath.Trim('/');
            if (rel.Length > 0)
            {
                var acc = "";
                foreach (var seg in rel.Split('/', StringSplitOptions.RemoveEmptyEntries))
                {
                    acc = acc.Length == 0 ? seg : acc + "/" + seg;
                    var loc = _prefixId.Length > 0 ? _prefixId + "/" + acc : acc;
                    nodes.Add((seg, loc));
                }
            }
        }

        for (var i = 0; i < nodes.Count; i++)
        {
            if (i > 0)
            {
                BreadcrumbPanel.Children.Add(new FontIcon
                {
                    Glyph = "\uE76C",
                    FontSize = 10,
                    VerticalAlignment = VerticalAlignment.Center,
                    Opacity = 0.55,
                    Margin = new Thickness(1, 0, 1, 0),
                });
            }
            var last = i == nodes.Count - 1;
            if (last)
            {
                var current = new TextBlock
                {
                    Text = nodes[i].label,
                    FontSize = 13,
                    FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                    VerticalAlignment = VerticalAlignment.Center,
                    Margin = new Thickness(6, 3, 6, 3),
                    TextTrimming = TextTrimming.CharacterEllipsis,
                    MaxWidth = 220,
                };
                ToolTipService.SetToolTip(current, nodes[i].label);
                BreadcrumbPanel.Children.Add(current);
            }
            else
            {
                var target = nodes[i].loc;
                var button = new Button
                {
                    Content = nodes[i].label,
                    Style = (Style)Resources["BreadcrumbButtonStyle"],
                    VerticalAlignment = VerticalAlignment.Center,
                };
                ToolTipService.SetToolTip(button, nodes[i].label);
                button.Click += async (_, _) => await NavigateAsync(target, true);
                BreadcrumbPanel.Children.Add(button);
            }
        }
    }

    private void UpdateNavButtons()
    {
        if (!_ready) return;
        BackButton.IsEnabled = _historyIndex > 0;
        ForwardButton.IsEnabled = _historyIndex >= 0 && _historyIndex < _history.Count - 1;
        UpButton.IsEnabled = !string.IsNullOrEmpty(_location);
    }

    private async void Back_Click(object sender, RoutedEventArgs e) => await GoBackAsync();

    private async Task GoBackAsync()
    {
        if (_historyIndex <= 0) return;
        _historyIndex--;
        await LoadAsync(_history[_historyIndex]);
        UpdateNavButtons();
    }

    private async void Forward_Click(object sender, RoutedEventArgs e) => await GoForwardAsync();

    private async Task GoForwardAsync()
    {
        if (_historyIndex < 0 || _historyIndex >= _history.Count - 1) return;
        _historyIndex++;
        await LoadAsync(_history[_historyIndex]);
        UpdateNavButtons();
    }

    private async void Up_Click(object sender, RoutedEventArgs e) => await GoUpAsync();

    private async Task GoUpAsync()
    {
        if (string.IsNullOrEmpty(_location)) return;
        var idx = _location.TrimEnd('/').LastIndexOf('/');
        var next = idx > 0 ? _location[..idx] : "";
        await NavigateAsync(next, true);
    }

    private async void Refresh_Click(object sender, RoutedEventArgs e) => await ReloadAsync();

    // ===== 列表视图 / 排序 / 搜索 =====

    private void RefreshView()
    {
        if (!_ready) return;
        var q = SearchBox?.Text?.Trim() ?? "";
        IEnumerable<RemoteEntry> source = _allEntries;
        if (q.Length > 0)
            source = source.Where(e => e.Name.Contains(q, StringComparison.OrdinalIgnoreCase));

        var s = AppState.Current.Settings;
        var desc = s.SortDesc;
        var ordered = source.OrderByDescending(e => e.Site).ThenByDescending(e => e.Dir);
        IOrderedEnumerable<RemoteEntry> sorted = s.Sort switch
        {
            "type" => desc
                ? ordered.ThenByDescending(e => Path.GetExtension(e.Name), StringComparer.OrdinalIgnoreCase).ThenByDescending(e => e.Name, StringComparer.OrdinalIgnoreCase)
                : ordered.ThenBy(e => Path.GetExtension(e.Name), StringComparer.OrdinalIgnoreCase).ThenBy(e => e.Name, StringComparer.OrdinalIgnoreCase),
            "time" => desc
                ? ordered.ThenByDescending(e => e.Mtime).ThenByDescending(e => e.Name, StringComparer.OrdinalIgnoreCase)
                : ordered.ThenBy(e => e.Mtime).ThenBy(e => e.Name, StringComparer.OrdinalIgnoreCase),
            "size" => desc
                ? ordered.ThenByDescending(e => e.Size).ThenByDescending(e => e.Name, StringComparer.OrdinalIgnoreCase)
                : ordered.ThenBy(e => e.Size).ThenBy(e => e.Name, StringComparer.OrdinalIgnoreCase),
            _ => desc
                ? ordered.ThenByDescending(e => e.Name, StringComparer.OrdinalIgnoreCase)
                : ordered.ThenBy(e => e.Name, StringComparer.OrdinalIgnoreCase),
        };
        _filtered = sorted.ToList();

        var selected = _multi ? GetSelectedEntries() : new List<RemoteEntry>();
        EntryList.ItemsSource = null;
        EntryGrid.ItemsSource = null;
        EntryList.ItemsSource = _filtered;
        EntryGrid.ItemsSource = _filtered;
        if (_multi && selected.Count > 0) ApplySelectionToViews(selected);

        EmptyPanel.Visibility = _filtered.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        EmptyText.Text = q.Length > 0
            ? "没有与搜索条件匹配的项目"
            : (_kind == "root" ? "还没有发布站点" : "此文件夹为空");
        UpdateSelectionUi();
    }

    private void Search_TextChanged(object sender, TextChangedEventArgs e)
    {
        if (!_ready) return;
        RefreshView();
    }

    private void Sort_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_ready || _syncingSettings) return;
        var tag = (SortBox.SelectedItem as ComboBoxItem)?.Tag as string ?? "name";
        var s = AppState.Current.Settings;
        if (s.Sort == tag) return;
        s.Sort = tag;
        AppState.Current.SaveSettings();
        UpdateHeaderSortIndicators();
        RefreshView();
    }

    private void SortDir_Click(object sender, RoutedEventArgs e)
    {
        var s = AppState.Current.Settings;
        s.SortDesc = !s.SortDesc;
        AppState.Current.SaveSettings();
        _syncingSettings = true;
        try
        {
            SortDirButton.Content = s.SortDesc ? "降序 ↓" : "升序 ↑";
            UpdateHeaderSortIndicators();
        }
        finally { _syncingSettings = false; }
        RefreshView();
    }

    private void Header_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button { Tag: string tag }) return;
        var s = AppState.Current.Settings;
        if (s.Sort == tag) s.SortDesc = !s.SortDesc;
        else { s.Sort = tag; s.SortDesc = false; }
        AppState.Current.SaveSettings();
        ApplySettingsToUi();
        RefreshView();
    }

    private void ViewButton_Click(object sender, RoutedEventArgs e)
    {
        var selected = _multi ? GetSelectedEntries() : new List<RemoteEntry>();
        var s = AppState.Current.Settings;
        s.ViewMode = s.ViewMode == "grid" ? "list" : "grid";
        AppState.Current.SaveSettings();
        ApplySettingsToUi();
        if (_multi && selected.Count > 0) ApplySelectionToViews(selected);
        if (EntryGrid.Visibility == Visibility.Visible) _ = LoadThumbsAsync();
        UpdateSelectionUi();
    }

    private void ApplySelectionToViews(List<RemoteEntry> selected)
    {
        try { EntryList.SelectedItems.Clear(); } catch { }
        try { EntryGrid.SelectedItems.Clear(); } catch { }
        foreach (var item in selected)
        {
            if (!_filtered.Contains(item)) continue;
            item.Selected = true;
            try { EntryList.SelectedItems.Add(item); } catch { }
            try { EntryGrid.SelectedItems.Add(item); } catch { }
        }
    }

    private void Conflict_Click(object sender, RoutedEventArgs e)
    {
        if (sender is ToggleMenuFlyoutItem { Tag: string mode })
        {
            AppState.Current.Settings.UploadConflict = mode;
            AppState.Current.SaveSettings();
            ApplySettingsToUi();
        }
    }

    private async Task LoadThumbsAsync()
    {
        var cfg = _cfg;
        if (cfg is null) return;
        var seq = _loadSeq;
        var targets = _filtered.Where(e => !e.Site && !e.Dir && e.Thumb is null && IsImage(e.Name)).Take(150).ToList();
        foreach (var e in targets)
        {
            if (seq != _loadSeq) return;
            try
            {
                var bmp = new BitmapImage { DecodePixelWidth = 96 };
                bmp.UriSource = new Uri(cfg.Url(e.Url));
                e.Thumb = bmp;
                await Task.Delay(8);
            }
            catch { }
        }
    }

    private static bool IsImage(string name)
    {
        var ext = Path.GetExtension(name).ToLowerInvariant();
        return ext is ".jpg" or ".jpeg" or ".png" or ".gif" or ".bmp" or ".webp";
    }

    // ===== 打开条目 / 文件操作 =====

    private async void Entry_ItemClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is not RemoteEntry entry || _cfg is null || _multi) return;
        await OpenEntryAsync(entry);
    }

    private async Task OpenEntryAsync(RemoteEntry entry)
    {
        if (_cfg is null) return;
        if (entry.Site)
        {
            await NavigateAsync(entry.FullPath, true);
            return;
        }
        if (entry.Dir)
        {
            var rel = entry.FullPath.Trim('/');
            var next = string.IsNullOrEmpty(_prefixId) ? rel : _prefixId + "/" + rel;
            await NavigateAsync(next, true);
            return;
        }
        await ShowFileOptionsAsync(entry);
    }

    private enum FileOption { None, Download, Browser, CopyLink, Rename, Delete }

    /// <summary>单击文件弹出操作选项：下载 / 在浏览器打开 / 复制下载链接 / 重命名 / 删除。</summary>
    private async Task ShowFileOptionsAsync(RemoteEntry entry)
    {
        if (_cfg is null || _dialogOpen) return;
        _dialogOpen = true;
        var choice = FileOption.None;
        try
        {
            var panel = new StackPanel { Spacing = 8, MinWidth = 320 };
            panel.Children.Add(new TextBlock
            {
                Text = entry.Name,
                FontSize = 16,
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold,
                TextWrapping = TextWrapping.Wrap,
            });
            panel.Children.Add(new TextBlock
            {
                Text = entry.Meta,
                FontSize = 12,
                Opacity = 0.65,
                TextWrapping = TextWrapping.Wrap,
            });
            var dialog = new ContentDialog
            {
                XamlRoot = DialogXamlRoot(),
                Title = "文件操作",
                Content = panel,
                CloseButtonText = "取消",
                DefaultButton = ContentDialogButton.Close,
            };
            void AddOption(string text, FileOption option)
            {
                var button = new Button
                {
                    Content = text,
                    HorizontalAlignment = HorizontalAlignment.Stretch,
                    HorizontalContentAlignment = HorizontalAlignment.Left,
                };
                button.Click += (_, _) => { choice = option; dialog.Hide(); };
                panel.Children.Add(button);
            }
            AddOption("下载", FileOption.Download);
            AddOption("在浏览器打开", FileOption.Browser);
            AddOption("复制下载链接", FileOption.CopyLink);
            if (_canManage && _kind == "dir" && !entry.Site)
            {
                AddOption("重命名", FileOption.Rename);
                AddOption("删除", FileOption.Delete);
            }
            await dialog.ShowAsync();
        }
        catch (Exception ex)
        {
            ShowMessage("无法打开选项", ex.Message, InfoBarSeverity.Error);
        }
        finally
        {
            _dialogOpen = false;
        }

        switch (choice)
        {
            case FileOption.Download: await DownloadEntryAsync(entry); break;
            case FileOption.Browser: await OpenInBrowserAsync(entry); break;
            case FileOption.CopyLink: CopyDownloadLink(entry); break;
            case FileOption.Rename: await RenameEntryAsync(entry); break;
            case FileOption.Delete: await DeleteEntriesAsync(new List<RemoteEntry> { entry }); break;
        }
    }

    private async void Entry_RightTapped(object sender, RightTappedRoutedEventArgs e)
    {
        if (sender is not FrameworkElement el || el.DataContext is not RemoteEntry entry) return;
        e.Handled = true;
        var flyout = new MenuFlyout();
        void AddItem(string text, Func<Task> action)
        {
            var item = new MenuFlyoutItem { Text = text };
            item.Click += async (_, _) => await action();
            flyout.Items.Add(item);
        }
        if (entry.Site)
        {
            AddItem("打开", async () => await OpenEntryAsync(entry));
            AddItem("下载整个站点", async () => await DownloadSiteAsync(entry));
        }
        else if (entry.Dir)
        {
            AddItem("打开", async () => await OpenEntryAsync(entry));
            AddItem("下载文件夹", async () => await DownloadFolderAsync(entry));
        }
        else
        {
            AddItem("下载", async () => await DownloadEntryAsync(entry));
            AddItem("在浏览器打开", async () => await OpenInBrowserAsync(entry));
            AddItem("复制下载链接", () => { CopyDownloadLink(entry); return Task.CompletedTask; });
        }
        if (_canManage && _kind == "dir" && !entry.Site)
        {
            flyout.Items.Add(new MenuFlyoutSeparator());
            AddItem("重命名", async () => await RenameEntryAsync(entry));
            AddItem("删除", async () => await DeleteEntriesAsync(new List<RemoteEntry> { entry }));
        }
        flyout.ShowAt(el);
    }

    private async Task OpenInBrowserAsync(RemoteEntry entry)
    {
        if (_cfg is null) return;
        try { await Windows.System.Launcher.LaunchUriAsync(new Uri(_cfg.Url(entry.Url))); } catch { }
    }

    private void CopyDownloadLink(RemoteEntry entry)
    {
        if (_cfg is null) return;
        try
        {
            var dp = new DataPackage();
            dp.SetText(_cfg.Url(entry.Url));
            Clipboard.SetContent(dp);
            Clipboard.Flush();
            ShowMessage("已复制", "下载链接已复制到剪贴板。", InfoBarSeverity.Success);
        }
        catch (Exception ex)
        {
            ShowMessage("复制失败", ex.Message, InfoBarSeverity.Error);
        }
    }

    private async void Browser_Click(object sender, RoutedEventArgs e)
    {
        if (_cfg is null) return;
        try
        {
            await Windows.System.Launcher.LaunchUriAsync(new Uri(_cfg.Url(CurrentBrowserPath())));
        }
        catch { }
    }

    private string CurrentBrowserPath()
    {
        if (_kind == "root") return "/";
        var segs = _pagePath.Trim('/').Split('/', StringSplitOptions.RemoveEmptyEntries)
            .Select(Uri.EscapeDataString);
        var rel = string.Join("/", segs);
        var suffix = _kind == "page" || rel.Length == 0 ? "" : "/";
        if (string.IsNullOrEmpty(_prefixId))
            return "/" + rel + suffix;
        return "/" + _prefixId + "/" + rel + suffix;
    }

    // ===== 多选 =====

    private List<RemoteEntry> GetSelectedEntries()
    {
        if (!_multi) return new List<RemoteEntry>();
        try { return ActiveView.SelectedItems.OfType<RemoteEntry>().ToList(); }
        catch { return new List<RemoteEntry>(); }
    }

    private void Entry_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_ready || !_multi) return;
        foreach (var added in e.AddedItems.OfType<RemoteEntry>()) added.Selected = true;
        foreach (var removed in e.RemovedItems.OfType<RemoteEntry>()) removed.Selected = false;
        UpdateSelectionUi();
    }

    private void EnterSelection()
    {
        _multi = true;
        EntryList.SelectionMode = ListViewSelectionMode.Multiple;
        EntryGrid.SelectionMode = ListViewSelectionMode.Multiple;
        EntryList.IsItemClickEnabled = false;
        EntryGrid.IsItemClickEnabled = false;
        UpdateSelectionUi();
    }

    private void ExitSelectionInternal()
    {
        // 先清空选中项，再把 SelectionMode 切回 None：在 None 模式下访问 SelectedItems 会触发 WinUI 异常闪退。
        var wasMulti = _multi;
        if (wasMulti)
        {
            try { EntryList.SelectedItems.Clear(); } catch { }
            try { EntryGrid.SelectedItems.Clear(); } catch { }
        }
        try { EntryList.SelectionMode = ListViewSelectionMode.None; } catch { }
        try { EntryGrid.SelectionMode = ListViewSelectionMode.None; } catch { }
        EntryList.IsItemClickEnabled = true;
        EntryGrid.IsItemClickEnabled = true;
        _multi = false;
        foreach (var entry in _allEntries) entry.Selected = false;
        UpdateSelectionUi();
    }

    private void Multi_Click(object sender, RoutedEventArgs e)
    {
        if (_multi) ExitSelectionInternal(); else EnterSelection();
    }

    private void SelectAll_Click(object sender, RoutedEventArgs e)
    {
        if (!_multi) return;
        var view = ActiveView;
        try { view.SelectedItems.Clear(); } catch { }
        foreach (var item in _filtered)
        {
            if (item.Site) continue;
            item.Selected = true;
            try { view.SelectedItems.Add(item); } catch { }
        }
        UpdateSelectionUi();
    }

    private void UpdateSelectionUi()
    {
        if (!_ready) return;
        var sel = _multi ? GetSelectedEntries() : new List<RemoteEntry>();
        var count = sel.Count;
        DownloadSelectedButton.IsEnabled = _multi && count > 0;
        RenameButton.IsEnabled = _canManage && _kind == "dir" && _multi && count == 1 && !sel[0].Site;
        DeleteButton.IsEnabled = _canManage && _kind == "dir" && _multi && count > 0;
        NewFolderButton.IsEnabled = _canManage && _kind == "dir";
        MultiButton.Content = _multi ? "完成多选" : "多选";
        SelectAllButton.Visibility = _multi ? Visibility.Visible : Visibility.Collapsed;
        CancelSelectionButton.Visibility = _multi ? Visibility.Visible : Visibility.Collapsed;

        var q = SearchBox?.Text?.Trim() ?? "";
        var total = _allEntries.Count;
        var shown = _filtered.Count;
        SelectionText.Text = _multi
            ? $"已选择 {count} 个项目　·　共 {shown} 个项目"
            : (q.Length > 0 ? $"筛选出 {shown} / {total} 个项目" : $"{total} 个项目");
        var place = _kind == "root" ? "全部站点" : (string.IsNullOrEmpty(_siteName) ? "站点" : _siteName);
        StatusText.Text = _cfg is null ? "" : $"{place}　·　{_boundKey}";
    }

    private async void DownloadSelected_Click(object sender, RoutedEventArgs e)
    {
        if (_cfg is null) return;
        var items = GetSelectedEntries();
        if (items.Count == 0) return;
        await DownloadEntriesAsync(items);
    }

    private async Task DownloadEntryAsync(RemoteEntry entry)
    {
        if (_cfg is null || entry.Site || entry.Dir) return;
        await DownloadEntriesAsync(new List<RemoteEntry> { entry });
    }

    private async Task DownloadFolderAsync(RemoteEntry entry)
    {
        if (_cfg is null || !entry.Dir) return;
        await DownloadEntriesAsync(new List<RemoteEntry> { entry });
    }

    private async Task DownloadSiteAsync(RemoteEntry entry)
    {
        if (_cfg is null || !entry.Site) return;
        await DownloadEntriesAsync(new List<RemoteEntry> { entry });
    }

    private sealed class FolderScan
    {
        public List<(string url, string rel, string name)> Files { get; } = new();
        public List<string> Dirs { get; } = new();
    }

    /// <summary>下载选中的文件 / 文件夹 / 站点到设置中的保存目录，文件夹与站点按原有结构递归下载。</summary>
    private async Task DownloadEntriesAsync(List<RemoteEntry> items)
    {
        if (_cfg is null || items.Count == 0) return;
        var cfg = _cfg;
        var settings = AppState.Current.Settings;
        var baseRoot = DownloadBaseRoot(settings);
        var siteRoot = SiteDownloadRoot(baseRoot, _siteName, settings);
        var queue = new List<(string url, string localPath, string name, string rel)>();
        var dirs = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var folderDirs = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        LoadingBar.Visibility = Visibility.Visible;
        MessageBar.IsOpen = false;
        try
        {
            Directory.CreateDirectory(baseRoot);
            foreach (var item in items)
            {
                if (item.Site)
                {
                    var root = Path.Combine(baseRoot, SafePathSegment(item.Name));
                    dirs.Add(root);
                    var scan = await ScanFolderAsync(cfg, item.Id, "");
                    foreach (var d in scan.Dirs) { folderDirs.Add(d); dirs.Add(BuildLocalPath(root, d)); }
                    foreach (var f in scan.Files)
                    {
                        var local = BuildLocalPath(root, f.rel);
                        queue.Add((f.url, local, f.name, f.rel));
                    }
                }
                else if (item.Dir)
                {
                    var folderRel = item.FullPath.Trim('/');
                    var scan = await ScanFolderAsync(cfg, FsPathForEntry(item), folderRel);
                    foreach (var d in scan.Dirs) { folderDirs.Add(d); dirs.Add(BuildLocalPath(siteRoot, d)); }
                    foreach (var f in scan.Files)
                    {
                        var local = BuildLocalPath(siteRoot, f.rel);
                        queue.Add((f.url, local, f.name, f.rel));
                    }
                }
                else
                {
                    var rel = item.FullPath.Trim('/');
                    var local = BuildLocalPath(siteRoot, rel);
                    queue.Add((item.Url, local, item.Name, rel));
                }
            }
            foreach (var dir in dirs) Directory.CreateDirectory(dir);
            foreach (var f in queue)
            {
                var parent = Path.GetDirectoryName(f.localPath);
                if (!string.IsNullOrEmpty(parent)) Directory.CreateDirectory(parent);
                TransferManager.Current.EnqueueDownload(cfg, f.url, f.localPath, f.name, f.rel);
            }
            if (_multi) ExitSelectionInternal();
            if (queue.Count == 0)
            {
                var hint = items.Count == 1 && (items[0].Site || items[0].Dir)
                    ? (items[0].Site ? Path.Combine(baseRoot, SafePathSegment(items[0].Name)) : siteRoot)
                    : baseRoot;
                ShowMessage("已创建文件夹", $"所选内容为空，已创建目录：{hint}", InfoBarSeverity.Success);
            }
            else
            {
                var hint = items.Count == 1 && !items[0].Site ? siteRoot : baseRoot;
                var dirsNote = folderDirs.Count > 0 ? "（保留文件夹结构）" : "";
                ShowMessage("已加入下载",
                    $"{queue.Count} 个文件已开始下载到：{hint}{dirsNote}",
                    InfoBarSeverity.Success);
            }
        }
        catch (Exception ex)
        {
            ShowMessage("下载失败", FsErrorText(ex), InfoBarSeverity.Error);
        }
        finally
        {
            LoadingBar.Visibility = Visibility.Collapsed;
        }
    }

    private static string DownloadBaseRoot(AppSettings settings)
    {
        var root = settings.EffectiveDownloadFolder;
        if (settings.DateFolder)
            root = Path.Combine(root, DateTime.Now.ToString("yyyy-MM-dd"));
        return root;
    }

    private static string SiteDownloadRoot(string baseRoot, string siteName, AppSettings settings)
    {
        if (!settings.SiteFolder || string.IsNullOrWhiteSpace(siteName)) return baseRoot;
        return Path.Combine(baseRoot, SafePathSegment(siteName));
    }

    private static string BuildLocalPath(string root, string relativePath)
    {
        var parts = (relativePath ?? "").Replace('\\', '/')
            .Split('/', StringSplitOptions.RemoveEmptyEntries)
            .Select(SafePathSegment)
            .ToArray();
        return parts.Length == 0 ? root : Path.Combine(new[] { root }.Concat(parts).ToArray());
    }

    private static string SafePathSegment(string value)
    {
        var invalid = Path.GetInvalidFileNameChars();
        var chars = (value ?? "").Select(ch => invalid.Contains(ch) ? '_' : ch).ToArray();
        var cleaned = new string(chars).Trim().TrimEnd('.');
        if (string.IsNullOrEmpty(cleaned) || cleaned is "." or "..") return "_";
        return cleaned;
    }

    private async Task<FolderScan> ScanFolderAsync(ServerConfig cfg, string listParam, string relativePrefix)
    {
        var scan = new FolderScan();
        var prefix = (relativePrefix ?? "").Trim('/');
        if (prefix.Length > 0) scan.Dirs.Add(prefix);
        await ScanFolderRecursiveAsync(cfg, listParam, prefix, scan, 0);
        return scan;
    }

    private async Task ScanFolderRecursiveAsync(ServerConfig cfg, string listParam, string relativePrefix,
        FolderScan scan, int depth)
    {
        if (depth > 64) throw new InvalidOperationException("文件夹层级过深，已停止扫描。");
        var page = await LanWebApi.ListAsync(cfg, listParam ?? "");
        foreach (var entry in page.Entries)
        {
            if (entry.Site) continue;
            var rel = string.IsNullOrEmpty(relativePrefix) ? entry.Name : relativePrefix + "/" + entry.Name;
            if (entry.Dir)
            {
                scan.Dirs.Add(rel);
                var childParam = string.IsNullOrEmpty(listParam)
                    ? entry.Name
                    : listParam.Trim('/') + "/" + entry.Name;
                await ScanFolderRecursiveAsync(cfg, childParam, rel, scan, depth + 1);
            }
            else
            {
                scan.Files.Add((entry.Url, rel, entry.Name));
            }
        }
    }

    // ===== 可选文件管理：新建文件夹 / 重命名 / 删除（/__api/fs） =====

    private string FsPathForEntry(RemoteEntry entry)
    {
        var rel = entry.FullPath.Trim('/');
        return string.IsNullOrEmpty(_prefixId) ? rel : _prefixId + "/" + rel;
    }

    private async void NewFolder_Click(object sender, RoutedEventArgs e)
    {
        if (_cfg is null || !_canManage || _kind != "dir") return;
        var name = await PromptTextAsync("新建文件夹", "文件夹名称", "新建文件夹", "创建");
        if (string.IsNullOrWhiteSpace(name)) return;
        try
        {
            await LanWebApi.FsAsync(_cfg, "mkdir", _location, name);
            ShowMessage("已创建", $"文件夹「{name}」已创建。", InfoBarSeverity.Success);
            await LoadAsync(_location);
        }
        catch (Exception ex)
        {
            ShowMessage("新建文件夹失败", FsErrorText(ex), InfoBarSeverity.Error);
        }
    }

    private async void RenameSelected_Click(object sender, RoutedEventArgs e)
    {
        var sel = GetSelectedEntries();
        if (sel.Count != 1) return;
        await RenameEntryAsync(sel[0]);
    }

    private async Task RenameEntryAsync(RemoteEntry entry)
    {
        if (_cfg is null || entry.Site || !_canManage || _kind != "dir") return;
        var name = await PromptTextAsync("重命名", "输入新名称", entry.Name, "保存");
        if (string.IsNullOrWhiteSpace(name) || name == entry.Name) return;
        try
        {
            await LanWebApi.FsAsync(_cfg, "rename", FsPathForEntry(entry), name);
            if (_multi) ExitSelectionInternal();
            ShowMessage("已重命名", $"已重命名为「{name}」。", InfoBarSeverity.Success);
            await LoadAsync(_location);
        }
        catch (Exception ex)
        {
            ShowMessage("重命名失败", FsErrorText(ex), InfoBarSeverity.Error);
        }
    }

    private async void DeleteSelected_Click(object sender, RoutedEventArgs e)
    {
        var entries = GetSelectedEntries().Where(x => !x.Site).ToList();
        if (entries.Count == 0) return;
        await DeleteEntriesAsync(entries);
    }

    private async Task DeleteEntriesAsync(List<RemoteEntry> entries)
    {
        if (_cfg is null || entries.Count == 0 || !_canManage || _kind != "dir") return;
        var preview = string.Join("、", entries.Take(3).Select(x => x.Name));
        if (entries.Count > 3) preview += " 等";
        var message = entries.Count == 1
            ? $"确定要永久删除「{entries[0].Name}」吗？此操作无法撤销。"
            : $"确定要永久删除所选的 {entries.Count} 个项目吗？\n{preview}\n此操作无法撤销。";
        if (!await ConfirmAsync("删除", message, "删除")) return;

        var ok = 0;
        string? lastError = null;
        foreach (var entry in entries)
        {
            try
            {
                await LanWebApi.FsAsync(_cfg, "delete", FsPathForEntry(entry));
                ok++;
            }
            catch (Exception ex)
            {
                lastError = $"「{entry.Name}」：{FsErrorText(ex)}";
            }
        }
        if (_multi) ExitSelectionInternal();
        await LoadAsync(_location);
        if (lastError is not null)
            ShowMessage(ok > 0 ? "部分项目删除失败" : "删除失败", lastError, InfoBarSeverity.Error);
        else if (ok > 0)
            ShowMessage("已删除", $"已删除 {ok} 个项目。", InfoBarSeverity.Success);
    }

    private async Task<string?> PromptTextAsync(string title, string hint, string initial, string primary)
    {
        if (_dialogOpen) return null;
        _dialogOpen = true;
        try
        {
            var box = new TextBox
            {
                Text = initial,
                PlaceholderText = hint,
                SelectionStart = 0,
                SelectionLength = initial.Length,
            };
            var panel = new StackPanel { Spacing = 8, MinWidth = 340 };
            panel.Children.Add(box);
            var dialog = new ContentDialog
            {
                XamlRoot = DialogXamlRoot(),
                Title = title,
                Content = panel,
                PrimaryButtonText = primary,
                CloseButtonText = "取消",
                DefaultButton = ContentDialogButton.Primary,
            };
            var result = await dialog.ShowAsync();
            return result == ContentDialogResult.Primary ? box.Text.Trim() : null;
        }
        catch (Exception ex)
        {
            ShowMessage("无法打开窗口", ex.Message, InfoBarSeverity.Error);
            return null;
        }
        finally
        {
            _dialogOpen = false;
        }
    }

    private async Task<bool> ConfirmAsync(string title, string message, string primary)
    {
        if (_dialogOpen) return false;
        _dialogOpen = true;
        try
        {
            var dialog = new ContentDialog
            {
                XamlRoot = DialogXamlRoot(),
                Title = title,
                Content = new TextBlock { Text = message, TextWrapping = TextWrapping.Wrap, MaxWidth = 380 },
                PrimaryButtonText = primary,
                CloseButtonText = "取消",
                DefaultButton = ContentDialogButton.Close,
            };
            return await dialog.ShowAsync() == ContentDialogResult.Primary;
        }
        catch (Exception ex)
        {
            ShowMessage("无法打开窗口", ex.Message, InfoBarSeverity.Error);
            return false;
        }
        finally
        {
            _dialogOpen = false;
        }
    }

    private XamlRoot DialogXamlRoot() => App.MainWindow?.Content?.XamlRoot ?? XamlRoot;

    private static string FsErrorText(Exception ex)
    {
        var code = ex is ApiException api ? api.Message : ex.Message;
        return code switch
        {
            "manage_disabled" => "服务端未开启文件管理（需要开启「允许上传」且未开启只读）。",
            "page_site" => "单页站点不支持文件管理。",
            "exists" => "同名文件或文件夹已存在。",
            "bad_name" => "名称无效：不能为空、不能以点开头，且不能包含 / \\ : * ? \" < > |。",
            "forbidden" => "无权执行该操作。",
            "not_found" => "目标不存在，可能已被其他设备修改，请刷新后重试。",
            "delete_failed" => "删除失败，请检查服务端文件权限。",
            "rename_failed" => "重命名失败，请检查服务端文件权限。",
            "mkdir_failed" => "新建文件夹失败，请检查服务端磁盘空间和权限。",
            "need_pin" or "401" => "口令已失效，请重新连接。",
            "no_site" => "服务端已没有可访问的站点。",
            _ => ex is ApiException ? $"服务端返回错误：{code}" : ex.Message,
        };
    }

    // ===== 上传 =====

    private async void UploadFiles_Click(object sender, RoutedEventArgs e)
    {
        if (_cfg is null) return;
        var picker = new FileOpenPicker { SuggestedStartLocation = PickerLocationId.DocumentsLibrary };
        picker.FileTypeFilter.Add("*");
        InitPicker(picker);
        var files = await picker.PickMultipleFilesAsync();
        if (files is null || files.Count == 0) return;
        var items = new List<(string local, string rel)>();
        foreach (var f in files) items.Add((f.Path, f.Name));
        await EnqueueUploadItemsAsync(items);
    }

    private async void UploadFolder_Click(object sender, RoutedEventArgs e)
    {
        if (_cfg is null) return;
        var picker = new FolderPicker { SuggestedStartLocation = PickerLocationId.DocumentsLibrary };
        picker.FileTypeFilter.Add("*");
        InitPicker(picker);
        var folder = await picker.PickSingleFolderAsync();
        if (folder is null) return;
        var items = new List<(string local, string rel)>();
        await WalkFolderAsync(folder, folder.Name, items, 0);
        await EnqueueUploadItemsAsync(items);
    }

    private async Task WalkFolderAsync(StorageFolder folder, string prefix, List<(string local, string rel)> items, int depth)
    {
        if (depth > 24) return;
        try
        {
            foreach (var item in await folder.GetItemsAsync())
            {
                if (item is StorageFile f) items.Add((f.Path, prefix + "/" + f.Name));
                else if (item is StorageFolder sub) await WalkFolderAsync(sub, prefix + "/" + sub.Name, items, depth + 1);
            }
        }
        catch { }
    }

    private async Task EnqueueUploadItemsAsync(List<(string local, string rel)> items)
    {
        if (_cfg is null) return;
        try
        {
            var info = await LanWebApi.GetInfoAsync(_cfg);
            _info = info;
            _canManage = info.Manage;
            ApplyCapabilities();
            if (!info.Upload)
            {
                ShowMessage("不能上传", info.ReadOnly ? "服务端处于只读模式且未开放上传。" : "服务端未开启「允许上传」。", InfoBarSeverity.Warning);
                return;
            }
            var basePath = CurrentDirPath();
            var accepted = 0;
            var skipped = 0;
            foreach (var (local, rel) in items)
            {
                if (!File.Exists(local)) continue;
                var size = new FileInfo(local).Length;
                if (size > 2L * 1024 * 1024 * 1024) { skipped++; continue; }
                var targetRel = string.IsNullOrEmpty(basePath) ? rel : basePath + "/" + rel;
                TransferManager.Current.EnqueueUpload(_cfg, local, targetRel);
                accepted++;
            }
            var message = $"{accepted} 个文件已加入上传队列。";
            if (skipped > 0) message += $" {skipped} 个文件超过 2 GB 上限已跳过。";
            ShowMessage("已加入上传", message, accepted > 0 ? InfoBarSeverity.Success : InfoBarSeverity.Warning);
        }
        catch (Exception ex)
        {
            ShowMessage("上传失败", ex.Message, InfoBarSeverity.Error);
        }
    }

    private string CurrentDirPath()
    {
        if (_kind != "dir") return "";
        return (_pagePath ?? "").Trim('/');
    }

    private static void InitPicker(object picker)
    {
        try
        {
            var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(App.MainWindow);
            WinRT.Interop.InitializeWithWindow.Initialize(picker, hwnd);
        }
        catch { }
    }

    private void ShowMessage(string title, string message, InfoBarSeverity severity)
    {
        MessageBar.Title = title;
        MessageBar.Message = message;
        MessageBar.Severity = severity;
        MessageBar.IsOpen = true;
    }
}