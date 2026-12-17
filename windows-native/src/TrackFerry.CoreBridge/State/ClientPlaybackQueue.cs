using System.Text.Json;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;

namespace TrackFerry.CoreBridge.State;

internal sealed class ClientPlaybackQueue(SafeTfClientQueueHandle handle) : IDisposable
{
    /// <summary>Order 非空表示列表被重排了：新的第 k 首是原来的第 Order[k] 首。</summary>
    internal readonly record struct Change(int Position, int Current, int[] Order);

    internal static ClientPlaybackQueue? Open()
    {
        if (!TfCoreNative.IsAvailable) return null;
        try { return new ClientPlaybackQueue(new SafeTfClientQueueHandle(TfCoreNative.tf_client_queue_open())); }
        catch (EntryPointNotFoundException) { return null; }
    }

    private Change Call(object command)
    {
        var pointer = TfCoreNative.tf_client_queue_call(handle, JsonSerializer.Serialize(command));
        using var result = JsonDocument.Parse(TfCoreNative.ConsumeJsonString(pointer));
        var data = result.RootElement.GetProperty("data");
        var order = data.TryGetProperty("order", out var moved) ? moved.EnumerateArray().Select(at => at.GetInt32()).ToArray() : [];
        return new(data.GetProperty("position").GetInt32(), data.GetProperty("current").GetInt32(), order);
    }

    internal int Reset(IEnumerable<TrackItem> tracks, int index, ulong seed) =>
        Call(new { op = "reset", ids = tracks.Select(track => track.Id), index, seed = unchecked((long)seed) }).Current;

    internal int Select(int index) =>
        Call(new { op = "select", index }).Position;

    internal int Insert(TrackItem track, bool next) =>
        Call(new { op = "insert", id = track.Id, next, unique = false }).Position;

    internal Change Move(int from, int to) =>
        Call(new { op = "move", from, to });

    internal Change Remove(int index) =>
        Call(new { op = "remove", index, keep_one = false });

    internal Change Navigate(PlaybackMode mode, bool previous, bool isManual) =>
        Call(new { op = "navigate", previous, mode = (int)mode, flags = isManual ? 1 : 0 });

    /// <summary>同网页、音箱：随机是把列表真打乱（当前这首排第一），关掉随机回到打乱前的顺序。</summary>
    internal Change Arrange(bool shuffle) =>
        Call(new { op = "arrange", shuffle });

    public void Dispose() => handle.Dispose();
}
