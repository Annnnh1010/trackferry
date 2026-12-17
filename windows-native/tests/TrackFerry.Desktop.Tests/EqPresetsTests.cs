using System.Text.Json;
using System.Runtime.InteropServices;
using TrackFerry.CoreBridge.Audio;
using TrackFerry.CoreBridge.Native;
using Xunit;

namespace TrackFerry.Desktop.Tests;

public sealed class EqPresetsTests
{
    [Fact]
    public void BuiltInPresets_MatchAndroidTenBands()
    {
        Assert.Equal(10, EqPresets.BandCount);
        Assert.Equal(new[] { 31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000 }, EqPresets.FrequenciesHz);
        Assert.Equal(10, EqPresets.FrequencyLabels.Length);

        var ids = EqPresets.BuiltIn.Select(p => p.Id).ToArray();
        Assert.Equal(new[] { "flat", "pop", "rock", "vocal", "classical", "electronic", "bass", "stereo", "jazz", "live", "late_night", "hires" }, ids);
        Assert.Equal(0.72f, EqPresets.GetById("stereo").StereoWidth);
        Assert.Equal(0.55f, EqPresets.GetById("bass").BassBoost);

        foreach (var preset in EqPresets.BuiltIn)
        {
            Assert.Equal(EqPresets.BandCount, preset.GainsDb.Length);
            Assert.All(preset.GainsDb, g => Assert.InRange(g, EqPresets.MinGainDb, EqPresets.MaxGainDb));
        }

        Assert.Equal(EqPresets.MaxGainDb, EqPresets.ClampGain(24f));
        Assert.Equal(EqPresets.MinGainDb, EqPresets.ClampGain(-30f));
    }

    [Fact]
    public void AutoPreamp_FollowsSummedResponseLikeNativeEngine()
    {
        // 参考值来自原生引擎 tf_dsp::auto_preamp_db，三端必须一致
        var bass = EqSettings.Flat.WithPreset(EqPresets.GetById("bass"));
        Assert.InRange(bass.EffectivePreampDb, -11.6529f, -11.6329f);
        var electronic = EqSettings.Flat.WithPreset(EqPresets.GetById("electronic"));
        Assert.InRange(electronic.EffectivePreampDb, -7.7006f, -7.6806f);
        Assert.Equal(0f, EqSettings.Flat.EffectivePreampDb);
        Assert.InRange((bass with { PreampDb = -12f }).EffectivePreampDb, -23.66f, -23.63f);
        Assert.Equal(-12f, (bass with { PreampDb = -12f, AutoPreamp = false }).EffectivePreampDb);
    }

    [Fact]
    public void BandEdit_BecomesCustom_AndCompareBypassesOnly()
    {
        var eq = EqSettings.Flat.WithPreset(EqPresets.GetById("rock")).WithBand(3, 20f);
        Assert.Equal(EqPresets.CustomId, eq.PresetId);
        Assert.Equal(12f, eq.GainsDb[3]);
        var compare = eq with { Bypassed = true };
        Assert.False(compare.IsActive);
        Assert.True(compare.Enabled);
    }

    [Fact]
    public void Settings_RoundTripJson_AndSanitizeBadValues()
    {
        var eq = EqSettings.Flat.WithPreset(EqPresets.GetById("live")) with { Balance = -0.3f, PreampDb = -2f };
        var back = JsonSerializer.Deserialize<EqSettings>(JsonSerializer.Serialize(eq))!;
        Assert.Equal(eq.GainsDb, back.GainsDb);
        Assert.Equal(eq.Balance, back.Balance);
        Assert.Equal("live", back.PresetId);

        var broken = new EqSettings { GainsDb = [1f, 2f], PreampDb = float.NaN, Balance = 5f }.Sanitized();
        Assert.Equal(EqPresets.BandCount, broken.GainsDb.Length);
        Assert.Equal(0f, broken.PreampDb);
        Assert.Equal(1f, broken.Balance);
    }

    [Fact]
    public void NativeStruct_MatchesRustLayout()
    {
        // Rust TfDspSettingsC：u8×2 + 2 字节保留 + f32×10 + f32×4 = 60 字节
        Assert.Equal(60, Marshal.SizeOf<TfDspSettingsNative>());
        Assert.Equal(4, (int)Marshal.OffsetOf<TfDspSettingsNative>(nameof(TfDspSettingsNative.GainsDb)));
        Assert.Equal(44, (int)Marshal.OffsetOf<TfDspSettingsNative>(nameof(TfDspSettingsNative.PreampDb)));
    }
}
