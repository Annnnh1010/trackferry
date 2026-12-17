import argparse
import ctypes
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile


ROOT = Path.cwd() if __file__ == "<stdin>" else Path(__file__).resolve().parents[1]
RUST = "native-core/crates/tf-core/src"
WIN = "windows-native/src/TrackFerry.CoreBridge"
APP = "android-native/app/src/main/java/com/trackferry/nativeapp"
JNI = "Java_com_trackferry_nativeapp_core_TfCoreBridge_"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read(path, staged):
    if staged:
        return subprocess.check_output(["git", "show", ":" + path], cwd=ROOT).decode()
    return (ROOT / path).read_text(encoding="utf-8")


def unique(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, f"重复声明 {key}")
        result[key] = value
    return result


def args_of(raw):
    return [part.strip() for part in raw.split(",") if part.strip() and part.strip() != "void"]


def rust_signatures(source, abi):
    pattern = rf'#\[no_mangle\]\s+pub (?:unsafe )?extern "{abi}" fn (\w+)\s*\(([^)]*)\)\s*(?:->\s*([^{{]+))?\s*{{'
    types = {
        "*const c_char": "string", "*mut c_char": "ptr", "*mut TfCoreHandle": "ptr",
        "*mut std::ffi::c_void": "ptr", "i32": "int", "u32": "uint", "u64": "ulong",
        "jint": "Int", "jlong": "Long", "jboolean": "Boolean", "JString": "String",
        "jstring": "String", "JByteBuffer": "ByteBuffer", "JFloatArray": "FloatArray",
    }
    result = []
    for name, raw, output in re.findall(pattern, source):
        fields = [part.split(":", 1)[1].strip() for part in args_of(raw)]
        if abi == "system":
            require(name.startswith(JNI) and fields[:2] == ["JNIEnv", "JClass"], f"JNI 包或签名不符 {name}")
            name = name[len(JNI):]
            fields = fields[2:]
        result.append((name, [types[output.strip()] if output else "void"] + [types[field] for field in fields]))
    require(result, f"未找到 Rust {abi} 导出")
    return unique(result)


def header_signatures(source):
    types = {"void": "void", "char*": "ptr", "void*": "ptr", "TfCoreHandle*": "ptr",
             "constchar*": "string", "uint32_t": "uint", "int32_t": "int", "uint64_t": "ulong"}
    source = re.sub(r"/\*.*?\*/", "", source, flags=re.S)
    result = []
    for output, name, raw in re.findall(r"^\s*([\w ]+\s*\*?)\s*(tf_\w+)\s*\(([^)]*)\)\s*;", source, re.M):
        fields = [re.sub(r"\w+$", "", part) for part in args_of(raw)]
        result.append((name, [types[re.sub(r"\s+", "", field)] for field in [output] + fields]))
    return unique(result)


def windows_signatures(source):
    result = []
    pattern = r"\[DllImport\(([^]]+)\)\]\s*(?:public|internal|private) static extern (\w+) (tf_\w+)\s*\((.*?)\);"
    for attr, output, name, raw in re.findall(pattern, source, re.S):
        require("CallingConvention.Cdecl" in attr and "ExactSpelling = true" in attr, f"C ABI 调用约定不符 {name}")
        fields = []
        for part in args_of(raw):
            if "string" in part:
                require("UnmanagedType.LPUTF8Str" in part, f"缺少 UTF-8 标注 {name}")
                fields.append("string")
            else:
                field = part.split()[0]
                fields.append("ptr" if field == "IntPtr" or field.startswith("SafeTf") else field)
        result.append((name, ["ptr" if output == "IntPtr" else output] + fields))
    return unique(result)


def android_signatures(source):
    pattern = r"external fun (\w+)\s*\(([^)]*)\)(?:\s*:\s*(\w+))?"
    return unique((name, [output or "void"] + [part.split(":")[1].strip().rstrip("?") for part in args_of(raw)])
                  for name, raw, output in re.findall(pattern, source))


def equal_signatures(label, exports, bindings):
    for name in sorted(set(exports) | set(bindings)):
        require(exports.get(name) == bindings.get(name),
                f"{label} {name} 与 Rust 不一致，Rust={exports.get(name)} 绑定={bindings.get(name)}")


def commands(source, enum):
    body = re.search(rf"enum {enum}\s*{{(.*?)^}}", source, re.M | re.S)
    require(body, f"找不到 {enum}")
    names = re.findall(r"^    ([A-Z]\w*)\s*[({,]", body.group(1), re.M)
    require(names, f"无法枚举 {enum}")
    return {re.sub(r"(?<!^)(?=[A-Z])", "_", name).lower() for name in names}


