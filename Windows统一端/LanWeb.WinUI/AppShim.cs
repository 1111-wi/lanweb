namespace LanWebClient.WinUI;

/// <summary>
/// 统一端中兼容原客户端页面对 App.MainWindow 的引用；实际窗口由 LanWebDeploy_WinUI.App 持有。
/// </summary>
internal static class App
{
    public static LanWebDeploy_WinUI.MainWindow? MainWindow => LanWebDeploy_WinUI.App.MainWindow;
}
