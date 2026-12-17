using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;
using Xunit;

namespace TrackFerry.Desktop.Tests;

public sealed class NetworkRouteManagerTests
{
    [Fact]
    public async Task EvaluateRoute_PrefersLanWhenReachableAndServerIdMatches()
    {
        var manager = new NetworkRouteManager((url, _, _) =>
        {
            if (url.StartsWith("http://192.168", StringComparison.Ordinal))
            {
                return Task.FromResult(new PingProbeResult(true, "srv-home-01", "2.4.0", 6));
            }
            return Task.FromResult(new PingProbeResult(true, "srv-home-01", "2.4.0", 48));
        });

        manager.Configure(new ServerEndpointConfig(
            "srv-home-01", "Home NAS", "http://192.168.50.10:18561", "https://music.example.com", "tok"));

        var route = await manager.EvaluateRouteAsync();
        Assert.Equal(NetworkRouteKind.LanDirect, route);
        Assert.Equal(AudioQuality.Original, manager.ResolveEffectiveQuality());
    }

    [Fact]
    public async Task EvaluateRoute_RejectsMismatchedLanServerId_AndFallsBackToWanHttps()
    {
        var manager = new NetworkRouteManager((url, _, _) =>
        {
            if (url.StartsWith("http://192.168", StringComparison.Ordinal))
            {
                // 局域网同 IP 指向了另一台不同 server_id 的实例，必须拦截防串服
                return Task.FromResult(new PingProbeResult(true, "srv-wrong-99", "2.4.0", 5));
            }
            return Task.FromResult(new PingProbeResult(true, "srv-home-01", "2.4.0", 55));
        });

        manager.Configure(new ServerEndpointConfig(
            "srv-home-01", "Home NAS", "http://192.168.50.10:18561", "https://music.example.com", "tok",
            LanQuality: AudioQuality.Original,
            WanQuality: AudioQuality.Standard192));

        var route = await manager.EvaluateRouteAsync();
        Assert.Equal(NetworkRouteKind.WanHttps, route);
        Assert.Equal(AudioQuality.Standard192, manager.ResolveEffectiveQuality());
    }

    private static ServerEndpointConfig Mine() => new("srv", "NAS", "http://192.168.1.10:18561", "https://mine.example.com", "tok");

    [Fact]
    public void ServerAddresses_EmptyAwayKeepsMine_OnlyRemovedIsCleared()
    {
        Assert.Equal(Mine(), new ServerAddresses("", "", Array.Empty<string>()).MergeInto(Mine()));
        Assert.Equal(Mine(), new ServerAddresses("", "", new[] { "https://other.example.com" }).MergeInto(Mine()));
        Assert.Equal("", new ServerAddresses("", "", new[] { "https://mine.example.com" }).MergeInto(Mine()).WanUrl);
        Assert.Equal("https://new.example.com", new ServerAddresses("", "https://new.example.com", Array.Empty<string>()).MergeInto(Mine()).WanUrl);
    }

    [Fact]
    public async Task ServerAddresses_HomeChangesOnlyAfterItAnswersAsTheSameServer()
    {
        var next = new ServerAddresses("http://10.0.0.2:18561", "", Array.Empty<string>());
        Assert.Equal(Mine().LanUrl, next.MergeInto(Mine()).LanUrl);
        Assert.Equal(next.Home, next.MergeInto(Mine() with { LanUrl = "" }).LanUrl);

        var manager = new NetworkRouteManager((_, _, _) => Task.FromResult(new PingProbeResult(true, "srv", "2.4.0", 5)));
        Assert.True(await manager.ReachesAsync(next.Home, "srv"));
        Assert.False(await manager.ReachesAsync(next.Home, "another"));
    }
}
