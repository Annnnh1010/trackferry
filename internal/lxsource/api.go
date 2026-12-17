package lxsource

import (
	"bytes"
	"compress/zlib"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/md5"
	"crypto/rand"
	"crypto/rsa"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"github.com/dop251/goja"
)

// glue is the little JS kept beside the script: bytes in and out, promises from plain values.
const glue = `
globalThis.__tfState = 0;
globalThis.__tfResult = undefined;
globalThis.__tfError = undefined;
globalThis.__tfU8 = function (ab) { return new Uint8Array(ab) };
globalThis.__tfBytesOf = function (v) {
  if (v instanceof Uint8Array) return v;
  if (v instanceof ArrayBuffer) return new Uint8Array(v);
  if (v && typeof v === 'object' && typeof v.length === 'number') return new Uint8Array(v);
  return new Uint8Array(0);
};
globalThis.__tfResolved = function (v) { return Promise.resolve(v) };
globalThis.__tfReject = function (e) { return Promise.reject(e) };
`

// boot starts the engine, installs the host API and runs the script until it says inited.
func (r *Runtime) boot(ctx context.Context) error {
	vm := goja.New()
	r.vm = vm
	if err := r.install(vm); err != nil {
		return fmt.Errorf("%w：%v", ErrInit, err)
	}
	if _, err := vm.RunString(glue); err != nil {
		return fmt.Errorf("%w：%v", ErrInit, err)
	}
	var ok bool
	if r.u8, ok = goja.AssertFunction(vm.Get("__tfU8")); !ok {
		return fmt.Errorf("%w：引擎准备失败", ErrInit)
	}
	if r.bytesOf, ok = goja.AssertFunction(vm.Get("__tfBytesOf")); !ok {
		return fmt.Errorf("%w：引擎准备失败", ErrInit)
	}
	if r.resolved, ok = goja.AssertFunction(vm.Get("__tfResolved")); !ok {
		return fmt.Errorf("%w：引擎准备失败", ErrInit)
	}
	if r.reject, ok = goja.AssertFunction(vm.Get("__tfReject")); !ok {
		return fmt.Errorf("%w：引擎准备失败", ErrInit)
	}
	if _, err := vm.RunString(r.raw); err != nil {
		return fmt.Errorf("%w：%v", ErrInit, scriptMessage(err))
	}
	deadline := time.Now().Add(initBudget)
	if d, ok := ctx.Deadline(); ok && d.Before(deadline) {
		deadline = d
	}
	for !r.inited {
		if _, err := vm.RunString("void 0"); err != nil {
			return fmt.Errorf("%w：%v", ErrInit, scriptMessage(err))
		}
		if r.inited {
			break
		}
		r.fireTimers()
		if !time.Now().Before(deadline) {
			return fmt.Errorf("%w：脚本没有发出 inited 事件", ErrInit)
		}
		time.Sleep(2 * time.Millisecond)
	}
	if len(r.srcs) == 0 {
		return fmt.Errorf("%w：脚本没有声明可用的平台", ErrInit)
	}
	return nil
}

// invoke hands one request to the script and waits for the promise it returns.
func (r *Runtime) invoke(payload map[string]any, deadline time.Time) (string, error) {
	vm := r.vm
	if err := vm.Set("__tfPayload", payload); err != nil {
		return "", fmt.Errorf("%w：%v", ErrNoURL, err)
	}
	if _, err := vm.RunString(`(function () {
  __tfState = 0; __tfResult = undefined; __tfError = undefined;
  var out = globalThis.__tfHandler(__tfPayload);
  Promise.resolve(out).then(function (v) { __tfState = 1; __tfResult = v }, function (e) { __tfState = 2; __tfError = e });
})()`); err != nil {
		return "", fmt.Errorf("%w：%v", ErrNoURL, scriptMessage(err))
	}
	for {
		if _, err := vm.RunString("void 0"); err != nil {
			return "", fmt.Errorf("%w：%v", ErrNoURL, scriptMessage(err))
		}
		switch vm.Get("__tfState").ToInteger() {
		case 1:
			v := vm.Get("__tfResult")
			if v == nil || goja.IsUndefined(v) || goja.IsNull(v) {
				return "", ErrNoURL
			}
			u := strings.TrimSpace(v.String())
			if u == "" {
				return "", ErrNoURL
			}
			return u, nil
		case 2:
			return "", fmt.Errorf("%w：%s", ErrNoURL, valueMessage(vm, vm.Get("__tfError")))
		}
		r.fireTimers()
		if r.call != nil && r.call.Err() != nil {
			return "", r.call.Err()
		}
		if !time.Now().Before(deadline) {
			return "", ErrTimeout
		}
		time.Sleep(2 * time.Millisecond)
	}
}

