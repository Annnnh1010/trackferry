import json
from pathlib import Path
import runpy
import unittest
from unittest.mock import patch


gate = runpy.run_path(str(Path(__file__).with_name("check-native.py")))
check = gate["check"]


class FailingContracts(unittest.TestCase):
    def reject(self, path, mutate):
        original = gate["read"]

        def read(name, staged):
            content = original(name, staged)
            if name != path:
                return content
            changed = mutate(content)
            self.assertNotEqual(changed, content)
            return changed

        with patch.dict(check.__globals__, read=read), self.assertRaises(ValueError):
            check()

    def test_jni_width(self):
        self.reject(gate["APP"] + "/core/TfCoreBridge.kt", lambda text: text.replace("nativeDspClose(handle: Long)", "nativeDspClose(handle: Int)"))

    def test_csharp_marshalling(self):
        self.reject(gate["WIN"] + "/Native/TfCoreNative.cs", lambda text: text.replace("LPUTF8Str", "LPStr", 1))

    def test_missing_header(self):
        self.reject("native-core/include/tf_core.h", lambda text: text.replace("tf_core_sync_library_all", "tf_core_unexpected"))

    def test_new_rule_without_fixture(self):
        self.reject(gate["RUST"] + "/client_policy.rs", lambda text: text.replace("enum Request {", "enum Request {\n    NewOperation,"))

    def test_missing_case(self):
        self.reject("native-core/testdata/mirror.json", lambda text: json.dumps([case for case in json.loads(text) if case["request"]["op"] != "page"]))

    def test_version_drift(self):
        self.reject(gate["WIN"] + "/Native/ClientPolicy.cs", lambda text: text.replace("version == ", "version == 999"))

    def test_production_call_removed(self):
        self.reject(gate["WIN"] + "/Data/CoreMusicRepository.cs", lambda text: text.replace("ClientPolicy.PlaylistProgress(", "LocalProgress("))

    def test_kotlin_typo(self):
        self.reject(gate["APP"] + "/network/RouteSelector.kt", lambda text: text.replace('clientPolicy("quality")', 'clientPolicy("qualities")'))

    def test_release_omits_native_verification(self):
        self.reject("scripts/publish.sh", lambda text: text.replace("python3 scripts/check-native.py --apk", "# skipped"))


if __name__ == "__main__":
    unittest.main()
