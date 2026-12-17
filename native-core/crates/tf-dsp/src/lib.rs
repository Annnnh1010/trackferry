//! 32-bit float 发烧级 DSP 处理管线：
//! 1. 10 段参量均衡器（31 Hz–16 kHz，频点与预设和安卓端一致）+ 前级增益 / 自动防削波 + 低音增强 + Mid-Side 声场展宽 + 左右声道平衡
//! 2. ReplayGain（Track / Album 增益 + 防削波软限幅器 Soft Limiter）
//! 3. 平滑淡入淡出 / 切歌交叉淡化（Equal-Power Crossfade）/ 无缝切歌（Gapless 环形衔接）
//! 4. 32 段出声对齐 FFT 频谱分析器（Hann 窗 + 基 2 FFT + 对数频带映射 + 峰值保持/重力回落 + 无锁原子快照）

use std::collections::VecDeque;
use std::f32::consts::PI;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::Arc;

use serde::{Deserialize, Serialize};

/// 均衡器频段数（与安卓 `EqPresets.kt`、C# `EqPresets.cs` 一致）。
pub const EQ_BAND_COUNT: usize = 10;

/// 10 段中心频率（Hz），每段相隔一个倍频程；首段低架、末段高架，其余峰值。
pub const EQ_BAND_FREQS: [f32; EQ_BAND_COUNT] = [
    31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0,
];

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum EqPreset {
    /// 原声（全平直）。
    Flat,
    /// 低音增强。
    #[serde(alias = "bass_boost")]
    Bass,
    /// 人声清晰。
    #[serde(alias = "vocal_clear")]
    Vocal,
    /// 流行。
    Pop,
    /// 摇滚。
    Rock,
    /// 古典。
    Classical,
    /// 电子。
    Electronic,
    /// 宽广（立体声声场展宽）。
    Stereo,
}

impl EqPreset {
    /// 返回全部 8 套预设枚举。
    pub fn all() -> [EqPreset; 8] {
        [
            EqPreset::Flat,
            EqPreset::Bass,
            EqPreset::Vocal,
            EqPreset::Pop,
            EqPreset::Rock,
            EqPreset::Classical,
            EqPreset::Electronic,
            EqPreset::Stereo,
        ]
    }

    /// 预设中文展示名。
    pub fn display_name(self) -> &'static str {
        match self {
            Self::Flat => "原声",
            Self::Bass => "低音",
            Self::Vocal => "人声",
            Self::Pop => "流行",
            Self::Rock => "摇滚",
            Self::Classical => "古典",
            Self::Electronic => "电子",
            Self::Stereo => "宽广",
        }
    }

    /// 10 段增益值（单位：dB，范围 `-12.0 ..= +12.0`），与安卓 `EqPresets.kt` 一致。
    pub fn gains_db(self) -> [f32; EQ_BAND_COUNT] {
        match self {
            Self::Flat => [0.0; EQ_BAND_COUNT],
            Self::Bass => [6.5, 6.0, 4.5, 2.5, 0.5, 0.0, 0.0, 0.0, 0.5, 0.5],
            Self::Vocal => [-2.5, -2.0, -1.0, 0.5, 2.5, 3.5, 3.5, 2.5, 1.0, 0.5],
            Self::Pop => [-1.0, 0.0, 1.5, 2.5, 3.0, 3.5, 2.5, 1.5, 0.5, -0.5],
            Self::Rock => [4.5, 4.0, 2.5, 1.5, -1.5, -2.0, 1.0, 2.5, 3.5, 4.0],
            Self::Classical => [3.0, 2.5, 1.5, 0.5, 0.0, 0.0, 0.5, 1.5, 2.5, 3.5],
            Self::Electronic => [5.0, 4.5, 2.5, 1.0, 0.0, 0.5, 1.5, 2.5, 3.5, 4.5],
            Self::Stereo => [1.0, 0.8, 0.3, 0.0, 0.0, 0.0, 0.4, 0.8, 1.2, 1.6],
        }
    }

    /// 声场展宽量（0 = 原样，1 = 最宽），与安卓 `presetStereoWidth` 一致。
    pub fn stereo_width(self) -> f32 {
        match self {
            Self::Stereo => 0.72,
            Self::Classical => 0.25,
            _ => 0.0,
        }
    }

    /// 低音增强量（0..1），与安卓 `presetBassBoost` 一致。
    pub fn bass_boost(self) -> f32 {
        match self {
            Self::Bass => 0.55,
            Self::Electronic => 0.30,
            _ => 0.0,
        }
    }
}

/// 自动防削波的前级衰减量（dB，<= 0），与安卓 `EqPresets.autoPreampDb` 一致。
///
/// 相邻倍频程的峰值滤波器、两端的架式滤波器和低音增强会互相叠加，只看「最大的一段」会算少：
/// 低音预设 31/62/125 Hz 加低音增强，40 Hz 附近实际要高出十几 dB。这里和 Equalizer APO、
/// JamesDSP 一样，把整条滤波器链在 20 Hz–20 kHz 的对数频点上逐点算出合成响应，取最高处，
/// 再加上声场展宽带来的侧声道提升。
pub fn auto_preamp_db(gains_db: &[f32], stereo_width: f32, bass_boost: f32) -> f32 {
    let extra_stereo = 20.0 * (1.0 + stereo_width.clamp(0.0, 1.0)).log10();
    -(response_peak_db(gains_db, bass_boost) + extra_stereo).clamp(0.0, AUTO_PREAMP_MAX_DB)
}

/// 自动衰减的上限：再多就说明设置本身离谱了，剩下的交给限幅器。
const AUTO_PREAMP_MAX_DB: f32 = 24.0;

/// 计算合成响应用的参考采样率与频点数（44.1/48 kHz 下 20 kHz 以内的形状几乎一样）。
const RESPONSE_RATE: f32 = 48_000.0;
const RESPONSE_POINTS: usize = 240;

