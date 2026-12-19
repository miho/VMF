"""Offline checks for the public package report."""

from contextlib import redirect_stdout
from http.client import IncompleteRead
from io import BytesIO, StringIO
import unittest
from unittest.mock import patch
from urllib.error import HTTPError

import check_package_registries as report


class RegistryTests(unittest.TestCase):
    def test_snapshot_coordinates(self):
        rows = list(report.packages("0.5.1-SNAPSHOT"))
        self.assertEqual({name for registry, name, _, _ in rows if registry == "Maven"},
                         {"vmf", "vmf-runtime", "vmf-gradle-plugin", "eu.mihosoft.vmf.gradle.plugin",
                          "vmf-jackson", "vmf-protobuf", "vmf-maven-plugin", "vmf-grpc", "vmf-sync"})
        self.assertEqual(len(rows), 18)
        self.assertEqual({name for _, name, _, _ in rows if name.lower().endswith("sync")},
                         {"vmf-sync", "Mihosoft.Vmf.Sync", "@mihosoft/vmf-sync", "mihosoft-vmf-sync"})
        for registry, name, version, url in rows:
            self.assertEqual(version, "0.5.1.dev0" if registry == "PyPI" else "0.5.1-SNAPSHOT")
            if registry == "Maven":
                self.assertIn(f"/maven-snapshots/eu/mihosoft/vmf/{name}/{version}/", url)
        self.assertIn("/maven2/eu/mihosoft/vmf/vmf/", next(report.packages("0.5.0"))[3])

    def test_require_matching_runtime_before_sync_upload(self):
        rows = list(report.packages("0.5.1-preview.2", "all"))
        self.assertEqual([row[:3] for row in rows], [
            ("NuGet", "Mihosoft.Vmf.Runtime", "0.5.1-preview.2"),
            ("npm", "@mihosoft/vmf-runtime", "0.5.1-preview.2"),
            ("PyPI", "mihosoft-vmf-runtime", "0.5.1a2"),
        ])
        for registry, name, _, _ in rows:
            with self.subTest(registry=registry), redirect_stdout(StringIO()):
                with patch.object(report, "lookup", return_value=("version listed", True)) as lookup:
                    self.assertEqual(report.main(["--version", "0.5.1", "--require-runtime", registry.lower()]), 0)
                    lookup.assert_called_once()
                    self.assertEqual(lookup.call_args.args[0][1], name)
        for missing in [("no public listing (404)", True), ("package listed, version absent", True),
                        ("unknown (HTTP 403)", False)]:
            def lookup(row):
                return missing if row[0] == "PyPI" else ("version listed", True)

            with self.subTest(missing=missing), patch.object(report, "lookup", lookup), redirect_stdout(StringIO()):
                self.assertEqual(report.main(["--version", "0.5.1", "--require-runtime", "all"]), 1)

    def test_maven_metadata(self):
        def metadata(data):
            return b"<metadata><groupId>eu.mihosoft.vmf</groupId><artifactId>vmf-grpc</artifactId>" + data + b"</metadata>"

        snapshot = metadata(b"<version>0.5.1-SNAPSHOT</version><versioning><snapshot/></versioning>")
        release = metadata(b"<versioning><versions><version>0.5.0</version></versions></versioning>")
        self.assertEqual(report.versions("Maven", "vmf-grpc", snapshot), ["0.5.1-SNAPSHOT"])
        self.assertEqual(report.versions("Maven", "vmf-grpc", release), ["0.5.0"])
        with self.assertRaises(ValueError):
            report.versions("Maven", "vmf-protobuf", release)

    def test_versions_in_metadata(self):
        for registry, body, expected in [
            ("NuGet", b'{"versions":["0.5.1-snapshot"]}', "version listed"),
            ("npm", b'{"name":"pkg","versions":{"0.5.0":{}}}', "package listed, version absent"),
            ("PyPI", b'{"info":{"name":"pkg"},"releases":{"0.5.0":[{}],"0.5.1.dev0":[]}}',
             "package listed, version absent"),
        ]:
            with self.subTest(registry=registry), patch.object(report, "urlopen", return_value=BytesIO(body)):
                version = "0.5.1.dev0" if registry == "PyPI" else "0.5.1-SNAPSHOT"
                self.assertEqual(report.lookup((registry, "pkg", version, "url")), (expected, True))

    def test_only_404_is_conclusive_when_a_request_fails(self):
        for code in (404, 403, 429, 500):
            error = HTTPError("url", code, "", {}, None)
            output = StringIO()
            with self.subTest(code=code), patch.object(report, "urlopen", side_effect=error), redirect_stdout(output):
                self.assertEqual(report.main(["--version", "0.5.0"]), 0 if code == 404 else 1)
                self.assertIn("no public listing" if code == 404 else "unknown", output.getvalue())

    def test_incomplete_or_unexpected_responses_are_unknown(self):
        for response in (TimeoutError(), IncompleteRead(b""), BytesIO(b"<html>"),
                         BytesIO(b'{"name":"other","versions":{"0.5.0":{}}}'), BytesIO(b'{"versions":[]}')):
            with self.subTest(response=response), patch.object(report, "urlopen", side_effect=[response]):
                status, known = report.lookup(("npm", "pkg", "0.5.0", "url"))
                self.assertFalse(known)
                self.assertIn("unknown", status)


if __name__ == "__main__":
    unittest.main()
