using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using TrackFerry.CoreBridge.Models;
using TrackFerry.CoreBridge.Native;

namespace TrackFerry.CoreBridge.Data;

public sealed partial class CoreMusicRepository
{
    public sealed record TrackPage(IReadOnlyList<TrackItem> Rows, JsonElement? Next, bool Reset = false);
    public sealed record CatalogPage<T>(IReadOnlyList<T> Rows, JsonElement? Next, bool Reset = false);
    private readonly Dictionary<string, SafeTfLibraryHandle?> _mirrors = new(StringComparer.OrdinalIgnoreCase);
    private int _mirrorTrackCount;
    private int CachedLibraryCount => Math.Max(_cachedTracks.Count, Volatile.Read(ref _mirrorTrackCount));

    private SafeTfLibraryHandle? OpenMirror(string serverKey)
    {
        if (!HasNativeCore) return null;
        lock (_mirrors)
        {
            if (_disposed) return null;
            if (_mirrors.TryGetValue(serverKey, out var current)) return current;
            try
            {
                Directory.CreateDirectory(_dataDirectory);
                var handle = new SafeTfLibraryHandle(TfCoreNative.tf_library_open(MirrorPath(serverKey)));
                if (!handle.IsInvalid)
                {
                    _mirrors[serverKey] = handle;
                    return handle;
                }
                handle.Dispose();
            }
            catch (EntryPointNotFoundException) { }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
            _mirrors[serverKey] = null;
            return null;
        }
    }