/// 10 段加低音增强在 20 Hz–20 kHz 内合成响应的最高点（dB，>= 0）。
pub fn response_peak_db(gains_db: &[f32], bass_boost: f32) -> f32 {
    let mut chain: Vec<BiquadFilter> = Vec::with_capacity(EQ_BAND_COUNT + 1);
    for (i, &freq) in EQ_BAND_FREQS.iter().enumerate() {
        let gain = gains_db.get(i).copied().unwrap_or(0.0).clamp(-12.0, 12.0);
        chain.push(band_filter(RESPONSE_RATE, i, freq, gain));
    }
    chain.push(BiquadFilter::low_shelf(
        RESPONSE_RATE,
        BASS_BOOST_FREQ_HZ,
        bass_boost.clamp(0.0, 1.0) * BASS_BOOST_MAX_DB,
    ));
    let mut peak = 0.0f64;
    for k in 0..RESPONSE_POINTS {
        let freq = 20.0 * 1000.0f64.powf(k as f64 / (RESPONSE_POINTS - 1) as f64);
        let w = 2.0 * std::f64::consts::PI * freq / RESPONSE_RATE as f64;
        let db: f64 = chain.iter().map(|f| f.magnitude_db(w)).sum();
        peak = peak.max(db);
    }
    peak as f32
}

/// 第 i 段用的滤波器：首段低架、末段高架，其余峰值（倍频程间隔对应 Q ≈ 1.41）。
fn band_filter(rate: f32, i: usize, freq: f32, gain: f32) -> BiquadFilter {
    if i == 0 {
        BiquadFilter::low_shelf(rate, freq, gain)
    } else if i == EQ_BAND_COUNT - 1 {
        BiquadFilter::high_shelf(rate, freq, gain)
    } else {
        BiquadFilter::peaking(rate, freq, 1.41, gain)
    }
}

/// 低音增强用的低架频率与满档增益。
const BASS_BOOST_FREQ_HZ: f32 = 100.0;
const BASS_BOOST_MAX_DB: f32 = 9.0;

/// 一次性下发的整套音效设置（与安卓 `EqState` 对应）。
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
pub struct DspSettings {
    /// 关掉即完全直通（也用于「原声对比」）。
    pub enabled: bool,
    pub gains_db: [f32; EQ_BAND_COUNT],
    /// 手动前级增益，-12..+6 dB。
    pub preamp_db: f32,
    /// 是否在手动前级之外再叠加自动防削波衰减。
    pub auto_preamp: bool,
    /// 低音增强 0..1。
    pub bass_boost: f32,
    /// 声场展宽 0..1（0 原样）。
    pub stereo_width: f32,
    /// 左右声道平衡 -1（全左）..+1（全右）。
    pub balance: f32,
}

impl Default for DspSettings {
    fn default() -> Self {
        Self {
            enabled: true,
            gains_db: [0.0; EQ_BAND_COUNT],
            preamp_db: 0.0,
            auto_preamp: true,
            bass_boost: 0.0,
            stereo_width: 0.0,
            balance: 0.0,
        }
    }
}

impl DspSettings {
    pub fn is_active(&self) -> bool {
        self.enabled
            && (self.gains_db.iter().any(|gain| gain.abs() >= 0.01)
                || self.preamp_db.abs() >= 0.01
                || self.stereo_width > 0.005
                || self.bass_boost > 0.005
                || self.balance.abs() > 0.005)
    }

    fn sanitized(mut self) -> Self {
        let fin = |v: f32, d: f32| if v.is_finite() { v } else { d };
        for g in &mut self.gains_db {
            *g = fin(*g, 0.0).clamp(-12.0, 12.0);
        }
        self.preamp_db = fin(self.preamp_db, 0.0).clamp(-12.0, 6.0);
        self.bass_boost = fin(self.bass_boost, 0.0).clamp(0.0, 1.0);
        self.stereo_width = fin(self.stereo_width, 0.0).clamp(0.0, 1.0);
        self.balance = fin(self.balance, 0.0).clamp(-1.0, 1.0);
        self
    }

    /// 实际生效的总前级（手动 + 自动防削波），-36..+6 dB。
    pub fn effective_preamp_db(&self) -> f32 {
        let auto = if self.auto_preamp {
            auto_preamp_db(&self.gains_db, self.stereo_width, self.bass_boost)
        } else {
            0.0
        };
        (self.preamp_db + auto).clamp(-(12.0 + AUTO_PREAMP_MAX_DB), 6.0)
    }
}

/// 双声道双二阶滤波器（Direct Form II Transposed）。
///
/// 系数和状态都用 f64：31/62 Hz 这类低频段在 f32 下极点贴近单位圆，量化噪声和极限环会变成
/// 听得见的杂音，Equalizer APO、JamesDSP 也都用双精度跑滤波器。
#[derive(Debug, Clone, Copy)]
struct BiquadFilter {
    b0: f64,
    b1: f64,
    b2: f64,
    a1: f64,
    a2: f64,
    z1: [f64; 2],
    z2: [f64; 2],
}

impl BiquadFilter {
    fn bypass() -> Self {
        Self {
            b0: 1.0,
            b1: 0.0,
            b2: 0.0,
            a1: 0.0,
            a2: 0.0,
            z1: [0.0; 2],
            z2: [0.0; 2],
        }
    }

    /// 按 RBJ Audio EQ Cookbook 公式计算 Peaking 滤波器系数。
    fn peaking(sample_rate: f32, freq_hz: f32, q: f32, gain_db: f32) -> Self {
        if gain_db.abs() < 0.01 || freq_hz >= sample_rate * 0.49 {
            return Self::bypass();
        }
        let (sample_rate, freq_hz, gain_db) = (sample_rate as f64, freq_hz as f64, gain_db as f64);
        let a = 10.0f64.powf(gain_db / 40.0);
        let w0 = 2.0 * std::f64::consts::PI * freq_hz / sample_rate;
        let cos_w0 = w0.cos();
        let alpha = w0.sin() / (2.0 * q as f64);

        let b0 = 1.0 + alpha * a;
        let b1 = -2.0 * cos_w0;
        let b2 = 1.0 - alpha * a;
        let a0 = 1.0 + alpha / a;
        let a1 = -2.0 * cos_w0;
        let a2 = 1.0 - alpha / a;

        Self {
            b0: b0 / a0,
            b1: b1 / a0,
            b2: b2 / a0,
            a1: a1 / a0,
            a2: a2 / a0,
            z1: [0.0; 2],
            z2: [0.0; 2],
        }
    }

