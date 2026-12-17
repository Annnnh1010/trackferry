using System.Collections.ObjectModel;
using CommunityToolkit.Mvvm.ComponentModel;
using TrackFerry.CoreBridge.Models;

namespace TrackFerry.Desktop.ViewModels;

public enum TrackSortColumn
{
    Default,
    Title,
    Artist,
    Album,
    AudioSpec,
    Duration,
}

/// <summary>
/// 曲库表格视图模型：支持列头排序、多选、右键菜单操作与拖拽排序。
/// </summary>
public sealed partial class LibraryViewModel : ObservableObject
{
    private List<TrackItem> _sourceTracks = [];

    [ObservableProperty] private string _filterText = string.Empty;
    [ObservableProperty] private TrackSortColumn _sortColumn = TrackSortColumn.Default;
    [ObservableProperty] private bool _sortDescending;

    public ObservableCollection<TrackItem> DisplayedTracks { get; } = [];

    public void LoadExplicitTracks(IReadOnlyList<TrackItem> tracks)
    {
        _sourceTracks = tracks.ToList();
        ApplySortAndFilter();
    }

    public void AppendTracks(IReadOnlyList<TrackItem> tracks)
    {
        _sourceTracks.AddRange(tracks);
        if (SortColumn != TrackSortColumn.Default || !string.IsNullOrEmpty(FilterText))
        {
            ApplySortAndFilter();
            return;
        }
        foreach (var track in tracks) DisplayedTracks.Add(track);
    }

    public void ToggleSort(TrackSortColumn column)
    {
        if (SortColumn == column)
        {
            SortDescending = !SortDescending;
        }
        else
        {
            SortColumn = column;
            SortDescending = false;
        }
        ApplySortAndFilter();
    }

    public void SetFilter(string query)
    {
        FilterText = query ?? string.Empty;
        ApplySortAndFilter();
    }

    public void ApplySortAndFilter()
    {
        IEnumerable<TrackItem> seq = _sourceTracks;

        if (!string.IsNullOrWhiteSpace(FilterText))
        {
            var q = FilterText.Trim();
            seq = seq.Where(t =>
                t.Title.Contains(q, StringComparison.OrdinalIgnoreCase) ||
                t.ArtistName.Contains(q, StringComparison.OrdinalIgnoreCase) ||
                t.AlbumTitle.Contains(q, StringComparison.OrdinalIgnoreCase) ||
                t.PinyinInitials.Contains(q, StringComparison.OrdinalIgnoreCase));
        }

        seq = SortColumn switch
        {
            TrackSortColumn.Title => SortDescending
                ? seq.OrderByDescending(t => t.Title, StringComparer.CurrentCultureIgnoreCase)
                : seq.OrderBy(t => t.Title, StringComparer.CurrentCultureIgnoreCase),
            TrackSortColumn.Artist => SortDescending
                ? seq.OrderByDescending(t => t.ArtistName, StringComparer.CurrentCultureIgnoreCase)
                : seq.OrderBy(t => t.ArtistName, StringComparer.CurrentCultureIgnoreCase),
            TrackSortColumn.Album => SortDescending
                ? seq.OrderByDescending(t => t.AlbumTitle, StringComparer.CurrentCultureIgnoreCase)
                : seq.OrderBy(t => t.AlbumTitle, StringComparer.CurrentCultureIgnoreCase),
            TrackSortColumn.AudioSpec => SortDescending
                ? seq.OrderByDescending(t => t.SampleRateHz).ThenByDescending(t => t.BitDepth)
                : seq.OrderBy(t => t.SampleRateHz).ThenBy(t => t.BitDepth),
            TrackSortColumn.Duration => SortDescending
                ? seq.OrderByDescending(t => t.Duration)
                : seq.OrderBy(t => t.Duration),
            _ => seq,
        };

        DisplayedTracks.Clear();
        foreach (var item in seq)
        {
            DisplayedTracks.Add(item);
        }
    }
}
