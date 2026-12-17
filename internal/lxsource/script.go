package lxsource

import (
	"context"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// fetchClient gets the script itself. It is not the client scripts use for lx.request: a script
// is the user's own file and may sit on an address of their own, LAN included, while what a
// script asks for is a music API out on the internet.
var fetchClient = &http.Client{Timeout: 20 * time.Second}

// read gets the script text: a local file, or an address fetched now (keeping a copy for the
// next start when the network is out).
func read(ctx context.Context, spec, cachePath string) (string, Info, error) {
	var (
		raw []byte
		err error
	)
	if isAddress(spec) {
		raw, err = fetch(ctx, spec)
		if err != nil {
			cached, cerr := os.ReadFile(cachePath)
			if cerr != nil || len(cached) == 0 {
				return "", Info{}, fmt.Errorf("%w：%v", ErrInit, err)
			}
			raw = cached
		} else if cachePath != "" {
			if derr := os.MkdirAll(filepath.Dir(cachePath), 0o700); derr == nil {
				_ = os.WriteFile(cachePath, raw, 0o600)
			}
		}
	} else {
		raw, err = readFile(spec)
		if err != nil {
			return "", Info{}, fmt.Errorf("%w：%v", ErrInit, err)
		}
	}
	text := strings.TrimPrefix(string(raw), "\ufeff")
	if len(text) > maxScript {
		return "", Info{}, ErrTooLarge
	}
	if strings.TrimSpace(text) == "" {
		return "", Info{}, fmt.Errorf("%w：脚本是空的", ErrInit)
	}
	return text, parseHeader(text), nil
}

func isAddress(s string) bool {
	return strings.HasPrefix(s, "http://") || strings.HasPrefix(s, "https://")
}

func readFile(path string) ([]byte, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()
	return io.ReadAll(io.LimitReader(f, maxScript+1))
}

func fetch(ctx context.Context, address string) ([]byte, error) {
	if ctx == nil {
		ctx = context.Background()
	}
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, address, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "trackferry")
	resp, err := fetchClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("地址返回 %s", resp.Status)
	}
	b, err := io.ReadAll(io.LimitReader(resp.Body, maxScript+1))
	if err != nil {
		return nil, err
	}
	if len(b) > maxScript {
		return nil, ErrTooLarge
	}
	return b, nil
}

// parseHeader reads the comment block a源 script starts with: @name, @description, @version,
// @author, @homepage.
func parseHeader(script string) Info {
	var info Info
	block := headerBlock(script)
	for _, line := range strings.Split(block, "\n") {
		line = strings.TrimSpace(strings.TrimLeft(strings.TrimSpace(line), "*"))
		if !strings.HasPrefix(line, "@") {
			continue
		}
		field, value, ok := strings.Cut(line, " ")
		if !ok {
			field, value, ok = strings.Cut(line, "\t")
		}
		value = strings.TrimSpace(value)
		switch strings.ToLower(strings.TrimPrefix(field, "@")) {
		case "name":
			info.Name = value
		case "description":
			info.Description = value
		case "version":
			info.Version = value
		case "author":
			info.Author = value
		case "homepage":
			info.Homepage = value
		}
	}
	return info
}

// headerBlock is the first /** … */ comment, when the script has one.
func headerBlock(script string) string {
	start := strings.Index(script, "/*")
	if start < 0 {
		return ""
	}
	end := strings.Index(script[start:], "*/")
	if end < 0 {
		return script[start:]
	}
	return script[start : start+end]
}