    private string MirrorPath(string serverKey)
    {
        var key = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(serverKey.ToLowerInvariant())));
        return Path.Combine(_dataDirectory, $"library-{key}.sqlite3");
    }

    internal async Task<LibraryPlaybackQueue?> OpenLibraryPlaybackQueueAsync(CancellationToken ct, string? savedOrder = null)
    {
        await EnsureLibrarySyncedAsync(ct).ConfigureAwait(false);
        var key = CurrentServerKey();
        if (OpenMirror(key) is null) return null;
        return await Task.Run(() =>
        {
            try
            {
                var database = MirrorPath(key);
                var pointer = savedOrder is null
                    ? TfCoreNative.tf_library_queue_open(database)
                    : TfCoreNative.tf_library_queue_restore(database, savedOrder);
                var handle = new SafeTfLibraryQueueHandle(pointer);
                if (!handle.IsInvalid && key == CurrentServerKey())
                    return new LibraryPlaybackQueue(handle, ParseClientTrack, () => key == CurrentServerKey());
                handle.Dispose();
                return null;
            }
            catch (EntryPointNotFoundException) { return null; }
        }, ct).ConfigureAwait(false);
    }

    private void CloseMirrors()
    {
        lock (_mirrors)
        {
            foreach (var mirror in _mirrors.Values) mirror?.Dispose();
            _mirrors.Clear();
        }
    }

    private static JsonElement MirrorCall(SafeTfLibraryHandle mirror, object command)
    {
        var raw = TfCoreNative.ConsumeJsonString(TfCoreNative.tf_library_call(mirror, JsonSerializer.Serialize(command)));
        using var doc = JsonDocument.Parse(raw);
        if (GetBool(doc.RootElement, "ok") && doc.RootElement.TryGetProperty("data", out var data))
            return data.Clone();
        throw new InvalidDataException(GetStr(doc.RootElement, "error") ?? "曲库 SQLite 操作失败");
    }

    private void LoadMirrorMetadata(SafeTfLibraryHandle mirror, string serverKey)
    {
        try
        {
            var stats = MirrorCall(mirror, new { op = "stats" });
            if (GetInt(stats, "track_count") == 0 && GetLong(stats, "version") == 0 &&
                File.Exists(LibrarySnapshotPath))
            {
                LibrarySnapshotDto? snapshot;
                using (var input = File.OpenRead(LibrarySnapshotPath))
                    snapshot = JsonSerializer.Deserialize<LibrarySnapshotDto>(input);
                if (snapshot is { Tracks.Count: > 0 } &&
                    string.Equals(snapshot.ServerKey, serverKey, StringComparison.OrdinalIgnoreCase))
                {
                    stats = ImportLegacyMirror(mirror, snapshot);
                    File.Delete(LibrarySnapshotPath);
                }
            }
            PublishMirrorMetadata(stats, serverKey);
        }
        catch (Exception error) when (error is IOException or JsonException or ObjectDisposedException) { }
    }

    private static JsonElement ImportLegacyMirror(SafeTfLibraryHandle mirror, LibrarySnapshotDto snapshot)
    {
        MirrorCall(mirror, new { op = "begin", force = true });
        try
        {
            const int size = 500;
            for (var offset = 0; offset < snapshot.Tracks.Count; offset += size)
            {
                var tracks = snapshot.Tracks.Skip(offset).Take(size).Select(track => new
                {
                    id = track.Id, title = track.Title, artist = track.ArtistName,
                    album = track.AlbumTitle, album_id = track.AlbumId,
                    duration_ms = (long)track.Duration.TotalMilliseconds,
                    format = track.Format, sample_rate = track.SampleRateHz, bits = track.BitDepth,
                    bitrate_kbps = track.BitrateKbps, cover = track.CoverUri,
                    favorite = track.IsFavorite, track_no = track.TrackNumber,
                });
                var albums = offset == 0 ? snapshot.Albums : new List<AlbumItem>();
                var artists = offset == 0 ? snapshot.Artists : new List<ArtistItem>();
                MirrorCall(mirror, new
                {
                    op = "apply",
                    page = new
                    {
                        version = snapshot.Version, full_sync = true,
                        has_more = offset + size < snapshot.Tracks.Count,
                        next_cursor = offset + size,
                        catalog_tag = offset == 0 ? snapshot.CatalogTag : "",
                        tracks,
                        albums = albums.Select(album => new
                        {
                            id = album.Id, name = album.Title, artist = album.ArtistName,
                            year = album.Year, cover = album.CoverUri,
                        }),
                        artists = artists.Select(artist => new
                        {
                            name = artist.Name, cover = artist.AvatarUri,
                        }),
                    },
                });
            }
            return MirrorCall(mirror, new { op = "commit" });
        }
        finally
        {
            MirrorCall(mirror, new { op = "abort" });
        }
    }

    private void PublishMirrorMetadata(JsonElement stats, string serverKey)
    {
        if (!string.Equals(CurrentServerKey(), serverKey, StringComparison.OrdinalIgnoreCase)) return;
        _syncVersion = GetLong(stats, "version");
        _catalogTag = GetStr(stats, "catalog_tag") ?? string.Empty;
        Volatile.Write(ref _mirrorTrackCount, GetInt(stats, "track_count"));
    }

    private async Task<bool> SyncMirrorAsync(
        SafeTfLibraryHandle mirror, string serverKey, bool force, bool allowStale, CancellationToken ct)
    {
        if (!force && CachedLibraryCount > 0)
        {
            if (DateTimeOffset.UtcNow - _lastSyncAt < TimeSpan.FromSeconds(45)) return true;
            if (allowStale)
            {
                StartBackgroundSync();
                return true;
            }
        }

        await _syncGate.WaitAsync(ct).ConfigureAwait(false);
        var begun = false;
        try
        {
            if (serverKey != CurrentServerKey()) return false;
            if (!force && CachedLibraryCount > 0 && DateTimeOffset.UtcNow - _lastSyncAt < TimeSpan.FromSeconds(45))
                return true;

            var request = MirrorCall(mirror, new { op = "begin", force });
            begun = true;
            while (request.ValueKind == JsonValueKind.Object)
            {
                var since = GetLong(request, "since");
                var cursor = GetLong(request, "cursor");
                var tag = Uri.EscapeDataString(GetStr(request, "catalog_tag") ?? "");
                var path = $"/api/client/v1/library/sync?since={since}&limit=1000&cursor={cursor}&catalog={tag}";
                JsonDocument? result = null;
                for (var attempt = 1; result is null; attempt++)
                {
                    if (serverKey != CurrentServerKey() || Volatile.Read(ref _revocationNotified) == 1)
                        return false;
                    result = await GetClientV1Async(path, ct).ConfigureAwait(false);
                    if (result is not null) break;
                    var delay = ClientPolicy.LibraryRetryDelay(attempt);
                    if (delay < 0) break;
                    await Task.Delay(delay, ct).ConfigureAwait(false);
                }
                using (result)
                {
                    if (result is null || serverKey != CurrentServerKey()) return false;
                    ct.ThrowIfCancellationRequested();
                    request = MirrorCall(mirror, new { op = "apply", page = result.RootElement });
                }
            }
            ct.ThrowIfCancellationRequested();
            if (serverKey != CurrentServerKey()) return false;
            PublishMirrorMetadata(MirrorCall(mirror, new { op = "commit" }), serverKey);
            begun = false;
            _lastSyncAt = DateTimeOffset.UtcNow;
            return true;
        }
        catch (Exception error) when (error is IOException or JsonException or ObjectDisposedException)
        {
            return false;
        }
        finally
        {
            if (begun)
            {
                try { MirrorCall(mirror, new { op = "abort" }); }
                catch (Exception error) when (error is IOException or JsonException or ObjectDisposedException) { }
            }
            _syncGate.Release();
        }
    }

    private async Task<JsonElement?> ReadMirrorAsync(object command, CancellationToken ct)
    {
        var key = CurrentServerKey();
        var result = await Task.Run(() =>
        {
            var mirror = OpenMirror(key);
            return mirror is null ? (JsonElement?)null : MirrorCall(mirror, command);
        }, ct).ConfigureAwait(false);
        return key == CurrentServerKey() ? result : null;
    }

    private async Task<List<T>?> ReadMirrorListAsync<T>(
        string op, Func<JsonElement, List<T>> parse, CancellationToken ct)
    {
        var items = new List<T>();
        const int size = 500;
        JsonElement? after = null;
        while (true)
        {
            var data = await ReadMirrorAsync(new { op = "page", kind = op, after, limit = size }, ct).ConfigureAwait(false);
            if (data is null) return null;
            if (GetBool(data.Value, "reset")) { items.Clear(); after = null; continue; }
            items.AddRange(parse(data.Value.GetProperty("rows")));
            after = MirrorNext(data.Value);
            if (after is null) return items;
        }
    }

    private static JsonElement? MirrorNext(JsonElement page) =>
        page.TryGetProperty("next", out var next) && next.ValueKind == JsonValueKind.Object ? next : null;

    public async Task<TrackPage> GetLibraryPageAsync(JsonElement? after, int limit, CancellationToken ct = default)
    {
        await EnsureLibrarySyncedAsync(ct).ConfigureAwait(false);
        var data = await ReadMirrorAsync(new { op = "page", kind = "tracks", after, limit }, ct).ConfigureAwait(false);
        if (data is { } page)
            return new TrackPage(ParseClientTracks(page.GetProperty("rows")), MirrorNext(page), GetBool(page, "reset"));
        var offset = after is { } old ? GetInt(old, "offset") : 0;
        var rows = _cachedTracks.Skip(offset).Take(limit).ToArray();
        var next = offset + rows.Length;
        return new TrackPage(rows, next < _cachedTracks.Count ? JsonSerializer.SerializeToElement(new { offset = next }) : null);
    }

    public Task<CatalogPage<AlbumItem>> GetAlbumsPageAsync(JsonElement? after, int limit, CancellationToken ct = default) =>
        GetCatalogPageAsync("albums", after, limit, ParseClientAlbums, () => _cachedAlbums, ct);

    public Task<CatalogPage<ArtistItem>> GetArtistsPageAsync(JsonElement? after, int limit, CancellationToken ct = default) =>
        GetCatalogPageAsync("artists", after, limit, ParseClientArtists, () => _cachedArtists, ct);

    private async Task<CatalogPage<T>> GetCatalogPageAsync<T>(
        string kind, JsonElement? after, int limit, Func<JsonElement, List<T>> parse,
        Func<IReadOnlyList<T>> legacy, CancellationToken ct)
    {
        await EnsureLibrarySyncedAsync(ct).ConfigureAwait(false);
        var data = await ReadMirrorAsync(new { op = "page", kind, after, limit }, ct).ConfigureAwait(false);
        if (data is { } page)
            return new CatalogPage<T>(parse(page.GetProperty("rows")), MirrorNext(page), GetBool(page, "reset"));
        var offset = after is { } old ? GetInt(old, "offset") : 0;
        var items = legacy();
        var rows = items.Skip(offset).Take(limit).ToArray();
        var next = offset + rows.Length;
        return new CatalogPage<T>(rows, next < items.Count ? JsonSerializer.SerializeToElement(new { offset = next }) : null);
    }

    public async Task<IReadOnlyList<TrackItem>> SearchLocalLibraryAsync(string query, CancellationToken ct = default)
    {
        try
        {
            var data = await ReadMirrorAsync(new { op = "search", query, limit = 200 }, ct).ConfigureAwait(false);
            if (data is { } rows) return ParseClientTracks(rows);
        }
        catch (Exception error) when (error is IOException or JsonException or ObjectDisposedException) { }
        return _cachedTracks.Where(track =>
            track.Title.Contains(query, StringComparison.OrdinalIgnoreCase) ||
            track.ArtistName.Contains(query, StringComparison.OrdinalIgnoreCase) ||
            track.AlbumTitle.Contains(query, StringComparison.OrdinalIgnoreCase)).Take(200).ToList();
    }

    public async Task<IReadOnlyList<TrackItem>> GetArtistTracksAsync(string artistName, CancellationToken ct = default)
    {
        await EnsureLibrarySyncedAsync(ct).ConfigureAwait(false);
        var data = await ReadMirrorAsync(new { op = "artist_tracks", name = artistName }, ct).ConfigureAwait(false);
        return data is null
            ? _cachedTracks.Where(track => track.ArtistName.Contains(artistName, StringComparison.OrdinalIgnoreCase)).ToArray()
            : ParseClientTracks(data.Value);
    }

    public async Task<TrackItem?> GetLocalTrackAsync(string id, CancellationToken ct = default)
    {
        await _snapshotTask.ConfigureAwait(false);
        var data = await ReadMirrorAsync(new { op = "track", id }, ct).ConfigureAwait(false);
        if (data is { ValueKind: JsonValueKind.Object } item) return ParseClientTrack(item);
        return _cachedTracks.FirstOrDefault(track => track.Id == id);
    }

    public async Task<IReadOnlyList<AlbumItem>> GetAlbumsByIdsAsync(IEnumerable<string> ids, CancellationToken ct = default)
    {
        var keys = ids.Where(id => !string.IsNullOrWhiteSpace(id)).Distinct(StringComparer.Ordinal).ToArray();
        if (keys.Length == 0) return Array.Empty<AlbumItem>();
        var data = await ReadMirrorAsync(new { op = "albums_by_ids", ids = keys }, ct).ConfigureAwait(false);
        if (data is { } rows) return ParseClientAlbums(rows);
        var wanted = keys.ToHashSet(StringComparer.Ordinal);
        return _cachedAlbums.Where(album => wanted.Contains(album.Id)).ToArray();
    }

    public async Task<(IReadOnlyList<TrackItem> Tracks, int TrackCount, IReadOnlyList<AlbumItem> Albums, int AlbumCount, IReadOnlyList<ArtistItem> Artists)> GetLibraryPreviewAsync(CancellationToken ct = default)
    {
        await EnsureLibrarySyncedAsync(ct).ConfigureAwait(false);
        var stats = await ReadMirrorAsync(new { op = "stats" }, ct).ConfigureAwait(false);
        if (stats is null)
            return (_cachedTracks.Take(60).ToList(), _cachedTracks.Count, _cachedAlbums.Take(24).ToList(),
                _cachedAlbums.Count, _cachedArtists.Take(24).ToList());
        var tracks = await ReadMirrorAsync(new { op = "page", kind = "tracks", limit = 60 }, ct).ConfigureAwait(false);
        var albums = await ReadMirrorAsync(new { op = "page", kind = "albums", limit = 24 }, ct).ConfigureAwait(false);
        var artists = await ReadMirrorAsync(new { op = "page", kind = "artists", limit = 24 }, ct).ConfigureAwait(false);
        return (tracks is { } tr ? ParseClientTracks(tr.GetProperty("rows")) : [],
            GetInt(stats.Value, "track_count"),
            albums is { } al ? ParseClientAlbums(al.GetProperty("rows")) : [],
            GetInt(stats.Value, "album_count"),
            artists is { } ar ? ParseClientArtists(ar.GetProperty("rows")) : []);
    }
}
