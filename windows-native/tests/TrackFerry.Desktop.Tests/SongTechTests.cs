using TrackFerry.CoreBridge.Models;
using Xunit;

namespace TrackFerry.Desktop.Tests;

public sealed class SongTechTests
{
    [Theory]
    [InlineData("flac", 0, 96000, 24, "hires", "FLAC 24bit 96kHz", "FLAC 24/96")]
    [InlineData("flac", 0, 44100, 16, "lossless", "FLAC 16bit 44.1kHz", "FLAC 16/44.1")]
    [InlineData("mp3", 320, 44100, 16, "high", "MP3 320k", "MP3 320k")]
    [InlineData("mp3", 0, 0, 0, "", "MP3", "MP3")]
    public void ShortLabel_MatchesWebAndAndroid(string format, int kbps, int rate, int bits, string tier, string label, string want)
        => Assert.Equal(want, new SongTech(format, kbps, rate, bits, tier, label, true).ShortLabel);

    [Fact]
    public void SourceNames_LearnsSubsonicMetadataAndFormatsTooltip()
    {
        SourceNames.LearnSource("subsonic-test", "家里的 Navidrome", "navidrome", "data:image/png;base64,AAA");
        try
        {
            Assert.True(SourceNames.IsServer("subsonic-test"));
            Assert.Equal("navidrome", SourceNames.BrandOf("subsonic-test"));
            Assert.Equal("data:image/png;base64,AAA", SourceNames.BadgeOf("subsonic-test"));
            Assert.Equal("QQ 音乐", SourceNames.DisplayName("subsonic-test", "qq"));
            Assert.Equal("QQ 音乐（经 家里的 Navidrome）", SourceNames.Tooltip("subsonic-test", "qq"));
            Assert.Equal("Apple Music", SourceNames.DisplayName("subsonic-test", "apple"));
            Assert.Equal("虾米", SourceNames.DisplayName("subsonic-test", "xiami"));
        }
        finally
        {
            SourceNames.LearnSource("subsonic-test", "家里的 Navidrome", "navidrome", "");
        }
    }

    [Fact]
    public void TrackItem_EffectiveSourceKey_HandlesLibraryOnlineAndMissing()
    {
        var lib = new TrackItem("1024", "夜渡", "林渡舟", "林渡舟", "a", "潮汐", TimeSpan.FromMinutes(3), "flac", 44100, 16, 0, null, 0, 0, false, false, false, "曲库", "夜渡");
        Assert.Equal("library", lib.EffectiveSourceKey);

        var onlineByKey = new TrackItem("online:subsonic-1:qq_99", "晴天", "歌手", "歌手", "a", "专辑", TimeSpan.FromMinutes(4), "", 0, 0, 0, null, 0, 0, false, false, false, "QQ 音乐", "晴天", Origin: "qq");
        Assert.Equal("subsonic-1", onlineByKey.EffectiveSourceKey);

        var explicitKey = onlineByKey with { SourceKey = "netease" };
        Assert.Equal("netease", explicitKey.EffectiveSourceKey);

        var missing = onlineByKey with { IsMissing = true };
        Assert.Equal("", missing.EffectiveSourceKey);
    }
}
