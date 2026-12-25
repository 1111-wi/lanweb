using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;
using Microsoft.UI.Xaml;

namespace LanWebClient.WinUI;

public partial class App : Application
{
    private const string InstanceMutexName = @"Local\LanWebClient.WinUI.SingleInstance";
    private const string ActivateEventName = @"Local\LanWebClient.WinUI.Activate";
    private static Mutex? _instanceMutex;
    private EventWaitHandle? _activateEvent;

    public static MainWindow? MainWindow { get; private set; }

    public App()
    {
        AppDomain.CurrentDomain.UnhandledException += (_, e) => Log(e.ExceptionObject as Exception);
        UnhandledException += (_, e) => Log(e.Exception);
        try
        {
            InitializeComponent();
        }
        catch (Exception ex)
        {
            Log(ex);
            throw;
        }
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        try
        {
            _instanceMutex = new Mutex(true, InstanceMutexName, out var createdNew);
            if (!createdNew)
            {
                NotifyExistingInstance();
                Environment.Exit(0);
                return;
            }

            try
            {
                _activateEvent = new EventWaitHandle(false, EventResetMode.AutoReset, ActivateEventName);
                StartActivationListener();
            }
            catch { }

            MainWindow = new MainWindow();
            MainWindow.Activate();
            MainWindow.ApplyInitialBounds();
        }
        catch (Exception ex)
        {
            Log(ex);
            throw;
        }
    }

    private static void NotifyExistingInstance()
    {
        try { AllowSetForegroundWindow(-1); } catch { }
        try
        {
            for (var i = 0; i < 20; i++)
            {
                try
                {
                    using var ev = EventWaitHandle.OpenExisting(ActivateEventName);
                    ev.Set();
                    return;
                }
                catch
                {
                    Thread.Sleep(50);
                }
            }
        }
        catch { }
    }

    private void StartActivationListener()
    {
        var ev = _activateEvent;
        if (ev is null) return;
        var thread = new Thread(() =>
        {
            while (true)
            {
                try { ev.WaitOne(); }
                catch { break; }
                var win = MainWindow;
                if (win is null) continue;
                win.DispatcherQueue.TryEnqueue(() => win.ShowFromTray());
            }
        })
        {
            IsBackground = true,
            Name = "SingleInstanceActivation",
        };
        thread.Start();
    }

    [DllImport("user32.dll")]
    private static extern bool AllowSetForegroundWindow(int dwProcessId);

    private static void Log(Exception? ex)
    {
        try
        {
            var folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "LanWebClient");
            Directory.CreateDirectory(folder);
            File.AppendAllText(Path.Combine(folder, "startup-error.txt"),
                $"[{DateTime.Now:yyyy-MM-dd HH:mm:ss}] {ex}\r\n\r\n");
        }
        catch { }
    }
}
