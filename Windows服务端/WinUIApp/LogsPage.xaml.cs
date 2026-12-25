using System;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;

namespace LanWebDeploy_WinUI;

public sealed partial class LogsPage : Page
{
    private ScrollViewer? _scrollViewer;
    private bool _stickToEnd = true;
    private int _lastLogCount;
    private bool _ready;

    public LogsPage()
    {
        InitializeComponent();
        DataContext = AppState.Current;
        Loaded += (_, _) =>
        {
            _lastLogCount = AppState.Current.Logs.Count;
            AppState.Current.StateChanged += OnStateChanged;
            LogsList.ApplyTemplate();
            LogsList.SelectionMode = ListViewSelectionMode.Single;
            _ready = true;
            RefreshFilter();
            _scrollViewer = FindDescendant<ScrollViewer>(LogsList);
            if (_scrollViewer is not null)
            {
                _scrollViewer.ViewChanged += OnViewChanged;
            }
            ScrollToEnd();
        };
        Unloaded += (_, _) =>
        {
            AppState.Current.StateChanged -= OnStateChanged;
            if (_scrollViewer is not null)
            {
                _scrollViewer.ViewChanged -= OnViewChanged;
                _scrollViewer = null;
            }
        };
    }

    private void OnViewChanged(object? sender, ScrollViewerViewChangedEventArgs e)
    {
        if (_scrollViewer is null) return;
        _stickToEnd = _scrollViewer.VerticalOffset >= _scrollViewer.ScrollableHeight - 8;
    }

    private void OnStateChanged(object? sender, EventArgs e)
    {
        var count = AppState.Current.Logs.Count;
        RefreshFilter();
        if (count > _lastLogCount && _stickToEnd)
        {
            ScrollToEnd();
        }
        _lastLogCount = count;
    }

    private void ScrollToEnd()
    {
        if (AppState.Current.Logs.Count == 0) return;
        DispatcherQueue.TryEnqueue(() =>
        {
            if (AppState.Current.Logs.Count > 0)
            {
                LogsList.ScrollIntoView(AppState.Current.Logs[^1]);
            }
        });
    }

    private static T? FindDescendant<T>(DependencyObject root) where T : DependencyObject
    {
        var count = VisualTreeHelper.GetChildrenCount(root);
        for (var i = 0; i < count; i++)
        {
            var child = VisualTreeHelper.GetChild(root, i);
            if (child is T match) return match;
            var nested = FindDescendant<T>(child);
            if (nested is not null) return nested;
        }
        return null;
    }

    private void Filter_Changed(object sender, object e)
    {
        RefreshFilter();
    }

    private void RefreshFilter()
    {
        if (!_ready || LogsList is null) return;
        var logs = AppState.Current.Logs;
        if (logs is null) return;
        var level = LevelBox?.SelectedIndex ?? 0;
        var q = SearchBox?.Text?.Trim() ?? "";
        var rows = new System.Collections.Generic.List<LogState>();
        foreach (var l in logs)
        {
            if (level == 1 && l.LevelText != "INFO") continue;
            if (level == 2 && l.LevelText != "OK") continue;
            if (level == 3 && l.LevelText != "WARN") continue;
            if (level == 4 && l.LevelText != "ERROR") continue;
            if (q.Length > 0 && !(l.Msg ?? "").Contains(q, StringComparison.OrdinalIgnoreCase)) continue;
            rows.Add(l);
        }
        LogsList.ItemsSource = rows;
    }

    private void Copy_Click(object sender, RoutedEventArgs e)
    {
        if (LogsList.SelectedItem is not LogState l) return;
        var pkg = new Windows.ApplicationModel.DataTransfer.DataPackage();
        pkg.SetText($"{l.Time} [{l.LevelText}] {l.Msg}");
        Windows.ApplicationModel.DataTransfer.Clipboard.SetContent(pkg);
    }

    private async void OpenLog_Click(object sender, RoutedEventArgs e)
    {
        var state = await BackendClient.CommandAsync("open_log_file");
        AppState.Current.Apply(state);
    }

    private async void Clear_Click(object sender, RoutedEventArgs e)
    {
        var state = await BackendClient.CommandAsync("clear_logs");
        AppState.Current.Apply(state);
    }
}

