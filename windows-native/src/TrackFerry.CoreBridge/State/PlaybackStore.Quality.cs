using TrackFerry.CoreBridge.Data;
using TrackFerry.CoreBridge.Models;

namespace TrackFerry.CoreBridge.State;

/// <summary>
/// 正在放的歌的真实音质与真实来源，和网页、安卓一样向服务端 /api/tech 读。
/// 在线歌开播前不知道格式，服务端取到音频后才有，所以没读准时每 3 秒再读一次，最多 6 次。
/// </summary>
public sealed partial class PlaybackStore
{
    private long _qualityRequest;
    private string? _qualityTrackId;

    /// <summary>当前这首的音质简写（如 FLAC 24/96、MP3 320k）；没读到时为 null，界面用曲目自带的。</summary>
    public string? CurrentQuality { get; private set; }

    /// <summary>当前这首的完整 /api/tech 信息（含曲库真实存放来源 origin/origin_name/brand 与在线 upstream/source）。</summary>
    public SongTech? CurrentTech { get; private set; }

    public event EventHandler<string?>? CurrentQualityChanged;
    public event EventHandler<SongTech?>? CurrentTechChanged;

    /// <summary>界面显示的音质：读到真实音质用它，否则用曲目自带的。</summary>
    public string QualityFor(TrackItem track) =>
        CurrentQuality is { Length: > 0 } q && CurrentTrack?.Id == track.Id ? q : track.QualityBadge;

    /// <summary>解析当前或任意曲目的真实来源展示信息，与网页 Quality.tsx 的 From 对齐。</summary>
    public (string Source, string Origin, string Brand, string Label, string Tooltip) ResolveTrackSource(TrackItem track)
    {
        var tech = CurrentTrack?.Id == track.Id ? CurrentTech : null;
        var isLibrary = long.TryParse(track.Id, out var numId) && numId > 0;
        if (isLibrary)
        {
            if (tech?.Origin == "server")
            {
                var name = string.IsNullOrWhiteSpace(tech.OriginName) ? SourceNames.Of(tech.Brand) : tech.OriginName;
                return ("server", "", tech.Brand, name, $"来源：{name}");
            }
            if (tech?.Origin == "feiniu")
            {
                var name = string.IsNullOrWhiteSpace(tech.OriginName) ? "飞牛音乐" : tech.OriginName;
                return ("feiniu", "", "", name, $"来源：{name}");
            }
            if (tech?.Origin == "folder")
            {
                var name = string.IsNullOrWhiteSpace(tech.OriginName) ? "音乐文件夹" : tech.OriginName;
                return ("folder", "", "", name, $"来源：{name}");
            }
            return ("library", "", "", "曲库", "来源：曲库");
        }

        var playedSource = !string.IsNullOrWhiteSpace(tech?.Source) ? tech!.Source : track.EffectiveSourceKey;
        var upstream = !string.IsNullOrWhiteSpace(tech?.Upstream) ? tech!.Upstream : track.Origin;
        var label = SourceNames.DisplayName(playedSource, upstream);
        if (string.IsNullOrWhiteSpace(label)) label = track.SourceTag;
        var tip = SourceNames.Tooltip(playedSource, upstream);
        return (playedSource, upstream, "", label, string.IsNullOrWhiteSpace(tip) ? $"来源：{label}" : tip);
    }

    private void RefreshQuality(TrackItem? track)
    {
        // 同一首歌重复通知（换页、换输出）不重读
        if (track?.Id == _qualityTrackId && track is not null) return;
        _qualityTrackId = track?.Id;
        var request = Interlocked.Increment(ref _qualityRequest);
        SetQuality(null);
        SetTech(null);
        var api = _apiClient;
        if (track is null || api is null || track.IsMissing) return;
        _ = FetchQualityAsync(api, track, request);
    }

    private async Task FetchQualityAsync(ITrackFerryApiClient api, TrackItem track, long request)
    {
        var online = !long.TryParse(track.Id, out _);
        for (var tries = 0; tries < 6 && request == Interlocked.Read(ref _qualityRequest); tries++)
        {
            SongTech? tech;
            try { tech = await api.GetSongTechAsync(track.Id).ConfigureAwait(false); }
            catch { tech = null; }
            if (tech is null) return;
            if (request != Interlocked.Read(ref _qualityRequest)) return;
            var label = tech.ShortLabel;
            RunOnUi(() =>
            {
                if (request != Interlocked.Read(ref _qualityRequest)) return;
                SetTech(tech);
                if (label.Length > 0) SetQuality(label);
            });
            if (tech.Known || !online) return;
            await Task.Delay(3000).ConfigureAwait(false);
        }
    }

    private void SetQuality(string? label)
    {
        if (CurrentQuality == label) return;
        CurrentQuality = label;
        CurrentQualityChanged?.Invoke(this, label);
    }

    private void SetTech(SongTech? tech)
    {
        if (Equals(CurrentTech, tech)) return;
        CurrentTech = tech;
        CurrentTechChanged?.Invoke(this, tech);
    }
}
