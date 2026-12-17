using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;

namespace TrackFerry.CoreBridge.Lyrics;

/// <summary>
/// LRC 与增强逐字卡拉 OK (`<mm:ss.xx>`) 双语歌词解析器。
/// </summary>
public static partial class LrcParser
{
    private static bool _native = TfCoreNative.IsAvailable;

    [GeneratedRegex(@"\[(\d{1,2}):(\d{2})(?:[\.:](\d{1,3}))?\]", RegexOptions.Compiled)]
    private static partial Regex LineTimeRegex();

    [GeneratedRegex(@"<(\d{1,2}):(\d{2})(?:[\.:](\d{1,3}))?>([^<]*)", RegexOptions.Compiled)]
    private static partial Regex WordTimeRegex();

    [GeneratedRegex(@"^\[offset:([+-]?\d+)\]$", RegexOptions.IgnoreCase | RegexOptions.Compiled)]
    private static partial Regex OffsetTagRegex();

    /// <summary>
    /// 解析原始主歌词 LRC 与可选双语翻译 LRC，合并同时间戳译文并补齐结束时间。
    /// </summary>
    public static LyricDocument Parse(
        string trackId,
        string? rawLrc,
        string? translationLrc = null,
        int userOffsetMs = 0,
        bool isInstrumental = false)
    {
        if (isInstrumental || string.IsNullOrWhiteSpace(rawLrc))
        {
            return new LyricDocument(trackId, true, false, userOffsetMs, Array.Empty<LyricLine>());
        }

        if (_native)
        {
            try { return ParseNative(trackId, rawLrc, translationLrc, userOffsetMs); }
            catch (Exception error) when (error is EntryPointNotFoundException or DllNotFoundException or JsonException or InvalidOperationException or KeyNotFoundException or OverflowException)
            {
                System.Diagnostics.Trace.TraceWarning("tf-core lyrics bridge failed: {0}", error.GetType().Name);
                return new LyricDocument(trackId, true, false, userOffsetMs, Array.Empty<LyricLine>());
            }
        }

        var embeddedOffsetMs = 0;
        var parsedEntries = new List<(TimeSpan Time, string Text, List<(TimeSpan Start, string Word)> Words)>();
        var anyWordTiming = false;

        foreach (var rawLine in rawLrc.Split(['\r', '\n'], StringSplitOptions.RemoveEmptyEntries))
        {
            var trimmed = rawLine.Trim();
            var offsetMatch = OffsetTagRegex().Match(trimmed);
            if (offsetMatch.Success && int.TryParse(offsetMatch.Groups[1].Value, out var parsedOffset))
            {
                embeddedOffsetMs = parsedOffset;
                continue;
            }

            var timeMatches = LineTimeRegex().Matches(trimmed);
            if (timeMatches.Count == 0)
            {
                continue;
            }

            var lastMatch = timeMatches[^1];
            var body = trimmed[(lastMatch.Index + lastMatch.Length)..].Trim();
            if (string.IsNullOrEmpty(body))
            {
                continue;
            }

            // 检测增强逐字标记 <mm:ss.xx>
            var wordMatches = WordTimeRegex().Matches(body);
            var wordList = new List<(TimeSpan Start, string Word)>();
            string plainText;
            if (wordMatches.Count > 0)
            {
                anyWordTiming = true;
                var sb = new System.Text.StringBuilder();
                foreach (Match wm in wordMatches)
                {
                    var wt = ParseTimestamp(wm.Groups[1].Value, wm.Groups[2].Value, wm.Groups[3].Value);
                    var token = wm.Groups[4].Value;
                    if (!string.IsNullOrEmpty(token))
                    {
                        wordList.Add((wt, token));
                        sb.Append(token);
                    }
                }
                plainText = sb.ToString();
            }
            else
            {
                plainText = body;
            }

            foreach (Match tm in timeMatches)
            {
                var lineTime = ParseTimestamp(tm.Groups[1].Value, tm.Groups[2].Value, tm.Groups[3].Value);
                parsedEntries.Add((lineTime, plainText, wordList));
            }
        }

        if (parsedEntries.Count == 0)
        {
            return new LyricDocument(trackId, true, false, userOffsetMs + embeddedOffsetMs, Array.Empty<LyricLine>());
        }

        parsedEntries.Sort((a, b) => a.Time.CompareTo(b.Time));

        // 解析译文映射表（容差 120ms 内视为同句译文）
        var translations = ParseSimpleMap(translationLrc);
        var finalLines = new List<LyricLine>(parsedEntries.Count);

        for (var i = 0; i < parsedEntries.Count; i++)
        {
            var entry = parsedEntries[i];
            var endTime = i + 1 < parsedEntries.Count
                ? parsedEntries[i + 1].Time
                : entry.Time + TimeSpan.FromSeconds(5);

            var words = new List<LyricWord>(entry.Words.Count);
            if (entry.Words.Count > 0)
            {
                for (var w = 0; w < entry.Words.Count; w++)
                {
                    var wStart = entry.Words[w].Start;
                    var wEnd = w + 1 < entry.Words.Count ? entry.Words[w + 1].Start : endTime;
                    if (wEnd <= wStart) wEnd = wStart + TimeSpan.FromMilliseconds(220);
                    words.Add(new LyricWord(wStart, wEnd, entry.Words[w].Word));
                }
            }

            var translation = FindClosestTranslation(translations, entry.Time);
            finalLines.Add(new LyricLine(entry.Time, endTime, entry.Text, translation, words));
        }

        return new LyricDocument(trackId, false, anyWordTiming, embeddedOffsetMs + userOffsetMs, finalLines);
    }

