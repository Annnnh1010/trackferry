using System.Reflection;
using System.Runtime.InteropServices;
using System.Text.Json;
using System.Text.Json.Nodes;
using TrackFerry.CoreBridge.Lyrics;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;
using TrackFerry.CoreBridge.State;

if (args.Length != 2) throw new ArgumentException("需要指定 tf-core 动态库和共享测试目录");
var library = NativeLibrary.Load(Path.GetFullPath(args[0]));
NativeLibrary.SetDllImportResolver(typeof(TfCoreNative).Assembly, (name, _, _) => name == "tf_core" ? library : IntPtr.Zero);
var imports = typeof(TfCoreNative).GetMethods(BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic)
    .Where(method => method.GetCustomAttribute<DllImportAttribute>() != null).ToArray();
foreach (var import in imports) NativeLibrary.GetExport(library, import.Name);
if (!TfCoreNative.HasCompatiblePolicyContract) throw new InvalidOperationException("tf-core 未加载或版本不匹配");

var count = 0;
var directory = Directory.CreateTempSubdirectory("tf-contract-");
try
{
    using var queue = new SafeTfClientQueueHandle(TfCoreNative.tf_client_queue_open());
    using var mirror = new SafeTfLibraryHandle(TfCoreNative.tf_library_open(Path.Combine(directory.FullName, "曲库.sqlite3")));
    if (queue.IsInvalid || mirror.IsInvalid) throw new InvalidOperationException("无法创建原生句柄");
    foreach (var suite in new[] { "policy_cases", "queue", "mirror" })
    {
        var cases = JsonNode.Parse(File.ReadAllText(Path.Combine(args[1], suite + ".json")))!.AsArray();
        if (cases.Count == 0) throw new InvalidDataException(suite);
        foreach (var test in cases)
        {
            var input = test!["request"]!.ToJsonString();
            var pointer = suite switch
            {
                "policy_cases" => TfCoreNative.tf_client_policy(input),
                "queue" => TfCoreNative.tf_client_queue_call(queue, input),
                _ => TfCoreNative.tf_library_call(mirror, input)
            };
            var result = JsonNode.Parse(TfCoreNative.ConsumeJsonString(pointer))!.AsObject();
            var error = test["error"]?.GetValue<bool>() == true;
            if (result["ok"]?.GetValue<bool>() != !error ||
                (error ? string.IsNullOrEmpty(result["error"]?.GetValue<string>()) || result.ContainsKey("data")
                       : !result.ContainsKey("data") || !Matches(test["expected"], result["data"], suite == "mirror")))
                throw new InvalidDataException($"{suite}/{test["name"]} 收到 {result}");
            count++;
        }
    }
    foreach (var line in File.ReadLines(Path.Combine(args[1], "lyrics.tsv")))
    {
        var fields = line.Split('\t');
        var lyrics = LrcParser.Parse("id", fields[0].Replace("\\n", "\n"));
        var first = lyrics.Lines.First();
        var text = string.Join("\n", new[] { first.Text, first.Translation }.Where(value => !string.IsNullOrEmpty(value)));
        if ((long)first.StartTime.TotalMilliseconds - lyrics.OffsetMs != long.Parse(fields[1]) || text != fields[2].Replace("\\n", "\n"))
            throw new InvalidDataException("歌词时间或内容不符 " + line);
        count++;
    }
    foreach (var line in File.ReadLines(Path.Combine(args[1], "playback.tsv")))
    {
        var fields = line.Split('\t');
        var mode = fields[0] switch
        {
            "order" => PlaybackMode.Sequential, "one" => PlaybackMode.RepeatOne,
            "loop" => PlaybackMode.RepeatAll, "shuffle" => PlaybackMode.Shuffle,
            _ => throw new InvalidDataException(line)
        };
        var size = int.Parse(fields[1]);
        var index = int.Parse(fields[2]);
        var manual = fields[3] == "manual";
        var expected = int.Parse(fields[4]);
        using var clientQueue = ClientPlaybackQueue.Open() ?? throw new InvalidOperationException("缺少队列");
        var tracks = Enumerable.Range(1, size).Select(id => new TrackItem(id.ToString(), "", "", "", "", "", TimeSpan.Zero,
            "", 0, 0, 0, null, 0, 0, false, false, false, "", ""));
        clientQueue.Reset(tracks, index, 1);
        if (clientQueue.Navigate(mode, false, manual).Position != expected || QueueRules.Next(size, index, mode, manual, 1) != expected)
            throw new InvalidDataException("队列结果不符 " + line);
        count++;
    }
    if (ClientPolicy.MatchesServer("", "") || ClientPolicy.SourceName("kuwo", null, null) != "酷我" ||
        ClientPolicy.Quality(false, null, null, "wan", "original", "320") != "320" ||
        ClientPolicy.PlaylistAccess(false) || ClientPolicy.AlarmAccess(false, ["one"], "two") ||
        ClientPolicy.PlaylistProgress("online:demo:1", TimeSpan.Zero, 10, 11, true)?.GetProperty("online").GetString() != "demo:1")
        throw new InvalidDataException("Windows 生产策略封装返回错误");
}
finally
{
    directory.Delete(true);
}
Console.WriteLine($"tf-core P/Invoke 验证通过，{imports.Length} 个导出，{count} 个共享用例");

static bool Matches(JsonNode? expected, JsonNode? actual, bool subset)
{
    if (subset && expected is JsonObject fields && actual is JsonObject row)
        return fields.All(pair => row.ContainsKey(pair.Key) && Matches(pair.Value, row[pair.Key], true));
    if (subset && expected is JsonArray list && actual is JsonArray rows)
        return list.Count == rows.Count && list.Select((item, index) => Matches(item, rows[index], true)).All(ok => ok);
    return JsonNode.DeepEquals(expected, actual);
}
