#!/usr/bin/env python3
"""Checks for release-manifest.py:  python3 release-manifest-test.py   (no dependencies)."""
import importlib.util, json, os, pathlib, tempfile, unittest

spec = importlib.util.spec_from_file_location("rm", pathlib.Path(__file__).with_name("release-manifest.py"))
rm = importlib.util.module_from_spec(spec)
spec.loader.exec_module(rm)


class Manifest(unittest.TestCase):
    def test_native_installers_are_classified(self):
        self.assertEqual(rm.classify("DMS-Gateway-1.0.0-windows.msi", "1.0.0"), ("windows", "x64", "msi"))
        self.assertEqual(rm.classify("DMS-Gateway-1.0.0-linux-x64.deb", "1.0.0"), ("linux", "x64", "deb"))
        self.assertEqual(rm.classify("DMS-Gateway-1.0.0-linux-x64.rpm", "1.0.0"), ("linux", "x64", "rpm"))
        self.assertEqual(rm.classify("DMS-Gateway-1.0.0-macos-x64.pkg", "1.0.0"), ("macos", "x64", "pkg"))
        self.assertEqual(rm.classify("DMS-Gateway-1.0.0-macos-arm64.pkg", "1.0.0"), ("macos", "arm64", "pkg"))

    def test_portable_and_impossible_files_are_not(self):
        for name in ["DMS-Gateway-1.0.0-windows.zip", "DMS-Gateway-1.0.0-linux-x64.tar.gz", "dms-scan-gateway-1.0.0.jar",
                     "Install-DMS-Gateway.cmd", "DMS-Gateway-1.0.0-windows.exe",
                     "DMS-Gateway-1.0.0-windows-arm64.msi", "DMS-Gateway-1.0.0-linux-arm64.deb",
                     "DMS-Gateway-1.0.0-macos-x64.deb", "DMS-Gateway-1.0.0-windows.pkg", "DMS-Gateway-2.0.0-windows.msi"]:
            self.assertIsNone(rm.classify(name, "1.0.0"), name)

    def test_manifest_lists_only_native_installers_with_real_checksums(self):
        with tempfile.TemporaryDirectory() as d:
            for n in ["DMS-Gateway-1.0.0-windows.msi", "DMS-Gateway-1.0.0-linux-x64.deb", "DMS-Gateway-1.0.0-windows.zip",
                      "dms-scan-gateway-1.0.0.jar", "notes.txt"]:
                pathlib.Path(d, n).write_bytes(b"x" + n.encode())
            rm.main(d, "1.0.0")
            m = json.loads(pathlib.Path(d, "gateway-manifest.json").read_text())
            self.assertEqual(sorted(f["file"] for f in m["files"]),
                             ["DMS-Gateway-1.0.0-linux-x64.deb", "DMS-Gateway-1.0.0-windows.msi"])
            sums = pathlib.Path(d, "SHA256SUMS").read_text()
            self.assertNotIn("zip", sums)
            self.assertNotIn("jar", sums)

    def test_no_installers_is_an_error_not_an_empty_release(self):
        with tempfile.TemporaryDirectory() as d:
            pathlib.Path(d, "DMS-Gateway-1.0.0-windows.zip").write_bytes(b"x")
            with self.assertRaises(SystemExit):
                rm.main(d, "1.0.0")


if __name__ == "__main__":
    unittest.main()
