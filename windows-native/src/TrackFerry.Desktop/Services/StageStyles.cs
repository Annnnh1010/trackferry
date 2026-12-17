namespace TrackFerry.Desktop.Services;

internal static class StageStyles
{
    internal static readonly (string Id, string Label)[] Scenes =
        [("lake", "暮湖"), ("aurora", "流光"), ("paper", "留白")];
    internal static readonly (string Id, string Label)[] Covers =
        [("cover", "原封面"), ("vinyl", "黑胶"), ("pulse", "律动"), ("ripple", "水波"), ("print", "相纸"), ("glass", "玻璃封套")];
    internal static readonly (string Id, string Label)[] Lyrics =
        [("classic", "居中"), ("left", "左对齐"), ("stage", "大字"), ("air", "轻盈")];
    internal static readonly (string Id, string Label)[] Waves =
        [("flow", "流光"), ("bars", "柱状"), ("blocks", "电平"), ("mirror", "镜像"), ("dots", "点阵"), ("off", "关闭")];

    internal static string Resolve((string Id, string Label)[] choices, string? value) =>
        choices.FirstOrDefault(choice => choice.Id == value).Id ?? choices[0].Id;

    internal static int HighlightLength(int[] boundaries, int textLength, double progress)
    {
        if (!double.IsFinite(progress) || progress <= 0) return 0;
        if (progress >= 1) return textLength;
        var requested = (int)Math.Ceiling(textLength * progress);
        var index = Array.BinarySearch(boundaries, requested);
        if (index < 0) index = ~index;
        return index < boundaries.Length ? boundaries[index] : textLength;
    }
}
