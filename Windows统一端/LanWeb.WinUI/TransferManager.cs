using System.Collections.ObjectModel;
using System.IO;
using System.Text.Json;
using Microsoft.UI.Dispatching;

namespace LanWebClient.WinUI;

public sealed class TransferManager
{
    public static TransferManager Current { get; } = new();

    public ObservableCollection<TransferTask> Tasks { get; } = new();

    public event EventHandler? AllFinished;

    private readonly object _admitLock = new();
    private readonly HashSet<string> _reserved = new(StringComparer.OrdinalIgnoreCase);
    private int _admitted;
    private int _sequence;
    private bool _wasBusy;

    private static readonly JsonSerializerOptions HistoryJson = new()
    {
        WriteIndented = true,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true
    };

    private TransferManager()
    {
        LoadHistory();
    }

    private DispatcherQueue? Dispatcher => App.MainWindow?.DispatcherQueue;
    private string HistoryPath => Path.Combine(AppState.Current.DataFolder, "transfers.json");

    public TransferTask EnqueueDownload(ServerConfig cfg, string remoteUrl, string savePath,
        string name, string relative)
    {
        var unique = UniquePath(savePath);
        var job = new TransferTask
        {
            Id = ++_sequence,
            Name = name,
            Direction = "下载",
            RemoteUrl = remoteUrl,
            LocalPath = unique,
            RelativePath = relative,
            State = "排队中"
        };
        Tasks.Add(job);
        RefreshBusy();
        _ = Task.Run(() => RunDownloadAsync(cfg, job));
        return job;
    }

    public TransferTask EnqueueUpload(ServerConfig cfg, string localPath, string relativePath)
    {
        var job = new TransferTask
        {
            Id = ++_sequence,
            Name = Path.GetFileName(localPath),
            Direction = "上传",
            LocalPath = localPath,
            RelativePath = relativePath,
            State = "排队中"
        };
        Tasks.Add(job);
        RefreshBusy();
        _ = Task.Run(() => RunUploadAsync(cfg, job));
        return job;
    }

    public int ActiveCount => Tasks.Count(x => x.IsActive);

    public void ClearFinished()
    {
        foreach (var job in Tasks.Where(x => !x.IsActive).ToList())
            Tasks.Remove(job);
        PersistHistory();
    }

    public void Cancel(TransferTask job)
    {
        try { job.Cancellation.Cancel(); } catch { }
        if (job.State == "排队中")
        {
            Set(job, () =>
            {
                job.State = "已取消";
                PersistHistory();
                RefreshBusy();
            });
        }
    }

    private async Task RunDownloadAsync(ServerConfig cfg, TransferTask job)
    {
        var admitted = false;
        const int maxAttempts = 3;
        try
        {
            await WaitForSlotAsync(job.Cancellation.Token);
            admitted = true;
            var threads = Math.Clamp(AppState.Current.Settings.DownloadThreads, 1, 8);
            var limit = Math.Max(0, AppState.Current.Settings.DownloadLimitKBps);
            var progress = new Progress<(long bytes, long total, double speed)>(p => Set(job, () =>
            {
                job.Bytes = p.bytes;
                if (p.total > 0) job.Total = p.total;
                job.Speed = p.speed;
            }));
            string saved = "";
            for (var attempt = 1; attempt <= maxAttempts; attempt++)
            {
                job.Cancellation.Token.ThrowIfCancellationRequested();
                var current = attempt;
                Set(job, () =>
                {
                    job.State = current == 1 ? "下载中" : "重试中";
                    job.Error = current == 1 ? "" : $"第 {current - 1} 次中断，正在续传";
                    if (current == 1) job.Bytes = 0;
                });
                try
                {
                    saved = await LanWebApi.DownloadAsync(cfg, job.RemoteUrl, job.LocalPath, progress,
                        job.Cancellation.Token, threads, limit);
                    break;
                }
                catch (OperationCanceledException)
                {
                    throw;
                }
                catch (Exception ex) when (attempt < maxAttempts && ShouldRetry(ex))
                {
                    await Task.Delay(attempt == 1 ? 1000 : 2500, job.Cancellation.Token);
                }
            }
            Set(job, () =>
            {
                job.SavedPath = saved;
                job.State = "已完成";
                job.Error = "";
                job.Speed = 0;
                if (job.Total > 0) job.Bytes = job.Total;
                PersistHistory();
                RefreshBusy();
            });
        }
        catch (OperationCanceledException)
        {
            Set(job, () =>
            {
                job.State = "已取消";
                job.Speed = 0;
                PersistHistory();
                RefreshBusy();
            });
        }
        catch (Exception ex)
        {
            Set(job, () =>
            {
                job.State = "失败";
                job.Error = Friendly(ex);
                job.Speed = 0;
                PersistHistory();
                RefreshBusy();
            });
        }
        finally
        {
            if (admitted) ReleaseSlot();
            lock (_admitLock) _reserved.Remove(job.LocalPath);
            RefreshBusy();
        }
    }

