using Microsoft.UI.Xaml;
using TrackFerry.CoreBridge.Data;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using TrackFerry.CoreBridge.Models;
using TrackFerry.Desktop.Services;

namespace TrackFerry.Desktop.Pages;

public sealed partial class ArtistDetailPage : Page
{
    private readonly AppServices _services = AppServices.Instance;
    private IReadOnlyList<TrackItem> _tracks = [];

    public ArtistDetailPage()
    {
        InitializeComponent();
    }

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        base.OnNavigatedTo(e);
        var artistId = e.Parameter switch
        {
            ArtistItem a => a.Id,
            string s when !string.IsNullOrWhiteSpace(s) => s,
            _ => "tf-art-01"
        };
        ArtistItem? artist;
        IReadOnlyList<AlbumItem> albums;
        using (_services.MainWindow?.BeginLoading("正在读取歌手…"))
        {
            var repository = _services.ActiveRepository;
            artist = e.Parameter as ArtistItem ?? await repository.GetArtistAsync(artistId);
            if (artist is null) return;
            if (repository is CoreMusicRepository core)
            {
                _tracks = await core.GetArtistTracksAsync(artist.Name);
                albums = await core.GetAlbumsByIdsAsync(_tracks.Select(track => track.AlbumId));
            }
            else
            {
                var sandboxTracks = await repository.GetLibraryTracksAsync();
                _tracks = sandboxTracks.Where(track => track.ArtistId == artist.Id).ToArray();
                var sandboxAlbums = await repository.GetAlbumsAsync();
                albums = sandboxAlbums.Where(album => album.ArtistId == artist.Id || album.ArtistName == artist.Name).ToArray();
            }
        }

        ArtistNameText.Text = artist.Name;
        ArtistBioText.Text = artist.Bio;
        ArtistAvatarImage.Source = BrandAssets.CoverFor(artist.AvatarUri, artist.Name);
        ArtistAlbumsList.ItemsSource = albums;
        ArtistTrackTable.BindTracks(_tracks);
    }

    private async void OnPlayTopClick(object sender, RoutedEventArgs e)
    {
        if (_tracks.Count > 0)
        {
            await _services.PlaybackStore.PlayQueueAsync(_tracks, 0);
        }
    }

    private void OnArtistAlbumContainerChanging(ListViewBase sender, ContainerContentChangingEventArgs args)
    {
        if (args.InRecycleQueue || args.Item is not AlbumItem album) return;
        if (args.ItemContainer?.ContentTemplateRoot is DependencyObject root)
        {
            var img = FindDescendant<Image>(root, "ArtistAlbumCover");
            if (img is not null) img.Source = BrandAssets.CoverFor(album.CoverUri, album.Title, args.ItemIndex);
        }
    }

    private static T? FindDescendant<T>(DependencyObject parent, string name) where T : FrameworkElement
    {
        var count = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChildrenCount(parent);
        for (var i = 0; i < count; i++)
        {
            var child = Microsoft.UI.Xaml.Media.VisualTreeHelper.GetChild(parent, i);
            if (child is T fe && fe.Name == name) return fe;
            var found = FindDescendant<T>(child, name);
            if (found is not null) return found;
        }
        return null;
    }

    private void OnAlbumClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is AlbumItem album)
        {
            Frame.Navigate(typeof(AlbumDetailPage), album.Id);
        }
    }

    private void OnBackClick(object sender, RoutedEventArgs e)
    {
        if (Frame.CanGoBack) Frame.GoBack();
    }

    private void OnAlbumsRailStep(object sender, RoutedEventArgs e) => RailScroll.Step(RailScroll.Find(ArtistAlbumsList), sender);
}
