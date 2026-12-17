// 首屏前按已存偏好写好深浅色与主题色，避免先闪一下深色。
// 单独成文件：正式服务的 CSP 不允许内联脚本。下面的 PRESETS 须与 src/theme.ts 的 THEME_PRESETS
// 一致（每种色调第一项为默认），tests/theme.test.ts 会核对。
(function () {
  var PRESETS = {"dark":{"night":"#0d1417","obsidian":"#040506"},"light":{"mist":"#eff4f3","paper":"#f7f3eb"}};
  try {
    var m = localStorage.getItem('tf-theme-mode') || 'system';
    var sys = window.matchMedia && window.matchMedia('(prefers-color-scheme: light)').matches;
    var r = m === 'light' || m === 'dark' ? m : (sys ? 'light' : 'dark');
    var list = PRESETS[r];
    var want = localStorage.getItem(r === 'light' ? 'tf-theme-light' : 'tf-theme-dark');
    var p = Object.prototype.hasOwnProperty.call(list, want) ? want : Object.keys(list)[0];
    var bg = list[p];
    var root = document.documentElement;
    root.dataset.theme = r;
    root.dataset.preset = p;
    root.style.colorScheme = r;
    root.style.backgroundColor = bg;
    document.querySelectorAll('meta[name="theme-color"]').forEach(function (el) { el.remove(); });
    var meta = document.createElement('meta');
    meta.name = 'theme-color';
    meta.content = bg;
    document.head.appendChild(meta);
  } catch (e) {}
})();
