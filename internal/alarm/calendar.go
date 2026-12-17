package alarm

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"maps"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
)

// 重复规则常量。
const (
	RepeatOnce      = "once"
	RepeatWeekdays  = "weekdays"
	RepeatCNWorkday = "cn_workday" // 中国法定工作日（含周末调休补班）
	RepeatCNRestday = "cn_restday" // 中国法定休息日（含周末与放假）
	RepeatCNHoliday = "cn_holiday" // 仅法定节假日
)

type holidayDay struct {
	Name  string `json:"name"`
	Date  string `json:"date"` // YYYY-MM-DD
	IsOff bool   `json:"isOffDay"`
}

type holidayYearFile struct {
	Year int          `json:"year"`
	Days []holidayDay `json:"days"`
}

// HolidaySources 是法定放假安排的公开来源：开源项目 NateScarlet/holiday-cn 按国务院办公厅通知自动更新的
// 逐年 JSON，{year} 换成年份。两个 jsDelivr 节点在国内大多能连上其一，都不行再走 GitHub 原地址；
// 网络都不通时可在配置里加自己的 GitHub 加速或静态文件地址（holiday_url），排在最前面试。
var HolidaySources = []string{
	"https://cdn.jsdelivr.net/gh/NateScarlet/holiday-cn@master/{year}.json",
	"https://fastly.jsdelivr.net/gh/NateScarlet/holiday-cn@master/{year}.json",
	"https://raw.githubusercontent.com/NateScarlet/holiday-cn/master/{year}.json",
}

// CalendarStatus 是日历数据的现状，给闹钟页显示。
type CalendarStatus struct {
	Years     []int     `json:"years"`
	CheckedAt time.Time `json:"checked_at,omitzero"`
	Error     string    `json:"error,omitempty"`
}

// Calendar 提供中国大陆法定节假日与调休日历查询。数据不内置：启动后从 HolidaySources 拉今年和明年的
// 放假安排，存进 dir 下的 <年>.json，之后定时再查；拉不到时用 dir 里上次存下的。
type Calendar struct {
	mu      sync.RWMutex
	dir     string
	years   map[int]map[string]holidayDay
	checked time.Time
	lastErr string

	Sources []string     // 默认 HolidaySources；{year} 换成年份；测试里换成本地假服务
	Client  *http.Client // 默认每个来源 10 秒超时
	Now     func() time.Time
}

// NewCalendar 初始化日历；dir 非空时先读出其中已缓存的年份（如 2027.json）。
func NewCalendar(dir string) *Calendar {
	c := &Calendar{
		dir:     dir,
		years:   map[int]map[string]holidayDay{},
		Sources: slices.Clone(HolidaySources),
		Client:  &http.Client{Timeout: 10 * time.Second},
		Now:     time.Now,
	}
	if dir != "" {
		c.loadDir(dir)
	}
	return c
}

// parseYear 校验一年的放假安排：年份对得上、日期都在这一年、至少有一天。
func parseYear(b []byte, want int) (map[string]holidayDay, error) {
	var yf holidayYearFile
	if err := json.Unmarshal(b, &yf); err != nil {
		return nil, fmt.Errorf("数据不是有效的 JSON：%w", err)
	}
	if want != 0 && yf.Year != want {
		return nil, fmt.Errorf("拿到的是 %d 年的数据，不是 %d 年", yf.Year, want)
	}
	if yf.Year < 2000 || len(yf.Days) == 0 {
		return nil, errors.New("数据里没有放假安排")
	}
	m := make(map[string]holidayDay, len(yf.Days))
	for _, d := range yf.Days {
		t, err := time.Parse("2006-01-02", d.Date)
		if err != nil || t.Year() != yf.Year {
			return nil, fmt.Errorf("日期 %q 不对", d.Date)
		}
		m[d.Date] = d
	}
	return m, nil
}

func (c *Calendar) loadDir(dir string) {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return
	}
	for _, e := range entries {
		y, err := strconv.Atoi(strings.TrimSuffix(e.Name(), ".json"))
		if e.IsDir() || filepath.Ext(e.Name()) != ".json" || err != nil {
			continue
		}
		b, err := os.ReadFile(filepath.Join(dir, e.Name()))
		if err != nil {
			continue
		}
		if m, err := parseYear(b, y); err == nil {
			c.years[y] = m
		}
	}
}

