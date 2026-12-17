using System.Net;
using System.Net.Http.Headers;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace TrackFerry.CoreBridge.Data;

public sealed record NativeUpdateProgress(
    [property: JsonPropertyName("phase")] string? Phase,
    [property: JsonPropertyName("done")] long Done,
    [property: JsonPropertyName("total")] long Total,
    [property: JsonPropertyName("error")] string? Error);

public sealed record NativeUpdateServer(
    [property: JsonPropertyName("current")] string? Current,
    [property: JsonPropertyName("latest")] string? Latest,
    [property: JsonPropertyName("newer")] bool Newer,
    [property: JsonPropertyName("notes")] string? Notes,
    [property: JsonPropertyName("installable")] bool Installable,
    [property: JsonPropertyName("packaged")] bool Packaged,
    [property: JsonPropertyName("image")] string? Image,
    [property: JsonPropertyName("checked_ms")] long CheckedAt,
    [property: JsonPropertyName("install")] NativeUpdateProgress? Install,
    [property: JsonPropertyName("failed")] string? Failed);

public sealed record NativeUpdateAsset(
    [property: JsonPropertyName("version")] string Version,
    [property: JsonPropertyName("phase")] string Phase,
    [property: JsonPropertyName("done")] long Done,
    [property: JsonPropertyName("total")] long Total,
    [property: JsonPropertyName("size")] long Size,
    [property: JsonPropertyName("sha256")] string? Sha256,
    [property: JsonPropertyName("signature")] string? Signature,
    [property: JsonPropertyName("error")] string? Error,
    [property: JsonPropertyName("error_code")] string? ErrorCode);

public sealed record NativeUpdateStatus(
    [property: JsonPropertyName("server")] NativeUpdateServer Server,
    [property: JsonPropertyName("app")] NativeUpdateAsset App);

public sealed partial class HttpTrackFerryApiClient
{
    private const string NativeUpdateTarget = "platform=windows&arch=x64";
    private const string NativeUpdateBase = "/api/client/v1/update";
    public event EventHandler<NativeUpdateStatus>? NativeUpdateReceived;

    public async Task<NativeUpdateStatus?> GetNativeUpdateStatusAsync(CancellationToken ct = default)
    {
        using var document = await GetJsonAsync($"{NativeUpdateBase}?{NativeUpdateTarget}", ct).ConfigureAwait(false);
        return document?.RootElement.Deserialize<NativeUpdateStatus>();
    }

    public Task<bool> PrepareNativeUpdateAsync(CancellationToken ct = default) =>
        SendNativeUpdateCommandAsync($"/app?{NativeUpdateTarget}", ct);

    public Task<bool> CheckNativeServerVersionAsync(CancellationToken ct = default) =>
        SendNativeUpdateCommandAsync("/server/check", ct);

    public Task<bool> InstallNativeServerAsync(CancellationToken ct = default) =>
        SendNativeUpdateCommandAsync("/server/install", ct);

    private async Task<bool> SendNativeUpdateCommandAsync(string path, CancellationToken ct)
    {
        var result = await SendJsonWithBodyAsync(HttpMethod.Post, NativeUpdateBase + path, null, ct).ConfigureAwait(false);
        result.Doc?.Dispose();
        return result.Ok;
    }

    public async Task<HttpResponseMessage> DownloadNativeUpdateAsync(string hash, long offset, CancellationToken ct)
    {
        var (request, token) = CreateRequest(HttpMethod.Get, Url($"{NativeUpdateBase}/app/file?{NativeUpdateTarget}"));
        using (request)
        {
            request.Headers.AcceptEncoding.Add(new StringWithQualityHeaderValue("identity"));
            if (offset > 0)
            {
                request.Headers.Range = new RangeHeaderValue(offset, null);
                request.Headers.IfRange = new RangeConditionHeaderValue(new EntityTagHeaderValue($"\"{hash}\""));
            }
            var response = await _http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
            CheckTokenRejection(response, token);
            return response;
        }
    }
}
