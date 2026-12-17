using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using TrackFerry.CoreBridge.Models;

namespace TrackFerry.CoreBridge.State;

public sealed record HeardTrack(string Id, string Title, string Artist, string Album, string Source, long Duration, string? Cover, DateTimeOffset Time)
{
    public TrackItem Track(string? server)
    {
        var artwork = !string.IsNullOrWhiteSpace(server) && Cover?.StartsWith("/api/client/v1/cover/", StringComparison.Ordinal) == true
            ? server.TrimEnd('/') + Cover : null;
        return new TrackItem(Id, Title, "", Artist, "", Album, TimeSpan.FromMilliseconds(Duration),
            "", 0, 0, 0, artwork, 0, 0, false, false, false, Source, "");
    }
}

public sealed class ListeningHistory(string directory)
{
    private readonly SemaphoreSlim _disk = new(1);
    private string? _file;
    private long _revision;
    public IReadOnlyList<HeardTrack> Items { get; private set; } = [];
    public event Action? Changed;

    public void Bind(ClientMeInfo account)
    {
        var path = account.IsLocalPlayer && account.User.Id > 0 && !string.IsNullOrWhiteSpace(account.ServerId)
            ? Path.Combine(directory, Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes($"{account.ServerId}:{account.User.Id}"))) + ".json")
            : null;
        if (_file == path) return;
        _file = path;
        _revision++;
        Items = [];
        if (path != null)
        {
            try
            {
                if (File.Exists(path)) Items = (JsonSerializer.Deserialize<HeardTrack[]>(File.ReadAllBytes(path)) ?? [])
                    .Where(entry => entry != null && ValidId(entry.Id) && entry.Duration >= 0 && entry.Duration <= TimeSpan.FromDays(1).TotalMilliseconds)
                    .Take(200).ToArray();
            }
            catch (Exception error) when (error is IOException or JsonException or UnauthorizedAccessException) { }
        }
        Changed?.Invoke();
    }

    private static bool ValidId(string? id) => !string.IsNullOrWhiteSpace(id) &&
        !id.Contains("://") && !id.Contains('?') && !id.StartsWith("remote-", StringComparison.Ordinal);

    public Task AddAsync(TrackItem track, DateTimeOffset time)
    {
        if (_file == null || track.IsMissing || !ValidId(track.Id)) return Task.CompletedTask;
        var path = Uri.TryCreate(track.CoverUri, UriKind.Absolute, out var address) ? address.AbsolutePath : track.CoverUri?.Split('?', '#')[0];
        var start = path?.IndexOf("/api/client/v1/cover/", StringComparison.Ordinal) ?? -1;
        var entry = new HeardTrack(track.Id, track.Title, track.ArtistName, track.AlbumTitle, track.SourceTag,
            (long)track.Duration.TotalMilliseconds, start >= 0 ? path![start..] : null, time);
        return ReplaceAsync([entry, .. Items.Skip(Items.FirstOrDefault()?.Id == entry.Id ? 1 : 0).Take(199)]);
    }

    public Task ClearAsync() => ReplaceAsync([]);

    private async Task ReplaceAsync(HeardTrack[] entries)
    {
        if (_file is not { } file) return;
        var revision = ++_revision;
        Items = entries;
        Changed?.Invoke();
        await _disk.WaitAsync().ConfigureAwait(false);
        try
        {
            if (revision != Volatile.Read(ref _revision) && _file == file) return;
            Directory.CreateDirectory(directory);
            await File.WriteAllBytesAsync(file + ".new", JsonSerializer.SerializeToUtf8Bytes(entries)).ConfigureAwait(false);
            File.Move(file + ".new", file, true);
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            Diagnostics.DiagLog.W("最近播放", "保存播放记录失败", error);
        }
        finally { _disk.Release(); }
    }
}
