#!/usr/bin/env bash
# Publishes the version in VERSION from this machine: every check, both images, the tag and the Release.
# Safe to run again after a failure: what is already published is left as it is, and what was
# already tested and built for this commit is not done again.
#
#   scripts/publish.sh --build     checks and builds only, publishes nothing
#   scripts/publish.sh --rebuild   tests and builds again even when this commit was built
#   scripts/publish.sh
set -euo pipefail
cd "$(dirname "$0")/.."
v="$(tr -d '[:space:]' < VERSION)"; tag="v$v"; image=madrays/trackferry; repo=madrays/trackferry
# Gradle wants JDK 17. A shell started outside a login profile often has no Java: look for it.
if [ -z "${JAVA_HOME:-}" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
  for j in /opt/homebrew/opt/openjdk@17 /usr/local/opt/openjdk@17 "$(/usr/libexec/java_home -v 17 2>/dev/null || true)"; do
    [ -n "$j" ] && [ -x "$j/bin/java" ] && { export JAVA_HOME="$j"; break; }
  done
fi
# The Android SDK where Android Studio puts it, when neither ANDROID_HOME nor local.properties says.
[ -n "${ANDROID_HOME:-}" ] || { [ -d "$HOME/Library/Android/sdk" ] && export ANDROID_HOME="$HOME/Library/Android/sdk"; } || true
step() { printf '\n▸ %s\n' "$*"; }
# retry runs a step that talks to Docker Hub or GitHub again when the network drops it.
retry() {
  local n
  for n in 1 2 3; do
    "$@" && return 0
    [ $n = 3 ] && return 1
    echo "  网络出错，15 秒后重试（第 $n 次）" >&2
    sleep 15
  done
}

step "核对 $tag"
[ -z "$(git status --porcelain)" ] || { echo "工作区有未提交的改动" >&2; exit 1; }
[ "$(git rev-parse --abbrev-ref HEAD)" = main ] || { echo "请在 main 上发版" >&2; exit 1; }
scripts/check-release.sh "$tag"
python3 scripts/check-native.py
go run ./scripts/sign check
for f in compose.yaml compose.bridge.yaml; do docker compose -f "$f" config -q; done
if git rev-parse -q --verify "refs/tags/$tag" >/dev/null && [ "$(git rev-parse "$tag^{commit}")" != "$(git rev-parse HEAD)" ]; then
  echo "$tag 已经指向别的提交，版本号不能重用" >&2; exit 1
fi

commit="$(git rev-parse HEAD)"
built=dist/.built # the commit everything in dist was tested and built from
done_before() {
  [ "${1:-}" != --rebuild ] && [ "$(cat "$built" 2>/dev/null)" = "$commit" ] || return 1
  [ -f dist/.native-checksums ] && shasum -a 256 -c dist/.native-checksums >/dev/null || return 1
  local f
  for f in dist/amd64/trackferry dist/arm64/trackferry dist/arm/trackferry dist/ca-certificates.crt \
    "dist/trackferry-android-$v.apk" "dist/trackferry-windows-$v-x64-setup.exe" "dist/trackferry-tv-$v-android-armeabi-v7a.apk" \
    "dist/trackferry-tv-$v-android-arm64-v8a.apk" "dist/trackferry-$v-fnos-x86.fpk" "dist/trackferry-$v-fnos-arm.fpk"; do
    [ -s "$f" ] || return 1
  done
}
# bx builds the plain image; with DOCKERFILE=build/Dockerfile.ffmpeg, the one carrying ffmpeg.
bx() {
  rm -rf dist/run && mkdir -p dist/run # the empty run directory the image starts with
  docker buildx build --platform linux/amd64,linux/arm64,linux/arm/v7 -f "${DOCKERFILE:-build/Dockerfile.release}" --provenance=false \
    --label org.opencontainers.image.source="https://github.com/$repo" \
    --label org.opencontainers.image.version="$v" \
    --label org.opencontainers.image.revision="$commit" \
    --label org.opencontainers.image.licenses=MIT "$@" .
}
skip=0
if done_before "${1:-}"; then
  skip=1
  step "${commit:0:7} 已经测过、构建过，直接接着发布（要重来加 --rebuild）"
fi

if [ $skip = 0 ]; then
step 测试
rm -f "$built"
(cd web && npm ci --no-audit --no-fund && npm test && npm run build)
[ -z "$(gofmt -l cmd internal)" ] || { echo "有文件没有 gofmt" >&2; exit 1; }
go vet ./...
go test -race ./...
bash scripts/check-native.sh
python3 design/parity/check_generated.py
python3 design/parity/check_list_rules.py
node design/parity/literals.mjs

step 构建
mkdir -p build/run dist
for ca in /etc/ssl/certs/ca-certificates.crt /etc/ssl/cert.pem; do [ ! -f "$ca" ] || { cp "$ca" dist/ca-certificates.crt; break; }; done
# arm is 32-bit ARMv7 (older NAS and boxes); the image's TARGETARCH for linux/arm/v7 is "arm".
for arch in amd64 arm64 arm; do
  CGO_ENABLED=0 GOOS=linux GOARCH=$arch GOARM=7 go build -trimpath \
    -ldflags "-s -w -X main.version=$v -X main.commit=${commit:0:7} -X main.repo=$repo" \
    -o dist/$arch/trackferry ./cmd/trackferry
done
# The television apps, one per ABI, signed with the key in .private (never in Git).
tv() {
  [ -f .private/trackferry-tv.properties ] || { echo "缺少 .private/trackferry-tv.properties，电视应用无法签名" >&2; exit 1; }
  [ -f android-tv/local.properties ] || [ -n "${ANDROID_HOME:-}" ] || { echo "找不到 Android SDK：设置 ANDROID_HOME 或 android-tv/local.properties" >&2; exit 1; }
  (cd android-tv && ./gradlew --no-daemon -q clean testDebugUnitTest assembleRelease)
  sdk="${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' android-tv/local.properties)}"
  signer="$(ls -d "$sdk"/build-tools/*/ | sort -V | tail -1)apksigner"
  for abi in armeabi-v7a arm64-v8a; do
    f="android-tv/app/build/outputs/apk/release/app-$abi-release.apk"
    "$signer" verify "$f" >/dev/null || { echo "$f 没有签名" >&2; exit 1; }
    "$signer" verify --print-certs "$f" | grep -q "CN=TrackFerry TV" || { echo "$f 不是用电视发版密钥签的" >&2; exit 1; }
    cp "$f" "dist/trackferry-tv-$v-android-$abi.apk"
  done
}
app() {
  local sdk signer f
  [ -f .private/trackferry-app.properties ] || { echo "缺少 .private/trackferry-app.properties，安卓应用无法签名" >&2; exit 1; }
  [ -f android-native/local.properties ] || [ -n "${ANDROID_HOME:-}" ] || { echo "找不到 Android SDK：设置 ANDROID_HOME 或 android-native/local.properties" >&2; exit 1; }
  sdk="${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' android-native/local.properties)}"
  (cd android-native && ANDROID_HOME="$sdk" ./gradlew --no-daemon -q testDebugUnitTest assembleRelease)
  signer="$(ls -d "$sdk"/build-tools/*/ | sort -V | tail -1)apksigner"
  f="android-native/app/build/outputs/apk/release/app-release.apk"
  python3 scripts/check-native.py --apk "$f"
  "$signer" verify "$f" >/dev/null || { echo "$f 没有签名" >&2; exit 1; }
  "$signer" verify --print-certs "$f" | grep -Eq 'CN=TrackFerry($|,)' || { echo "$f 不是用应用密钥签的" >&2; exit 1; }
  cp "$f" "dist/trackferry-android-$v.apk"
}

# The fnOS packages, one per architecture. Signed when this machine has the fnOS developer
# certificate (.private/, .private/fnos/ or fnpack cert import); sideloading works either way,
# the app center only accepts signed uploads.
fpk() {
  local sign=() fp
  fp="$(command -v fnpack || echo "$HOME/bin/fnpack")"
  if [ -f .private/fnos/developer.key ] || [ -f .private/developer.key ] ||
     { [ -x "$fp" ] && ! "$fp" cert status 2>&1 | grep -qi 'not configured\|missing'; }; then
    sign=(--sign)
  else
    echo "  没有飞牛开发者证书：fpk 不签名（侧载能装，上架应用中心要签名）"
  fi
  fnos-app/build.sh ${sign[@]+"${sign[@]}"}
}

step 电视应用
tv
step 安卓应用
app
step Windows 安装包
bash scripts/build-windows-client.sh
step 飞牛应用包
fpk
shasum -a 256 "dist/trackferry-android-$v.apk" "dist/trackferry-windows-$v-x64-setup.exe" \
  "dist/trackferry-tv-$v-android-arm64-v8a.apk" "dist/trackferry-tv-$v-android-armeabi-v7a.apk" > dist/.native-checksums
printf '%s\n' "$commit" > "$built"
fi
native_android="dist/trackferry-android-$v.apk"
native_windows="dist/trackferry-windows-$v-x64-setup.exe"
go run ./scripts/sign "$v" android-app/universal "$native_android" > "$native_android.sig"
go run ./scripts/sign "$v" windows/x64 "$native_windows" > "$native_windows.sig"
for abi in armeabi-v7a arm64-v8a; do
  f="dist/trackferry-tv-$v-android-$abi.apk"
  go run ./scripts/sign "$v" "android/$abi" "$f" > "$f.sig"
done
scripts/check-release.sh --assets
if [ "${1:-}" = --build ]; then bx -t "$image:$v"; DOCKERFILE=build/Dockerfile.ffmpeg bx -t "$image:$v-ffmpeg"; exit; fi

step 镜像
git fetch -q origin main
git merge-base --is-ancestor HEAD origin/main || { echo "先推送 main：git push origin main" >&2; exit 1; }
if out="$(docker buildx imagetools inspect "$image:$v" --format '{{json .Image}}' 2>&1)"; then
  grep -q "$commit" <<< "$out" || { echo "$image:$v 已由别的提交发布，版本号不能重用" >&2; exit 1; }
  echo "$image:$v 已在 Docker Hub"
else
  grep -qiE "not found|does not exist|insufficient_scope|denied" <<< "$out" || { echo "$out" >&2; exit 1; }
  retry bx -t "$image:$v" --push
fi
# Always: an earlier run may have stopped between the image and these.
retry docker buildx imagetools create -t "$image:${v%.*}" -t "$image:latest" "$image:$v"
# The same binary with ffmpeg, for the "无损转 MP3" switch: tags $v-ffmpeg, x.y-ffmpeg, ffmpeg.
if out="$(docker buildx imagetools inspect "$image:$v-ffmpeg" --format '{{json .Image}}' 2>&1)"; then
  grep -q "$commit" <<< "$out" || { echo "$image:$v-ffmpeg 已由别的提交发布，版本号不能重用" >&2; exit 1; }
  echo "$image:$v-ffmpeg 已在 Docker Hub"
else
  grep -qiE "not found|does not exist|insufficient_scope|denied" <<< "$out" || { echo "$out" >&2; exit 1; }
  DOCKERFILE=build/Dockerfile.ffmpeg retry bx -t "$image:$v-ffmpeg" --push
fi
retry docker buildx imagetools create -t "$image:${v%.*}-ffmpeg" -t "$image:ffmpeg" "$image:$v-ffmpeg"

step "标签与 Release"
git rev-parse -q --verify "refs/tags/$tag" >/dev/null || scripts/release-notes.sh "$v" | git tag -a "$tag" --cleanup=whitespace -F -
retry git push origin "$tag"
# What the settings page installs: the binary of each platform with its signature.
assets=(compose.yaml dist/trackferry-homeassistant.zip)
mkdir -p dist
git archive --format=zip -o dist/trackferry-homeassistant.zip HEAD custom_components/trackferry # unpacks into the configuration folder
# Named trackferry-<version>-<os>-<arch>, as internal/update ServerAssets and TVAssets ask.
# Since 1.12.0 they no longer go up again under the names before 1.9.0: servers that old update
# by pulling the image (docs/deployment.md).
for arch in amd64 arm64 arm; do
  name=$arch; [ $arch = arm ] && name=armv7
  f="dist/trackferry-$v-linux-$name"
  cp "dist/$arch/trackferry" "$f"
  go run ./scripts/sign "$v" "$arch" "$f" > "$f.sig"
  assets+=("$f" "$f.sig")
done
# The fnOS packages: plain downloads too.
for a in x86 arm; do
  f="dist/trackferry-$v-fnos-$a.fpk"
  go run ./scripts/sign "$v" "fnos/$a" "$f" > "$f.sig"
  assets+=("$f" "$f.sig")
done
assets+=("$native_android" "$native_android.sig" "$native_windows" "$native_windows.sig")
for abi in armeabi-v7a arm64-v8a; do
  f="dist/trackferry-tv-$v-android-$abi.apk"
  assets+=("$f" "$f.sig")
done
if have="$(gh release view "$tag" -R "$repo" --json assets --jq '.assets[].name' 2>/dev/null)"; then
  missing=0
  for f in "${assets[@]}"; do grep -qx "$(basename "$f")" <<< "$have" || missing=1; done
  if [ $missing = 1 ]; then retry gh release upload "$tag" -R "$repo" --clobber "${assets[@]}"; else echo "Release 已存在"; fi
  scripts/release-body.sh "$v" | gh release edit "$tag" -R "$repo" --notes-file - >/dev/null # the guide follows the script
else
  scripts/release-body.sh "$v" > dist/release-notes.md # a file: a retry reads it again
  retry gh release create "$tag" -R "$repo" --verify-tag --title "TrackFerry $v" --notes-file dist/release-notes.md "${assets[@]}"
fi
