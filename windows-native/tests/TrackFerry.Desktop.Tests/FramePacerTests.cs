using TrackFerry.Desktop.Controls;
using Xunit;

namespace TrackFerry.Desktop.Tests;

public sealed class FramePacerTests
{
    [Theory]
    [InlineData(60, 60)]
    [InlineData(75, 75)]
    [InlineData(90, 90)]
    [InlineData(120, 60)]
    [InlineData(144, 72)]
    [InlineData(240, 80)]
    public void Step_CapsHighRefreshScreens(int hz, int want)
    {
        var pacer = new FramePacer();
        int drawn = 0;
        double advanced = 0;
        for (var i = 0; i < hz * 10; i++)
        {
            if (!pacer.Step(1.0 / hz, out var step)) continue;
            drawn++;
            advanced += step;
        }
        Assert.InRange(drawn, want * 10 - 1, want * 10 + 1);
        Assert.InRange(advanced, 9.95, 10.001); // 少画几帧，动画走的时间不变
    }

    [Theory]
    [InlineData(60, 30)]
    [InlineData(144, 29)]
    [InlineData(240, 34)]
    public void Step_CalmMotionDrawsAboutThirtyTimes(int hz, int want)
    {
        var pacer = new FramePacer();
        var drawn = 0;
        for (var i = 0; i < hz; i++) if (pacer.Step(1.0 / hz, out _, FramePacer.CalmStep)) drawn++;
        Assert.InRange(drawn, want - 1, want + 1);
    }

    [Fact]
    public void Step_LimitsTheJumpAfterAStall()
    {
        var pacer = new FramePacer();
        Assert.True(pacer.Step(3, out var step));
        Assert.Equal(FramePacer.MaxStep, step);
        Assert.False(pacer.Step(0, out _));
        Assert.False(pacer.Step(0.006, out _));
        pacer.Reset();
        Assert.False(pacer.Step(0.006, out _));
    }
}