    private async Task RunUploadAsync(ServerConfig cfg, TransferTask job)
    {
        var admitted = false;
        const int maxAttempts = 3;
        try
        {
            await WaitForSlotAsync(job.Cancellation.Token);
            admitted = true;
            var limit = Math.Max(0, AppState.Current.Settings.UploadLimitKBps);
            var conflict = AppState.Current.Settings.UploadConflict;
            var progress = new Progress<(long bytes, long total, double speed)>(p => Set(job, () =>
            {
                job.Bytes = p.bytes;
                if (p.total > 0) job.Total = p.total;
                job.Speed = p.speed;
            }));
            var saved = "";
            var skipped = false;
            for (var attempt = 1; attempt <= maxAttempts; attempt++)
            {
                job.Cancellation.Token.ThrowIfCancellationRequested();
                var current = attempt;
                Set(job, () =>
                {
                    job.State = current == 1 ? "上传中" : "重试中";
                    job.Error = current == 1 ? "" : $"第 {current - 1} 次中断，正在重试";
                    job.Bytes = 0;
                    if (current == 1) job.Total = new FileInfo(job.LocalPath).Length;
                });
                try
                {
                    (saved, skipped) = await LanWebApi.UploadAsync(cfg, job.LocalPath, job.RelativePath, progress,
                        job.Cancellation.Token, limit, conflict);
                    break;
                }
                catch (OperationCanceledException)
                {
                    throw;
                }
                catch (Exception ex) when (attempt < maxAttempts && ShouldRetry(ex))
                {
                    await Task.Delay(attempt == 1 ? 1000 : 2500, job.Cancellation.Token);
                }
            }
            Set(job, () =>
            {
                job.SavedPath = saved;
                job.State = skipped ? "已跳过" : "已完成";
                job.Error = skipped ? "服务端已存在同名文件" : "";
                job.Speed = 0;
                if (!skipped && job.Total > 0) job.Bytes = job.Total;
                PersistHistory();
                RefreshBusy();
            });
        }
        catch (OperationCanceledException)
        {
            Set(job, () =>
            {
                job.State = "已取消";
                job.Speed = 0;
                PersistHistory();
                RefreshBusy();
            });
        }
        catch (Exception ex)
        {
            Set(job, () =>
            {
                job.State = "失败";
                job.Error = Friendly(ex);
                job.Speed = 0;
                PersistHistory();
                RefreshBusy();
            });
        }
        finally
        {
            if (admitted) ReleaseSlot();
            RefreshBusy();
        }
    }

    private static bool ShouldRetry(Exception ex) => ex switch
    {
        ApiException api => api.Status is 408 or 429 or >= 500,
        OperationCanceledException => false,
        _ => true,
    };

    private async Task WaitForSlotAsync(CancellationToken ct)
    {
        while (true)
        {
            ct.ThrowIfCancellationRequested();
            lock (_admitLock)
            {
                var limit = Math.Clamp(AppState.Current.Settings.MaxParallel, 1, 4);
                if (_admitted < limit)
                {
                    _admitted++;
                    return;
                }
            }
            await Task.Delay(80, ct);
        }
    }

    private void ReleaseSlot()
    {
        lock (_admitLock)
        {
            if (_admitted > 0) _admitted--;
        }
    }

    private void RefreshBusy()
    {
        var active = Tasks.Any(x => x.IsActive);
        var notify = false;
        lock (_admitLock)
        {
            if (active)
            {
                _wasBusy = true;
            }
            else if (_wasBusy)
            {
                _wasBusy = false;
                notify = true;
            }
        }
        if (notify)
            Dispatch(() => AllFinished?.Invoke(this, EventArgs.Empty));
    }

