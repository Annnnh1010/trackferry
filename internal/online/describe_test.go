package online

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"testing"
)

// 平台出错时给人看的原因：能说清的说清，写好的中文原因原样给，带地址的不给。
func TestDescribeSaysWhatWentWrong(t *testing.T) {
	var syn error
	if err := json.Unmarshal([]byte("<html>"), &struct{}{}); err != nil {
		syn = fmt.Errorf("search: %w", err)
	}
	cases := []struct {
		err  error
		want string
	}{
		{syn, "平台回的不是歌曲数据，可能地址不对、要先登录，或者被拦下了"},
		{fmt.Errorf("ask: %w", context.Canceled), "没等它回答：别处已经找到了"},
		{errors.New("用户名或密码不对"), "用户名或密码不对"},
		{errors.New("服务器说：Wrong username or password"), "服务器说：Wrong username or password"},
		{errors.New("连不上 http://192.0.2.1:4533/rest 这个地址"), "平台返回了看不懂的内容"},
		{errors.New("unexpected thing"), "平台返回了看不懂的内容"},
	}
	for _, c := range cases {
		if got := describe(c.err); got != c.want {
			t.Errorf("describe(%v) = %q，想要 %q", c.err, got, c.want)
		}
	}
}