// install puts the lx object scripts talk to in place.
func (r *Runtime) install(vm *goja.Runtime) error {
	lx := vm.NewObject()
	_ = lx.Set("version", apiVersion)
	_ = lx.Set("env", apiEnv)

	info := vm.NewObject()
	_ = info.Set("name", r.info.Name)
	_ = info.Set("description", r.info.Description)
	_ = info.Set("version", r.info.Version)
	_ = info.Set("author", r.info.Author)
	_ = info.Set("homepage", r.info.Homepage)
	_ = info.Set("rawScript", r.raw)
	_ = lx.Set("currentScriptInfo", info)

	events := vm.NewObject()
	_ = events.Set("inited", "inited")
	_ = events.Set("request", "request")
	_ = events.Set("updateAlert", "updateAlert")
	_ = lx.Set("EVENT_NAMES", events)

	_ = lx.Set("on", func(call goja.FunctionCall) goja.Value {
		name := strings.TrimSpace(call.Argument(0).String())
		if name != "request" {
			return goja.Undefined()
		}
		fn := call.Argument(1)
		if _, ok := goja.AssertFunction(fn); !ok {
			return goja.Undefined()
		}
		r.handler = fn
		_ = vm.Set("__tfHandler", fn)
		return goja.Undefined()
	})

	_ = lx.Set("send", func(call goja.FunctionCall) goja.Value {
		switch strings.TrimSpace(call.Argument(0).String()) {
		case "inited":
			r.noteInited(call.Argument(1))
		case "updateAlert":
			if r.log != nil {
				r.log.Info("洛雪音源　脚本提示有更新", "音源", r.Label())
			}
		}
		return goja.Undefined()
	})

	_ = lx.Set("request", func(call goja.FunctionCall) goja.Value {
		address := strings.TrimSpace(call.Argument(0).String())
		var options map[string]any
		if o := call.Argument(1); o != nil && !goja.IsUndefined(o) && !goja.IsNull(o) {
			if m, ok := o.Export().(map[string]any); ok {
				options = m
			}
		}
		cb, _ := goja.AssertFunction(call.Argument(2))
		r.httpRequest(address, options, cb)
		return vm.ToValue(func(goja.FunctionCall) goja.Value { return goja.Undefined() })
	})

	_ = lx.Set("utils", r.utils(vm))

	debug, warn := func(string, ...any) {}, func(string, ...any) {}
	if r.log != nil {
		debug, warn = r.log.Debug, r.log.Warn
	}
	console := vm.NewObject()
	logAt := func(fn func(string, ...any), level string) func(goja.FunctionCall) goja.Value {
		return func(call goja.FunctionCall) goja.Value {
			parts := make([]string, 0, len(call.Arguments))
			for _, a := range call.Arguments {
				parts = append(parts, a.String())
			}
			fn("洛雪音源　"+level, "音源", r.Label(), "内容", strings.Join(parts, " "))
			return goja.Undefined()
		}
	}
	_ = console.Set("log", logAt(debug, "输出"))
	_ = console.Set("info", logAt(debug, "输出"))
	_ = console.Set("debug", logAt(debug, "输出"))
	_ = console.Set("warn", logAt(warn, "警告"))
	_ = console.Set("error", logAt(warn, "错误"))
	_ = vm.Set("console", console)

	_ = vm.Set("setTimeout", func(call goja.FunctionCall) goja.Value {
		return vm.ToValue(r.addTimer(call, false))
	})
	_ = vm.Set("setInterval", func(call goja.FunctionCall) goja.Value {
		return vm.ToValue(r.addTimer(call, true))
	})
	_ = vm.Set("clearTimeout", func(call goja.FunctionCall) goja.Value {
		r.dropTimer(call.Argument(0).ToInteger())
		return goja.Undefined()
	})
	_ = vm.Set("clearInterval", func(call goja.FunctionCall) goja.Value {
		r.dropTimer(call.Argument(0).ToInteger())
		return goja.Undefined()
	})

	return vm.Set("lx", lx)
}