def callers(text, operations):
    kotlin = "\n".join(text(f"{APP}/{file}.kt") for file in [
        "core/TfCoreBridge", "core/SourceCatalog", "network/RouteSelector", "network/ClientApiService",
        "model/Models", "data/NetworkRepository",
    ])
    csharp = text(f"{WIN}/Native/ClientPolicy.cs")
    android = set(re.findall(r'clientPolicy\(\s*"(\w+)"', kotlin))
    windows = set(re.findall(r'\bop\s*=\s*"(\w+)"|"op"\s*:\s*"(\w+)"', csharp))
    for label, actual in [("安卓", android), ("Windows", {left or right for left, right in windows})]:
        require(actual == operations, f"{label} 策略调用缺失或拼写错误 {sorted(actual ^ operations)}")
    consumers = "\n".join(text(f"{WIN}/{file}.cs") for file in [
        "Data/CoreMusicRepository", "Data/CoreMusicRepository.LibraryMirror", "Data/NetworkRouteManager",
        "Data/HttpTrackFerryApiClient", "Models/MultiUserModels", "Models/SourceNames", "Native/TfCoreNative",
    ])
    for method in re.findall(r'(?:public|internal) static [^\n]+?\s+(\w+)\(', csharp):
        if method != "Query":
            require(f"ClientPolicy.{method}(" in consumers, f"Windows 缺少业务调用 ClientPolicy.{method}")
    app = kotlin + text(f"{APP}/player/PlaybackStore.kt") + text(f"{APP}/core/LyricsParser.kt") + text(f"{APP}/player/AudioDspController.kt")
    for marker in ["TfCoreBridge.writeOutcome(", "TfCoreBridge.clientQueueCall(", "TfCoreBridge.parseLyrics(",
                   "TfCoreBridge.mirrorCall(", "TfCoreBridge.processDsp("]:
        require(marker in app, f"安卓缺少业务调用 {marker}")
    queue = text(f"{WIN}/Data/LibraryPlaybackQueue.cs")
    require(set(re.findall(r'op\s*=\s*"(\w+)"', queue)) == commands(text(f"{RUST}/library_queue.rs"), "Command"),
            "Windows 分页队列命令与 Rust 不一致")


def check_vectors(enum, operations, cases):
    names = set()
    covered = set()
    for case in cases:
        name = case["name"]
        require(name and name not in names, f"{enum} 用例重名 {name}")
        names.add(name)
        request = case["request"]
        require(request["op"] in operations, f"{name} 未知命令 {request['op']}")
        require(("expected" in case) != (case.get("error") is True), f"{name} 必须指定唯一的预期结果")
        if "expected" in case:
            covered.add(request["op"])
    require(covered == operations, f"{enum} 缺少成功用例 {sorted(operations - covered)}")
    require(any(case.get("error") for case in cases), f"{enum} 未覆盖错误返回")


def check_report(path, suite, required):
    report = Path(path) / f"TEST-{suite}.xml"
    root = ET.parse(report).getroot()
    names = {test.get("name") for test in root.findall("testcase")}
    require(names.issuperset(required) and all(root.get(field) == "0" for field in ("skipped", "errors", "failures")),
            f"{suite} 失败、跳过或缺少测试 {sorted(required - names)}")


def check_reports(path):
    check_report(path, "com.trackferry.nativeapp.data.RemoteControlContractTest", {
        "remoteSeekUsesTheProtocolFieldForEachTargetType",
    })
    check_report(path, "com.trackferry.nativeapp.core.NativePolicyContractTest", {
        "nativePlaybackAndLyricsMatchSharedBehavior", "sharedVectorsCrossTheActualJniBridge",
        "pcmThroughMedia3AndJniTracksPeaksAndReturnsToExactBypass", "productionAdaptersUseCoreResults",
    })


def verify_revision(revision):
    with tempfile.TemporaryDirectory(prefix="tf-core-check-") as folder:
        archive = subprocess.Popen(["git", "archive", "--format=tar", revision], stdout=subprocess.PIPE, cwd=ROOT)
        with archive.stdout:
            subprocess.run(["tar", "-xf", "-", "-C", folder], stdin=archive.stdout, check=True)
        require(archive.wait() == 0, "无法读取将要推送的提交")
        subprocess.run(["bash", "scripts/check-native.sh"], cwd=folder, check=True)


