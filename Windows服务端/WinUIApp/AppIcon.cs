using System;
using System.IO;
using System.Reflection;

namespace LanWebDeploy_WinUI;

internal static class AppIcon
{
    private const string ResourceName = "LanWebDeploy_WinUI.Assets.AppIcon.ico";

    public static string? Path
    {
        get
        {
            var local = System.IO.Path.Combine(AppContext.BaseDirectory, "Assets", "AppIcon.ico");
            if (File.Exists(local)) return local;

            var temp = System.IO.Path.Combine(System.IO.Path.GetTempPath(), "lanweb_appicon_v2_0_0.ico");
            if (File.Exists(temp)) return temp;

            try
            {
                using var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream(ResourceName);
                if (stream is null) return null;
                using var file = File.Create(temp);
                stream.CopyTo(file);
                return temp;
            }
            catch
            {
                return null;
            }
        }
    }
}
