#!/bin/bash
# 打飞牛应用包：每个架构一个 fpk，只带那个架构的程序。
#
#   ./build.sh                 x86 与 ARM 两个包，不签名（自用、侧载）
#   ./build.sh --sign          签名（上架应用中心用）
#   ./build.sh --arch x86      只打一个架构（x86 或 arm）
#
# 产物：仓库根的 dist/trackferry-<版本>-fnos-<x86|arm>.fpk
#
# 签名用的开发者证书二选一：
#   - fnpack cert import -key developer.key -crt developer.crt 导入过的（~/.config/fnpack/certificates）
#   - 仓库根 .private/fnos/ 或 .private/ 下的 developer.key 与 developer.crt（不进 Git）
# 私钥只放本机，永远不提交、不发给任何人。证书一年有效，过期后打包照样“成功”，上传会被拒。
#
# 这里不改仓库里的任何文件：先把包的内容复制到 dist/fnos-build/<arch>/，在那里定架构、放程序、
# 打包。manifest 的版本号必须已经和 VERSION 一致（scripts/release.sh 会写好）。
#
# 没装 fnpack 的话先下载（Linux 用 linux-amd64，Intel Mac 用 darwin-amd64）：
#   curl -L https://static2.fnnas.com/fnpack/fnpack-1.3.3-darwin-arm64 -o ~/bin/fnpack && chmod +x ~/bin/fnpack
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/.." && pwd)"
sign=0
arches="x86 arm"
while [ $# -gt 0 ]; do
    case "$1" in
        --sign) sign=1 ;;
        --nosign) sign=0 ;;
        --arch) arches="${2:?--arch 要跟 x86 或 arm}"; shift ;;
        *) echo "用法：$0 [--sign] [--arch x86|arm]" >&2; exit 2 ;;
    esac
    shift
done

fail() { echo "✗ $*" >&2; exit 1; }
field() { sed -n "s/^$1[[:space:]]*=[[:space:]]*//p" "$here/manifest" | head -1; }

version="$(tr -d '[:space:]' < "$root/VERSION")"
commit="$(git -C "$root" rev-parse --short HEAD 2>/dev/null || echo local)"

# ---------- 打包前检查：fnpack 打得出来、但应用中心不收的问题都在这里拦住 ----------
echo "检查包的内容"
cd "$here"
[ "$(field appname)" = trackferry ] || fail "manifest 的 appname 必须是 trackferry：它和上架时登记的名字绑定，永远不能改"
[ "$(field version)" = "$version" ] || fail "manifest 的 version 是 $(field version)，VERSION 是 ${version}。用 scripts/release.sh 改版本号"
case "$(field changelog)" in "${version}："*) ;; *) fail "manifest 的 changelog 要以「${version}：」开头，写这一版用户看得懂的一两句话" ;; esac
[ "$(field changelog | perl -CI -ne 'chomp; print length')" -le 300 ] || fail "manifest 的 changelog 太长（超过 300 字），挑最要紧的写"
launch="$(field desktop_applaunchname)"
[ "${#launch}" -le 32 ] || fail "desktop_applaunchname 超过 32 个字符"
node -e 'const c=JSON.parse(require("fs").readFileSync(process.argv[1],"utf8"))[".url"]||{}; if(!c[process.argv[2]]) process.exit(1)' \
    "$here/app/ui/config" "$launch" || fail "app/ui/config 里没有 $launch 这个入口（要和 desktop_applaunchname 一致）"
for f in manifest config/privilege config/resource app/ui/config wizard/* cmd/*; do
    ! LC_ALL=C grep -q $'\r' "$f" || fail "$f 有 Windows 换行（CRLF），飞牛读不了"
done
for f in config/privilege config/resource app/ui/config wizard/*; do
    node -e 'JSON.parse(require("fs").readFileSync(process.argv[1],"utf8"))' "$f" 2>/dev/null || fail "$f 不是合法的 JSON"
done
for f in cmd/*; do bash -n "$f" || fail "$f 有语法错误"; done
for f in ICON.PNG:64 ICON_256.PNG:256 app/ui/images/icon_64.png:64 app/ui/images/icon_256.png:256; do
    p="$here/${f%%:*}"; want="${f##*:}"
    [ -f "$p" ] || fail "缺少图标 ${f%%:*}"
    [ "$(wc -c < "$p")" -le 1048576 ] || fail "${f%%:*} 超过 1 MB"
    got="$(file "$p" | sed -n 's/.*PNG image data, \([0-9]*\) x \([0-9]*\).*/\1x\2/p')"
    [ "$got" = "${want}x${want}" ] || fail "${f%%:*} 应为 ${want}×${want} 的 PNG（现在：${got:-不是 PNG}）"
done

fnpack="$(command -v fnpack || true)"
[ -n "$fnpack" ] || for p in "$HOME/bin/fnpack" /usr/local/bin/fnpack; do [ -x "$p" ] && { fnpack="$p"; break; }; done
[ -n "$fnpack" ] || fail "找不到 fnpack，下载方法见本脚本开头"
"$fnpack" --help 2>&1 | grep -q 'cert ' || fail "fnpack 太旧：签名要 1.3.3 以上"