def check(staged=False, library=None, apk=None):
    def text(path):
        return read(path, staged)

    if staged:
        sources = subprocess.check_output(["git", "ls-files", "-z", "--", RUST], cwd=ROOT).decode().split("\0")
    else:
        sources = [str(path.relative_to(ROOT)) for path in (ROOT / RUST).rglob("*.rs")]
    core = "\n".join(text(path) for path in sources if path.endswith(".rs"))
    for path, markers in {
        "scripts/hooks/pre-commit": ["scripts/check-native.py", "--staged"],
        "scripts/hooks/pre-push": ["scripts/check-native.py", "--revision"],
        "scripts/check-native.sh": ["--jni-report android-native/app/build/native-contract/testDebugUnitTest/xml", "--tv-report",
                                    "dotnet run --project windows-native/contract", "TestClientOpenAPIRegistration",
                                    "TrackFerryApiClientTests", "RemoteControlContractTest", "TestClientV1MultiUserAuthAndPairing"],
        "scripts/publish.sh": ["bash scripts/check-native.sh", "scripts/check-native.py --apk"],
        "scripts/release.sh": ["bash scripts/check-native.sh"],
        "windows-native/installer/build.ps1": ["test-policy.ps1", "windows-native\\contract", "tf_core.dll"],
        "android-native/app/build.gradle.kts": ["buildReleaseCore", "mergeReleaseJniLibFolders", "it.inputs.file(path)"],
        ".github/workflows/native-contract.yml": ["pull_request:", "bash scripts/check-native.sh", "windows-native/contract"],
    }.items():
        content = "\n".join(line for line in text(path).splitlines() if not line.lstrip().startswith("#"))
        for marker in markers:
            require(marker in content, f"{path} 缺少检查步骤 {marker}")
    kotlin = text(f"{APP}/core/TfCoreBridge.kt")
    windows = text(f"{WIN}/Native/TfCoreNative.cs")
    exports = rust_signatures(core, "C")
    bindings = rust_signatures(core, "system")
    declared = re.findall(r'extern "(?:C|system)" fn ((?:tf_|Java_)\w+)', core)
    require(len(declared) == len(exports) + len(bindings), "有未解析或缺少 no_mangle 的导出")
    equal_signatures("C 头文件", exports, header_signatures(text("native-core/include/tf_core.h")))
    equal_signatures("Windows P/Invoke", exports, windows_signatures(windows))
    equal_signatures("Android JNI", bindings, android_signatures(kotlin))
    policy = text(f"{RUST}/client_policy.rs")
    cases = json.loads(text("native-core/testdata/policy_cases.json"), object_pairs_hook=unique)
    check_vectors("Request", commands(policy, "Request"), cases)
    callers(text, commands(policy, "Request"))
    version = next(case["expected"] for case in cases if case["request"]["op"] == "contract")
    for path, source, pattern in [
        ("Rust", policy, r"Request::Contract\s*=>\s*json!\((\d+)\)"),
        ("Windows", text(f"{WIN}/Native/ClientPolicy.cs"), r"version\s*==\s*(\d+)"),
        ("Android", kotlin, r'clientPolicy\("contract"\).*?==\s*(\d+)'),
    ]:
        found = re.search(pattern, source)
        require(found and int(found.group(1)) == version, f"{path} 核心契约版本与用例不同")
    for enum, file, fixture in [("ClientQueueCommand", "queue", "queue"), ("LibraryCommand", "library_mirror", "mirror")]:
        vectors = json.loads(text(f"native-core/testdata/{fixture}.json"), object_pairs_hook=unique)
        check_vectors(enum, commands(text(f"{RUST}/{file}.rs"), enum), vectors)
    for filename, columns in [("lyrics", 3), ("playback", 5)]:
        rows = text(f"native-core/testdata/{filename}.tsv").splitlines()
        require(rows and all(len(row.split("\t")) == columns for row in rows), f"{filename} 用例为空或列数有误")
    require({row.split("\t")[0] for row in rows} == {"order", "one", "shuffle", "loop"}, "播放模式没有全部覆盖")
    if library:
        loaded = ctypes.CDLL(str(Path(library).resolve()))
        for symbol in list(exports) + [JNI + name for name in bindings]:
            require(hasattr(loaded, symbol), f"编译产物缺少导出 {symbol}")
    if apk:
        with zipfile.ZipFile(apk) as archive:
            files = [name for name in archive.namelist() if name.endswith("/libtf_core.so")]
            expected = {f"lib/{abi}/libtf_core.so" for abi in ["arm64-v8a", "armeabi-v7a"]}
            require(set(files) == expected and len(files) == 2, f"Release 包 ABI 不完整 {files}")
            for name in files:
                content = archive.read(name)
                original = (ROOT / "android-native/app/src/main/jniLibs" / name[4:]).read_bytes()
                require(hashlib.sha256(content).digest() == hashlib.sha256(original).digest(), f"安装包里的 {name} 与本次编译不同")
                for symbol in bindings:
                    require((JNI + symbol).encode() + b"\0" in content, f"{name} 未包含 {symbol}")
    print(f"tf-core v{version} · C/Windows {len(exports)} · JNI {len(bindings)} · 策略 {len(cases)} · 队列与曲库命令覆盖通过")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--staged", action="store_true")
    parser.add_argument("--library")
    parser.add_argument("--apk")
    parser.add_argument("--jni-report")
    parser.add_argument("--tv-report")
    parser.add_argument("--revision")
    try:
        args = parser.parse_args()
        if args.revision:
            verify_revision(args.revision)
        else:
            check(args.staged, args.library, args.apk)
            if args.jni_report:
                check_reports(args.jni_report)
            if args.tv_report:
                check_report(args.tv_report, "com.trackferry.tv.LyricsTest", {"commonTimeline"})
    except (ValueError, KeyError, OSError, StopIteration, subprocess.CalledProcessError) as error:
        sys.exit(f"tf-core 检查失败，{error}")