// noteInited reads the sources a script declares.
func (r *Runtime) noteInited(data goja.Value) {
	if data == nil || goja.IsUndefined(data) || goja.IsNull(data) {
		return
	}
	obj := data.ToObject(r.vm)
	srcs := obj.Get("sources")
	if srcs != nil && !goja.IsUndefined(srcs) && !goja.IsNull(srcs) {
		o := srcs.ToObject(r.vm)
		for _, key := range o.Keys() {
			v := o.Get(key)
			if v == nil || goja.IsUndefined(v) || goja.IsNull(v) {
				continue
			}
			it := v.ToObject(r.vm)
			p := Platform{Key: strings.ToLower(key)}
			if n := it.Get("name"); n != nil && !goja.IsUndefined(n) {
				p.Name = strings.TrimSpace(n.String())
			}
			if qs := it.Get("qualitys"); qs != nil && !goja.IsUndefined(qs) && !goja.IsNull(qs) {
				if list, ok := qs.Export().([]any); ok {
					for _, q := range list {
						if s, ok := q.(string); ok && s != "" {
							p.Qualitys = append(p.Qualitys, s)
						}
					}
				}
			}
			r.srcs[p.Key] = p
		}
	}
	r.inited = true
}

// addTimer schedules a callback; timers fire while waiting for the script.
func (r *Runtime) addTimer(call goja.FunctionCall, repeat bool) int64 {
	fn, ok := goja.AssertFunction(call.Argument(0))
	if !ok {
		return 0
	}
	ms := call.Argument(1).ToInteger()
	if ms < 0 {
		ms = 0
	}
	if ms > int64(initBudget/time.Millisecond) {
		ms = int64(initBudget / time.Millisecond)
	}
	r.seq++
	id := r.seq
	t := &timer{at: time.Now().Add(time.Duration(ms) * time.Millisecond), fn: fn}
	if repeat {
		t.repeat = time.Duration(max(ms, 10)) * time.Millisecond
	}
	r.timers[id] = t
	return id
}

func (r *Runtime) dropTimer(id int64) {
	delete(r.timers, id)
}

// fireTimers runs the callbacks that are due. The caller holds the lock.
func (r *Runtime) fireTimers() {
	if len(r.timers) == 0 {
		return
	}
	now := time.Now()
	for id, t := range r.timers {
		if t.at.After(now) {
			continue
		}
		if t.repeat > 0 {
			t.at = now.Add(t.repeat)
		} else {
			delete(r.timers, id)
		}
		_, _ = t.fn(goja.Undefined())
	}
}

