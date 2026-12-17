#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
python3 scripts/check-native.py
python3 scripts/test-native-gate.py
go test -count=1 ./internal/api -run 'TestGoRustWireContractGolden|TestClientMusicEndpointsAndOutputsHandoff|TestClientOpenAPIRegistration|TestClientV1MultiUserAuthAndPairing'
node --experimental-strip-types --test web/tests/sharedPlayback.test.ts
(cd native-core && cargo test --locked --workspace --features tf-core/jni-test && cargo build --locked -p tf-core --features jni-test)
case "$(uname -s)" in
  Darwin) library=libtf_core.dylib ;;
  Linux) library=libtf_core.so ;;
  *) echo "请在 macOS 或 Linux 执行跨端检查" >&2; exit 1 ;;
esac
target_dir="$(cd native-core && cargo metadata --locked --no-deps --format-version 1 | python3 -c 'import json,sys;print(json.load(sys.stdin)["target_directory"])')"
library="$target_dir/debug/$library"
python3 scripts/check-native.py --library "$library"
dotnet run --project windows-native/contract -p:NuGetAudit=false -- "$library" native-core/testdata
dotnet test windows-native/tests/TrackFerry.Desktop.Tests -p:NuGetAudit=false --filter 'FullyQualifiedName~TrackFerryApiClientTests' --nologo
if [ -z "${JAVA_HOME:-}" ] && [ -x /opt/homebrew/opt/openjdk@17/bin/java ]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17
fi
if [ -z "${ANDROID_HOME:-}" ] && [ -d "$HOME/Library/Android/sdk" ]; then
  export ANDROID_HOME="$HOME/Library/Android/sdk"
fi
(cd android-native && ./gradlew -q :app:testDebugUnitTest --tests '*.NativePolicyContractTest' --tests '*.RemoteControlContractTest' "-PtrackferryNativeTestLibrary=$library")
python3 scripts/check-native.py --jni-report android-native/app/build/native-contract/testDebugUnitTest/xml
(cd android-tv && ./gradlew -q :app:testDebugUnitTest --tests '*.LyricsTest')
python3 scripts/check-native.py --tv-report android-tv/app/build/test-results/testDebugUnitTest
