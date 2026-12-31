using System;
using System.Text;
using System.Threading.Tasks;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Storage;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace LanWebDeploy_WinUI;

public sealed partial class DevicesPage : Page
{
    public DevicesPage()
    {
        InitializeComponent();
        DataContext = AppState.Current;
    }

    private async Task ApplyAsync(Task<BackendState> task)
    {
        var state = await task;
        AppState.Current.Apply(state);
    }

    private async void Export_Click(object sender, RoutedEventArgs e)
    {
        if (AppState.Current.Devices.Count == 0) return;
        var picker = new FileSavePicker
        {
            SuggestedFileName = $"访问记录_{DateTime.Now:yyyyMMdd_HHmm}",
        };
        InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(App.MainWindow!));
        picker.FileTypeChoices.Add("CSV 文件", new[] { ".csv" });
        var file = await picker.PickSaveFileAsync();
        if (file is null) return;

        var sb = new StringBuilder();
        sb.AppendLine("IP,请求数,最近访问,客户端");
        foreach (var d in AppState.Current.Devices)
        {
            var agent = d.Agent.Replace("\"", "'");
            sb.AppendLine($"{d.Ip},{d.Count},{d.Last},\"{agent}\"");
        }
        await FileIO.WriteTextAsync(file, sb.ToString());
    }

    private async void Clear_Click(object sender, RoutedEventArgs e)
    {
        await ApplyAsync(BackendClient.CommandAsync("clear_stats"));
    }
}