    private static LyricDocument ParseNative(string trackId, string rawLrc, string? translation, int userOffset)
    {
        var request = new { id = trackId, lrc = rawLrc, translation, user_offset = userOffset };
        var pointer = TfCoreNative.tf_lyrics_parse(JsonSerializer.Serialize(request));
        using var result = JsonDocument.Parse(TfCoreNative.ConsumeJsonString(pointer));
        var data = result.RootElement.GetProperty("data");
        var lines = data.GetProperty("lines").EnumerateArray().Select(line =>
        {
            var words = line.GetProperty("words").EnumerateArray().Select(word => new LyricWord(
                TimeSpan.FromMilliseconds(word.GetProperty("start_ms").GetInt64()),
                TimeSpan.FromMilliseconds(word.GetProperty("end_ms").GetInt64()),
                word.GetProperty("text").GetString() ?? "")).ToArray();
            return new LyricLine(
                TimeSpan.FromMilliseconds(line.GetProperty("start_ms").GetInt64()),
                TimeSpan.FromMilliseconds(line.GetProperty("end_ms").GetInt64()),
                line.GetProperty("text").GetString() ?? "",
                line.GetProperty("translation").GetString(),
                words);
        }).ToList();
        foreach (var line in data.GetProperty("plain_lines").EnumerateArray())
            lines.Add(new LyricLine(TimeSpan.FromMilliseconds(-1), TimeSpan.FromMilliseconds(-1),
                line.GetString() ?? "", null, Array.Empty<LyricWord>()));
        return new LyricDocument(trackId, data.GetProperty("is_instrumental").GetBoolean(),
            data.GetProperty("is_word_timed").GetBoolean(),
            (int)Math.Clamp(data.GetProperty("offset_ms").GetInt64(), int.MinValue, int.MaxValue), lines);
    }

