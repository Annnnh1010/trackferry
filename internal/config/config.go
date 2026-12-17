// Package config loads and validates TrackFerry's runtime configuration.
package config

import (
	"errors"
	"fmt"
	"net"
	"net/url"
	"os"
	"strconv"
	"strings"

	"gopkg.in/yaml.v3"
)

// Config is the whole runtime configuration.
type Config struct {
	Listen        string `yaml:"listen"`
	TVListen      string `yaml:"tv_listen"`
	PublicBaseURL string `yaml:"public_base_url"`
	FeiniuURL     string `yaml:"feiniu_url"`
	DataDir       string `yaml:"data_dir"`
	MusicDir      string `yaml:"music_dir"`
	// TakeoverSpeakers are (parts of) the names of speakers that may be taken over; "*" = all.
	TakeoverSpeakers []string `yaml:"takeover_speakers"`
	// Legacy carries the removed "devices" list so Load can warn about it. Speakers are
	// now discovered from the linked Xiaomi account and stored in the database.
	Legacy []any `yaml:"devices"`
	// UpdateCheck asks GitHub for newer releases.
	UpdateCheck bool `yaml:"update_check"`
	// Cast looks for DLNA and Chromecast devices on the network to play on.
	Cast bool `yaml:"cast"`
	// FFmpeg is the ffmpeg for the lossless-to-MP3 switch; empty: the one on PATH, if any.
	FFmpeg string `yaml:"ffmpeg"`
	// MP3CacheMB is no longer used: converted songs count toward the one cache limit set on the
	// settings page. Read still, so that old files and environments keep working.
	MP3CacheMB int `yaml:"mp3_cache_mb"`
	// HolidayURL is a further place for the yearly Chinese holiday schedule, tried before the
	// public mirrors: a GitHub proxy or one's own static copy, with {year} where the year goes.
	HolidayURL string `yaml:"holiday_url"`
	// LXSource is a 洛雪（LX Music）自定义源脚本 — a local .js path or an http(s) address — that
	// trades a platform song for a playable address when the platform holds the song back.
	LXSource string `yaml:"lx_source"`
}

// fromEnv lets compose.yaml carry the whole configuration.
func (c *Config) fromEnv() {
	set := func(name string, to *string) {
		if v := strings.TrimSpace(os.Getenv(name)); v != "" {
			*to = v
		}
	}
	set("TRACKFERRY_LISTEN", &c.Listen)
	set("TRACKFERRY_TV_LISTEN", &c.TVListen)
	set("TRACKFERRY_URL", &c.PublicBaseURL)
	set("TRACKFERRY_FEINIU_URL", &c.FeiniuURL)
	set("TRACKFERRY_MUSIC_DIR", &c.MusicDir)
	set("TRACKFERRY_FFMPEG", &c.FFmpeg)
	set("TRACKFERRY_HOLIDAY_URL", &c.HolidayURL)
	set("TRACKFERRY_LX_SOURCE", &c.LXSource)
	if n, err := strconv.Atoi(strings.TrimSpace(os.Getenv("TRACKFERRY_MP3_CACHE_MB"))); err == nil && n > 0 {
		c.MP3CacheMB = n
	}
	c.PublicBaseURL = strings.TrimRight(c.PublicBaseURL, "/")
	if v, ok := os.LookupEnv("TRACKFERRY_TAKEOVER"); ok {
		c.TakeoverSpeakers = nil
		for _, n := range strings.FieldsFunc(v, func(r rune) bool { return r == ',' || r == '，' }) {
			if n = strings.TrimSpace(n); n != "" {
				c.TakeoverSpeakers = append(c.TakeoverSpeakers, n)
			}
		}
	}
	switch strings.ToLower(os.Getenv("TRACKFERRY_UPDATE_CHECK")) {
	case "off", "false", "0":
		c.UpdateCheck = false
	case "on", "true", "1":
		c.UpdateCheck = true
	}
	switch strings.ToLower(os.Getenv("TRACKFERRY_CAST")) {
	case "off", "false", "0":
		c.Cast = false
	case "on", "true", "1":
		c.Cast = true
	}
}

// TakeoverAllowed reports whether a speaker of this name may be set to takeover. Speakers
// are released one by one after they passed the tests at home.
func (c Config) TakeoverAllowed(name string) bool {
	for _, n := range c.TakeoverSpeakers {
		if n == "*" || n != "" && strings.Contains(name, n) {
			return true
		}
	}
	return false
}