    /// 低架滤波器（31Hz 频段）。
    fn low_shelf(sample_rate: f32, freq_hz: f32, gain_db: f32) -> Self {
        if gain_db.abs() < 0.01 {
            return Self::bypass();
        }
        let (sample_rate, freq_hz, gain_db) = (sample_rate as f64, freq_hz as f64, gain_db as f64);
        let a = 10.0f64.powf(gain_db / 40.0);
        let w0 = 2.0 * std::f64::consts::PI * freq_hz / sample_rate;
        let cos_w0 = w0.cos();
        let sin_w0 = w0.sin();
        let alpha = sin_w0 / 2.0 * ((a + 1.0 / a) * (1.0 / 0.9 - 1.0) + 2.0).max(0.01).sqrt();
        let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;

        let b0 = a * ((a + 1.0) - (a - 1.0) * cos_w0 + two_sqrt_a_alpha);
        let b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cos_w0);
        let b2 = a * ((a + 1.0) - (a - 1.0) * cos_w0 - two_sqrt_a_alpha);
        let a0 = (a + 1.0) + (a - 1.0) * cos_w0 + two_sqrt_a_alpha;
        let a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cos_w0);
        let a2 = (a + 1.0) + (a - 1.0) * cos_w0 - two_sqrt_a_alpha;

        Self {
            b0: b0 / a0,
            b1: b1 / a0,
            b2: b2 / a0,
            a1: a1 / a0,
            a2: a2 / a0,
            z1: [0.0; 2],
            z2: [0.0; 2],
        }
    }

    /// 高架滤波器（16kHz 频段）。
    fn high_shelf(sample_rate: f32, freq_hz: f32, gain_db: f32) -> Self {
        if gain_db.abs() < 0.01 || freq_hz >= sample_rate * 0.49 {
            return Self::bypass();
        }
        let (sample_rate, freq_hz, gain_db) = (sample_rate as f64, freq_hz as f64, gain_db as f64);
        let a = 10.0f64.powf(gain_db / 40.0);
        let w0 = 2.0 * std::f64::consts::PI * freq_hz / sample_rate;
        let cos_w0 = w0.cos();
        let sin_w0 = w0.sin();
        let alpha = sin_w0 / 2.0 * ((a + 1.0 / a) * (1.0 / 0.9 - 1.0) + 2.0).max(0.01).sqrt();
        let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;

        let b0 = a * ((a + 1.0) + (a - 1.0) * cos_w0 + two_sqrt_a_alpha);
        let b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cos_w0);
        let b2 = a * ((a + 1.0) + (a - 1.0) * cos_w0 - two_sqrt_a_alpha);
        let a0 = (a + 1.0) - (a - 1.0) * cos_w0 + two_sqrt_a_alpha;
        let a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cos_w0);
        let a2 = (a + 1.0) - (a - 1.0) * cos_w0 - two_sqrt_a_alpha;

        Self {
            b0: b0 / a0,
            b1: b1 / a0,
            b2: b2 / a0,
            a1: a1 / a0,
            a2: a2 / a0,
            z1: [0.0; 2],
            z2: [0.0; 2],
        }
    }

    /// 在角频率 w（弧度/采样）处的增益（dB）。
    fn magnitude_db(&self, w: f64) -> f64 {
        let (c1, s1, c2, s2) = (w.cos(), w.sin(), (2.0 * w).cos(), (2.0 * w).sin());
        let (b0, b1, b2, a1, a2) = (self.b0, self.b1, self.b2, self.a1, self.a2);
        let num = (b0 + b1 * c1 + b2 * c2).hypot(b1 * s1 + b2 * s2);
        let den = (1.0 + a1 * c1 + a2 * c2).hypot(a1 * s1 + a2 * s2);
        20.0 * (num / den.max(1e-12)).max(1e-12).log10()
    }

    #[inline]
    fn process_sample(&mut self, channel: usize, x: f64) -> f64 {
        let y = self.b0 * x + self.z1[channel];
        self.z1[channel] = self.b1 * x - self.a1 * y + self.z2[channel];
        self.z2[channel] = self.b2 * x - self.a2 * y;
        y
    }
}

/// 10 段参量均衡器 + 前级 / 自动防削波 + 低音增强 + Mid-Side 声场展宽 + 声道平衡。
#[derive(Debug, Clone)]
pub struct ParametricEq {
    sample_rate: f32,
    settings: DspSettings,
    preamp_linear: f32,
    bands: [BiquadFilter; EQ_BAND_COUNT],
    bass: BiquadFilter,
}

/// 兼容旧引用的类型别名。
pub type ParametricEq5 = ParametricEq;
pub type ParametricEq10 = ParametricEq;

impl ParametricEq {
    pub fn new(sample_rate: u32) -> Self {
        let mut eq = Self {
            sample_rate: sample_rate.max(8_000) as f32,
            settings: DspSettings::default(),
            preamp_linear: 1.0,
            bands: [BiquadFilter::bypass(); EQ_BAND_COUNT],
            bass: BiquadFilter::bypass(),
        };
        eq.rebuild_coefficients();
        eq
    }

    pub fn set_sample_rate(&mut self, sample_rate: u32) {
        self.sample_rate = sample_rate.max(8_000) as f32;
        self.rebuild_coefficients();
    }

    pub fn set_enabled(&mut self, enabled: bool) {
        self.settings.enabled = enabled;
    }

    /// 套用预设：频段、声场、低音一起换，手动前级与平衡保持不变。
    pub fn set_preset(&mut self, preset: EqPreset) {
        self.settings.gains_db = preset.gains_db();
        self.settings.stereo_width = preset.stereo_width();
        self.settings.bass_boost = preset.bass_boost();
        self.rebuild_coefficients();
    }

    pub fn set_gains_db(&mut self, gains_db: [f32; EQ_BAND_COUNT]) {
        self.settings.gains_db = gains_db;
        self.settings = self.settings.sanitized();
        self.rebuild_coefficients();
    }

    /// 一次下发整套设置。
    pub fn set_settings(&mut self, settings: DspSettings) {
        self.settings = settings.sanitized();
        self.rebuild_coefficients();
    }

    pub fn settings(&self) -> DspSettings {
        self.settings
    }

    /// 声场展宽量 0..1。
    pub fn set_stereo_width(&mut self, width: f32) {
        self.settings.stereo_width = width;
        self.settings = self.settings.sanitized();
        self.rebuild_coefficients();
    }

    pub fn stereo_width(&self) -> f32 {
        self.settings.stereo_width
    }

    pub fn gains_db(&self) -> [f32; EQ_BAND_COUNT] {
        self.settings.gains_db
    }

