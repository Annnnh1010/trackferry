using System.Text.Json;
using System.Diagnostics;

namespace TrackFerry.CoreBridge.Native;

internal static class ClientPolicy
{
    private static bool _available = TfCoreNative.IsAvailable;

    public static bool CheckContract() => Query("""{"op":"contract"}""") is { } data && data.TryGetInt32(out var version) && version == 4;

    internal static JsonElement? Experience(bool confirmed, bool known, JsonElement root)
    {
        var present = root.TryGetProperty("experience", out var value);
        return Call(new { op = "experience", confirmed, known, present, value = present ? value : (JsonElement?)null });
    }

    internal static (int Changed, int Queued, string Error) WriteOutcome(JsonElement response, IReadOnlyList<string>? expected = null)
    {
        if (response.ValueKind != JsonValueKind.Object || !response.TryGetProperty("targets", out var targets)
            || Call(new { op = "write_outcome", targets, expected }) is not { } result)
            return (0, 0, "未收到完整写入结果");
        return (result.GetProperty("changed").GetInt32(), result.GetProperty("queued").GetInt32(),
            result.GetProperty("error").GetString() ?? "");
    }

    private static JsonElement? Call(object request) => Query(JsonSerializer.Serialize(request));

    internal static JsonElement? QueueInsert(bool tv, bool next, string id, string title, string artist) =>
        Call(new { op = "queue_insert", tv, next, id, title, artist });

    internal static JsonElement? PlaylistProgress(string id, TimeSpan position, long sessionMs, long sampledMs, bool finished) =>
        Call(new { op = "playlist_progress", id, position_ms = (long)position.TotalMilliseconds, session_ms = sessionMs, sampled_ms = sampledMs, finished });

    internal static JsonElement? Query(string request)
    {
        if (!_available) return null;
        try
        {
            var pointer = TfCoreNative.tf_client_policy(request);
            using var result = JsonDocument.Parse(TfCoreNative.ConsumeJsonString(pointer));
            if (result.RootElement.TryGetProperty("data", out var value)) return value.Clone();
            Trace.TraceWarning("tf-core policy rejected a request.");
            return null;
        }
        catch (Exception error) when (error is JsonException or DllNotFoundException or BadImageFormatException or InvalidOperationException)
        {
            Trace.TraceWarning("tf-core policy bridge failed: {0}", error.GetType().Name);
            return null;
        }
        catch (EntryPointNotFoundException)
        {
            _available = false;
            return null;
        }
    }

    internal static (bool Lan, bool Wan) Route(bool lan, bool wan, bool forceWan)
    {
        var data = Call(new { op = "route", platform = "windows", lan, wan, local_network = false, force_wan = forceWan });
        return data is { } plan
            ? (plan.GetProperty("lan").GetBoolean(), plan.GetProperty("wan").GetBoolean())
            : !TfCoreNative.IsAvailable ? (lan && !forceWan, wan) : (false, false);
    }

    internal static bool MatchesServer(string? expected, string? actual) =>
        Call(new { op = "identity", expected = expected ?? "", actual = actual ?? "" })?.GetBoolean()
        ?? (!TfCoreNative.IsAvailable && !string.IsNullOrWhiteSpace(actual) &&
            (string.IsNullOrWhiteSpace(expected) || string.Equals(expected, actual, StringComparison.Ordinal)));

    internal static bool AlarmAccess(bool all, IReadOnlyList<string> devices, string? device) =>
        Call(new { op = "alarm", all, devices, device })?.GetBoolean()
        ?? (all || (device is null ? devices.Count > 0 : devices.Contains(device, StringComparer.Ordinal)));

    internal static bool PlaylistAccess(bool? canManage) =>
        Call(new { op = "playlist", can_manage = canManage })?.GetBoolean() ?? (canManage ?? true);

    internal static string? Quality(bool weak, string? requested, string? manual, string route, string lan, string wan) =>
        Call(new { op = "quality", weak, requested, manual, route, lan, wan })?.GetString();

    internal static string SourceName(string source, string? origin, string? label) =>
        Call(new { op = "source", source, origin, label })?.GetString() ?? source;

    internal static bool IsOrigin(string origin) =>
        Call(new { op = "origin", origin })?.GetBoolean() == true;

    internal static int LibraryRetryDelay(int attempts) =>
        Call(new { op = "library_retry", failed_attempts = attempts })?.GetInt32()
        ?? (!TfCoreNative.IsAvailable && attempts < 3 ? 250 * attempts : -1);
}
