package library

import (
	"cmp"
	"maps"
	"slices"
	"strings"
	"sync"

	"golang.org/x/text/collate"
	"golang.org/x/text/language"

	"trackferry/internal/names"
	"trackferry/internal/store"
)

const catalogPageSize = 24

type CatalogPage[T any] struct {
	Items []T `json:"items"`
	Page  int `json:"page"`
	Pages int `json:"pages"`
	Total int `json:"total"`
}

type catalog struct {
	artistsByName, artistsByTracks []Artist
	albumsByName, albumsByTracks   []Album
	albumsByAdded                  []Album
}

func catalogFor(albums []Album, artists []Artist, rows []store.TrackRow, byArtist map[string][]int) func() catalog {
	return sync.OnceValue(func() catalog {
		credited := make(map[string]Artist, len(byArtist))
		for _, artist := range artists {
			credited[names.Norm(artist.Name)] = artist
		}
		for _, track := range rows {
			for credit := range names.ArtistCredits(track.Artist) {
				key := names.Norm(credit)
				if len(byArtist[key]) == 0 {
					continue
				}
				artist, ok := credited[key]
				if !ok {
					artist = Artist{Name: credit, Tracks: len(byArtist[key])}
				}
				if artist.Cover == "" {
					artist.Cover = track.Cover
				}
				credited[key] = artist
			}
		}

		order := collate.New(language.Chinese, collate.IgnoreCase, collate.Numeric)
		byName := func(left, right string) int {
			if result := order.CompareString(left, right); result != 0 {
				return result
			}
			return strings.Compare(left, right)
		}
		result := catalog{
			artistsByName: slices.SortedFunc(maps.Values(credited), func(left, right Artist) int { return byName(left.Name, right.Name) }),
			albumsByName:  slices.Clone(albums),
		}
		slices.SortFunc(result.albumsByName, func(left, right Album) int {
			return cmp.Or(byName(left.Name, right.Name), byName(left.Artist, right.Artist), cmp.Compare(left.ID, right.ID))
		})
		result.artistsByTracks = slices.Clone(result.artistsByName)
		slices.SortStableFunc(result.artistsByTracks, func(left, right Artist) int { return cmp.Compare(right.Tracks, left.Tracks) })
		result.albumsByTracks = slices.Clone(result.albumsByName)
		slices.SortStableFunc(result.albumsByTracks, func(left, right Album) int { return cmp.Compare(right.Tracks, left.Tracks) })
		result.albumsByAdded = slices.Clone(result.albumsByName)
		slices.SortStableFunc(result.albumsByAdded, func(left, right Album) int { return cmp.Compare(right.AddedMS, left.AddedMS) })
		return result
	})
}

func paginateCatalog[T any](items []T, page int) CatalogPage[T] {
	total := len(items)
	pages := max(1, (total+catalogPageSize-1)/catalogPageSize)
	page = min(max(1, page), pages)
	start := (page - 1) * catalogPageSize
	return CatalogPage[T]{
		Items: append([]T{}, items[start:min(start+catalogPageSize, total)]...),
		Page:  page, Pages: pages, Total: total,
	}
}

func (l *Library) CatalogArtists(page int, sort string) CatalogPage[Artist] {
	catalog := l.index().catalog()
	if sort == "name" {
		return paginateCatalog(catalog.artistsByName, page)
	}
	return paginateCatalog(catalog.artistsByTracks, page)
}

func (l *Library) CatalogAlbums(page int, sort string) CatalogPage[Album] {
	catalog := l.index().catalog()
	switch sort {
	case "name":
		return paginateCatalog(catalog.albumsByName, page)
	case "tracks":
		return paginateCatalog(catalog.albumsByTracks, page)
	default:
		return paginateCatalog(catalog.albumsByAdded, page)
	}
}

// ByTitle puts an album's songs in the order of their titles, as the catalog orders names
// (#54): for a page that would rather not have the album's own order.
func ByTitle(rows []store.TrackRow) {
	order := collate.New(language.Chinese, collate.IgnoreCase, collate.Numeric)
	slices.SortStableFunc(rows, func(left, right store.TrackRow) int {
		return cmp.Or(order.CompareString(left.Title, right.Title), strings.Compare(left.Title, right.Title))
	})
}
