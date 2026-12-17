using System.Buffers.Binary;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Sockets;
using System.Text;
using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;
using Xunit;

namespace TrackFerry.Desktop.Tests;

/// <summary>
/// 通过本地回环服务验证 Windows 客户端鉴权和同步。
/// </summary>
public sealed class CoreBridgeAuthAndSyncTests
{
    [Fact]
    public void ServerAuthGuard_ShouldOnlyAttachBearerToSameOrigin_AndDetectRevocationAccurately()
    {
        var serverOrigin = ServerAuthGuard.TryParseOrigin("http://127.0.0.1:18561")!;
        var allowed = new[] { serverOrigin };

        // 同源请求附带 Bearer
        using var sameReq = new HttpRequestMessage(HttpMethod.Get, "http://127.0.0.1:18561/api/client/v1/outputs");
        var sentSame = ServerAuthGuard.AttachBearerIfSameOrigin(sameReq, "dev-tok-1", allowed);
        Assert.Equal("dev-tok-1", sentSame);
        Assert.Equal("Bearer", sameReq.Headers.Authorization?.Scheme);
        Assert.Equal("dev-tok-1", sameReq.Headers.Authorization?.Parameter);

        // 第三方外链绝不附带 Bearer
        using var otherReq = new HttpRequestMessage(HttpMethod.Get, "https://cdn.example.invalid/cover.jpg");
        var sentOther = ServerAuthGuard.AttachBearerIfSameOrigin(otherReq, "dev-tok-1", allowed);
        Assert.Null(sentOther);
        Assert.Null(otherReq.Headers.Authorization);

        // 401 + WWW-Authenticate: Bearer realm="trackferry-client" + 携带当前令牌 => 判定为吊销
        using var revokedResp = new HttpResponseMessage(HttpStatusCode.Unauthorized) { RequestMessage = sameReq };
        revokedResp.Headers.WwwAuthenticate.Add(new AuthenticationHeaderValue("Bearer", "realm=\"trackferry-client\""));
        Assert.True(ServerAuthGuard.IsTokenRejection(revokedResp, "dev-tok-1", "dev-tok-1", allowed));

        // 401 但无 WWW-Authenticate（例如密码输错）=> 不触发吊销
        using var wrongPassResp = new HttpResponseMessage(HttpStatusCode.Unauthorized) { RequestMessage = sameReq };
        Assert.False(ServerAuthGuard.IsTokenRejection(wrongPassResp, "dev-tok-1", "dev-tok-1", allowed));

        // 401 但携带的是旧令牌 => 不触发吊销
        Assert.False(ServerAuthGuard.IsTokenRejection(revokedResp, "old-tok", "dev-tok-1", allowed));
    }

    [Fact]
    public void LanMdnsDiscovery_ShouldPreferTxtPortOverSrvTvPort()
    {
        var packet = BuildMockMdnsResponse(
            instanceName: "书房NAS._trackferry._tcp.local",
            hostName: "nas.local",
            ipv4: new byte[] { 10, 0, 0, 88 },
            srvPort: 18562, // 电视端端口
            txtEntries: new[]
            {
                "server_id=srv-nas-01",
                "name=书房 TrackFerry",
                "port=18561",
                "client_proto=1"
            });

        var records = LanMdnsDiscovery.ParseMdnsPacket(packet);
        Assert.Single(records);
        Assert.Equal(18562, records[0].ServicePort);
        Assert.Equal(18561, records[0].EffectivePort);
        Assert.Equal("http://10.0.0.88:18561", records[0].LanUrl);
        Assert.Equal("书房 TrackFerry", records[0].InstanceName);
    }