// httpRequest runs one lx.request on the spot: scripts are written against a callback, and
// answering at once keeps the engine free of a second event loop.
func (r *Runtime) httpRequest(address string, options map[string]any, cb goja.Callable) {
	fail := func(err error) {
		if cb == nil {
			return
		}
		e := r.vm.NewObject()
		_ = e.Set("statusCode", 0)
		_ = e.Set("message", err.Error())
		_, _ = cb(goja.Undefined(), e, goja.Undefined(), goja.Undefined())
	}
	method := http.MethodGet
	if options != nil {
		if s, ok := options["method"].(string); ok && s != "" {
			method = strings.ToUpper(s)
		}
	}
	var body io.Reader
	contentType := ""
	switch {
	case options == nil:
	case options["body"] != nil:
		if s, ok := options["body"].(string); ok {
			body = strings.NewReader(s)
		}
	case options["form"] != nil:
		if m, ok := options["form"].(map[string]any); ok {
			v := url.Values{}
			for k, x := range m {
				v.Set(k, fmt.Sprint(x))
			}
			body = strings.NewReader(v.Encode())
			contentType = "application/x-www-form-urlencoded"
		}
	}
	ctx := r.call
	if ctx == nil {
		ctx = context.Background()
	}
	timeout := 15 * time.Second
	if options != nil {
		if ms, ok := options["timeout"].(float64); ok && ms > 0 {
			timeout = time.Duration(ms) * time.Millisecond
		}
	}
	ctx, cancel := context.WithTimeout(ctx, minDuration(timeout, 20*time.Second))
	defer cancel()

	req, err := http.NewRequestWithContext(ctx, method, address, body)
	if err != nil {
		fail(err)
		return
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 trackferry")
	if contentType != "" {
		req.Header.Set("Content-Type", contentType)
	}
	if options != nil {
		if hs, ok := options["headers"].(map[string]any); ok {
			for k, v := range hs {
				req.Header.Set(k, fmt.Sprint(v))
			}
		}
	}
	resp, err := r.client.Do(req)
	if err != nil {
		fail(err)
		return
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, maxBody))
	if err != nil {
		fail(err)
		return
	}
	bodyVal := goja.Value(r.vm.ToValue(string(raw)))
	if v := parseBody(resp.Header.Get("Content-Type"), raw); v != nil {
		bodyVal = r.vm.ToValue(v)
	}
	headers := r.vm.NewObject()
	for k, v := range resp.Header {
		_ = headers.Set(k, strings.Join(v, ", "))
	}
	ro := r.vm.NewObject()
	_ = ro.Set("statusCode", resp.StatusCode)
	_ = ro.Set("statusMessage", resp.Status)
	_ = ro.Set("headers", headers)
	_ = ro.Set("body", bodyVal)
	if cb != nil {
		_, _ = cb(goja.Undefined(), goja.Null(), ro, bodyVal)
	}
}

// parseBody reads JSON answers the way the players do: as objects, not as text.
func parseBody(contentType string, raw []byte) any {
	trimmed := strings.TrimSpace(string(raw))
	looksJSON := strings.Contains(strings.ToLower(contentType), "json")
	if !looksJSON {
		looksJSON = strings.HasPrefix(trimmed, "{") || strings.HasPrefix(trimmed, "[")
	}
	if !looksJSON || trimmed == "" {
		return nil
	}
	var v any
	if err := json.Unmarshal(raw, &v); err != nil {
		return nil
	}
	return v
}

