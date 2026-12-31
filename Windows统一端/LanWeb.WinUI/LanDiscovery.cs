using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace LanWebClient.WinUI;

public static class LanDiscovery
{
    public static async Task<List<DiscoveredServer>> ScanAsync(CancellationToken ct = default)
    {
        var addresses = LocalIpv4();
        if (addresses.Count == 0) return new List<DiscoveredServer>();

        var ports = new List<int> { 8897, 8914, 8899, 8080 };
        foreach (var r in AppState.Current.Recent)
            if (r.Port is > 0 and < 65536 && !ports.Contains(r.Port)) ports.Add(r.Port);

        var candidates = new List<(string host, int port)>();
        foreach (var local in addresses)
        {
            var text = local.ToString();
            var dot = text.LastIndexOf('.');
            if (dot <= 0) continue;
            var prefix = text[..(dot + 1)];
            for (var i = 1; i <= 254; i++)
                foreach (var port in ports)
                    candidates.Add((prefix + i, port));
        }

        var results = new List<DiscoveredServer>();
        var gate = new SemaphoreSlim(128);
        var tasks = candidates.Distinct().Select(async item =>
        {
            await gate.WaitAsync(ct);
            try
            {
                var found = await LanWebApi.ProbeAsync(item.host, item.port, ct);
                if (found is not null)
                {
                    lock (results) results.Add(found);
                }
            }
            finally { gate.Release(); }
        });
        await Task.WhenAll(tasks);
        return results
            .GroupBy(x => x.Config.Host + ":" + x.Config.Port)
            .Select(g => g.First())
            .OrderBy(x => LastOctet(x.Config.Host))
            .ThenBy(x => x.Config.Port)
            .ToList();
    }

    private static List<IPAddress> LocalIpv4()
    {
        var list = new List<IPAddress>();
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                if (ni.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;
                var name = ni.Name.ToLowerInvariant();
                if (name.Contains("vethernet") || name.Contains("vmware") ||
                    name.Contains("virtualbox") || name.Contains("hyper-v")) continue;
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                    if (IPAddress.IsLoopback(ua.Address)) continue;
                    var b = ua.Address.GetAddressBytes();
                    if (b[0] == 169 && b[1] == 254) continue;
                    if (!list.Contains(ua.Address)) list.Add(ua.Address);
                }
            }
        }
        catch { }
        return list;
    }

    private static int LastOctet(string host)
    {
        var i = host.LastIndexOf('.');
        return i > 0 && int.TryParse(host[(i + 1)..], out var n) ? n : 0;
    }
}