    fn rebuild_coefficients(&mut self) {
        // 只换系数、保留滤波器内部状态，拖动推子时不会爆音
        let keep = |old: &BiquadFilter, mut new: BiquadFilter| {
            new.z1 = old.z1;
            new.z2 = old.z2;
            new
        };
        self.preamp_linear = 10.0f32.powf(self.settings.effective_preamp_db() / 20.0);
        for (i, &freq) in EQ_BAND_FREQS.iter().enumerate() {
            let next = band_filter(self.sample_rate, i, freq, self.settings.gains_db[i]);
            self.bands[i] = keep(&self.bands[i], next);
        }
        let bass = BiquadFilter::low_shelf(
            self.sample_rate,
            BASS_BOOST_FREQ_HZ,
            self.settings.bass_boost * BASS_BOOST_MAX_DB,
        );
        self.bass = keep(&self.bass, bass);
    }

    /// 原地处理立体声交错 32-bit float PCM 帧：前级 -> 10 段滤波 -> 低音增强 -> 声场展宽 -> 声道平衡。
    pub fn process_stereo_interleaved(&mut self, samples: &mut [f32]) {
        let s = self.settings;
        if !s.enabled {
            return;
        }
        let preamp = self.preamp_linear as f64;
        let width = 1.0 + s.stereo_width as f64;
        let apply_width = s.stereo_width > 0.005;
        let apply_bass = s.bass_boost > 0.005;
        let left_gain = (1.0 - s.balance as f64).min(1.0);
        let right_gain = (1.0 + s.balance as f64).min(1.0);
        for frame in samples.chunks_exact_mut(2) {
            let mut l = frame[0] as f64 * preamp;
            let mut r = frame[1] as f64 * preamp;
            for band in &mut self.bands {
                l = band.process_sample(0, l);
                r = band.process_sample(1, r);
            }
            if apply_bass {
                l = self.bass.process_sample(0, l);
                r = self.bass.process_sample(1, r);
            }
            if apply_width {
                let mid = 0.5 * (l + r);
                let side = 0.5 * (l - r) * width;
                l = mid + side;
                r = mid - side;
            }
            frame[0] = (l * left_gain) as f32;
            frame[1] = (r * right_gain) as f32;
        }
    }
}

pub fn soft_limit(value: f32) -> f32 {
    if value.abs() <= 0.92 {
        value
    } else {
        value.signum() * (0.92 + 0.08 * ((value.abs() - 0.92) / 0.08).tanh())
    }
}

/// 前视峰值限幅器（立体声联动）。
///
/// 不削波形，而是提前 2 ms 看到要过线的峰值，把整体增益平滑地压下去，过后 80 ms 慢慢放回：
/// 压缩期间只是音量短暂变小，没有 tanh 削顶那种谐波失真。做法是常见的「窗口最小值 + 同长
/// 滑动平均」：输出第 k 个采样时，平均窗口里每个增益都不超过它自己需要的增益，所以一定不过线。
///
/// 不调音时（`engage == false`）增益恒为 1，只多 2 ms 延迟，输出和输入逐位相同。
#[derive(Debug, Clone)]
pub struct PeakLimiter {
    look: usize,
    release: f64,
    ceiling: f32,
    delay: VecDeque<[f32; 2]>,
    mins: VecDeque<(u64, f32)>,
    box_: VecDeque<f32>,
    sum: f64,
    held: f64,
    n: u64,
    gain: f32,
}

impl PeakLimiter {
    /// 限幅线：-0.2 dBFS，给 16 位取整留一点余量。
    pub const CEILING: f32 = 0.977;

    pub fn new(rate: u32) -> Self {
        // 前视 2 ms（整数换算，安卓、Windows 测试按同一公式算延迟）
        let look = (rate.max(8000) as usize * 2 / 1000).max(2);
        let rate = rate.max(8000) as f32;
        Self {
            look,
            release: (-1.0 / (0.08 * rate as f64)).exp(),
            ceiling: Self::CEILING,
            delay: VecDeque::with_capacity(look + 1),
            mins: VecDeque::with_capacity(look + 1),
            box_: VecDeque::with_capacity(look + 1),
            sum: 0.0,
            held: 1.0,
            n: 0,
            gain: 1.0,
        }
    }

    /// 延迟的帧数：`采样率 * 2 / 1000 - 1`，48 kHz 下 95 帧。
    pub fn latency(&self) -> usize {
        self.look - 1
    }

    /// 当前作用在输出上的增益（1 = 没有压）。
    pub fn gain(&self) -> f32 {
        self.gain
    }

    pub fn process(&mut self, frame: [f32; 2], engage: bool) -> [f32; 2] {
        let peak = frame[0].abs().max(frame[1].abs());
        let need = if engage && peak > self.ceiling {
            self.ceiling / peak
        } else {
            1.0
        };
        // 最近 look 个采样里最小的需要增益
        while matches!(self.mins.back(), Some(&(_, g)) if g >= need) {
            self.mins.pop_back();
        }
        self.mins.push_back((self.n, need));
        while matches!(self.mins.front(), Some(&(i, _)) if i + (self.look as u64) <= self.n) {
            self.mins.pop_front();
        }
        self.n += 1;
        let min = self.mins.front().map_or(1.0, |&(_, g)| g as f64);
        // 往下立刻跟，往上按释放时间慢慢回
        self.held = if min < self.held {
            min
        } else {
            min + self.release * (self.held - min)
        };
        self.box_.push_back(self.held as f32);
        self.sum += self.held as f32 as f64;
        if self.box_.len() > self.look {
            self.sum -= self.box_.pop_front().unwrap_or(1.0) as f64;
        }
        let gain = if self.box_.len() == self.look {
            (self.sum / self.look as f64) as f32
        } else {
            self.box_.iter().copied().fold(1.0f32, f32::min)
        };
        self.delay.push_back(frame);
        if self.delay.len() < self.look {
            return [0.0; 2];
        }
        let out = self.delay.pop_front().unwrap_or([0.0; 2]);
        // 离 1 只差 0.001 dB 时直接归位，回到逐位直通
        self.gain = if gain >= 0.9999 { 1.0 } else { gain };
        if self.gain == 1.0 {
            out
        } else {
            out.map(|v| (v * self.gain).clamp(-self.ceiling, self.ceiling))
        }
    }
}

pub struct SmoothEq {
    rate: u32,
    current: ParametricEq,
    next: Option<ParametricEq>,
    target: DspSettings,
    position: u32,
    started: bool,
    limiter: PeakLimiter,
}