// utils builds lx.utils: buffer, crypto and zlib, as the scripts expect them.
func (r *Runtime) utils(vm *goja.Runtime) *goja.Object {
	u := vm.NewObject()

	buffer := vm.NewObject()
	_ = buffer.Set("from", func(call goja.FunctionCall) goja.Value {
		input := call.Argument(0)
		enc := strings.ToLower(strings.TrimSpace(call.Argument(1).String()))
		if s, ok := input.Export().(string); ok {
			switch enc {
			case "hex":
				if b, err := hex.DecodeString(strings.TrimSpace(s)); err == nil {
					return r.uint8(b)
				}
				return r.uint8(nil)
			case "base64":
				if b, err := base64.StdEncoding.DecodeString(s); err == nil {
					return r.uint8(b)
				}
				return r.uint8(nil)
			case "binary", "latin1", "ascii":
				b := make([]byte, len(s))
				for i := 0; i < len(s); i++ {
					b[i] = s[i]
				}
				return r.uint8(b)
			}
			return r.uint8([]byte(s))
		}
		return r.uint8(r.toBytes(input))
	})
	_ = buffer.Set("bufToString", func(call goja.FunctionCall) goja.Value {
		b := r.toBytes(call.Argument(0))
		switch strings.ToLower(strings.TrimSpace(call.Argument(1).String())) {
		case "hex":
			return vm.ToValue(hex.EncodeToString(b))
		case "base64":
			return vm.ToValue(base64.StdEncoding.EncodeToString(b))
		}
		return vm.ToValue(string(b))
	})
	_ = u.Set("buffer", buffer)

	cryptoObj := vm.NewObject()
	_ = cryptoObj.Set("md5", func(call goja.FunctionCall) goja.Value {
		sum := md5.Sum([]byte(call.Argument(0).String()))
		return vm.ToValue(hex.EncodeToString(sum[:]))
	})
	_ = cryptoObj.Set("randomBytes", func(call goja.FunctionCall) goja.Value {
		n := int(call.Argument(0).ToInteger())
		if n <= 0 || n > 1<<16 {
			n = 16
		}
		b := make([]byte, n)
		_, _ = rand.Read(b)
		return r.uint8(b)
	})
	_ = cryptoObj.Set("aesEncrypt", func(call goja.FunctionCall) goja.Value {
		out, err := aesEncrypt(r.toBytes(call.Argument(0)), call.Argument(1).String(), r.toBytes(call.Argument(2)), r.toBytes(call.Argument(3)))
		if err != nil {
			if r.log != nil {
				r.log.Warn("洛雪音源　AES 没加密成", "原因", err)
			}
			return goja.Undefined()
		}
		return r.uint8(out)
	})
	_ = cryptoObj.Set("rsaEncrypt", func(call goja.FunctionCall) goja.Value {
		out, err := rsaEncrypt(r.toBytes(call.Argument(0)), call.Argument(1).String())
		if err != nil {
			if r.log != nil {
				r.log.Warn("洛雪音源　RSA 没加密成", "原因", err)
			}
			return goja.Undefined()
		}
		return r.uint8(out)
	})
	_ = u.Set("crypto", cryptoObj)

	zlibObj := vm.NewObject()
	_ = zlibObj.Set("inflate", func(call goja.FunctionCall) goja.Value {
		out, err := inflate(r.toBytes(call.Argument(0)))
		if err != nil {
			return r.failed(err)
		}
		return r.promised(r.uint8(out))
	})
	_ = zlibObj.Set("deflate", func(call goja.FunctionCall) goja.Value {
		out, err := deflate(r.toBytes(call.Argument(0)))
		if err != nil {
			return r.failed(err)
		}
		return r.promised(r.uint8(out))
	})
	_ = u.Set("zlib", zlibObj)

	return u
}

// promised makes a settled promise from JS, so its .then runs in the job queue as usual.
func (r *Runtime) promised(v goja.Value) goja.Value {
	if r.resolved == nil {
		return goja.Undefined()
	}
	out, err := r.resolved(goja.Undefined(), v)
	if err != nil || out == nil {
		return goja.Undefined()
	}
	return out
}

// failed is a rejected promise.
func (r *Runtime) failed(err error) goja.Value {
	if r.reject == nil {
		return goja.Undefined()
	}
	out, e := r.reject(goja.Undefined(), r.vm.NewGoError(err))
	if e != nil || out == nil {
		return goja.Undefined()
	}
	return out
}

// toBytes reads any of the byte shapes scripts pass around.
func (r *Runtime) toBytes(v goja.Value) []byte {
	if v == nil || goja.IsUndefined(v) || goja.IsNull(v) {
		return nil
	}
	if s, ok := v.Export().(string); ok {
		return []byte(s)
	}
	if r.bytesOf == nil {
		return nil
	}
	out, err := r.bytesOf(goja.Undefined(), v)
	if err != nil || out == nil || goja.IsUndefined(out) {
		return nil
	}
	o := out.ToObject(r.vm)
	n := int(o.Get("length").ToInteger())
	if n <= 0 || n > maxBody {
		return nil
	}
	b := make([]byte, n)
	for i := 0; i < n; i++ {
		b[i] = byte(o.Get(strconv.Itoa(i)).ToInteger())
	}
	return b
}

// uint8 makes a JS Uint8Array out of Go bytes.
func (r *Runtime) uint8(b []byte) goja.Value {
	if r.u8 == nil || r.vm == nil {
		return goja.Undefined()
	}
	ab := r.vm.NewArrayBuffer(append([]byte(nil), b...))
	out, err := r.u8(goja.Undefined(), r.vm.ToValue(ab))
	if err != nil || out == nil {
		return goja.Undefined()
	}
	return out
}