signflags=(--nosign)
if [ $sign = 1 ]; then
    key="$root/.private/fnos/developer.key"; crt="$root/.private/fnos/developer.crt"
    if ! [ -f "$key" ] || ! [ -f "$crt" ]; then key="$root/.private/developer.key"; crt="$root/.private/developer.crt"; fi
    if [ -f "$key" ] && [ -f "$crt" ]; then
        signflags=(--key "$key" --cert "$crt")
    else
        "$fnpack" cert status 2>&1 | grep -qi 'not configured\|missing' && \
            fail "没有开发者证书：把 developer.key 与 developer.crt 放进 .private/ 或 .private/fnos/，或者 fnpack cert import 导入"
        crt="$(ls "$HOME/.config/fnpack/certificates/"*.crt 2>/dev/null | head -1)"
        signflags=()
    fi
    if [ -n "$crt" ] && [ -f "$crt" ]; then
        openssl x509 -in "$crt" -noout -checkend 0 >/dev/null 2>&1 || fail "开发者证书已经过期：打得出包，但上传会被拒。重新申请证书"
        openssl x509 -in "$crt" -noout -checkend $((30 * 86400)) >/dev/null 2>&1 || \
            echo "  ! 开发者证书 30 天内过期：$(openssl x509 -in "$crt" -noout -enddate | cut -d= -f2)，记得续"
    fi
fi

# ---------- 编译、组装、打包 ----------
out="$root/dist"
mkdir -p "$out"
for a in $arches; do
    case "$a" in
        x86) goarch=amd64 ;;
        arm) goarch=arm64 ;;
        *) fail "不认识的架构 ${a}：只有 x86 与 arm" ;;
    esac
    stage="$out/fnos-build/$a"
    rm -rf "$stage"
    mkdir -p "$stage/app/server"
    (cd "$here" && cp -R manifest ICON.PNG ICON_256.PNG config cmd wizard "$stage/" && cp -R app/ui "$stage/app/")
    rm -f "$stage/app/ui/.DS_Store"; find "$stage" -name .DS_Store -delete
    chmod 755 "$stage"/cmd/*
    sed -i.bak "s/^platform=.*/platform=$a/" "$stage/manifest" && rm -f "$stage/manifest.bak"

    echo "编译 ${version}（${commit}）$a"
    (cd "$root" && CGO_ENABLED=0 GOOS=linux GOARCH=$goarch go build -trimpath \
        -ldflags "-s -w -X main.version=$version -X main.commit=$commit -X main.repo=madrays/trackferry" \
        -o "$stage/app/server/trackferry-$goarch" ./cmd/trackferry)
    chmod 755 "$stage/app/server/trackferry-$goarch"

    echo "打包 $a"
    (cd "$stage" && "$fnpack" build ${signflags[@]+"${signflags[@]}"} >/dev/null)
    [ -f "$stage/trackferry.fpk" ] || fail "fnpack 没有产出 trackferry.fpk"
    fpk="$out/trackferry-$version-fnos-$a.fpk"
    mv -f "$stage/trackferry.fpk" "$fpk"

    # ---------- 打包后自检：包里的就是要发的 ----------
    list="$(tar -tzf "$fpk")"
    for f in manifest app.tgz cmd/main config/privilege wizard/install ICON.PNG ICON_256.PNG; do
        grep -qx "$f" <<< "$list" || fail "$(basename "$fpk") 里缺 $f"
    done
    tar -xzOf "$fpk" manifest | grep -Eq "^platform[[:space:]]*=[[:space:]]*$a\$" || fail "$(basename "$fpk") 的 platform 不是 $a"
    tar -xzOf "$fpk" app.tgz | tar -tzf - | grep -qx "server/trackferry-$goarch" || fail "$(basename "$fpk") 里没有 trackferry-$goarch"
    if [ $sign = 1 ]; then
        for f in META-INF/checksums.json META-INF/developer.crt META-INF/signature.json; do
            grep -qx "$f" <<< "$list" || fail "$(basename "$fpk") 没签上：缺 $f"
        done
        tmp="$(mktemp -d)"
        tar -xzf "$fpk" -C "$tmp"
        node -e '
            const fs=require("fs"),c=require("crypto"),d=process.argv[1];
            const sums=JSON.parse(fs.readFileSync(d+"/META-INF/checksums.json","utf8"));
            const files=sums.files||sums;
            // fnpack 写的是 [{path, sha256}]；也认 {路径: 校验值} 这种写法
            const pairs=Array.isArray(files)?files.map(e=>[e.path,e]):Object.entries(files);
            let n=0;
            for (const [f,v] of pairs) {
                const want=(typeof v==="string"?v:v.sha256||"").toLowerCase();
                const got=c.createHash("sha256").update(fs.readFileSync(d+"/"+f)).digest("hex");
                if (want!==got) { console.error("校验值不符："+f); process.exit(1); }
                n++;
            }
            if (!n) { console.error("checksums.json 是空的"); process.exit(1); }
        ' "$tmp" || { rm -rf "$tmp"; fail "$(basename "$fpk") 签名后的校验值对不上"; }
        rm -rf "$tmp"
    fi
    echo "  ✓ $(basename "$fpk")（$(du -h "$fpk" | cut -f1 | tr -d ' ')，$([ $sign = 1 ] && echo 已签名 || echo 未签名)）"
done
rm -rf "$out/fnos-build"