impl SmoothEq {
    pub fn new(rate: u32) -> Self {
        let mut current = ParametricEq::new(rate);
        current.set_enabled(false);
        Self {
            rate,
            target: current.settings(),
            current,
            next: None,
            position: 0,
            started: false,
            limiter: PeakLimiter::new(rate),
        }
    }

    /// 限幅器正在压低音量。
    pub fn limiting(&self) -> bool {
        self.limiter.gain() < 1.0
    }

    /// 限幅路径（`process_pair(.., true)`）的延迟采样数。
    pub fn latency(&self) -> usize {
        self.limiter.latency()
    }

    pub fn set_sample_rate(&mut self, rate: u32) {
        let target = self.target;
        *self = Self::new(rate);
        self.set_settings(target);
    }

    pub fn set_settings(&mut self, settings: DspSettings) {
        self.target = settings.sanitized();
    }

    pub fn set_preset(&mut self, preset: EqPreset) {
        self.target.enabled = true;
        self.target.gains_db = preset.gains_db();
        self.target.bass_boost = preset.bass_boost();
        self.target.stereo_width = preset.stereo_width();
    }

    pub fn set_gains_db(&mut self, gains_db: [f32; EQ_BAND_COUNT]) {
        self.set_settings(DspSettings {
            enabled: true,
            gains_db,
            ..self.target
        });
    }

    pub fn gains_db(&self) -> [f32; EQ_BAND_COUNT] {
        self.target.gains_db
    }

    pub fn stereo_width(&self) -> f32 {
        self.target.stereo_width
    }

    /// 处理一帧，返回限幅前的值。`limit` 为真时经过前视限幅器（输出延迟 `latency()` 帧，
    /// 不调音时逐位直通）；为假时不限幅也不延迟，交给调用方自己处理。
    pub fn process_pair(&mut self, samples: &mut [f32; 2], limit: bool) -> [f32; 2] {
        if self.next.is_none() && self.current.settings != self.target {
            let mut next = ParametricEq::new(self.rate);
            next.set_settings(self.target);
            if self.started {
                self.next = Some(next);
                self.position = 0;
            } else {
                self.current = next;
            }
        }
        self.started = true;
        let mut other = *samples;
        let mut engaged = self.current.settings.is_active();
        if engaged {
            self.current.process_stereo_interleaved(samples);
        }
        if let Some(next) = &mut self.next {
            let active = next.settings.is_active();
            engaged |= active;
            if active {
                next.process_stereo_interleaved(&mut other);
            }
            let duration = (self.rate / 50).max(1);
            self.position += 1;
            let fraction = self.position as f32 / duration as f32;
            for (sample, target) in samples.iter_mut().zip(other) {
                *sample += fraction * (target - *sample);
            }
            if self.position >= duration {
                self.current = self.next.take().unwrap();
            }
        }
        let raw = *samples;
        if limit {
            *samples = self.limiter.process(raw, engaged);
        }
        raw
    }

    pub fn process_stereo_interleaved(&mut self, samples: &mut [f32]) {
        for frame in samples.chunks_exact_mut(2) {
            self.process_pair(frame.try_into().unwrap(), false);
        }
    }
}

/// ReplayGain 模式。
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ReplayGainMode {
    Off,
    Track,
    Album,
}

/// ReplayGain 增益与软限幅器（防削波）。
#[derive(Debug, Clone)]
pub struct ReplayGainLimiter {
    pub mode: ReplayGainMode,
    pub preamp_db: f32,
    linear_gain: f32,
}

impl Default for ReplayGainLimiter {
    fn default() -> Self {
        Self {
            mode: ReplayGainMode::Track,
            preamp_db: 0.0,
            linear_gain: 1.0,
        }
    }
}

impl ReplayGainLimiter {
    /// 根据曲目/专辑 ReplayGain 与峰值元数据计算防削波线性增益。
    pub fn configure_for_track(
        &mut self,
        track_gain_db: Option<f32>,
        album_gain_db: Option<f32>,
        peak: Option<f32>,
    ) {
        let gain_db = match self.mode {
            ReplayGainMode::Off => return self.linear_gain = 1.0,
            ReplayGainMode::Track => track_gain_db.or(album_gain_db).unwrap_or(0.0),
            ReplayGainMode::Album => album_gain_db.or(track_gain_db).unwrap_or(0.0),
        };
        let mut linear = 10.0f32.powf((gain_db + self.preamp_db) / 20.0);
        // 若已知峰值且增益后可能超 0 dBFS，自动压低避免硬削波
        if let Some(p) = peak {
            if p > 0.0 && linear * p > 0.98 {
                linear = 0.98 / p;
            }
        }
        self.linear_gain = linear.clamp(0.05, 4.0);
    }

    pub fn linear_gain(&self) -> f32 {
        self.linear_gain
    }

    /// 应用线性增益、软件音量，并通过 `tanh` 软限幅器防止削波爆音。
    pub fn process_with_volume(&self, samples: &mut [f32], volume: f32) {
        let scale = self.linear_gain * volume.clamp(0.0, 1.5);
        for s in samples.iter_mut() {
            *s = soft_limit(*s * scale);
        }
    }
}

/// 平滑淡入淡出与交叉淡化处理器（切歌防爆音 + Gapless 衔接）。
#[derive(Debug, Clone)]
pub struct FadeProcessor {
    current_gain: f32,
    target_gain: f32,
    step_per_frame: f32,
}

impl Default for FadeProcessor {
    fn default() -> Self {
        Self {
            current_gain: 1.0,
            target_gain: 1.0,
            step_per_frame: 0.0,
        }
    }
}

impl FadeProcessor {
    /// 启动一次淡入/淡出过渡（例如暂停 35ms 淡出、恢复 25ms 淡入）。
    pub fn start_ramp(&mut self, from: f32, to: f32, duration_ms: u32, sample_rate: u32) {
        self.current_gain = from.clamp(0.0, 1.0);
        self.target_gain = to.clamp(0.0, 1.0);
        let total_frames = ((sample_rate as u64 * duration_ms as u64) / 1000).max(1) as f32;
        self.step_per_frame = (self.target_gain - self.current_gain) / total_frames;
    }

