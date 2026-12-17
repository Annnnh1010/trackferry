using System.Buffers.Binary;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;

namespace TrackFerry.CoreBridge.Data;

/// <summary>
/// mDNS `_trackferry._tcp.local.` 局域网自动发现（RFC 6762 / 6763 纯托管实现，零外部依赖）：
/// - 发送 `_trackferry._tcp.local.` PTR 组播查询并解析 PTR / SRV / TXT / A 记录；
/// - 优先采用 TXT 记录中的 `port` 字段，SRV 中的端口供电视端使用。
/// </summary>
public sealed record MdnsServiceRecord(
    string InstanceName,
    string Host,
    int ServicePort,
    int EffectivePort,
    IReadOnlyDictionary<string, string> Txt,
    string LanUrl);

public static class LanMdnsDiscovery
{
    public const string ServiceType = "_trackferry._tcp.local";
    private static readonly IPAddress MulticastV4 = IPAddress.Parse("224.0.0.251");
    private const int MdnsPort = 5353;

    private const ushort TypeA = 1;
    private const ushort TypePtr = 12;
    private const ushort TypeTxt = 16;
    private const ushort TypeSrv = 33;

    /// <summary>
    /// 构造标准 `_trackferry._tcp.local.` PTR 查询报文。
    /// </summary>
    public static byte[] BuildPtrQueryPacket(string serviceName = ServiceType)
    {
        using var ms = new MemoryStream(64);
        // Header: ID=0, Flags=0, QDCOUNT=1, ANCOUNT=0, NSCOUNT=0, ARCOUNT=0
        Span<byte> hdr = stackalloc byte[12];
        hdr.Clear();
        BinaryPrimitives.WriteUInt16BigEndian(hdr[4..6], 1);
        ms.Write(hdr);

        WriteDomainName(ms, serviceName);
        Span<byte> tail = stackalloc byte[4];
        BinaryPrimitives.WriteUInt16BigEndian(tail[0..2], TypePtr);
        BinaryPrimitives.WriteUInt16BigEndian(tail[2..4], 1); // Class IN (multicast response)
        ms.Write(tail);
        return ms.ToArray();
    }

    /// <summary>
    /// 按 TrackFerry 约定构造局域网地址：TXT 中的 `port` 优先于 SRV 端口（SRV 是电视端口）。
    /// </summary>
    public static (int EffectivePort, string LanUrl) BuildDiscoveredUrl(
        string host,
        int srvPort,
        IReadOnlyDictionary<string, string> txt)
    {
        var cleanHost = host.Trim().TrimEnd('.');
        var effectivePort = 18561;
        if (txt.TryGetValue("port", out var rawPort) &&
            int.TryParse(rawPort.Trim(), out var txtPort) &&
            txtPort is > 0 and <= 65535)
        {
            effectivePort = txtPort;
        }
        else if (srvPort is > 0 and <= 65535)
        {
            effectivePort = srvPort;
        }

        var formattedHost = cleanHost.Contains(':') && !cleanHost.StartsWith('[')
            ? $"[{cleanHost}]"
            : cleanHost;
        return (effectivePort, $"http://{formattedHost}:{effectivePort}");
    }

    /// <summary>
    /// 解析单个 mDNS 响应报文中的 `_trackferry._tcp.local.` 服务实例。
    /// </summary>
    public static IReadOnlyList<MdnsServiceRecord> ParseMdnsPacket(byte[] packet, string? fallbackSenderIp = null)
    {
        if (packet is null || packet.Length < 12) return Array.Empty<MdnsServiceRecord>();

        var qdCount = BinaryPrimitives.ReadUInt16BigEndian(packet.AsSpan(4, 2));
        var anCount = BinaryPrimitives.ReadUInt16BigEndian(packet.AsSpan(6, 2));
        var nsCount = BinaryPrimitives.ReadUInt16BigEndian(packet.AsSpan(8, 2));
        var arCount = BinaryPrimitives.ReadUInt16BigEndian(packet.AsSpan(10, 2));

        var offset = 12;
        for (var i = 0; i < qdCount; i++)
        {
            if (!TryReadName(packet, ref offset, out _)) return Array.Empty<MdnsServiceRecord>();
            if (offset + 4 > packet.Length) return Array.Empty<MdnsServiceRecord>();
            offset += 4;
        }

        var ptrInstances = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var srvMap = new Dictionary<string, (string Target, int Port)>(StringComparer.OrdinalIgnoreCase);
        var txtMap = new Dictionary<string, Dictionary<string, string>>(StringComparer.OrdinalIgnoreCase);
        var hostIpv4Map = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);

