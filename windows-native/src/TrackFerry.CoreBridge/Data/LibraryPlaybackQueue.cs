using System.Text.Json;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;

namespace TrackFerry.CoreBridge.Data;

internal sealed class LibraryPlaybackQueue(
    SafeTfLibraryQueueHandle handle, Func<JsonElement, TrackItem> parse, Func<bool> isCurrent) : IDisposable
{
    internal sealed record Page(int Count, int Offset, IReadOnlyList<TrackItem?> Rows);
    internal sealed record Selection(int Index, Page Page, TrackItem Track);

    private JsonElement Call(object operation)
    {
        if (!isCurrent()) throw new InvalidDataException("曲库队列所属的服务端已切换");
        var pointer = TfCoreNative.tf_library_queue_call(handle, JsonSerializer.Serialize(operation));
        using var result = JsonDocument.Parse(TfCoreNative.ConsumeJsonString(pointer));
        if (result.RootElement.GetProperty("ok").GetBoolean() && result.RootElement.TryGetProperty("data", out var data))
            return data.Clone();
        throw new InvalidDataException(result.RootElement.TryGetProperty("error", out var fault)
            ? fault.GetString() : "本地曲库队列操作失败");
    }

    internal Page Read(int offset, int limit) => ParsePage(Call(new { op = "page", offset, limit }));

    internal Selection? Select(int index, int pageSize, int step, bool wrap, ulong? shuffleSeed)
    {
        var data = Call(new { op = "select", index, page_size = pageSize, step, wrap, shuffle_seed = shuffleSeed });
        if (data.ValueKind == JsonValueKind.Null) return null;
        var absolute = data.GetProperty("index").GetInt32();
        var page = ParsePage(data.GetProperty("page"));
        return page.Rows[absolute - page.Offset] is { } track ? new Selection(absolute, page, track) : null;
    }

    private Page ParsePage(JsonElement data)
    {
        var rows = data.GetProperty("rows").EnumerateArray().Select(row =>
            row.ValueKind == JsonValueKind.Null ? null :
            row.TryGetProperty("client", out var client) ? client.Deserialize<TrackItem>() : parse(row)).ToArray();
        return new Page(data.GetProperty("count").GetInt32(), data.GetProperty("offset").GetInt32(), rows);
    }

    internal int Insert(int index, TrackItem track) =>
        Call(new { op = "insert", index, track = new { client = track } }).GetInt32();

    internal int Move(int from, int to) => Call(new { op = "move", from, to }).GetInt32();

    internal int Remove(int index) => Call(new { op = "remove", index }).GetInt32();

    /// <summary>随机打开：index 这首排第一、其余真打乱（index 为 -1 时全部打乱）；关掉：回到打乱前的顺序。回 index 这首的新位置。</summary>
    internal int Arrange(int index, bool shuffle) => Call(new { op = "arrange", index, shuffle }).GetInt32();

    internal void SaveOrder(string path) => Call(new { op = "save", path });

    public void Dispose() => handle.Dispose();
}