    /// 应用平滑包络到立体声交错采样。
    pub fn process_stereo(&mut self, samples: &mut [f32]) {
        if (self.current_gain - self.target_gain).abs() < 1e-6 {
            if (self.current_gain - 1.0).abs() > 1e-6 {
                for s in samples.iter_mut() {
                    *s *= self.current_gain;
                }
            }
            return;
        }
        for frame in samples.chunks_exact_mut(2) {
            frame[0] *= self.current_gain;
            frame[1] *= self.current_gain;
            self.current_gain += self.step_per_frame;
            if (self.step_per_frame > 0.0 && self.current_gain >= self.target_gain)
                || (self.step_per_frame < 0.0 && self.current_gain <= self.target_gain)
            {
                self.current_gain = self.target_gain;
                self.step_per_frame = 0.0;
            }
        }
    }

    /// 切歌等功率交叉淡化（Equal-Power Crossfade）：将 `outgoing` 与 `incoming` 混合写入 `out`。
    pub fn crossfade_equal_power(outgoing: &[f32], incoming: &[f32], out: &mut Vec<f32>) {
        let len = outgoing.len().min(incoming.len());
        let frames = len / 2;
        out.clear();
        out.reserve(len);
        for f in 0..frames {
            let t = if frames > 1 {
                f as f32 / (frames - 1) as f32
            } else {
                1.0
            };
            let g_out = (t * PI * 0.5).cos();
            let g_in = (t * PI * 0.5).sin();
            out.push(outgoing[f * 2] * g_out + incoming[f * 2] * g_in);
            out.push(outgoing[f * 2 + 1] * g_out + incoming[f * 2 + 1] * g_in);
        }
    }
}

/// 无锁 32 段频谱原子快照（UI 按 60/120fps 拉取，绝不跨 FFI 推高频流）。
pub struct SpectrumSnapshot {
    bands: [AtomicU32; 32],
    peaks: [AtomicU32; 32],
}

impl Default for SpectrumSnapshot {
    fn default() -> Self {
        Self::new()
    }
}

impl SpectrumSnapshot {
    pub fn new() -> Self {
        Self {
            bands: std::array::from_fn(|_| AtomicU32::new(0)),
            peaks: std::array::from_fn(|_| AtomicU32::new(0)),
        }
    }

    pub fn store(&self, bars: &[f32; 32], peaks: &[f32; 32]) {
        for i in 0..32 {
            self.bands[i].store(bars[i].to_bits(), Ordering::Relaxed);
            self.peaks[i].store(peaks[i].to_bits(), Ordering::Relaxed);
        }
    }

    pub fn load(&self) -> ([f32; 32], [f32; 32]) {
        let mut bars = [0.0f32; 32];
        let mut peaks = [0.0f32; 32];
        for i in 0..32 {
            bars[i] = f32::from_bits(self.bands[i].load(Ordering::Relaxed));
            peaks[i] = f32::from_bits(self.peaks[i].load(Ordering::Relaxed));
        }
        (bars, peaks)
    }
}

/// 32 段出声对齐 FFT 频谱分析器（Hann 窗 + 1024 点基 2 FFT + 对数频带 + 峰值保持/重力回落 + 延迟对齐）。
pub struct SpectrumAnalyzer32 {
    fft_size: usize,
    sample_rate: f32,
    hann: Vec<f32>,
    ring: VecDeque<f32>,
    /// 按输出硬件延迟对齐的帧缓冲队列（存储 `(due_playout_ms, bars)`）。
    delayed_frames: VecDeque<(u64, [f32; 32])>,
    smoothed: [f32; 32],
    peaks: [f32; 32],
    snapshot: Arc<SpectrumSnapshot>,
}

impl SpectrumAnalyzer32 {
    pub fn new(sample_rate: u32, snapshot: Arc<SpectrumSnapshot>) -> Self {
        let fft_size = 1024usize;
        let hann: Vec<f32> = (0..fft_size)
            .map(|n| 0.5 * (1.0 - (2.0 * PI * n as f32 / (fft_size - 1) as f32).cos()))
            .collect();
        Self {
            fft_size,
            sample_rate: sample_rate.max(8_000) as f32,
            hann,
            ring: VecDeque::with_capacity(fft_size * 2),
            delayed_frames: VecDeque::new(),
            smoothed: [0.0; 32],
            peaks: [0.0; 32],
            snapshot,
        }
    }

    pub fn set_sample_rate(&mut self, sample_rate: u32) {
        self.sample_rate = sample_rate.max(8_000) as f32;
    }

    /// 喂入即将送往声卡的立体声 PCM，并按 `now_ms + output_latency_ms` 入队对齐出声时刻。
    pub fn push_stereo_pcm(&mut self, interleaved: &[f32], now_ms: u64, output_latency_ms: u64) {
        for frame in interleaved.chunks_exact(2) {
            let mono = 0.5 * (frame[0] + frame[1]);
            self.ring.push_back(mono);
        }

        while self.ring.len() >= self.fft_size {
            let raw_bars = self.compute_32_bands();
            // 50% 重叠滑动窗口提升时域平滑度
            for _ in 0..(self.fft_size / 2) {
                self.ring.pop_front();
            }
            self.delayed_frames
                .push_back((now_ms.saturating_add(output_latency_ms), raw_bars));
        }

        self.flush_due_frames(now_ms);
    }

    /// 按当前播放时钟弹出已到达出声时刻的频谱帧并更新峰值保持与原子快照。
    pub fn flush_due_frames(&mut self, current_playout_ms: u64) {
        let mut latest: Option<[f32; 32]> = None;
        while let Some(&(due_ms, bars)) = self.delayed_frames.front() {
            if due_ms <= current_playout_ms {
                latest = Some(bars);
                self.delayed_frames.pop_front();
            } else {
                break;
            }
        }

        // 若无延迟（或处于直接测试模式），确保队列中至少最新帧在 due==now 时刷新
        if let Some(raw) = latest {
            for i in 0..32 {
                // 上升快、回落平滑
                self.smoothed[i] = if raw[i] > self.smoothed[i] {
                    self.smoothed[i] * 0.35 + raw[i] * 0.65
                } else {
                    self.smoothed[i] * 0.80 + raw[i] * 0.20
                };
                // 峰值保持与重力回落
                if self.smoothed[i] >= self.peaks[i] {
                    self.peaks[i] = self.smoothed[i];
                } else {
                    self.peaks[i] = (self.peaks[i] - 0.015).max(self.smoothed[i]);
                }
            }
            self.snapshot.store(&self.smoothed, &self.peaks);
        }
    }

