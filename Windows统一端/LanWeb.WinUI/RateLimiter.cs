using System.Diagnostics;

namespace LanWebClient.WinUI;

/// <summary>把字节均匀排到时间轴上的限速器；0 或负数表示不限速，可在多个分段下载线程间共享。</summary>
public sealed class AsyncRateLimiter
{
    private readonly double _bytesPerSecond;
    private readonly object _sync = new();
    private readonly Stopwatch _clock = Stopwatch.StartNew();
    private double _nextAvailableSeconds;

    public AsyncRateLimiter(double bytesPerSecond)
    {
        _bytesPerSecond = bytesPerSecond;
    }

    public bool Enabled => _bytesPerSecond > 0;

    private TimeSpan Reserve(int bytes)
    {
        var now = _clock.Elapsed.TotalSeconds;
        var start = Math.Max(now, _nextAvailableSeconds);
        _nextAvailableSeconds = start + bytes / _bytesPerSecond;
        var delay = start - now;
        return delay > 0 ? TimeSpan.FromSeconds(delay) : TimeSpan.Zero;
    }

    public async Task AcquireAsync(int bytes, CancellationToken ct)
    {
        if (!Enabled || bytes <= 0) return;
        TimeSpan delay;
        lock (_sync) delay = Reserve(bytes);
        if (delay > TimeSpan.Zero)
            await Task.Delay(delay, ct).ConfigureAwait(false);
    }

    public void Wait(int bytes, CancellationToken ct)
    {
        if (!Enabled || bytes <= 0) return;
        TimeSpan delay;
        lock (_sync) delay = Reserve(bytes);
        if (delay <= TimeSpan.Zero) return;
        // 分片休眠，便于及时响应取消
        var end = DateTime.UtcNow + delay;
        while (DateTime.UtcNow < end)
        {
            ct.ThrowIfCancellationRequested();
            var remain = end - DateTime.UtcNow;
            Thread.Sleep(remain > TimeSpan.FromMilliseconds(80) ? TimeSpan.FromMilliseconds(80) : remain);
        }
    }
}