    [Fact]
    public async Task CoreRepository_IncrementalSync_ShouldPreserveLibraryOnMidwayFailure_AndSupportSetupAndRevocation()
    {
        var tempDir = Path.Combine(Path.GetTempPath(), "tf-win-test-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(tempDir);

        var phase = "full";
        var syncRequests = new List<string>();
        var thirdPartyGotAuth = false;

        var mainListener = new TcpListener(IPAddress.Loopback, 0);
        mainListener.Start();
        var mainPort = ((IPEndPoint)mainListener.LocalEndpoint).Port;
        var mainBase = $"http://127.0.0.1:{mainPort}";

        var otherListener = new TcpListener(IPAddress.Loopback, 0);
        otherListener.Start();
        var otherPort = ((IPEndPoint)otherListener.LocalEndpoint).Port;
        var otherBase = $"http://127.0.0.1:{otherPort}";

        using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(15));

        var otherTask = Task.Run(async () =>
        {
            while (!cts.IsCancellationRequested)
            {
                TcpClient client;
                try { client = await otherListener.AcceptTcpClientAsync(cts.Token); }
                catch { break; }
                using (client)
                using (var stream = client.GetStream())
                using (var reader = new StreamReader(stream, Encoding.UTF8, leaveOpen: true))
                {
                    var reqLine = await reader.ReadLineAsync();
                    if (string.IsNullOrWhiteSpace(reqLine)) continue;
                    string? line;
                    while (!string.IsNullOrEmpty(line = await reader.ReadLineAsync()))
                    {
                        if (line.StartsWith("Authorization:", StringComparison.OrdinalIgnoreCase))
                        {
                            thirdPartyGotAuth = true;
                        }
                    }
                    var resp = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: 4\r\nConnection: close\r\n\r\nDATA";
                    await stream.WriteAsync(Encoding.UTF8.GetBytes(resp));
                }
            }
        });

        var mainTask = Task.Run(async () =>
        {
            while (!cts.IsCancellationRequested)
            {
                TcpClient client;
                try { client = await mainListener.AcceptTcpClientAsync(cts.Token); }
                catch { break; }
                using (client)
                using (var stream = client.GetStream())
                using (var reader = new StreamReader(stream, Encoding.UTF8, leaveOpen: true))
                {
                    var reqLine = await reader.ReadLineAsync();
                    if (string.IsNullOrWhiteSpace(reqLine)) continue;
                    var parts = reqLine.Split(' ');
                    var method = parts[0];
                    var path = parts[1];
                    int contentLen = 0;
                    string? line;
                    while (!string.IsNullOrEmpty(line = await reader.ReadLineAsync()))
                    {
                        if (line.StartsWith("Content-Length:", StringComparison.OrdinalIgnoreCase))
                        {
                            int.TryParse(line["Content-Length:".Length..].Trim(), out contentLen);
                        }
                    }
                    if (contentLen > 0)
                    {
                        var buf = new char[contentLen];
                        await reader.ReadBlockAsync(buf, 0, contentLen);
                    }

                    int status = 200;
                    string extraHeaders = "";
                    string body = "{}";

                    if (path == "/api/client/v1/ping")
                    {
                        body = "{\"server_id\":\"srv-local-1\",\"name\":\"测试服务\",\"version\":\"1.20.0\",\"client_proto\":\"1\"}";
                    }
                    else if (path == "/api/session")
                    {
                        body = "{\"authenticated\":false,\"setup_required\":true,\"build\":{\"version\":\"1.20.0\"}}";
                    }
                    else if (method == "POST" && path == "/api/setup")
                    {
                        body = "{\"ok\":true}";
                    }
                    else if (path.StartsWith("/api/client/v1/library/sync", StringComparison.Ordinal))
                    {
                        lock (syncRequests) syncRequests.Add(path);
                        if (phase == "revoked")
                        {
                            status = 401;
                            extraHeaders = "WWW-Authenticate: Bearer realm=\"trackferry-client\"\r\n";
                            body = "{\"error\":\"unauthorized\",\"message\":\"设备已移除\"}";
                        }
                        else if (phase == "full")
                        {
                            if (!path.Contains("cursor=") || path.Split('&').Contains("cursor=0"))
                            {
                                body = """{"version":10,"full_sync":true,"has_more":true,"next_cursor":2,"catalog_tag":"cat-v1","tracks":[{"id":1,"title":"夜航船","artist":"青灯港","album":"旧港","duration_ms":200000,"favorite":true}],"albums":[{"id":"alb1","name":"旧港","artist":"青灯港"}],"artists":[{"name":"青灯港"}]}""";
                            }
                            else
                            {
                                body = """{"version":10,"full_sync":true,"has_more":false,"next_cursor":0,"catalog_tag":"","albums":[],"artists":[],"tracks":[{"id":2,"title":"潮汐","artist":"青灯港","album":"旧港","duration_ms":210000,"favorite":false}]}""";
                            }
                        }
                        else if (phase == "fail_midway")
                        {
                            if (!path.Contains("cursor=") || path.Split('&').Contains("cursor=0"))
                            {
                                body = """{"version":11,"full_sync":true,"has_more":true,"next_cursor":9,"tracks":[{"id":9,"title":"残缺歌","artist":"未知","album":"","duration_ms":180000}]}""";
                            }
                            else
                            {
                                status = 500;
                                body = "{\"error\":\"boom\"}";
                            }
                        }
                        else if (phase == "delta")
                        {
                            body = "{\"version\":12,\"has_more\":false,\"next_cursor\":0,\"catalog_tag\":\"cat-v1\",\"tracks\":[{\"id\":3,\"title\":\"新曲\",\"artist\":\"青灯港\",\"album\":\"旧港\",\"duration_ms\":190000}],\"deleted_track_ids\":[2],\"albums\":[],\"artists\":[]}";
                        }
                    }

                    var bodyBytes = Encoding.UTF8.GetBytes(body);
                    var header = $"HTTP/1.1 {status} OK\r\nContent-Type: application/json\r\n{extraHeaders}Content-Length: {bodyBytes.Length}\r\nConnection: close\r\n\r\n";
                    await stream.WriteAsync(Encoding.UTF8.GetBytes(header));
                    await stream.WriteAsync(bodyBytes);
                }
            }
        });

        try
        {
            var routeMgr = new NetworkRouteManager();
            using var repo = new CoreMusicRepository(tempDir, "TestPC", routeMgr);
            Assert.False(repo.IsSandboxMode);

            // 1. 探测 setup_required 并执行首次初始化设置管理密码
            var probe = await repo.ProbeServerStatusAsync(mainBase);
            Assert.True(probe.Reachable);
            Assert.True(probe.SetupRequired);
            var setupRes = await repo.SetupAdminPasswordAsync(mainBase, "ABCD-2345", "password123");
            Assert.True(setupRes.Ok);

            var cfg = new ServerEndpointConfig("srv-local-1", "测试服务", mainBase, "", "tok-valid-123");
            repo.ConfigureServer(cfg);
            var route = await routeMgr.EvaluateRouteAsync();
            Assert.Equal(NetworkRouteKind.LanDirect, route);

            // 2. 全量分页同步
            var okFull = await repo.SyncLibraryNowAsync(forceFull: true);
            Assert.True(okFull);
            Assert.Contains(syncRequests, path => path.Split('&').Contains("cursor=2"));
            var tracksAfterFull = await repo.GetLibraryTracksAsync();
            Assert.Equal(2, tracksAfterFull.Count);
            Assert.Equal(10, repo.SyncVersion);
            Assert.Equal("cat-v1", repo.CatalogTag);
            Assert.Single(await repo.GetAlbumsAsync());
            Assert.Single(await repo.GetArtistsAsync());

            // 3. 中途分页失败：原曲库必须完整保留，不能残缺
            phase = "fail_midway";
            var okFail = await repo.SyncLibraryNowAsync(forceFull: true);
            Assert.False(okFail);
            Assert.Contains(syncRequests, path => path.Split('&').Contains("cursor=9"));
            var tracksAfterFail = await repo.GetLibraryTracksAsync();
            Assert.Equal(2, tracksAfterFail.Count);
            Assert.Equal(10, repo.SyncVersion);

            // 4. 增量同步：发 since=10&catalog=cat-v1，新增 3、删除 2、保留原专辑与歌手
            phase = "delta";
            var okDelta = await repo.SyncLibraryNowAsync(forceFull: false);
            Assert.True(okDelta);
            Assert.Contains(syncRequests, r => r.Contains("since=10") && r.Contains("catalog=cat-v1"));
            var tracksAfterDelta = await repo.GetLibraryTracksAsync();
            Assert.Equal(2, tracksAfterDelta.Count);
            Assert.Contains(tracksAfterDelta, t => t.Id == "1");
            Assert.Contains(tracksAfterDelta, t => t.Id == "3");
            Assert.DoesNotContain(tracksAfterDelta, t => t.Id == "2");
            Assert.Single(await repo.GetAlbumsAsync());

            // 5. 跨域拉取字节不得泄露 Bearer 令牌
            var bytes = await repo.FetchAuthenticatedBytesAsync($"{otherBase}/cover.jpg");
            Assert.NotNull(bytes);
            Assert.False(thirdPartyGotAuth);

            // 6. 设备被移除（401 + WWW-Authenticate: Bearer realm="trackferry-client"）触发 TokenRevoked
            string? revokedReason = null;
            repo.TokenRevoked += (_, reason) => revokedReason = reason;
            phase = "revoked";
            await repo.SyncLibraryNowAsync(forceFull: true);
            Assert.False(string.IsNullOrWhiteSpace(revokedReason));
        }
        finally
        {
            cts.Cancel();
            mainListener.Stop();
            otherListener.Stop();
            await Task.WhenAll(mainTask, otherTask);
            try { Directory.Delete(tempDir, recursive: true); } catch { }
        }
    }

