using System.Text;
using System.Text.RegularExpressions;

namespace TrackFerry.CoreBridge.Diagnostics;

public enum DiagLevel { Info, Warn, Error, Crash }

public sealed record DiagEntry(DateTimeOffset Time, DiagLevel Level, string Tag, string Message)
{
    public string LevelLabel => Level switch
    {
        DiagLevel.Warn => "警告",
        DiagLevel.Error => "错误",
        DiagLevel.Crash => "闪退",
        _ => "信息",
    };

    public string TimeText => Time.ToString("MM-dd HH:mm:ss");

    public override string ToString() => $"{Time:yyyy-MM-dd HH:mm:ss.fff} [{LevelLabel}] {Tag}: {Message}";
}

/// <summary>
/// 应用内诊断日志（和安卓端一致）：内存里留最近 400 条，同时写到
/// %LOCALAPPDATA%\TrackFerry\diag\log.txt（超过 512KB 轮换一次）；未处理异常另存 crash.txt，
/// 下次启动在「诊断日志」页里能看到。写入前统一脱敏，不记 token、密码、Cookie。
/// </summary>
public static class DiagLog
{
    private const int MaxEntries = 400;
    private const long MaxFileBytes = 512 * 1024;
    private static readonly object Gate = new();
    private static readonly LinkedList<DiagEntry> Entries = new();
    private static string? _dir;

    /// <summary>有新条目或被清空时触发（可能在任意线程）。</summary>
    public static event EventHandler? Changed;

    public static string? Directory => _dir;

    public static void Init(string directory)
    {
        try
        {
            System.IO.Directory.CreateDirectory(directory);
            _dir = directory;
            I("启动", $"TrackFerry Windows · {Environment.OSVersion.VersionString} · .NET {Environment.Version}");
        }
        catch
        {
            _dir = null;
        }
    }

    public static void I(string tag, string message) => Add(DiagLevel.Info, tag, message, null);
    public static void W(string tag, string message, Exception? ex = null) => Add(DiagLevel.Warn, tag, message, ex);
    public static void E(string tag, string message, Exception? ex = null) => Add(DiagLevel.Error, tag, message, ex);

    /// <summary>未处理异常：既进日志，也单独落盘 crash.txt（同步写，进程可能马上退出）。</summary>
    public static void Crash(string stage, Exception? ex)
    {
        Add(DiagLevel.Crash, stage, ex?.GetType().Name ?? "未知异常", ex);
        try
        {
            if (_dir is null) return;
            var text = $"{DateTimeOffset.Now:yyyy-MM-dd HH:mm:ss} [{stage}]\n{Redact(ex?.ToString() ?? "(无异常对象)")}\n";
            File.WriteAllText(Path.Combine(_dir, "crash.txt"), text, Encoding.UTF8);
        }
        catch { }
    }

    public static IReadOnlyList<DiagEntry> Snapshot()
    {
        lock (Gate) return Entries.ToList();
    }

    /// <summary>上次闪退记录（crash.txt），没有返回 null。</summary>
    public static string? LastCrash()
    {
        try
        {
            if (_dir is null) return null;
            var p = Path.Combine(_dir, "crash.txt");
            return File.Exists(p) ? File.ReadAllText(p) : null;
        }
        catch
        {
            return null;
        }
    }

    public static void Clear()
    {
        lock (Gate) Entries.Clear();
        try
        {
            if (_dir is not null)
            {
                foreach (var n in new[] { "log.txt", "log.1.txt", "crash.txt" })
                {
                    var p = Path.Combine(_dir, n);
                    if (File.Exists(p)) File.Delete(p);
                }
            }
        }
        catch { }
        Changed?.Invoke(null, EventArgs.Empty);
    }

    /// <summary>导出全文：附加信息 + 上次闪退 + 日志文件（含本次之前的记录），已脱敏。</summary>
    public static string ExportText(IEnumerable<KeyValuePair<string, string>>? extra = null)
    {
        var sb = new StringBuilder();
        sb.AppendLine("TrackFerry Windows 诊断日志");
        sb.AppendLine($"导出时间：{DateTimeOffset.Now:yyyy-MM-dd HH:mm:ss}");
        sb.AppendLine($"系统：{Environment.OSVersion.VersionString} · {(Environment.Is64BitProcess ? "x64" : "x86")} · .NET {Environment.Version}");
        if (extra is not null)
        {
            foreach (var kv in extra) sb.AppendLine($"{kv.Key}：{Redact(kv.Value)}");
        }
        var crash = LastCrash();
        if (!string.IsNullOrWhiteSpace(crash))
        {
            sb.AppendLine().AppendLine("—— 上次闪退 ——").AppendLine(crash.TrimEnd());
        }
        sb.AppendLine().AppendLine("—— 日志 ——");
        var fileText = ReadLogFiles();
        if (!string.IsNullOrEmpty(fileText))
        {
            sb.Append(fileText);
        }
        else
        {
            foreach (var e in Snapshot()) sb.AppendLine(e.ToString());
        }
        return sb.ToString();
    }

    private static readonly Regex[] Secrets =
    {
        new(@"(?i)(bearer\s+)[A-Za-z0-9\-\._~\+/=]+", RegexOptions.Compiled),
        new(@"(?i)((?:access_?token|refresh_?token|token|password|passwd|pwd|secret|api_?key|cookie|session|sig|signature)\s*[=:]\s*""?)[^\s&""',;]+", RegexOptions.Compiled),
    };

    /// <summary>抹掉 token、密码、Cookie 之类的值，只留键名。</summary>
    public static string Redact(string text)
    {
        if (string.IsNullOrEmpty(text)) return text;
        var s = text;
        foreach (var re in Secrets) s = re.Replace(s, m => m.Groups[1].Value + "***");
        return s;
    }

    private static void Add(DiagLevel level, string tag, string message, Exception? ex)
    {
        var msg = ex is null ? message : $"{message} · {ex.GetType().Name}: {ex.Message}";
        var entry = new DiagEntry(DateTimeOffset.Now, level, tag, Redact(msg));
        lock (Gate)
        {
            Entries.AddLast(entry);
            while (Entries.Count > MaxEntries) Entries.RemoveFirst();
            AppendToFile(entry, level >= DiagLevel.Error && ex is not null ? Redact(ex.ToString()) : null);
        }
        try { Changed?.Invoke(null, EventArgs.Empty); } catch { }
    }

    // 调用方已持锁
    private static void AppendToFile(DiagEntry entry, string? stack)
    {
        if (_dir is null) return;
        try
        {
            var path = Path.Combine(_dir, "log.txt");
            var fi = new FileInfo(path);
            if (fi.Exists && fi.Length > MaxFileBytes)
            {
                File.Move(path, Path.Combine(_dir, "log.1.txt"), overwrite: true);
            }
            var line = entry + "\n";
            if (stack is not null) line += "    " + stack.Replace("\n", "\n    ") + "\n";
            File.AppendAllText(path, line, Encoding.UTF8);
        }
        catch { }
    }

    private static string ReadLogFiles()
    {
        if (_dir is null) return string.Empty;
        lock (Gate)
        {
            var sb = new StringBuilder();
            foreach (var n in new[] { "log.1.txt", "log.txt" })
            {
                try
                {
                    var p = Path.Combine(_dir, n);
                    if (File.Exists(p)) sb.Append(File.ReadAllText(p));
                }
                catch { }
            }
            return sb.ToString();
        }
    }
}
