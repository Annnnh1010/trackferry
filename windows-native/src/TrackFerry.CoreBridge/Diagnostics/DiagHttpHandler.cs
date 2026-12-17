using System.Diagnostics;

namespace TrackFerry.CoreBridge.Diagnostics;

/// <summary>
/// 接口请求记账：只记失败、HTTP ≥400 和超过 3 秒的慢请求，且只记方法和路径（不带查询串，不带请求体）。
/// </summary>
public sealed class DiagHttpHandler : DelegatingHandler
{
    private static readonly TimeSpan Slow = TimeSpan.FromSeconds(3);

    public DiagHttpHandler(HttpMessageHandler inner) : base(inner) { }

    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
    {
        var sw = Stopwatch.StartNew();
        var what = $"{request.Method} {request.RequestUri?.AbsolutePath ?? "?"}";
        try
        {
            var resp = await base.SendAsync(request, cancellationToken).ConfigureAwait(false);
            sw.Stop();
            var code = (int)resp.StatusCode;
            if (code >= 400)
            {
                DiagLog.W("网络", $"{what} → {code}（{sw.ElapsedMilliseconds} ms）");
            }
            else if (sw.Elapsed > Slow)
            {
                DiagLog.W("网络", $"{what} 慢请求 {sw.ElapsedMilliseconds} ms");
            }
            return resp;
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception ex)
        {
            DiagLog.W("网络", $"{what} 失败（{sw.ElapsedMilliseconds} ms）", ex);
            throw;
        }
    }
}
