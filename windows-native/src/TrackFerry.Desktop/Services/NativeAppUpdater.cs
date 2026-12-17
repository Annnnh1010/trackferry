using System.Diagnostics;
using System.Net;
using System.Text.Json;
using System.Text.RegularExpressions;
using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Native;
using TrackFerry.CoreBridge.State;

namespace TrackFerry.Desktop.Services;

internal sealed partial class NativeAppUpdater : IDisposable
{
    internal enum Stage { Idle, Preparing, Download, Verifying, Ready, Installing, Failed }
    internal sealed record Progress(Stage Stage, string Version = "", long Done = 0, long Total = 0, long Speed = 0, string Message = "", string ErrorCode = "");
    internal sealed record RestorePoint(string Version, string ServerId, int X, int Y, int Width, int Height, PlaybackUpdateState Playback);
    private sealed class UpdateIssue(string message, string code = "") : IOException(message)
    {
        public string Code { get; } = code;
    }

    private const string SignedPlatform = "windows/x64";
    internal static string InstalledVersion =>
        typeof(App).Assembly.GetName().Version?.ToString(3) ?? "0.0.0";
    private static readonly string Cache = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "TrackFerry", "updates");
    private static readonly string Pending = Path.Combine(Cache, "install-pending.json");
    internal static readonly string PendingOrder = Path.Combine(Cache, "install-queue.sqlite3");
    private HttpTrackFerryApiClient? _client;
    private CancellationTokenSource? _connection;
    private (NativeUpdateAsset Asset, string Path)? _downloaded;
    private int _working;
    private int _serverWorking;

    internal event EventHandler? Changed;
    internal NativeUpdateStatus? Status { get; private set; }
    internal Progress Transfer { get; private set; } = new(Stage.Idle);
    internal string ServerNotice { get; private set; } = "";
    internal bool ServerWorking => Volatile.Read(ref _serverWorking) == 1;
    internal bool HasAppUpdate => IsNewer(Status?.App.Version);

    [GeneratedRegex(@"^\d+\.\d+\.\d+$")]
    private static partial Regex VersionPattern();

    [GeneratedRegex("^[a-f0-9]{64}$")]
    private static partial Regex HashPattern();

    private static bool IsNewer(string? version) =>
        Version.TryParse(version, out var next) && Version.TryParse(InstalledVersion, out var current) && next > current;

    internal void Attach(HttpTrackFerryApiClient? client)
    {
        if (ReferenceEquals(_client, client)) return;
        if (_client is not null) _client.NativeUpdateReceived -= OnStatus;
        _connection?.Cancel();
        _connection?.Dispose();
        _client = client;
        _connection = client is null ? null : new CancellationTokenSource();
        Status = null;
        _downloaded = null;
        Transfer = new(Stage.Idle);
        if (client is not null)
        {
            client.NativeUpdateReceived += OnStatus;
            _ = RefreshAsync();
        }
        Changed?.Invoke(this, EventArgs.Empty);
    }

    private void OnStatus(object? sender, NativeUpdateStatus status)
    {
        if (!ReferenceEquals(sender, _client)) return;
        Status = status;
        Changed?.Invoke(this, EventArgs.Empty);
    }

    private void Set(Progress value)
    {
        Transfer = value;
        Changed?.Invoke(this, EventArgs.Empty);
    }

    private void NotifyServer(string message)
    {
        ServerNotice = message;
        Changed?.Invoke(this, EventArgs.Empty);
    }

    internal async Task RefreshAsync(bool checkRemote = false)
    {
        if (_client is not { } client || _connection is not { } connection) return;
        try
        {
            var ct = connection.Token;
            if (checkRemote && !await client.CheckNativeServerVersionAsync(ct).ConfigureAwait(false))
                NotifyServer("暂时无法检查服务端更新，请稍后重试");
            var status = await client.GetNativeUpdateStatusAsync(ct).ConfigureAwait(false);
            if (status is null || ct.IsCancellationRequested) return;
            OnStatus(client, status);
            var asset = status.App;
            if (Volatile.Read(ref _working) == 1 || !HasAppUpdate || !ValidAsset(asset)) return;
            var path = FileFor(asset);
            if (await Task.Run(() => Verified(asset, path), ct).ConfigureAwait(false))
            {
                _downloaded = (asset, path);
                Set(new(Stage.Ready, asset.Version, asset.Size, asset.Size));
            }
        }
        catch (Exception error) when (error is IOException or HttpRequestException or JsonException or OperationCanceledException) { }
    }

    internal async Task StartAsync()
    {
        if (_client is not { } client || _connection is not { } connection ||
            Interlocked.CompareExchange(ref _working, 1, 0) != 0) return;
        var version = Status?.App.Version ?? "";
        try
        {
            var ct = connection.Token;
            Set(new(Stage.Preparing, version));
            if (!await client.PrepareNativeUpdateAsync(ct).ConfigureAwait(false))
                throw new UpdateIssue("服务端未能准备安装包，请稍后重试");
            var deadline = DateTimeOffset.UtcNow.AddMinutes(20);
            NativeUpdateAsset? asset = null;
            while (DateTimeOffset.UtcNow < deadline)
            {
                ct.ThrowIfCancellationRequested();
                var status = await client.GetNativeUpdateStatusAsync(ct).ConfigureAwait(false);
                if (status is not null)
                {
                    OnStatus(client, status);
                    version = status.App.Version;
                    if (status.App.Phase == "failed") throw new UpdateIssue(
                        status.App.Error ?? "服务端未能准备安装包", status.App.ErrorCode ?? "");
                    if (status.App.Phase == "ready") { asset = status.App; break; }
                    Set(new(Stage.Preparing, version, status.App.Done, status.App.Total));
                }
                await Task.Delay(2000, ct).ConfigureAwait(false);
            }
            if (asset is null) throw new UpdateIssue("服务端准备安装包超时，请重试");
            if (!IsNewer(version)) { Set(new(Stage.Idle)); return; }
            if (!ValidAsset(asset) || !ReleaseVerifier.VerifyMetadata(version, SignedPlatform, asset.Sha256!, asset.Signature!))
                throw new UpdateIssue("安装包校验没通过，请重新下载");
            var file = await DownloadAsync(client, asset, ct).ConfigureAwait(false);
            ct.ThrowIfCancellationRequested();
            _downloaded = (asset, file);
            Set(new(Stage.Ready, version, asset.Size, asset.Size));
        }
        catch (OperationCanceledException) { }
        catch (UpdateIssue error) { Set(new(Stage.Failed, version, Message: error.Message, ErrorCode: error.Code)); }
        catch (Exception error) when (error is IOException or HttpRequestException or JsonException or UnauthorizedAccessException)
        {
            Set(new(Stage.Failed, version, Message: "下载中断了，已保存进度"));
        }
        finally { Volatile.Write(ref _working, 0); }
    }

    internal async Task InstallServerAsync()
    {
        if (_client is not { } client || _connection is not { } connection || Status?.Server.Latest is not { } target ||
            Interlocked.CompareExchange(ref _serverWorking, 1, 0) != 0) return;
        try
        {
            var ct = connection.Token;
            if (!await client.InstallNativeServerAsync(ct).ConfigureAwait(false))
            {
                NotifyServer("暂时无法启动服务端更新，请重试");
                return;
            }
            var stop = DateTimeOffset.UtcNow.AddMinutes(30);
            DateTimeOffset? lostAt = null;
            var delay = 1000;
            NotifyServer("正在更新服务端");
            while (DateTimeOffset.UtcNow < stop)
            {
                await Task.Delay(delay, ct).ConfigureAwait(false);
                var status = await client.GetNativeUpdateStatusAsync(ct).ConfigureAwait(false);
                ct.ThrowIfCancellationRequested();
                if (status is null)
                {
                    lostAt ??= DateTimeOffset.UtcNow;
                    if (DateTimeOffset.UtcNow - lostAt >= TimeSpan.FromMinutes(2)) break;
                    NotifyServer("正在重新连接");
                    delay = Math.Min(10_000, delay * 2);
                    continue;
                }
                delay = 2000;
                lostAt = null;
                OnStatus(client, status);
                if (status.Server.Failed == target)
                {
                    NotifyServer($"新版本没能启动，已自动退回 {status.Server.Current}");
                    return;
                }
                if (status.Server.Install?.Error is { Length: > 0 })
                {
                    NotifyServer("服务端更新失败，请查看运行日志");
                    return;
                }
                if (status.Server.Current == target)
                {
                    NotifyServer($"服务端已更新到 {target}" + (HasAppUpdate ? "，现在可以更新这台设备" : ""));
                    return;
                }
            }
            NotifyServer("服务端尚未重新连上，请稍后检查");
        }
        catch (OperationCanceledException) { }
        catch (JsonException) { NotifyServer("暂时无法读取服务端更新状态"); }
        finally { Volatile.Write(ref _serverWorking, 0); }
    }

    internal async Task<bool> LaunchInstallerAsync(RestorePoint state)
    {
        if (_downloaded is not { } download || Interlocked.CompareExchange(ref _working, 1, 0) != 0) return false;
        try
        {
            Set(new(Stage.Verifying, download.Asset.Version));
            if (!await Task.Run(() => Verified(download.Asset, download.Path)).ConfigureAwait(false))
            {
                File.Delete(download.Path);
                _downloaded = null;
                throw new UpdateIssue("安装包校验没通过，已删除，请重新下载");
            }
            Directory.CreateDirectory(Cache);
            var tmp = Pending + ".new";
            await File.WriteAllTextAsync(tmp, JsonSerializer.Serialize(state with { Version = download.Asset.Version })).ConfigureAwait(false);
            File.Move(tmp, Pending, overwrite: true);
            using var process = Process.Start(new ProcessStartInfo(download.Path)
            {
                Arguments = "/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /CLOSEAPPLICATIONS /UPDATED=1",
                UseShellExecute = true,
            });
            if (process is null) throw new UpdateIssue("没能打开安装包，请重试");
            Set(new(Stage.Installing, download.Asset.Version, Message: "正在安装，TrackFerry 会自动重新打开"));
            return true;
        }
        catch (Exception error) when (error is IOException or System.ComponentModel.Win32Exception or UnauthorizedAccessException)
        {
            Set(new(Stage.Failed, download.Asset.Version, Message: error is UpdateIssue ? error.Message : "没能启动安装，请重试"));
            return false;
        }
        finally { Volatile.Write(ref _working, 0); }
    }

    internal static RestorePoint? ReadRestorePoint()
    {
        try { return File.Exists(Pending) ? JsonSerializer.Deserialize<RestorePoint>(File.ReadAllText(Pending)) : null; }
        catch (Exception error) when (error is IOException or JsonException or UnauthorizedAccessException) { return null; }
    }

    internal static void CompleteRestore()
    {
        try { File.Delete(Pending); File.Delete(PendingOrder); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
    }

    internal static string TransferText(Progress transfer) => transfer.Message.Length > 0 ? transfer.Message : transfer.Stage switch
    {
        Stage.Preparing => "服务端正在准备安装包…" + (transfer.Total > 0 ? $"　{Megabytes(transfer.Done)} / {Megabytes(transfer.Total)}" : ""),
        Stage.Download => $"正在下载 {Megabytes(transfer.Done)} / {Megabytes(transfer.Total)}" + (transfer.Speed > 0 ? $" · {transfer.Speed / 1024} KB/s" : ""),
        Stage.Verifying => "正在核对安装包",
        Stage.Ready => "新版本已就绪",
        _ => "",
    };

    internal static string Megabytes(long bytes) => $"{bytes / 1048576d:0.0} MB";

    private static string ReminderPath(bool server, string version) =>
        Path.Combine(Cache, $"reminder-{(server ? "server" : "app")}-{version}");

    internal static bool IsReminderDismissed(bool server, string version)
    {
        if (!VersionPattern().IsMatch(version)) return false;
        return DateTime.UtcNow - File.GetLastWriteTimeUtc(ReminderPath(server, version)) < TimeSpan.FromDays(3);
    }

    internal static void DismissReminder(bool server, string version)
    {
        if (!VersionPattern().IsMatch(version)) return;
        try
        {
            Directory.CreateDirectory(Cache);
            File.WriteAllText(ReminderPath(server, version), "");
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
    }

    private static bool ValidAsset(NativeUpdateAsset asset) =>
        VersionPattern().IsMatch(asset.Version) && asset.Size is > 0 and <= 200 * 1024 * 1024 &&
        asset.Sha256 is { } hash && HashPattern().IsMatch(hash) && asset.Signature is { Length: > 0 };

    private static bool Verified(NativeUpdateAsset asset, string file) =>
        File.Exists(file) && new FileInfo(file).Length == asset.Size &&
        ReleaseVerifier.VerifyMetadata(asset.Version, SignedPlatform, asset.Sha256!, asset.Signature!) &&
        ReleaseVerifier.VerifyFile(file, asset.Sha256!);

    private static string FileFor(NativeUpdateAsset asset) => Path.Combine(Cache, $"trackferry-{asset.Version}-{asset.Sha256}.exe");

    private async Task<string> DownloadAsync(HttpTrackFerryApiClient client, NativeUpdateAsset asset, CancellationToken ct)
    {
        var ready = FileFor(asset);
        if (Verified(asset, ready)) return ready;
        Directory.CreateDirectory(Cache);
        File.Delete(ready);
        foreach (var old in Directory.EnumerateFiles(Cache, "trackferry-*.exe*"))
        {
            if (!old.StartsWith(ready, StringComparison.OrdinalIgnoreCase)) File.Delete(old);
        }
        var partial = ready + ".part";
        var offset = File.Exists(partial) ? new FileInfo(partial).Length : 0;
        if (offset > asset.Size) { File.Delete(partial); offset = 0; }
        if (new DriveInfo(Path.GetPathRoot(Cache)!).AvailableFreeSpace < asset.Size - offset)
            throw new UpdateIssue($"这台设备空间不够，还需要约 {Megabytes(asset.Size - offset)}");
        if (offset < asset.Size)
        {
            using var response = await client.DownloadNativeUpdateAsync(asset.Sha256!, offset, ct).ConfigureAwait(false);
            if (response.Headers.ETag?.Tag != $"\"{asset.Sha256}\"") throw new IOException("安装包版本已变化");
            if (response.StatusCode == HttpStatusCode.OK) offset = 0;
            else if (response.StatusCode != HttpStatusCode.PartialContent || offset == 0 ||
                response.Content.Headers.ContentRange is not { Unit: "bytes" } range ||
                range.From != offset || range.To != asset.Size - 1 || range.Length != asset.Size)
                throw new IOException("续传响应不完整");
            await using var source = await response.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
            await using var dest = new FileStream(partial, offset == 0 ? FileMode.Create : FileMode.Append, FileAccess.Write, FileShare.None, 65536, true);
            var watch = Stopwatch.StartNew();
            long elapsed = 0;
            var done = offset;
            Set(new(Stage.Download, asset.Version, done, asset.Size));
            var buffer = new byte[65536];
            while (true)
            {
                using var idle = CancellationTokenSource.CreateLinkedTokenSource(ct);
                idle.CancelAfter(TimeSpan.FromSeconds(15));
                int size;
                try { size = await source.ReadAsync(buffer, idle.Token).ConfigureAwait(false); }
                catch (OperationCanceledException) when (!ct.IsCancellationRequested) { throw new IOException("下载中断"); }
                if (size == 0) break;
                if (size > asset.Size - done) throw new IOException("安装包大小不符");
                await dest.WriteAsync(buffer.AsMemory(0, size), ct).ConfigureAwait(false);
                done += size;
                if (watch.ElapsedMilliseconds - elapsed >= 250)
                {
                    elapsed = watch.ElapsedMilliseconds;
                    Set(new(Stage.Download, asset.Version, done, asset.Size, (done - offset) * 1000 / elapsed));
                }
            }
            if (done != asset.Size) throw new IOException("安装包下载不完整");
        }
        Set(new(Stage.Verifying, asset.Version, asset.Size, asset.Size));
        if (!Verified(asset, partial))
        {
            File.Delete(partial);
            throw new UpdateIssue("安装包校验没通过，已删除，请重新下载");
        }
        File.Move(partial, ready);
        return ready;
    }

    public void Dispose() => Attach(null);
}
