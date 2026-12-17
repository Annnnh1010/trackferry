using TrackFerry.CoreBridge.Lyrics;
using Xunit;

namespace TrackFerry.Desktop.Tests;

public sealed class LrcParserTests
{
    [Fact]
    public void Parse_WordTimedBilingualLrc_ExtractsWordsAndTranslation()
    {
        const string raw = """
            [offset:100]
            [00:01.00]<00:01.00>潮<00:01.50>水<00:02.00>声
            [00:04.00]<00:04.00>渡<00:04.50>口<00:05.00>灯
            """;
        const string trans = """
            [00:01.00]Sound of the tide
            [00:04.00]Pier lantern
            """;

        var doc = LrcParser.Parse("trk-1", raw, trans, userOffsetMs: 50);

        Assert.False(doc.IsInstrumental);
        Assert.True(doc.HasWordTiming);
        Assert.Equal(150, doc.OffsetMs);
        Assert.Equal(2, doc.Lines.Count);
        Assert.Equal("潮水声", doc.Lines[0].Text);
        Assert.Equal("Sound of the tide", doc.Lines[0].Translation);
        Assert.Equal(3, doc.Lines[0].Words.Count);

        // 二分查找与逐字进度测试
        Assert.Equal(-1, LrcParser.FindActiveLineIndex(doc, TimeSpan.FromMilliseconds(500)));
        Assert.Equal(0, LrcParser.FindActiveLineIndex(doc, TimeSpan.FromSeconds(1.2)));
        Assert.Equal(1, LrcParser.FindActiveLineIndex(doc, TimeSpan.FromSeconds(4.2)));

        var progress = LrcParser.ComputeLineProgress(doc.Lines[0], TimeSpan.FromSeconds(1.5), offsetMs: 0);
        Assert.InRange(progress, 0.30, 0.45);
    }
}
