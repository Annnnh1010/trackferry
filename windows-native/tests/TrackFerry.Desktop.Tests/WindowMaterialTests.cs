using TrackFerry.Desktop.Services;
using Xunit;

namespace TrackFerry.Desktop.Tests;

public sealed class WindowMaterialTests
{
    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("unknown")]
    [InlineData("99")]
    public void FreshAndLegacyPreferencesUseAcrylic(string? saved)
    {
        Assert.Equal(WindowBackdropPreference.Acrylic, WindowMaterial.Default);
        Assert.Equal(WindowBackdropPreference.Acrylic, WindowMaterial.FromPreference(saved));
    }

    [Theory]
    [InlineData("Acrylic", WindowBackdropPreference.Acrylic)]
    [InlineData("mica", WindowBackdropPreference.Mica)]
    [InlineData("Solid", WindowBackdropPreference.Solid)]
    public void ExplicitSelectionSurvivesReload(string saved, WindowBackdropPreference expected)
    {
        Assert.Equal(expected, WindowMaterial.FromPreference(saved));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public void WindowsStayTranslucentWhileTextPanelsHaveMoreTint(bool dark)
    {
        Assert.InRange(WindowMaterial.SheetTint(WindowBackdropPreference.Acrylic, dark), dark ? 0.08 : 0.00, dark ? 0.22 : 0.12);
        Assert.Equal(WindowMaterial.SheetTint(WindowBackdropPreference.Acrylic, dark), WindowMaterial.SheetTint(WindowBackdropPreference.Mica, dark));
        Assert.Equal(1, WindowMaterial.SheetTint(WindowBackdropPreference.Solid, dark));
        Assert.InRange(WindowMaterial.SheetLuminosity(WindowBackdropPreference.Acrylic, dark), dark ? 0.65 : 0.62, dark ? 0.88 : 0.85);
        Assert.Equal(1, WindowMaterial.SheetLuminosity(WindowBackdropPreference.Solid, dark));
        Assert.InRange((int)WindowMaterial.TrayAlpha(WindowBackdropPreference.Acrylic, dark), 128, 200);
        Assert.Equal(255, WindowMaterial.TrayAlpha(WindowBackdropPreference.Solid, dark));
        foreach (var backdrop in new[] { WindowBackdropPreference.Acrylic, WindowBackdropPreference.Mica })
        {
            var shell = WindowMaterial.ShellAlpha(backdrop, dark);
            var panel = WindowMaterial.PanelAlpha(backdrop, dark);
            Assert.InRange((int)shell, 1, 127);
            Assert.InRange((int)panel, 128, 254);
        }
        Assert.Equal(255, WindowMaterial.ShellAlpha(WindowBackdropPreference.Solid, dark));
        Assert.Equal(255, WindowMaterial.PanelAlpha(WindowBackdropPreference.Solid, dark));
    }

    [Theory]
    [InlineData(1)]
    [InlineData(1.25)]
    [InlineData(1.5)]
    [InlineData(1.75)]
    [InlineData(2)]
    public void StrokeEdgesFallOnPhysicalPixels(double scale)
    {
        foreach (var width in new[] { 1, 1.25, 1.5, 2 })
        {
            var stroke = WindowMaterial.Stroke(width, scale);
            var center = WindowMaterial.LineCenter(53.25, stroke, scale);
            foreach (var edge in new[] { center - stroke / 2, center + stroke / 2 })
                Assert.Equal(Math.Round(edge * scale), edge * scale, 6);
        }
    }

    [Fact]
    public void StagePreservesEveryAvailableSelection()
    {
        foreach (var group in new[] { StageStyles.Scenes, StageStyles.Waves, StageStyles.Covers, StageStyles.Lyrics })
        {
            Assert.Equal(group.Length, group.Select(option => option.Id).Distinct().Count());
            foreach (var option in group) Assert.Equal(option.Id, StageStyles.Resolve(group, option.Id));
        }
        Assert.Equal("cover", StageStyles.Resolve(StageStyles.Covers, "orbit"));
        Assert.Equal("classic", StageStyles.Resolve(StageStyles.Lyrics, "cards"));
        Assert.Equal("print", StageStyles.Resolve(StageStyles.Covers, "print"));
        Assert.Equal("glass", StageStyles.Resolve(StageStyles.Covers, "glass"));
        Assert.Equal("left", StageStyles.Resolve(StageStyles.Lyrics, "left"));
    }

    [Fact]
    public void SweepUsesWholeTextElementsWhenSeekingAcrossWrappedLyrics()
    {
        const string line = "清晨 e\u0301 🌊\n水面和月光";
        var starts = System.Globalization.StringInfo.ParseCombiningCharacters(line);
        Assert.Equal(0, StageStyles.HighlightLength(starts, line.Length, 0));
        Assert.Equal(line.Length, StageStyles.HighlightLength(starts, line.Length, 1));
        foreach (var progress in new[] { 0.15, 0.6, 0.9, 0.3, 0.01 })
            Assert.Contains(StageStyles.HighlightLength(starts, line.Length, progress), starts.Append(line.Length));
    }
}