    /// <summary>
    /// 根据当前播放时刻与偏移量二分查找当前激活的歌词行索引（-1 表示尚未开始）。
    /// </summary>
    public static int FindActiveLineIndex(LyricDocument doc, TimeSpan position)
    {
        if (doc.Lines.Count == 0 || doc.Lines[0].StartTime < TimeSpan.Zero) return -1;

        var adjusted = position + TimeSpan.FromMilliseconds(doc.OffsetMs);
        if (adjusted < doc.Lines[0].StartTime) return -1;

        var lo = 0;
        var hi = doc.Lines.Count - 1;
        var result = 0;

        while (lo <= hi)
        {
            var mid = lo + ((hi - lo) / 2);
            if (doc.Lines[mid].StartTime <= adjusted)
            {
                result = mid;
                lo = mid + 1;
            }
            else
            {
                hi = mid - 1;
            }
        }
        return result;
    }

    /// <summary>
    /// 计算指定行在当前播放时刻的逐字卡拉 OK 染色进度（0.0 ~ 1.0）。
    /// </summary>
    public static double ComputeLineProgress(LyricLine line, TimeSpan position, int offsetMs)
    {
        var adjusted = position + TimeSpan.FromMilliseconds(offsetMs);
        if (adjusted <= line.StartTime) return 0.0;
        if (adjusted >= line.EndTime) return 1.0;

        if (line.Words.Count > 0 && line.Text.Length > 0)
        {
            var totalChars = line.Text.Length;
            var consumedChars = 0.0;
            foreach (var w in line.Words)
            {
                if (adjusted >= w.EndTime)
                {
                    consumedChars += w.Text.Length;
                }
                else if (adjusted > w.StartTime)
                {
                    var span = Math.Max(0.05, (w.EndTime - w.StartTime).TotalSeconds);
                    var frac = Math.Clamp((adjusted - w.StartTime).TotalSeconds / span, 0.0, 1.0);
                    consumedChars += w.Text.Length * frac;
                    break;
                }
                else
                {
                    break;
                }
            }
            return Math.Clamp(consumedChars / totalChars, 0.0, 1.0);
        }

        var lineSpan = Math.Max(0.1, (line.EndTime - line.StartTime).TotalSeconds);
        return Math.Clamp((adjusted - line.StartTime).TotalSeconds / lineSpan, 0.0, 1.0);
    }

    private static List<(TimeSpan Time, string Text)> ParseSimpleMap(string? lrc)
    {
        var result = new List<(TimeSpan, string)>();
        if (string.IsNullOrWhiteSpace(lrc)) return result;

        foreach (var rawLine in lrc.Split(['\r', '\n'], StringSplitOptions.RemoveEmptyEntries))
        {
            var trimmed = rawLine.Trim();
            var matches = LineTimeRegex().Matches(trimmed);
            if (matches.Count == 0) continue;
            var last = matches[^1];
            var text = trimmed[(last.Index + last.Length)..].Trim();
            if (string.IsNullOrEmpty(text)) continue;

            foreach (Match m in matches)
            {
                result.Add((ParseTimestamp(m.Groups[1].Value, m.Groups[2].Value, m.Groups[3].Value), text));
            }
        }
        return result;
    }

    private static string? FindClosestTranslation(List<(TimeSpan Time, string Text)> map, TimeSpan target)
    {
        string? best = null;
        var bestDiff = 150.0;
        foreach (var item in map)
        {
            var diff = Math.Abs((item.Time - target).TotalMilliseconds);
            if (diff <= bestDiff)
            {
                bestDiff = diff;
                best = item.Text;
            }
        }
        return best;
    }

    private static TimeSpan ParseTimestamp(string minStr, string secStr, string fracStr)
    {
        var min = int.Parse(minStr, CultureInfo.InvariantCulture);
        var sec = int.Parse(secStr, CultureInfo.InvariantCulture);
        var ms = 0;
        if (!string.IsNullOrEmpty(fracStr))
        {
            ms = fracStr.Length switch
            {
                1 => int.Parse(fracStr, CultureInfo.InvariantCulture) * 100,
                2 => int.Parse(fracStr, CultureInfo.InvariantCulture) * 10,
                _ => int.Parse(fracStr[..3], CultureInfo.InvariantCulture),
            };
        }
        return new TimeSpan(0, 0, min, sec, ms);
    }
}