    fn compute_32_bands(&self) -> [f32; 32] {
        let n = self.fft_size;
        let mut re = vec![0.0f32; n];
        let mut im = vec![0.0f32; n];
        for i in 0..n {
            re[i] = self.ring[i] * self.hann[i];
        }
        fft_radix2(&mut re, &mut im);

        let nyquist = self.sample_rate * 0.5;
        let min_freq = 24.0f32;
        let max_freq = nyquist.min(18_000.0);
        let log_ratio = (max_freq / min_freq).ln();
        let bin_hz = self.sample_rate / n as f32;

        let mut bands = [0.0f32; 32];
        for b in 0..32 {
            let f_lo = min_freq * (log_ratio * (b as f32 / 32.0)).exp();
            let f_hi = min_freq * (log_ratio * ((b + 1) as f32 / 32.0)).exp();
            let k_lo = ((f_lo / bin_hz).floor() as usize).clamp(1, n / 2 - 1);
            let k_hi = ((f_hi / bin_hz).ceil() as usize).clamp(k_lo + 1, n / 2);

            let mut max_mag = 0.0f32;
            for k in k_lo..k_hi {
                let mag = (re[k] * re[k] + im[k] * im[k]).sqrt() / (n as f32 * 0.5);
                if mag > max_mag {
                    max_mag = mag;
                }
            }
            // 转换到 dBFS 并映射到 [0.0, 1.0]（-64 dB .. 0 dB）
            let db = 20.0 * (max_mag.max(1e-6)).log10();
            bands[b] = ((db + 64.0) / 64.0).clamp(0.0, 1.0);
        }
        bands
    }
}