// errNotYet 表示这一年的放假安排还没公布（来源返回 404）。
var errNotYet = errors.New("还没公布")

func (c *Calendar) fetch(ctx context.Context, year int) ([]byte, error) {
	if len(c.Sources) == 0 {
		return nil, errors.New("没有可用的数据来源")
	}
	var errs []error
	notYet := 0
	for _, src := range c.Sources {
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, strings.ReplaceAll(src, "{year}", strconv.Itoa(year)), nil)
		if err != nil {
			errs = append(errs, err)
			continue
		}
		resp, err := c.Client.Do(req)
		if err != nil {
			errs = append(errs, fmt.Errorf("%s 连不上", req.URL.Host))
			continue
		}
		b, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
		resp.Body.Close()
		switch {
		case resp.StatusCode == http.StatusNotFound:
			notYet++
		case resp.StatusCode != http.StatusOK:
			errs = append(errs, fmt.Errorf("%s 返回 %d", req.URL.Host, resp.StatusCode))
		case err != nil:
			errs = append(errs, err)
		default:
			return b, nil
		}
	}
	if notYet > 0 && len(errs) == 0 {
		return nil, errNotYet
	}
	return nil, errors.Join(errs...)
}

// Refresh 拉今年和明年的放假安排；有变化才写缓存。明年还没公布不算错。
func (c *Calendar) Refresh(ctx context.Context) error {
	now := c.Now()
	var errs []error
	if len(c.Sources) == 0 {
		errs = append(errs, errors.New("没有可用的数据来源"))
	}
	for _, y := range []int{now.Year(), now.Year() + 1} {
		if len(c.Sources) == 0 {
			break
		}
		b, err := c.fetch(ctx, y)
		if errors.Is(err, errNotYet) {
			if y == now.Year() && !c.HasYear(y) {
				errs = append(errs, fmt.Errorf("%d 年的放假安排在来源里找不到", y))
			}
			continue
		}
		if err == nil {
			var m map[string]holidayDay
			if m, err = parseYear(b, y); err == nil {
				err = c.keep(y, b, m)
			}
		}
		if err != nil {
			errs = append(errs, fmt.Errorf("%d 年：%w", y, err))
		}
	}
	err := errors.Join(errs...)
	c.mu.Lock()
	c.checked = now
	c.lastErr = ""
	if err != nil {
		c.lastErr = err.Error()
	}
	c.mu.Unlock()
	return err
}

func (c *Calendar) keep(year int, raw []byte, m map[string]holidayDay) error {
	c.mu.Lock()
	same := maps.Equal(c.years[year], m)
	c.years[year] = m
	c.mu.Unlock()
	if same || c.dir == "" {
		return nil
	}
	if err := os.MkdirAll(c.dir, 0o755); err != nil {
		return err
	}
	tmp, err := os.CreateTemp(c.dir, ".holiday-*")
	if err != nil {
		return err
	}
	_, werr := tmp.Write(raw)
	cerr := tmp.Close()
	if err := errors.Join(werr, cerr); err != nil {
		os.Remove(tmp.Name())
		return err
	}
	return os.Rename(tmp.Name(), filepath.Join(c.dir, strconv.Itoa(year)+".json"))
}

// Load 收下一年的放假安排（与来源同样的 JSON），校验后存进缓存。
func (c *Calendar) Load(year int, raw []byte) error {
	m, err := parseYear(raw, year)
	if err != nil {
		return err
	}
	return c.keep(year, raw, m)
}

// Run 启动时拉一次，之后每 12 小时再查（国务院通知多在年底发，半天内就能跟上）；没拉成就 1 小时后再试，
// 免得 NAS 刚开机网络还没好时错过一整轮。
func (c *Calendar) Run(ctx context.Context, log *slog.Logger) {
	t := time.NewTimer(5 * time.Second)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
		next := 12 * time.Hour
		if err := c.Refresh(ctx); err != nil && ctx.Err() == nil {
			next = time.Hour
			if log != nil {
				log.Warn("闹钟　法定日历更新失败，先用已存的，1 小时后再试", "错误", err)
			}
		}
		t.Reset(next)
	}
}