// Default returns the configuration used when no file is present.
func Default() Config {
	return Config{Listen: ":18561", TVListen: ":18562", DataDir: "/data", MusicDir: "/music", UpdateCheck: true, Cast: true, MP3CacheMB: 2048}
}

// Load reads path and then the environment, which wins. A missing file yields Default(); any
// other read or parse error is returned.
func Load(path string) (Config, error) {
	cfg := Default()
	raw, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		cfg.fromEnv()
		return cfg, cfg.Validate()
	}
	if err != nil {
		return Config{}, fmt.Errorf("read config: %w", err)
	}
	if err := yaml.Unmarshal(raw, &cfg); err != nil {
		return Config{}, fmt.Errorf("parse config %s: %w", path, err)
	}
	cfg.fromEnv()
	return cfg, cfg.Validate()
}

// Validate checks the configuration for values TrackFerry cannot run with.
func (c Config) Validate() error {
	var errs []error
	if _, err := ListenPort(c.Listen); err != nil {
		errs = append(errs, err)
	}
	if c.TVListen != "off" && c.TVListen != "" {
		if _, err := ListenPort(c.TVListen); err != nil {
			errs = append(errs, fmt.Errorf("tv_listen: %w", err))
		}
	}
	if u, err := url.Parse(c.PublicBaseURL); c.PublicBaseURL != "" && (err != nil || u.Scheme != "http" && u.Scheme != "https" || u.Host == "") {
		errs = append(errs, fmt.Errorf("TRACKFERRY_URL %q: want something like http://192.168.1.10:18561", c.PublicBaseURL))
	}
	if c.FeiniuURL != "" {
		u, err := url.Parse(c.FeiniuURL)
		if err != nil || (u.Scheme != "https" && u.Scheme != "http") || u.Hostname() == "" || u.User != nil || strings.HasSuffix(u.Host, ":") {
			errs = append(errs, errors.New("TRACKFERRY_FEINIU_URL: want an HTTP or HTTPS address like https://192.168.1.10:8443"))
		} else if u.Port() != "" {
			if _, err := ListenPort(u.Host); err != nil {
				errs = append(errs, fmt.Errorf("TRACKFERRY_FEINIU_URL: %w", err))
			}
		}
	}
	if c.HolidayURL != "" {
		u, err := url.Parse(strings.ReplaceAll(c.HolidayURL, "{year}", "2026"))
		if err != nil || (u.Scheme != "https" && u.Scheme != "http") || u.Host == "" || !strings.Contains(c.HolidayURL, "{year}") {
			errs = append(errs, errors.New("TRACKFERRY_HOLIDAY_URL: want an HTTP or HTTPS address with {year} in it, like https://example.com/holiday-cn/{year}.json"))
		}
	}
	if c.LXSource != "" && strings.HasPrefix(strings.ToLower(c.LXSource), "http") {
		if u, err := url.Parse(c.LXSource); err != nil || (u.Scheme != "https" && u.Scheme != "http") || u.Host == "" {
			errs = append(errs, errors.New("TRACKFERRY_LX_SOURCE: want a .js path or an HTTP/HTTPS address"))
		}
	}
	if c.DataDir == "" {
		errs = append(errs, errors.New("data_dir is required"))
	}
	if c.MusicDir == "" {
		errs = append(errs, errors.New("music_dir is required"))
	}
	return errors.Join(errs...)
}

// LocalURL is where the server is reached from inside its own container.
func (c Config) LocalURL() (string, error) {
	port, err := ListenPort(c.Listen)
	if err != nil {
		return "", err
	}
	host, _, _ := net.SplitHostPort(c.Listen)
	if ip := net.ParseIP(host); host == "" || ip != nil && ip.IsUnspecified() {
		host = "127.0.0.1"
	}
	return "http://" + net.JoinHostPort(host, strconv.Itoa(port)), nil
}

// ListenPort extracts the TCP port from a listen address such as ":18561".
func ListenPort(listen string) (int, error) {
	_, portStr, err := net.SplitHostPort(listen)
	if err != nil {
		return 0, fmt.Errorf("listen %q: %w", listen, err)
	}
	port, err := strconv.Atoi(portStr)
	if err != nil || port < 1 || port > 65535 {
		return 0, fmt.Errorf("listen %q: invalid port", listen)
	}
	return port, nil
}