/// 纯 Rust 原地基 2 Cooley-Tukey FFT（`re.len()` 必须为 2 的幂）。
fn fft_radix2(re: &mut [f32], im: &mut [f32]) {
    let n = re.len();
    debug_assert!(n.is_power_of_two());

    // 位反转重排
    let mut j = 0usize;
    for i in 1..n {
        let mut bit = n >> 1;
        while j & bit != 0 {
            j ^= bit;
            bit >>= 1;
        }
        j ^= bit;
        if i < j {
            re.swap(i, j);
            im.swap(i, j);
        }
    }

    let mut len = 2usize;
    while len <= n {
        let half = len >> 1;
        let angle = -2.0 * PI / len as f32;
        let wlen_re = angle.cos();
        let wlen_im = angle.sin();
        for start in (0..n).step_by(len) {
            let mut w_re = 1.0f32;
            let mut w_im = 0.0f32;
            for k in 0..half {
                let u_re = re[start + k];
                let u_im = im[start + k];
                let v_re = re[start + k + half] * w_re - im[start + k + half] * w_im;
                let v_im = re[start + k + half] * w_im + im[start + k + half] * w_re;
                re[start + k] = u_re + v_re;
                im[start + k] = u_im + v_im;
                re[start + k + half] = u_re - v_re;
                im[start + k + half] = u_im - v_im;

                let next_w_re = w_re * wlen_re - w_im * wlen_im;
                w_im = w_re * wlen_im + w_im * wlen_re;
                w_re = next_w_re;
            }
        }
        len <<= 1;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn eq_bass_boost_increases_low_frequency_energy() {
        let sr = 48_000u32;
        let mut eq_low = ParametricEq5::new(sr);
        eq_low.set_preset(EqPreset::Bass);
        let mut eq_mid = ParametricEq5::new(sr);
        eq_mid.set_preset(EqPreset::Bass);

        let mut low_samples = Vec::with_capacity(4800 * 2);
        let mut mid_samples = Vec::with_capacity(4800 * 2);
        for n in 0..4800 {
            let sl = 0.2 * (2.0 * PI * 40.0 * n as f32 / sr as f32).sin();
            low_samples.push(sl);
            low_samples.push(sl);
            let sm = 0.2 * (2.0 * PI * 1000.0 * n as f32 / sr as f32).sin();
            mid_samples.push(sm);
            mid_samples.push(sm);
        }
        eq_low.process_stereo_interleaved(&mut low_samples);
        eq_mid.process_stereo_interleaved(&mut mid_samples);
        let rms_low: f32 =
            (low_samples.iter().map(|x| x * x).sum::<f32>() / low_samples.len() as f32).sqrt();
        let rms_mid: f32 =
            (mid_samples.iter().map(|x| x * x).sum::<f32>() / mid_samples.len() as f32).sqrt();
        assert!(
            rms_low > rms_mid * 1.5,
            "低音预设相对 1kHz 中频应显著提升低频能量 (low={rms_low}, mid={rms_mid})"
        );
    }

    #[test]
    fn eq_stereo_width_expands_side_energy() {
        let sr = 48_000u32;
        let mut eq = ParametricEq5::new(sr);
        eq.set_gains_db([0.0; EQ_BAND_COUNT]);
        eq.set_stereo_width(0.6);
        let mut samples = vec![0.6f32, 0.2, -0.4, 0.2];
        eq.process_stereo_interleaved(&mut samples);
        // 原差值 0.4，展宽 0.6（即 1.6 倍）后差值应约为 0.64；展宽会自动压低前级，按前级折算回来
        let preamp = 10.0f32.powf(eq.settings().effective_preamp_db() / 20.0);
        let diff = (samples[0] - samples[1]).abs() / preamp;
        assert!(
            (diff - 0.64).abs() < 0.02,
            "Mid-Side 展宽应放大左右声道差值，实际 diff={}",
            diff
        );
    }

    #[test]
    fn balance_and_preamp_follow_settings() {
        let mut eq = ParametricEq::new(48_000);
        eq.set_settings(DspSettings {
            balance: -0.5,
            auto_preamp: false,
            preamp_db: -6.0,
            ..DspSettings::default()
        });
        let mut samples = vec![0.5f32, 0.5];
        eq.process_stereo_interleaved(&mut samples);
        let half = 10.0f32.powf(-6.0 / 20.0);
        assert!((samples[0] - 0.5 * half).abs() < 1e-4, "偏左时左声道不衰减");
        assert!(
            (samples[1] - 0.25 * half).abs() < 1e-4,
            "偏左一半时右声道减半"
        );
    }

    #[test]
    fn auto_preamp_covers_summed_band_response() {
        assert_eq!(auto_preamp_db(&[0.0; EQ_BAND_COUNT], 0.0, 0.0), 0.0);
        // 单独一段：合成响应就是这一段本身
        let mut one = [0.0f32; EQ_BAND_COUNT];
        one[5] = 6.0;
        assert!((response_peak_db(&one, 0.0) - 6.0).abs() < 0.1);
        // 低音预设 + 低音增强：相邻频段叠加后远高于最大单段 6.5 dB
        let bass = EqPreset::Bass;
        let peak = response_peak_db(&bass.gains_db(), bass.bass_boost());
        assert!(peak > 6.5 + 3.0, "合成峰值 {peak}");
        // 把前级压下去之后，真正过一遍滤波器，低频正弦不会超过满幅
        let settings = DspSettings {
            gains_db: bass.gains_db(),
            bass_boost: bass.bass_boost(),
            ..DspSettings::default()
        };
        let mut eq = ParametricEq::new(48_000);
        eq.set_settings(settings);
        for freq in [30.0f32, 45.0, 60.0, 90.0] {
            let mut peak_out = 0.0f32;
            for n in 0..48_000 {
                let v = (2.0 * PI * freq * n as f32 / 48_000.0).sin();
                let mut frame = [v, v];
                eq.process_stereo_interleaved(&mut frame);
                if n > 24_000 {
                    peak_out = peak_out.max(frame[0].abs());
                }
            }
            assert!(peak_out <= 1.01, "{freq} Hz 输出峰值 {peak_out}");
        }
        let settings = DspSettings {
            gains_db: [12.0; EQ_BAND_COUNT],
            preamp_db: -12.0,
            bass_boost: 1.0,
            ..DspSettings::default()
        };
        let total = settings.effective_preamp_db();
        assert!((-36.0..=-30.0).contains(&total), "总前级 {total}");
    }

    #[test]
    fn transition_stays_under_ceiling_and_returns_to_bit_exact_bypass() {
        let mut filter = SmoothEq::new(48000);
        let delay = filter.latency();
        let input = |n: usize| {
            let v = 0.99 * (2.0 * PI * 997.0 * n as f32 / 48_000.0).sin();
            [v, -v]
        };
        // 不调音：延迟 latency 帧后逐位相同
        for n in 0..500 {
            let mut frame = input(n);
            filter.process_pair(&mut frame, true);
            if n >= delay {
                assert_eq!(frame, input(n - delay));
            }
        }
        filter.set_settings(DspSettings {
            preamp_db: 6.0,
            ..DspSettings::default()
        });
        let mut exceeded = false;
        let mut limited = false;
        for n in 500..12_000 {
            if n == 3000 {
                filter.set_settings(DspSettings::default());
            }
            let mut frame = input(n);
            let raw = filter.process_pair(&mut frame, true);
            exceeded |= raw[0].abs() > 1.0;
            limited |= filter.limiting();
            assert!(frame.iter().all(|v| v.abs() <= PeakLimiter::CEILING));
        }
        assert!(exceeded && limited);
        // 放开之后回到逐位直通
        for _ in 0..40_000 {
            let mut frame = [0.0; 2];
            filter.process_pair(&mut frame, true);
        }
        for n in 0..500 {
            let mut frame = input(n);
            filter.process_pair(&mut frame, true);
            if n >= delay {
                assert_eq!(frame, input(n - delay));
            }
        }
    }

    #[test]
    fn limiter_reduces_gain_instead_of_clipping_waveform() {
        let mut limiter = PeakLimiter::new(48_000);
        let delay = limiter.latency();
        let input: Vec<f32> = (0..20_000)
            .map(|n| 1.6 * (2.0 * PI * 220.0 * n as f32 / 48_000.0).sin())
            .collect();
        let out: Vec<f32> = input
            .iter()
            .map(|&v| limiter.process([v, v], true)[0])
            .collect();
        assert!(out.iter().all(|v| v.abs() <= PeakLimiter::CEILING));
        // 稳态下输出是输入乘一个常数，波形形状不变（没有削顶）
        let ratio: Vec<f32> = (15_000..20_000)
            .filter(|&n| input[n - delay].abs() > 0.3)
            .map(|n| out[n] / input[n - delay])
            .collect();
        let (lo, hi) = ratio
            .iter()
            .fold((f32::MAX, f32::MIN), |(a, b), &r| (a.min(r), b.max(r)));
        assert!(hi - lo < 0.01, "增益应基本恒定：{lo}..{hi}");
    }

    #[test]
    fn disabled_eq_is_bit_exact_passthrough() {
        let mut eq = ParametricEq::new(44_100);
        eq.set_preset(EqPreset::Rock);
        eq.set_enabled(false);
        let original = vec![0.3f32, -0.2, 0.1, 0.05];
        let mut samples = original.clone();
        eq.process_stereo_interleaved(&mut samples);
        assert_eq!(samples, original);
    }

    #[test]
    fn replay_gain_soft_limiter_prevents_clipping() {
        let mut rg = ReplayGainLimiter::default();
        rg.configure_for_track(Some(6.0), None, Some(0.95));
        let mut samples = vec![1.5, -1.5, 0.5, -0.5];
        rg.process_with_volume(&mut samples, 1.2);
        assert!(samples.iter().all(|s| s.abs() <= 1.0));
    }

    #[test]
    fn spectrum_analyzer_detects_1khz_peak_with_latency_alignment() {
        let sr = 48_000u32;
        let snap = Arc::new(SpectrumSnapshot::new());
        let mut analyzer = SpectrumAnalyzer32::new(sr, snap.clone());

        let mut pcm = Vec::with_capacity(2048 * 2);
        for n in 0..2048 {
            let s = 0.7 * (2.0 * PI * 1000.0 * n as f32 / sr as f32).sin();
            pcm.push(s);
            pcm.push(s);
        }

        // 模拟 40ms 声卡硬件延迟：在 t=100ms 喂入，此时出声时刻为 140ms，尚未出声
        analyzer.push_stereo_pcm(&pcm, 100, 40);
        let (bars_early, _) = snap.load();
        assert!(bars_early.iter().all(|&b| b == 0.0));

        // 推进到 140ms 出声时刻
        analyzer.flush_due_frames(140);
        let (bars_due, peaks_due) = snap.load();
        let (max_idx, &max_val) = bars_due
            .iter()
            .enumerate()
            .max_by(|a, b| a.1.partial_cmp(b.1).unwrap())
            .unwrap();
        assert!(max_val > 0.5, "1kHz 频段应有明显能量");
        assert!(
            (14..=20).contains(&max_idx),
            "1kHz 应落在对数频带中段，实际 idx={}",
            max_idx
        );
        assert!(peaks_due[max_idx] >= max_val);
    }
}