    private static byte[] BuildMockMdnsResponse(
        string instanceName,
        string hostName,
        byte[] ipv4,
        ushort srvPort,
        string[] txtEntries)
    {
        using var ms = new MemoryStream();
        Span<byte> hdr = stackalloc byte[12];
        hdr.Clear();
        BinaryPrimitives.WriteUInt16BigEndian(hdr[2..4], 0x8400); // standard response
        BinaryPrimitives.WriteUInt16BigEndian(hdr[6..8], 4);      // ANCOUNT = 4 (PTR, SRV, TXT, A)
        ms.Write(hdr);

        void WriteName(string name)
        {
            foreach (var label in name.Trim('.').Split('.'))
            {
                var b = Encoding.UTF8.GetBytes(label);
                ms.WriteByte((byte)b.Length);
                ms.Write(b);
            }
            ms.WriteByte(0);
        }

        void WriteRecord(string owner, ushort type, byte[] rdata)
        {
            WriteName(owner);
            Span<byte> meta = stackalloc byte[10];
            BinaryPrimitives.WriteUInt16BigEndian(meta[0..2], type);
            BinaryPrimitives.WriteUInt16BigEndian(meta[2..4], 1);
            BinaryPrimitives.WriteUInt32BigEndian(meta[4..8], 120);
            BinaryPrimitives.WriteUInt16BigEndian(meta[8..10], (ushort)rdata.Length);
            ms.Write(meta);
            ms.Write(rdata);
        }

        // PTR
        using (var ptrData = new MemoryStream())
        {
            foreach (var label in instanceName.Split('.'))
            {
                var b = Encoding.UTF8.GetBytes(label);
                ptrData.WriteByte((byte)b.Length);
                ptrData.Write(b);
            }
            ptrData.WriteByte(0);
            WriteRecord(LanMdnsDiscovery.ServiceType, 12, ptrData.ToArray());
        }

        // SRV
        using (var srvData = new MemoryStream())
        {
            Span<byte> prefix = stackalloc byte[6];
            prefix.Clear();
            BinaryPrimitives.WriteUInt16BigEndian(prefix[4..6], srvPort);
            srvData.Write(prefix);
            foreach (var label in hostName.Split('.'))
            {
                var b = Encoding.UTF8.GetBytes(label);
                srvData.WriteByte((byte)b.Length);
                srvData.Write(b);
            }
            srvData.WriteByte(0);
            WriteRecord(instanceName, 33, srvData.ToArray());
        }

        // TXT
        using (var txtData = new MemoryStream())
        {
            foreach (var e in txtEntries)
            {
                var b = Encoding.UTF8.GetBytes(e);
                txtData.WriteByte((byte)b.Length);
                txtData.Write(b);
            }
            WriteRecord(instanceName, 16, txtData.ToArray());
        }

        // A
        WriteRecord(hostName, 1, ipv4);
        return ms.ToArray();
    }