        var totalRecords = anCount + nsCount + arCount;
        for (var i = 0; i < totalRecords; i++)
        {
            if (!TryReadName(packet, ref offset, out var rrName)) break;
            if (offset + 10 > packet.Length) break;

            var rrType = BinaryPrimitives.ReadUInt16BigEndian(packet.AsSpan(offset, 2));
            offset += 2;
            offset += 2; // class
            offset += 4; // ttl
            var rdLen = BinaryPrimitives.ReadUInt16BigEndian(packet.AsSpan(offset, 2));
            offset += 2;

            if (offset + rdLen > packet.Length) break;
            var rdataStart = offset;
            var rdataEnd = offset + rdLen;

            switch (rrType)
            {
                case TypePtr:
                {
                    var p = rdataStart;
                    if (TryReadName(packet, ref p, out var instance) &&
                        rrName.Equals(ServiceType, StringComparison.OrdinalIgnoreCase))
                    {
                        ptrInstances.Add(instance);
                    }
                    break;
                }
                case TypeSrv when rdLen >= 6:
                {
                    var port = BinaryPrimitives.ReadUInt16BigEndian(packet.AsSpan(rdataStart + 4, 2));
                    var p = rdataStart + 6;
                    if (TryReadName(packet, ref p, out var target))
                    {
                        srvMap[rrName] = (target, port);
                    }
                    break;
                }
                case TypeTxt:
                {
                    var dict = txtMap.TryGetValue(rrName, out var existing)
                        ? existing
                        : (txtMap[rrName] = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase));
                    var p = rdataStart;
                    while (p < rdataEnd)
                    {
                        var len = packet[p++];
                        if (len == 0 || p + len > rdataEnd) break;
                        var entry = Encoding.UTF8.GetString(packet, p, len);
                        p += len;
                        var eq = entry.IndexOf('=');
                        if (eq > 0)
                        {
                            var k = entry[..eq].Trim();
                            var v = entry[(eq + 1)..].Trim();
                            if (!string.IsNullOrEmpty(k)) dict[k] = v;
                        }
                    }
                    break;
                }
                case TypeA when rdLen == 4:
                {
                    var ip = new IPAddress(packet.AsSpan(rdataStart, 4)).ToString();
                    hostIpv4Map[rrName] = ip;
                    break;
                }
            }