// HasYear 报告是否收录了指定年份的法定节假日数据。
func (c *Calendar) HasYear(year int) bool {
	c.mu.RLock()
	defer c.mu.RUnlock()
	_, ok := c.years[year]
	return ok
}

// Years 返回已收录的年份，从小到大。
func (c *Calendar) Years() []int {
	c.mu.RLock()
	defer c.mu.RUnlock()
	return slices.Sorted(maps.Keys(c.years))
}

// Status 返回已收录的年份与最近一次更新的结果。
func (c *Calendar) Status() CalendarStatus {
	ys := c.Years()
	c.mu.RLock()
	defer c.mu.RUnlock()
	return CalendarStatus{Years: ys, CheckedAt: c.checked, Error: c.lastErr}
}

// Matches 判断某个日期是否命中指定的重复规则，并返回简要说明（如 "调休补班"、"春节"）。
func (c *Calendar) Matches(day time.Time, repeatKind string, weekdaysMask int) (ok bool, note string, known bool) {
	switch repeatKind {
	case RepeatOnce:
		return true, "单次", true
	case RepeatWeekdays:
		if weekdaysMask == 0 {
			return false, "", true
		}
		bit := 1 << uint(day.Weekday())
		return (weekdaysMask & bit) != 0, "", true
	case RepeatCNWorkday, RepeatCNRestday, RepeatCNHoliday:
		c.mu.RLock()
		ym, has := c.years[day.Year()]
		c.mu.RUnlock()
		isWeekend := day.Weekday() == time.Saturday || day.Weekday() == time.Sunday
		if !has {
			// 没有当年的放假安排时按普通周一到周五 / 周末兜底，known=false 让调用方提示补数据；
			// 仅法定节假日无从判断，不响。
			note := fmt.Sprintf("%d 年的放假安排还没拿到，暂按普通周末判断", day.Year())
			switch repeatKind {
			case RepeatCNWorkday:
				return !isWeekend, note, false
			case RepeatCNRestday:
				return isWeekend, note, false
			}
			return false, fmt.Sprintf("%d 年的放假安排还没拿到", day.Year()), false
		}
		key := day.Format("2006-01-02")
		hd, special := ym[key]
		switch repeatKind {
		case RepeatCNHoliday:
			if special && hd.IsOff {
				return true, hd.Name, true
			}
			return false, "", true
		case RepeatCNRestday:
			if special {
				if hd.IsOff {
					return true, hd.Name, true
				}
				return false, "", true // 调休补班不算休息日
			}
			return isWeekend, "", true
		case RepeatCNWorkday:
			if special {
				if !hd.IsOff {
					return true, hd.Name, true // 周末调休补班
				}
				return false, "", true // 法定放假
			}
			return !isWeekend, "", true
		}
	}
	return false, "", true
}

// PreviewItem 是一次未来的预计响铃日期预览。
type PreviewItem struct {
	Date    string `json:"date"`    // 2026-12-10
	Time    string `json:"time"`    // 07:30
	Weekday string `json:"weekday"` // 周四
	Note    string `json:"note,omitempty"`
}

var cnWeekdays = []string{"周日", "周一", "周二", "周三", "周四", "周五", "周六"}

// PreviewNext 计算从 now 之后的接下来 count 次预计响铃日期（默认最多向后查找 400 天）。
func (c *Calendar) PreviewNext(now time.Time, hour, minute int, repeatKind string, weekdaysMask, count int) ([]PreviewItem, string) {
	if count <= 0 {
		count = 3
	}
	if repeatKind == RepeatOnce {
		count = 1
	}
	out := make([]PreviewItem, 0, count)
	loc := now.Location()
	start := time.Date(now.Year(), now.Month(), now.Day(), hour, minute, 0, 0, loc)
	if !start.After(now) {
		start = start.AddDate(0, 0, 1)
	}
	var warn string
	for i := 0; i < 400 && len(out) < count; i++ {
		d := start.AddDate(0, 0, i)
		ok, note, known := c.Matches(d, repeatKind, weekdaysMask)
		if !known && warn == "" {
			warn = note
		}
		if ok {
			out = append(out, PreviewItem{
				Date:    d.Format("2006-01-02"),
				Time:    fmt.Sprintf("%02d:%02d", hour, minute),
				Weekday: cnWeekdays[d.Weekday()],
				Note:    note,
			})
		}
	}
	return out, warn
}
