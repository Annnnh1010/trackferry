package api

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"image"
	_ "image/gif"
	_ "image/jpeg"
	_ "image/png"
	"io"
	"net/http"
	"strings"
	"time"
)

const maxListCover = 4 << 20

func validListCover(b []byte) bool {
	switch http.DetectContentType(b) {
	case "image/png", "image/jpeg", "image/gif":
		cfg, _, err := image.DecodeConfig(bytes.NewReader(b))
		return err == nil && cfg.Width > 0 && cfg.Height > 0 && cfg.Width <= 4096 && cfg.Height <= 4096
	case "image/webp":
		if len(b) < 30 || uint64(binary.LittleEndian.Uint32(b[4:8]))+8 != uint64(len(b)) {
			return false
		}
		w, h := webpSize(b)
		return w > 0 && h > 0 && w <= 4096 && h <= 4096
	}
	return false
}

// webpSize reads a WebP picture's size from its first chunk; 0 when it cannot.
func webpSize(b []byte) (w, h int) {
	switch string(b[12:16]) {
	case "VP8X": // extended: the canvas, 24 bits each, minus one
		return 1 + (int(b[24]) | int(b[25])<<8 | int(b[26])<<16), 1 + (int(b[27]) | int(b[28])<<8 | int(b[29])<<16)
	case "VP8 ": // lossy: after the frame tag and start code, 14 bits each
		if b[23] != 0x9d || b[24] != 0x01 || b[25] != 0x2a {
			return 0, 0
		}
		return int(binary.LittleEndian.Uint16(b[26:28]) & 0x3fff), int(binary.LittleEndian.Uint16(b[28:30]) & 0x3fff)
	case "VP8L": // lossless: after the signature, 14 bits each, minus one
		if b[20] != 0x2f {
			return 0, 0
		}
		v := binary.LittleEndian.Uint32(b[21:25])
		return int(v&0x3fff) + 1, int(v>>14&0x3fff) + 1
	}
	return 0, 0
}

func (s *Server) listCover(w http.ResponseWriter, r *http.Request) {
	if !s.hasLists(w) {
		return
	}
	id := r.PathValue("id")
	if id == "" || len(id) > 512 || strings.HasPrefix(id, "chart:") || strings.HasPrefix(id, "album:") || strings.HasPrefix(id, "artist:") {
		http.NotFound(w, r)
		return
	}
	ctx := r.Context()
	if r.Method == http.MethodGet {
		w.Header().Set("Cache-Control", "private, no-store")
		picture, err := s.Store.ListCover(ctx, id)
		if err != nil {
			writeError(w, http.StatusInternalServerError, "cover", "没能读取封面")
		} else if len(picture) == 0 {
			w.WriteHeader(http.StatusNoContent)
		} else {
			w.Header().Set("Content-Type", http.DetectContentType(picture))
			w.Header().Set("X-Content-Type-Options", "nosniff")
			_, _ = w.Write(picture)
		}
		return
	}
	if r.Method != http.MethodGet && id != "favorites" {
		if !s.checkListManage(w, r, id, "更换这个歌单的封面") {
			return
		}
	}
	var picture []byte
	if r.Method == http.MethodPut {
		var err error
		picture, err = io.ReadAll(http.MaxBytesReader(w, r.Body, maxListCover))
		var large *http.MaxBytesError
		switch {
		case errors.As(err, &large):
			writeError(w, http.StatusRequestEntityTooLarge, "cover_size", "封面不能超过 4 MB")
			return
		case err != nil || !validListCover(picture):
			writeError(w, http.StatusBadRequest, "cover_image", "请选择有效的 JPG、PNG、WebP 或 GIF 图片")
			return
		}
		if id != "favorites" {
			lookup, cancel := context.WithTimeout(ctx, 15*time.Second)
			defer cancel()
			if _, _, err := s.Lists.Playlist(lookup, id); err != nil {
				listError(w, err)
				return
			}
		}
	}
	if err := s.Store.SetListCover(ctx, id, picture); err != nil {
		writeError(w, http.StatusInternalServerError, "cover", "没能保存封面，请重试")
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// listCovers names the lists that have a cover of their own, so a page asks only for those.
func (s *Server) listCovers(w http.ResponseWriter, r *http.Request) {
	ids, err := s.Store.ListCoverIDs(r.Context())
	if err != nil {
		writeError(w, http.StatusInternalServerError, "cover", "没能读取封面")
		return
	}
	w.Header().Set("Cache-Control", "private, no-store")
	writeJSON(w, http.StatusOK, map[string]any{"ids": ids})
}
