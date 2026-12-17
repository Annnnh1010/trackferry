using System.Runtime.InteropServices;

namespace TrackFerry.CoreBridge.Native;

/// <summary>
/// Rust C-ABI 统一状态码。
/// </summary>
public enum TfNativeStatus : int
{
    Ok = 0,
    InvalidArgument = 1,
    NotInitialized = 2,
    NetworkError = 3,
    AuthRequired = 4,
    ServerIdMismatch = 5,
    AudioDeviceError = 6,
    ExclusiveModeDenied = 7,
    UnsupportedFormat = 8,
    InternalError = 99,
}

/// <summary>
/// 底层播放时钟原子快照（通过 C-ABI 粗粒度轮询读取，避免跨 FFI 高频回调）。
/// </summary>
[StructLayout(LayoutKind.Sequential)]
public struct TfAudioClockSnapshot
{
    public double PositionSeconds;
    public double DurationSeconds;
    public double BufferedSeconds;
    public double OutputLatencySeconds;
    public uint SampleRateHz;
    public uint BitDepth;
    public byte IsPlaying;
    public byte IsExclusiveActive;
    public byte Reserved0;
    public byte Reserved1;
    public ulong SeekGeneration;
}

/// <summary>
/// 32 段出声对齐 FFT 频谱固定快照（无锁环形缓冲区读取目标）。
/// </summary>
[StructLayout(LayoutKind.Sequential)]
public unsafe struct TfSpectrumSnapshot
{
    public const int BandCount = 32;

    public ulong FrameSequence;
    public double PresentedTimeSeconds;
    public fixed float Bands[BandCount];
    public float PeakLeft;
    public float PeakRight;
}

/// <summary>
/// 整套音效设置，与 Rust `TfDspSettingsC` 字段顺序、对齐一致（4 字节对齐，共 60 字节）。
/// </summary>
[StructLayout(LayoutKind.Sequential)]
public unsafe struct TfDspSettingsNative
{
    public byte Enabled;
    public byte AutoPreamp;
    private byte _reserved0;
    private byte _reserved1;
    public fixed float GainsDb[10];
    public float PreampDb;
    public float BassBoost;
    public float StereoWidth;
    public float Balance;
}

/// <summary>
/// WASAPI 音频设备原生描述符。
/// </summary>
[StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
public struct TfDeviceDescriptor
{
    [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)]
    public string DeviceId;

    [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)]
    public string FriendlyName;

    public byte IsDefault;
    public byte SupportsExclusive;
    public ushort Reserved;
    public uint MaxSampleRateHz;
    public uint MaxBitDepth;
}

/// <summary>
/// tf-core Rust 句柄安全包装。
/// </summary>
public sealed class SafeTfCoreHandle : SafeHandle
{
    public SafeTfCoreHandle() : base(IntPtr.Zero, ownsHandle: true)
    {
    }

    public SafeTfCoreHandle(IntPtr existingHandle, bool ownsHandle = true)
        : base(IntPtr.Zero, ownsHandle)
    {
        SetHandle(existingHandle);
    }

    public override bool IsInvalid => handle == IntPtr.Zero;

    protected override bool ReleaseHandle()
    {
        if (!IsInvalid && TfCoreNative.IsAvailable)
        {
            TfCoreNative.tf_core_destroy(handle);
        }
        return true;
    }
}

/// <summary>
/// tf-audio-desktop Rust 音频引擎句柄安全包装。
/// </summary>
public sealed class SafeTfAudioHandle : SafeHandle
{
    public SafeTfAudioHandle() : base(IntPtr.Zero, ownsHandle: true)
    {
    }

    public SafeTfAudioHandle(IntPtr existingHandle, bool ownsHandle = true)
        : base(IntPtr.Zero, ownsHandle)
    {
        SetHandle(existingHandle);
    }

    public override bool IsInvalid => handle == IntPtr.Zero;

    protected override bool ReleaseHandle()
    {
        if (!IsInvalid && TfAudioNative.IsAvailable)
        {
            TfAudioNative.tf_audio_desktop_destroy(handle);
        }
        return true;
    }
}

public sealed class SafeTfAudioSourceHandle : SafeHandle
{
    public SafeTfAudioSourceHandle(IntPtr existingHandle) : base(IntPtr.Zero, ownsHandle: true)
    {
        SetHandle(existingHandle);
    }

    public override bool IsInvalid => handle == IntPtr.Zero;

    protected override bool ReleaseHandle()
    {
        TfAudioNative.tf_audio_desktop_destroy_prepared(handle);
        return true;
    }
}

internal sealed class SafeTfLibraryHandle : SafeHandle
{
    public SafeTfLibraryHandle(IntPtr existingHandle) : base(IntPtr.Zero, ownsHandle: true)
    {
        SetHandle(existingHandle);
    }

    public override bool IsInvalid => handle == IntPtr.Zero;

    protected override bool ReleaseHandle()
    {
        TfCoreNative.tf_library_close(handle);
        return true;
    }
}

internal sealed class SafeTfClientQueueHandle : SafeHandle
{
    internal SafeTfClientQueueHandle(IntPtr pointer) : base(IntPtr.Zero, ownsHandle: true) => SetHandle(pointer);

    public override bool IsInvalid => handle == IntPtr.Zero;

    protected override bool ReleaseHandle()
    {
        TfCoreNative.tf_client_queue_close(handle);
        return true;
    }
}

internal sealed class SafeTfLibraryQueueHandle : SafeHandle
{
    public SafeTfLibraryQueueHandle(IntPtr handle) : base(IntPtr.Zero, true) => SetHandle(handle);
    public override bool IsInvalid => handle == IntPtr.Zero;

    protected override bool ReleaseHandle()
    {
        TfCoreNative.tf_library_queue_close(handle);
        return true;
    }
}
