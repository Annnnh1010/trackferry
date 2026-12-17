// 由 design/generate_list_rules.py 从 design/list-rules.json 生成，不要手改。
namespace TrackFerry.CoreBridge.State;

public static class ListRules
{
    /// <summary>「接下来」一次显示多少首，点「更多」再加这么多</summary>
    public const int Page = 60;
    /// <summary>「全部歌曲」一页多少首，各端一样</summary>
    public const int LibraryPage = 50;
    /// <summary>单曲开播时一次跟上多少首随机歌；之后按播放模式往下放，不再零碎续加</summary>
    public const int Follow = 500;
    /// <summary>把不在曲库里的一串在线歌推到音箱或电视时，从选中那首起最多带多少首</summary>
    public const int PushMost = 200;
    /// <summary>一个播放列表最多多少首</summary>
    public const int MaxQueue = 20000;
    /// <summary>「接下来」先列当前之后的歌；只有列表循环时，才把当前之前的歌接在后面。随机放完一轮会重新打乱，所以不接。</summary>
    public static readonly IReadOnlyList<string> WrapModes = ["loop"];

    /// <summary>「接下来」按顺序列出的位置：count 首、正放第 pos 首、播放模式 mode。</summary>
    public static List<int> Upcoming(int count, int pos, string mode)
    {
        var output = new List<int>();
        if (count <= 0 || pos >= count) return output;
        for (var i = Math.Max(pos + 1, 0); i < count; i++) output.Add(i);
        if (WrapModes.Contains(mode)) for (var i = 0; i < pos; i++) output.Add(i);
        return output;
    }

    /// <summary>各端共用的核对用例，测试逐条跑过。</summary>
    public static readonly IReadOnlyList<(int Count, int Pos, string Mode, int[] Want)> Cases =
    [
        (0, 0, "loop", []),
        (1, 0, "loop", []),
        (5, 2, "loop", [3, 4, 0, 1]),
        (5, 2, "shuffle", [3, 4]),
        (5, 2, "one", [3, 4]),
        (5, 2, "order", [3, 4]),
        (5, 4, "loop", [0, 1, 2, 3]),
        (5, 4, "order", []),
        (3, -1, "loop", [0, 1, 2]),
        (3, 7, "loop", []),
    ];
}