// aesEncrypt is LX's aesEncrypt: the mode picks the key size, PKCS#7 padding, ecb or cbc.
func aesEncrypt(data []byte, mode string, key, iv []byte) ([]byte, error) {
	lower := strings.ToLower(mode)
	size := 0
	for _, bits := range []int{256, 192, 128} {
		if strings.Contains(lower, strconv.Itoa(bits)) {
			size = bits / 8
			break
		}
	}
	if size == 0 {
		size = len(key)
	}
	if size != 16 && size != 24 && size != 32 {
		return nil, fmt.Errorf("密钥长度 %d 不对", size)
	}
	k := make([]byte, size)
	copy(k, key)
	block, err := aes.NewCipher(k)
	if err != nil {
		return nil, err
	}
	padded := pkcs7(data, block.BlockSize())
	out := make([]byte, len(padded))
	switch {
	case strings.Contains(lower, "ecb"):
		for i := 0; i < len(padded); i += block.BlockSize() {
			block.Encrypt(out[i:i+block.BlockSize()], padded[i:i+block.BlockSize()])
		}
	case strings.Contains(lower, "ctr"):
		ivb := make([]byte, block.BlockSize())
		copy(ivb, iv)
		cipher.NewCTR(block, ivb).XORKeyStream(out, padded)
	default:
		ivb := make([]byte, block.BlockSize())
		copy(ivb, iv)
		cipher.NewCBCEncrypter(block, ivb).CryptBlocks(out, padded)
	}
	return out, nil
}

func pkcs7(data []byte, size int) []byte {
	if size <= 0 {
		return data
	}
	pad := size - len(data)%size
	out := make([]byte, len(data)+pad)
	copy(out, data)
	for i := len(data); i < len(out); i++ {
		out[i] = byte(pad)
	}
	return out
}

// rsaEncrypt is LX's rsaEncrypt: a PEM public key, PKCS#1 v1.5.
func rsaEncrypt(data []byte, key string) ([]byte, error) {
	block, _ := pem.Decode([]byte(key))
	if block == nil {
		return nil, fmt.Errorf("公钥读不出来")
	}
	var pub *rsa.PublicKey
	if p, err := x509.ParsePKIXPublicKey(block.Bytes); err == nil {
		if rp, ok := p.(*rsa.PublicKey); ok {
			pub = rp
		}
	}
	if pub == nil {
		if p, err := x509.ParsePKCS1PublicKey(block.Bytes); err == nil {
			pub = p
		}
	}
	if pub == nil {
		return nil, fmt.Errorf("公钥不是 RSA")
	}
	return rsa.EncryptPKCS1v15(rand.Reader, pub, data)
}

func inflate(b []byte) ([]byte, error) {
	if len(b) == 0 {
		return nil, fmt.Errorf("没有内容")
	}
	zr, err := zlib.NewReader(bytes.NewReader(b))
	if err != nil {
		return nil, err
	}
	defer zr.Close()
	return io.ReadAll(io.LimitReader(zr, maxBody))
}

func deflate(b []byte) ([]byte, error) {
	var buf bytes.Buffer
	zw := zlib.NewWriter(&buf)
	if _, err := zw.Write(b); err != nil {
		return nil, err
	}
	if err := zw.Close(); err != nil {
		return nil, err
	}
	return buf.Bytes(), nil
}

// scriptMessage is a thrown value as text.
func scriptMessage(err error) string {
	if e, ok := err.(*goja.Exception); ok {
		return valueMessage(nil, e.Value())
	}
	return err.Error()
}

func valueMessage(vm *goja.Runtime, v goja.Value) string {
	if v == nil || goja.IsUndefined(v) || goja.IsNull(v) {
		return "脚本没有给出原因"
	}
	if o, ok := v.Export().(map[string]any); ok {
		if m, ok := o["message"].(string); ok && m != "" {
			return m
		}
	}
	if vm != nil {
		if obj := v.ToObject(vm); obj != nil {
			if m := obj.Get("message"); m != nil && !goja.IsUndefined(m) {
				if s := strings.TrimSpace(m.String()); s != "" && s != "undefined" {
					return s
				}
			}
		}
	}
	return v.String()
}

func minDuration(a, b time.Duration) time.Duration {
	if a < b {
		return a
	}
	return b
}
