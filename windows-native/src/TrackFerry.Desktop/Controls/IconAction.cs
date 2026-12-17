namespace TrackFerry.Desktop.Controls;

internal static class IconAction
{
    public static string? Name(IconKind kind, bool active) => kind switch
    {
        IconKind.Playback => active ? "暂停" : "播放",
        IconKind.Favorite => active ? "取消收藏" : "收藏",
        IconKind.Volume => active ? "取消静音" : "静音",
        IconKind.Pin => active ? "取消窗口置顶" : "窗口置顶",
        IconKind.Sequential => "顺序播放，点击切换模式",
        IconKind.Repeat => "列表循环，点击切换模式",
        IconKind.RepeatOne => "单曲循环，点击切换模式",
        IconKind.Shuffle => "随机播放，点击切换模式",
        _ => null
    };

    public static bool ShowMuted(bool muted, float volume) => muted || volume <= 0;
}
