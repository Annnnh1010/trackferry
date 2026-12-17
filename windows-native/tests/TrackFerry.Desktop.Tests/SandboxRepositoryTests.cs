using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;
using Xunit;

namespace TrackFerry.Desktop.Tests;

public sealed class SandboxRepositoryTests
{
    [Fact]
    public async Task SandboxData_HasRichTracksAlbumsPlaylistsChartsAndComments()
    {
        var repo = new SandboxMusicRepository();

        var tracks = await repo.GetLibraryTracksAsync();
        var albums = await repo.GetAlbumsAsync();
        var artists = await repo.GetArtistsAsync();
        var playlists = await repo.GetPlaylistsAsync();
        var charts = await repo.GetChartsAsync();
        var targets = await repo.GetOutputTargetsAsync();

        Assert.True(tracks.Count >= 8);
        Assert.True(albums.Count >= 4);
        Assert.True(artists.Count >= 4);
        Assert.True(playlists.Count >= 3);
        Assert.Contains(playlists, p => p.LastPlayedTrackId is not null && p.LastPlayedPosition > TimeSpan.Zero);
        Assert.True(charts.Count >= 3);
        Assert.True(targets.Count >= 3);

        // 验证多页热评
        var page1 = await repo.GetCommentsAsync("tf-trk-01", page: 1, pageSize: 6);
        var page2 = await repo.GetCommentsAsync("tf-trk-01", page: 2, pageSize: 6);
        Assert.Equal(6, page1.Items.Count);
        Assert.True(page1.HasMore);
        Assert.NotEmpty(page2.Items);
    }

    [Fact]
    public async Task Search_SupportsPinyinInitialsAndOnlineCatalog()
    {
        var repo = new SandboxMusicRepository();
        var byPinyin = await repo.SearchAsync("ydcs");
        Assert.Contains(byPinyin.LocalTracks, t => t.Id == "tf-trk-01");

        var byOnline = await repo.SearchAsync("星海");
        Assert.NotEmpty(byOnline.OnlineTracks);
    }

    [Fact]
    public async Task FaultInjection_ModifiesCoverInstrumentalAndStreamQuality()
    {
        var repo = new SandboxMusicRepository();
        repo.UpdateFaultConfig(new FaultInjectionConfig(
            StripCoverArt: true,
            ForceInstrumentalMode: true,
            SimulateWeakNetworkDowngrade: true,
            PreferOfflineCacheHit: true));

        var tracks = await repo.GetLibraryTracksAsync();
        Assert.All(tracks, t => Assert.Null(t.CoverUri));
        Assert.All(tracks, t => Assert.True(t.IsInstrumental));

        var lyrics = await repo.GetLyricsAsync("tf-trk-01");
        Assert.True(lyrics.IsInstrumental);

        var uri = await repo.ResolveStreamUriAsync(tracks[0], AudioQuality.Original);
        Assert.StartsWith("sandbox-cache://", uri);
        Assert.Contains("Low128", uri);
    }
}