    [Fact]
    public async Task GetClientMeAsync_And_Alarms_ParseMultiUserPermissions()
    {
        var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var port = ((IPEndPoint)listener.LocalEndpoint).Port;
        var baseUrl = $"http://127.0.0.1:{port}";
        using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(10));

        var serverTask = Task.Run(async () =>
        {
            while (!cts.IsCancellationRequested)
            {
                TcpClient? tcp = null;
                try { tcp = await listener.AcceptTcpClientAsync(cts.Token); } catch { break; }
                using (tcp)
                {
                    await using var stream = tcp.GetStream();
                    using var reader = new StreamReader(stream, Encoding.ASCII, leaveOpen: true);
                    var reqLine = await reader.ReadLineAsync();
                    if (string.IsNullOrEmpty(reqLine)) continue;
                    string? line;
                    while (!string.IsNullOrEmpty(line = await reader.ReadLineAsync())) { }
                    var path = reqLine.Split(' ')[1];
                    string body = path switch
                    {
                        "/api/client/v1/me" => """{"user":{"id":2,"username":"mama","name":"妈妈","role":"member"},"can":{"settings":false,"alarm_devices":["spk-bedroom"],"manage_lists":"some"},"network":{"home_url":"http://192.168.1.10:18561","away_url":"","away_removed":["https://old.example.com/"],"can_transcode":true}}""",
                        "/api/alarms" => """{"alarms":[{"id":7,"name":"卧室早安","enabled":true,"device_id":"spk-bedroom","device_name":"卧室","hour":7,"minute":30,"repeat_kind":"once","source_kind":"favorites","source_label":"我的收藏","volume":40,"can_edit":true,"created_by_name":"妈妈"},{"id":8,"name":"书房提醒","enabled":true,"device_id":"spk-study","device_name":"书房","hour":8,"minute":0,"repeat_kind":"once","source_kind":"favorites","source_label":"我的收藏","volume":35,"can_edit":false,"created_by_name":"管理员"}]}""",
                        _ => "{}"
                    };
                    var payload = Encoding.UTF8.GetBytes(body);
                    var resp = $"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {payload.Length}\r\nConnection: close\r\n\r\n";
                    var head = Encoding.ASCII.GetBytes(resp);
                    await stream.WriteAsync(head, cts.Token);
                    await stream.WriteAsync(payload, cts.Token);
                }
            }
        });

        try
        {
            using var client = new HttpTrackFerryApiClient(baseUrl, bearerToken: "tok-member");
            var me = await client.GetClientMeAsync();
            Assert.Equal("mama", me.User.Username);
            Assert.False(me.User.IsAdmin);
            Assert.False(me.Can.Settings);
            Assert.True(me.Can.CanManageSpeakerAlarm("spk-bedroom"));
            Assert.False(me.Can.CanManageSpeakerAlarm("spk-study"));
            Assert.Equal("http://192.168.1.10:18561", me.NetworkHomeUrl);
            Assert.Equal(new[] { "https://old.example.com" }, me.NetworkAwayRemoved);

            var alarms = await client.GetAlarmsAsync();
            Assert.Equal(2, alarms.Count);
            Assert.True(alarms[0].CanEdit);
            Assert.Equal("妈妈", alarms[0].CreatedByName);
            Assert.False(alarms[1].CanEdit);
            Assert.Equal("管理员", alarms[1].CreatedByName);
        }
        finally
        {
            cts.Cancel();
            listener.Stop();
            await serverTask;
        }
    }
}
