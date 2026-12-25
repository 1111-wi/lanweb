using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace LanWebClient.WinUI;

public sealed partial class SettingsPage : Page
{
    private readonly AppSettings _settings = AppState.Current.Settings;
    private TextBlock? _downloadPathText;
    private TextBlock? _statusText;
    private string _category = "transfer";

    public SettingsPage()
    {
        InitializeComponent();
        Loaded += SettingsPage_Loaded;
    }

    private void SettingsPage_Loaded(object sender, RoutedEventArgs e)
    {
        if (CategoryList.ItemsSource is null)
        {
            CategoryList.ItemsSource = new[]
            {
                new SettingsCategory { Key = "transfer", Title = "传输与存储", Subtitle = "目录、归档与保存位置", Glyph = "\uE8B7" },
                new SettingsCategory { Key = "browse", Title = "浏览与列表", Subtitle = "排序、字号与文件信息", Glyph = "\uE8A5" },
                new SettingsCategory { Key = "appearance", Title = "外观与个性化", Subtitle = "主题与界面", Glyph = "\uE790" },
                new SettingsCategory { Key = "privacy", Title = "连接与隐私", Subtitle = "最近连接与口令记忆", Glyph = "\uE72E" },
                new SettingsCategory { Key = "about", Title = "关于与维护", Subtitle = "版本、数据和传输记录", Glyph = "\uE946" }
            };
            CategoryList.SelectedIndex = 0;
        }
        ShowCategory(_category);
    }

