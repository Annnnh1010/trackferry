using TrackFerry.CoreBridge.Diagnostics;
using Xunit;

namespace TrackFerry.Desktop.Tests;

public class DiagLogTests
{
    [Fact]
    public void Redact_HidesTokensAndPasswords()
    {
        var s = DiagLog.Redact("Authorization: Bearer abc.def-123 url?token=xyz&x=1 password=hunter2");
        Assert.DoesNotContain("abc.def-123", s);
        Assert.DoesNotContain("xyz", s);
        Assert.DoesNotContain("hunter2", s);
        Assert.Contains("x=1", s);
    }

    [Fact]
    public void Redact_LeavesPlainTextAlone()
    {
        const string plain = "切到下一首 · 书房音箱 → 204";
        Assert.Equal(plain, DiagLog.Redact(plain));
    }

    [Fact]
    public void Entries_AreCappedAt400()
    {
        for (var i = 0; i < 450; i++) DiagLog.I("测试", $"第 {i} 条");
        var all = DiagLog.Snapshot();
        Assert.True(all.Count <= 400);
        Assert.Equal("第 449 条", all[^1].Message);
    }
}
