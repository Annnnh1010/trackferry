using TrackFerry.Desktop.Controls;
using Xunit;

namespace TrackFerry.Desktop.Tests;

public sealed class IconMotionTests
{
    [Theory]
    [InlineData(IconKind.Playback, "播放", "暂停")]
    [InlineData(IconKind.Favorite, "收藏", "取消收藏")]
    [InlineData(IconKind.Volume, "静音", "取消静音")]
    [InlineData(IconKind.Pin, "窗口置顶", "取消窗口置顶")]
    public void ActionLabelTracksTheDisplayedState(IconKind kind, string idle, string active)
    {
        Assert.Equal(idle, IconAction.Name(kind, false));
        Assert.Equal(active, IconAction.Name(kind, true));
    }

    [Theory]
    [InlineData(false, 0.01f, false)]
    [InlineData(false, 0f, true)]
    [InlineData(true, 0.5f, true)]
    public void MuteIndicatorDistinguishesQuietAndSilent(bool muted, float volume, bool expected)
    {
        Assert.Equal(expected, IconAction.ShowMuted(muted, volume));
    }

    [Theory]
    [InlineData(30)]
    [InlineData(60)]
    [InlineData(144)]
    public void PlaybackCanReverseBeforeSettling(int frequency)
    {
        var motion = new IconMotion();
        motion.Set(true, true);
        motion.Advance(0.05);
        var position = motion.Position;
        Assert.InRange(position, 0.2, 0.5);
        motion.Set(false, true);
        Assert.Equal(position, motion.Position);
        motion.Advance(0.001);
        Assert.True(motion.Position > position);
        for (var frame = 0; frame < frequency; frame++) motion.Advance(1.0 / frequency);
        Assert.False(motion.Moving);
        Assert.Equal(0, motion.Position);
        motion.Set(true, true);
        for (var frame = 0; frame < frequency; frame++) motion.Advance(1.0 / frequency);
        Assert.False(motion.Moving);
        Assert.Equal(1, motion.Position);
    }

    [Fact]
    public void ReducedMotionAndRecycledRowsSnapToTheRequestedEndpoint()
    {
        var motion = new IconMotion();
        motion.Set(true, true);
        motion.Advance(0.04);
        motion.Set(false, false);
        Assert.False(motion.Moving);
        Assert.Equal(0, motion.Position);
        motion.Set(true, false);
        Assert.False(motion.Moving);
        Assert.Equal(1, motion.Position);
    }

    [Fact]
    public void EveryIconHasTwoDistinctStatesAndSafeInterpolationBounds()
    {
        foreach (var kind in Enum.GetValues<IconKind>())
        {
            var paths = IconPaths.For(kind);
            Assert.Contains(paths.Contours, contour => !contour.Keys[0].SequenceEqual(contour.Keys[^1]));
            foreach (var contour in paths.Contours)
            {
                var keys = contour.Keys;
                Assert.True(keys.Length >= 2);
                Assert.True(keys[0].Length >= 4 && keys[0].Length % 2 == 0);
                if (paths.Filled) Assert.True(contour.Closed);
                foreach (var key in keys)
                {
                    Assert.Equal(keys[0].Length, key.Length);
                    Assert.All(key, value => Assert.InRange(value, 0, 24));
                }
                Assert.Equal((0, 0.0), IconMotion.Segment(keys.Length, -0.1));
                Assert.Equal((keys.Length - 2, 1.0), IconMotion.Segment(keys.Length, 1.1));
                for (var index = 0; index < keys.Length - 1; index++)
                    Assert.Equal((index, 0.5), IconMotion.Segment(keys.Length, (index + 0.5) / (keys.Length - 1)));
            }
        }
    }
}