    private void CategoryList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (CategoryList.SelectedItem is SettingsCategory category)
        {
            _category = category.Key;
            ShowCategory(_category);
        }
    }

    private void ShowCategory(string key)
    {
        if (SettingsPanel is null) return;
        SettingsPanel.Children.Clear();
        _statusText = null;
        switch (key)
        {
            case "browse": BuildBrowse(); break;
            case "appearance": BuildAppearance(); break;
            case "privacy": BuildPrivacy(); break;
            case "about": BuildAbout(); break;
            default: BuildTransfer(); break;
        }
        SettingsPanel.Children.Add(StatusLine());
    }

    private void BuildTransfer()
    {
        var queue = Section("下载队列", "同时传输任务控制整体并发；多线程下载只对大文件分段，小于 1 MB 自动走单线程。");
        var parallel = new ComboBox { Header = "同时传输任务", HorizontalAlignment = HorizontalAlignment.Stretch };
        parallel.Items.Add(new ComboBoxItem { Content = "1 个（最省资源）", Tag = 1 });
        parallel.Items.Add(new ComboBoxItem { Content = "2 个（推荐）", Tag = 2 });
        parallel.Items.Add(new ComboBoxItem { Content = "3 个（最快）", Tag = 3 });
        parallel.SelectedIndex = Math.Clamp(_settings.MaxParallel, 1, 3) - 1;
        parallel.SelectionChanged += (_, _) =>
        {
            if (parallel.SelectedItem is ComboBoxItem item && item.Tag is int n)
            {
                _settings.MaxParallel = n;
                Save();
                SetStatus($"同时传输任务已设为 {n} 个。");
            }
        };
        queue.Children.Add(parallel);

        var threads = new ComboBox { Header = "多线程下载（单个文件）", HorizontalAlignment = HorizontalAlignment.Stretch };
        foreach (var n in new[] { 1, 2, 4, 8 })
        {
            threads.Items.Add(new ComboBoxItem
            {
                Content = n == 1 ? "1 段（关闭多线程）" : n == 4 ? "4 段（推荐）" : n + " 段",
                Tag = n
            });
        }
        threads.SelectedIndex = _settings.DownloadThreads switch { 1 => 0, 2 => 1, 8 => 3, _ => 2 };
        threads.SelectionChanged += (_, _) =>
        {
            if (threads.SelectedItem is ComboBoxItem item && item.Tag is int n)
            {
                _settings.DownloadThreads = n;
                Save();
                SetStatus(n == 1 ? "已关闭多线程下载。" : $"多线程下载已设为 {n} 段。");
            }
        };
        queue.Children.Add(threads);
        queue.Children.Add(Toggle("下载完成提示", "全部下载和上传任务结束时，在窗口底部显示提示。", _settings.DoneNotification,
            v => { _settings.DoneNotification = v; Save(); }));
        SettingsPanel.Children.Add(Card(queue));

        var section = Section("保存方式", "下载文件默认放在用户下载目录下的「局域网文件服务」文件夹。");
        var pathRow = new Grid { ColumnSpacing = 10 };
        pathRow.ColumnDefinitions.Add(new ColumnDefinition());
        pathRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        _downloadPathText = new TextBlock
            {
                Text = _settings.EffectiveDownloadFolder,
                TextTrimming = TextTrimming.CharacterEllipsis,
                VerticalAlignment = VerticalAlignment.Center,
                TextWrapping = TextWrapping.NoWrap
            };
        pathRow.Children.Add(_downloadPathText);
        var choose = new Button { Content = "选择文件夹…" };
        choose.Click += async (_, _) => await ChooseDownloadFolderAsync();
        Grid.SetColumn(choose, 1);
        pathRow.Children.Add(choose);
        section.Children.Add(pathRow);
        section.Children.Add(Toggle("按站点分文件夹", "下载时把文件放进以站点名命名的子目录。", _settings.SiteFolder,
            v => { _settings.SiteFolder = v; Save(); }));
        section.Children.Add(Toggle("按日期归档", "在保存目录下增加 yyyy-MM-dd 日期文件夹。", _settings.DateFolder,
            v => { _settings.DateFolder = v; Save(); }));
        SettingsPanel.Children.Add(Card(section));

        var speed = Section("速度上限", "按单个任务生效，0 表示不限速。下载限速对多线程下载的各分段合并计算；上传限速在发送时生效。");
        var dl = new NumberBox
        {
            Header = "下载速度上限（KB/s）",
            Minimum = 0, Maximum = 1048576, SmallChange = 64,
            Value = Math.Clamp(_settings.DownloadLimitKBps, 0, 1048576),
            SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact,
            HorizontalAlignment = HorizontalAlignment.Stretch
        };
        dl.ValueChanged += (_, e) =>
        {
            if (double.IsNaN(e.NewValue)) return;
            _settings.DownloadLimitKBps = (int)Math.Clamp(Math.Round(e.NewValue), 0, 1048576);
            Save();
            SetStatus(_settings.DownloadLimitKBps == 0 ? "下载不限速。" : $"下载速度上限已设为 {_settings.DownloadLimitKBps} KB/s（新任务生效）。");
        };
        speed.Children.Add(dl);
        var ul = new NumberBox
        {
            Header = "上传速度上限（KB/s）",
            Minimum = 0, Maximum = 1048576, SmallChange = 64,
            Value = Math.Clamp(_settings.UploadLimitKBps, 0, 1048576),
            SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact,
            HorizontalAlignment = HorizontalAlignment.Stretch
        };
        ul.ValueChanged += (_, e) =>
        {
            if (double.IsNaN(e.NewValue)) return;
            _settings.UploadLimitKBps = (int)Math.Clamp(Math.Round(e.NewValue), 0, 1048576);
            Save();
            SetStatus(_settings.UploadLimitKBps == 0 ? "上传不限速。" : $"上传速度上限已设为 {_settings.UploadLimitKBps} KB/s（新任务生效）。");
        };
        speed.Children.Add(ul);
        SettingsPanel.Children.Add(Card(speed));

        var conflict = Section("上传重名处理", "上传前也可以在浏览页「上传」菜单里临时选择；服务端版本低于 2.4.0 时只会自动重命名。");
        var conflictBox = new ComboBox { Header = "目标目录存在同名文件时", HorizontalAlignment = HorizontalAlignment.Stretch };
        conflictBox.Items.Add(new ComboBoxItem { Content = "自动重命名，如 文件 (1).txt", Tag = "rename" });
        conflictBox.Items.Add(new ComboBoxItem { Content = "跳过这个文件", Tag = "skip" });
        conflictBox.Items.Add(new ComboBoxItem { Content = "覆盖已有文件", Tag = "overwrite" });
        conflictBox.SelectedIndex = _settings.UploadConflict switch { "skip" => 1, "overwrite" => 2, _ => 0 };
        conflictBox.SelectionChanged += (_, _) =>
        {
            if (conflictBox.SelectedItem is ComboBoxItem item)
            {
                _settings.UploadConflict = item.Tag?.ToString() ?? "rename";
                Save();
                SetStatus("上传重名处理已更新。");
            }
        };
        conflict.Children.Add(conflictBox);
        SettingsPanel.Children.Add(Card(conflict));
    }

    private void BuildBrowse()
    {
        var section = Section("列表显示", "只影响当前 Windows 客户端的浏览页。");
        var sort = new ComboBox { Header = "文件排序", HorizontalAlignment = HorizontalAlignment.Stretch };
        sort.Items.Add(new ComboBoxItem { Content = "按名称", Tag = "name" });
        sort.Items.Add(new ComboBoxItem { Content = "按类型（扩展名）", Tag = "type" });
        sort.Items.Add(new ComboBoxItem { Content = "按修改时间（新→旧）", Tag = "time" });
        sort.Items.Add(new ComboBoxItem { Content = "按大小（大→小）", Tag = "size" });
        sort.SelectedIndex = _settings.Sort switch { "type" => 1, "time" => 2, "size" => 3, _ => 0 };
        sort.SelectionChanged += (_, _) =>
        {
            if (sort.SelectedItem is ComboBoxItem item)
            {
                _settings.Sort = item.Tag?.ToString() ?? "name";
                Save();
            }
        };
        section.Children.Add(sort);

        var view = new ComboBox { Header = "默认文件视图", HorizontalAlignment = HorizontalAlignment.Stretch };
        view.Items.Add(new ComboBoxItem { Content = "列表视图（紧凑、加载快）", Tag = "list" });
        view.Items.Add(new ComboBoxItem { Content = "网格 / 缩略图视图（大文件夹虚拟化加载）", Tag = "grid" });
        view.SelectedIndex = _settings.ViewMode == "grid" ? 1 : 0;
        view.SelectionChanged += (_, _) =>
        {
            if (view.SelectedItem is ComboBoxItem item)
            {
                _settings.ViewMode = item.Tag?.ToString() ?? "list";
                Save();
            }
        };
        section.Children.Add(view);
        section.Children.Add(new TextBlock
        {
            Text = "浏览页工具栏还提供「搜索当前目录」「按类型排序」「按修改时间倒序」以及列表 / 网格视图即时切换。",
            Style = CaptionStyle(),
            TextWrapping = TextWrapping.Wrap
        });
        section.Children.Add(Toggle("大字号文件列表", "文件名更大，便于触控或远距离查看。", _settings.BigFont,
            v => { _settings.BigFont = v; Save(); }));
        section.Children.Add(Toggle("显示文件详情", "在文件名下显示大小和修改时间。", _settings.FileDetails,
            v => { _settings.FileDetails = v; Save(); }));
        SettingsPanel.Children.Add(Card(section));
    }

    private void BuildAppearance()
    {
        var section = Section("主题", "跟随系统或固定深色/浅色；窗口继续使用 Mica 材质。");
        var theme = new ComboBox { Header = "界面主题", HorizontalAlignment = HorizontalAlignment.Stretch };
        theme.Items.Add(new ComboBoxItem { Content = "跟随系统", Tag = "system" });
        theme.Items.Add(new ComboBoxItem { Content = "浅色", Tag = "light" });
        theme.Items.Add(new ComboBoxItem { Content = "深色", Tag = "dark" });
        theme.SelectedIndex = _settings.Theme switch { "light" => 1, "dark" => 2, _ => 0 };
        theme.SelectionChanged += (_, _) =>
        {
            if (theme.SelectedItem is ComboBoxItem item)
            {
                _settings.Theme = item.Tag?.ToString() ?? "system";
                Save();
                AppState.Current.ApplyTheme();
            }
        };
        section.Children.Add(theme);
        SettingsPanel.Children.Add(Card(section));
    }

    private void BuildPrivacy()
    {
        var section = Section("连接与隐私", "最近连接最多保留 5 个服务端。");
        section.Children.Add(Toggle("记住最近连接口令", "关闭后会立即清除最近连接里保存的口令。", _settings.RememberPin,
            v =>
            {
                _settings.RememberPin = v;
                if (!v) AppState.Current.DropPins();
                Save();
            }));
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        var drop = new Button { Content = "清除已保存口令" };
        drop.Click += (_, _) =>
        {
            AppState.Current.DropPins();
            SetStatus("已清除最近连接中的口令。");
        };
        var clear = new Button { Content = "清空最近连接" };
        clear.Click += (_, _) =>
        {
            AppState.Current.ClearRecent();
            SetStatus("最近连接已清空。");
        };
        buttons.Children.Add(drop);
        buttons.Children.Add(clear);
        section.Children.Add(buttons);
        SettingsPanel.Children.Add(Card(section));
    }

    private void BuildAbout()
    {
        var section = Section("关于", "Windows 客户端 v2.2.0 · WinUI 3 / Windows App SDK 1.8");
        section.Children.Add(new TextBlock
        {
            Text = "接口与安卓版一致：/__api/info（含 manage、features）、/__api/list、/__api/fs、/__upload（支持 X-Lan-Conflict 重名策略）；连接诊断页会检查版本、端口、协议能力与局域网提示。",
            TextWrapping = TextWrapping.Wrap,
            Style = CaptionStyle()
        });
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        var clear = new Button { Content = "清理已结束的传输记录" };
        clear.Click += (_, _) =>
        {
            TransferManager.Current.ClearFinished();
            SetStatus("已清理结束的传输记录。");
        };
        var open = new Button { Content = "打开数据目录" };
        open.Click += (_, _) => OpenDataFolder();
        buttons.Children.Add(clear);
        buttons.Children.Add(open);
        section.Children.Add(buttons);
        section.Children.Add(new TextBlock
        {
            Text = "数据目录：" + AppState.Current.DataFolder,
            Style = CaptionStyle(),
            TextWrapping = TextWrapping.Wrap
        });
        SettingsPanel.Children.Add(Card(section));
    }

    private async Task ChooseDownloadFolderAsync()
    {
        var picker = new FolderPicker();
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(App.MainWindow!));
        picker.FileTypeFilter.Add("*");
        var folder = await picker.PickSingleFolderAsync();
        if (folder is null) return;
        _settings.DownloadFolder = folder.Path;
        if (_downloadPathText is not null) _downloadPathText.Text = folder.Path;
        Save();
        SetStatus("下载目录已更新。");
    }

    private void OpenDataFolder()
    {
        try
        {
            Directory.CreateDirectory(AppState.Current.DataFolder);
            Process.Start(new ProcessStartInfo("explorer.exe", AppState.Current.DataFolder) { UseShellExecute = true });
        }
        catch { }
    }

    private void Save() => AppState.Current.SaveSettings();

    private void SetStatus(string text)
    {
        if (_statusText is null) return;
        _statusText.Text = text;
    }

    private StackPanel Section(string title, string caption)
    {
        var panel = new StackPanel { Spacing = 12 };
        panel.Children.Add(new TextBlock { Text = title, Style = SectionTitleStyle() });
        panel.Children.Add(new TextBlock { Text = caption, Style = CaptionStyle() });
        return panel;
    }

    private static StackPanel Toggle(string header, string description, bool value, Action<bool> changed)
    {
        var toggle = new ToggleSwitch
        {
            Header = header,
            OnContent = "开启",
            OffContent = "关闭",
            IsOn = value
        };
        var hint = new TextBlock { Text = description, Style = CaptionStyle(), Margin = new Thickness(0, -4, 0, 0) };
        var panel = new StackPanel { Spacing = 4 };
        panel.Children.Add(toggle);
        panel.Children.Add(hint);
        toggle.Toggled += (_, _) => changed(toggle.IsOn);
        return panel;
    }

    private Border Card(UIElement content)
        => new() { Style = (Style)Application.Current.Resources["CardStyle"], Child = content };

    private TextBlock StatusLine()
    {
        _statusText = new TextBlock { Style = CaptionStyle(), Margin = new Thickness(2, 0, 2, 8) };
        return _statusText;
    }

    private static Style? CaptionStyle() => Application.Current.Resources["CaptionStyle"] as Style;
    private static Style? SectionTitleStyle() => Application.Current.Resources["SectionTitleStyle"] as Style;
}