            offset = rdataEnd;
        }

        // 既支持 PTR 列举出的实例，也支持直接包含 _trackferry._tcp.local 的 SRV/TXT 响应
        foreach (var k in srvMap.Keys)
        {
            if (k.EndsWith("." + ServiceType, StringComparison.OrdinalIgnoreCase))
            {
                ptrInstances.Add(k);
            }
        }

        var results = new List<MdnsServiceRecord>();
        foreach (var instance in ptrInstances)
        {
            srvMap.TryGetValue(instance, out var srv);
            var txt = txtMap.TryGetValue(instance, out var t)
                ? (IReadOnlyDictionary<string, string>)t
                : new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);

            string? host = null;
            if (!string.IsNullOrWhiteSpace(srv.Target))
            {
                host = hostIpv4Map.TryGetValue(srv.Target, out var mappedIp) ? mappedIp : srv.Target;
            }
            if (string.IsNullOrWhiteSpace(host))
            {
                host = fallbackSenderIp;
            }
            if (string.IsNullOrWhiteSpace(host)) continue;

            var (effectivePort, lanUrl) = BuildDiscoveredUrl(host, srv.Port, txt);
            var friendlyName = txt.TryGetValue("name", out var n) && !string.IsNullOrWhiteSpace(n)
                ? n
                : instance.Split('.')[0];

            results.Add(new MdnsServiceRecord(
                InstanceName: friendlyName,
                Host: host,
                ServicePort: srv.Port,
                EffectivePort: effectivePort,
                Txt: txt,
                LanUrl: lanUrl));
        }

        return results;
    }

    /// <summary>
    /// 在本机局域网发送 `_trackferry._tcp.local.` mDNS 组播查询并在短窗口内收集所有服务端候选记录。
    /// </summary>
    public static async Task<IReadOnlyList<MdnsServiceRecord>> DiscoverAsync(
        TimeSpan? timeout = null,
        CancellationToken ct = default)
    {
        var window = timeout ?? TimeSpan.FromMilliseconds(1200);
        var discovered = new Dictionary<string, MdnsServiceRecord>(StringComparer.OrdinalIgnoreCase);
        var query = BuildPtrQueryPacket();
        var multicastEp = new IPEndPoint(MulticastV4, MdnsPort);

        var localIps = GetActiveIPv4Addresses();
        if (localIps.Count == 0) localIps.Add(IPAddress.Any);

        var tasks = localIps.Select(ip => ProbeInterfaceAsync(ip, query, multicastEp, window, discovered, ct));
        await Task.WhenAll(tasks).ConfigureAwait(false);
        return discovered.Values.ToList();
    }

    private static async Task ProbeInterfaceAsync(
        IPAddress localIp,
        byte[] query,
        IPEndPoint multicastEp,
        TimeSpan window,
        Dictionary<string, MdnsServiceRecord> discovered,
        CancellationToken ct)
    {
        using var udp = new UdpClient();
        try
        {
            udp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            udp.Client.Bind(new IPEndPoint(localIp, 0));
            try
            {
                udp.JoinMulticastGroup(MulticastV4, localIp);
            }
            catch { }

            await udp.SendAsync(query, query.Length, multicastEp).ConfigureAwait(false);
            using var windowCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
            windowCts.CancelAfter(window);

            while (!windowCts.IsCancellationRequested)
            {
                UdpReceiveResult recv;
                try
                {
                    recv = await udp.ReceiveAsync(windowCts.Token).ConfigureAwait(false);
                }
                catch
                {
                    break;
                }

                var parsed = ParseMdnsPacket(recv.Buffer, recv.RemoteEndPoint.Address.ToString());
                if (parsed.Count == 0) continue;
                lock (discovered)
                {
                    foreach (var rec in parsed)
                    {
                        discovered[rec.LanUrl] = rec;
                    }
                }
            }
        }
        catch
        {
            // 个别虚拟网卡或防火墙拦截组播时静默跳过，不影响其他网卡与兜底地址
        }
    }

    private static List<IPAddress> GetActiveIPv4Addresses()
    {
        var ips = new List<IPAddress>();
        try
        {
            foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (nic.OperationalStatus != OperationalStatus.Up) continue;
                if (nic.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel) continue;
                foreach (var uni in nic.GetIPProperties().UnicastAddresses)
                {
                    if (uni.Address.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(uni.Address))
                    {
                        ips.Add(uni.Address);
                    }
                }
            }
        }
        catch { }
        return ips;
    }

    private static void WriteDomainName(Stream stream, string name)
    {
        foreach (var label in name.Trim('.').Split('.', StringSplitOptions.RemoveEmptyEntries))
        {
            var bytes = Encoding.UTF8.GetBytes(label);
            if (bytes.Length > 63) continue;
            stream.WriteByte((byte)bytes.Length);
            stream.Write(bytes, 0, bytes.Length);
        }
        stream.WriteByte(0);
    }

    private static bool TryReadName(byte[] packet, ref int offset, out string name)
    {
        var labels = new List<string>();
        var pos = offset;
        var jumped = false;
        var jumps = 0;

        while (pos < packet.Length)
        {
            var len = packet[pos];
            if (len == 0)
            {
                if (!jumped) offset = pos + 1;
                name = string.Join(".", labels);
                return true;
            }
            if ((len & 0xC0) == 0xC0)
            {
                if (pos + 1 >= packet.Length) { name = ""; return false; }
                var ptr = ((len & 0x3F) << 8) | packet[pos + 1];
                if (!jumped) offset = pos + 2;
                jumped = true;
                pos = ptr;
                if (++jumps > 16) { name = ""; return false; }
                continue;
            }
            pos++;
            if (pos + len > packet.Length) { name = ""; return false; }
            labels.Add(Encoding.UTF8.GetString(packet, pos, len));
            pos += len;
        }

        name = "";
        return false;
    }
}