    private string UniquePath(string path)
    {
        lock (_admitLock)
        {
            var candidate = path;
            if (!File.Exists(candidate) && _reserved.Add(candidate))
                return candidate;
            var dir = Path.GetDirectoryName(path) ?? "";
            var name = Path.GetFileNameWithoutExtension(path);
            var ext = Path.GetExtension(path);
            for (var i = 1; i < 10000; i++)
            {
                candidate = Path.Combine(dir, $"{name} ({i}){ext}");
                if (!File.Exists(candidate) && _reserved.Add(candidate))
                    return candidate;
            }
            return path;
        }
    }

    private void LoadHistory()
    {
        try
        {
            if (!File.Exists(HistoryPath)) return;
            using var doc = JsonDocument.Parse(File.ReadAllText(HistoryPath));
            if (doc.RootElement.ValueKind != JsonValueKind.Array) return;
            foreach (var h in doc.RootElement.EnumerateArray().TakeLast(300))
            {
                var name = ReadString(h, "name");
                if (string.IsNullOrWhiteSpace(name)) continue;
                var state = ReadString(h, "state");
                if (state is "排队中" or "下载中" or "上传中" or "重试中") state = "失败";
                var task = new TransferTask
                {
                    Id = ++_sequence,
                    Name = name,
                    Direction = ReadString(h, "direction", "下载"),
                    LocalPath = ReadString(h, "localPath"),
                    RelativePath = ReadString(h, "relativePath"),
                    State = state,
                    Bytes = ReadLong(h, "bytes"),
                    Total = ReadLong(h, "total", -1),
                    Error = ReadString(h, "error"),
                    SavedPath = ReadString(h, "savedPath")
                };
                if (task.State == "失败" && string.IsNullOrEmpty(task.Error))
                    task.Error = "上次退出时未完成";
                Tasks.Add(task);
            }
        }
        catch (Exception ex)
        {
            try { File.WriteAllText(Path.Combine(AppState.Current.DataFolder, "transfer-error.txt"), ex.ToString()); } catch { }
        }
    }

    private static string ReadString(JsonElement element, string name, string fallback = "")
    {
        return element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String
            ? value.GetString() ?? fallback
            : fallback;
    }

    private static long ReadLong(JsonElement element, string name, long fallback = 0)
    {
        return element.TryGetProperty(name, out var value) && value.TryGetInt64(out var n) ? n : fallback;
    }

    private void PersistHistory()
    {
        try
        {
            var list = Tasks.Where(x => !x.IsActive).Select(x => new TransferHistoryItem
            {
                Name = x.Name,
                Direction = x.Direction,
                LocalPath = x.LocalPath,
                RelativePath = x.RelativePath,
                State = x.State,
                Bytes = x.Bytes,
                Total = x.Total,
                Error = x.Error,
                SavedPath = x.SavedPath
            }).TakeLast(300).ToList();
            File.WriteAllText(HistoryPath,
                JsonSerializer.Serialize(list, HistoryJson));
        }
        catch { }
    }

    private static string Friendly(Exception ex) => ex switch
    {
        ApiException api when api.Status == 401 => "口令已过期，请重新连接",
        ApiException api => api.Code,
        _ when ex.InnerException is not null => ex.InnerException.Message,
        _ => ex.Message
    };

    private void Set(TransferTask job, Action action)
    {
        var dispatcher = Dispatcher;
        if (dispatcher is null || dispatcher.HasThreadAccess)
        {
            action();
            return;
        }
        dispatcher.TryEnqueue(() => action());
    }

    private void Dispatch(Action action)
    {
        var dispatcher = Dispatcher;
        if (dispatcher is null || dispatcher.HasThreadAccess)
        {
            action();
            return;
        }
        dispatcher.TryEnqueue(() => action());
    }
}

public sealed class TransferHistoryItem
{
    public string Name { get; set; } = "";
    public string Direction { get; set; } = "下载";
    public string LocalPath { get; set; } = "";
    public string RelativePath { get; set; } = "";
    public string State { get; set; } = "";
    public long Bytes { get; set; }
    public long Total { get; set; } = -1;
    public string Error { get; set; } = "";
    public string SavedPath { get; set; } = "";
}
