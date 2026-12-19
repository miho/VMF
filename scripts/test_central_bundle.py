"""Exercise the local Maven release planner without a registry or signing key."""

from contextlib import redirect_stderr, redirect_stdout
import hashlib
import json
from io import BytesIO, StringIO
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import central_bundle as bundle


def jar(manifest):
    data = BytesIO()
    with ZipFile(data, "w") as archive:
        archive.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n" + manifest)
    return data.getvalue()


class BundleTests(unittest.TestCase):
    def test_revision_must_be_in_the_main_section(self):
        full = "a" * 64
        folded = f"Build-Revision: {full[:54]}\r\n {full[54:]}\r\n"
        self.assertEqual(full, bundle.jar_revision("vmf.jar", jar(folded)))
        for invalid in [b"invalid", jar(""), jar("Build-Revision: abc\n"), jar(folded * 2),
                        jar("\r\nName: file\r\n" + folded)]:
            with self.assertRaisesRegex(ValueError, "vmf.jar"):
                bundle.jar_revision("vmf.jar", invalid)

    def test_snapshot_uses_current_build_only_and_keeps_marker_pom_only(self):
        with TemporaryDirectory() as work:
            folder = Path(work)
            artifact = bundle.MARKER
            (folder / "maven-metadata.xml").write_text(f"""
                <metadata><groupId>{bundle.GROUP}</groupId><artifactId>{artifact}</artifactId>
                  <version>0.5.1-SNAPSHOT</version><versioning><snapshot>
                    <timestamp>20261219.114512</timestamp><buildNumber>2</buildNumber>
                  </snapshot></versioning></metadata>""")
            (folder / f"{artifact}-0.5.1-20261218.111111-1.pom").write_bytes(b"old")
            (folder / f"{artifact}-0.5.1-20261219.114512-2.pom").write_bytes(b"new")
            self.assertEqual(bundle.gradle_files(folder, artifact, "0.5.1-SNAPSHOT"),
                             {f"{artifact}-0.5.1-SNAPSHOT.pom": b"new"})

    def test_rejects_mixed_versions_and_unresolved_maven_plugin(self):
        def pom(version, dep):
            return f"""<project xmlns="http://maven.apache.org/POM/4.0.0">
                <groupId>{bundle.GROUP}</groupId><artifactId>{bundle.MAVEN_PLUGIN}</artifactId>
                <version>{version}</version><dependencies><dependency><groupId>{bundle.GROUP}</groupId>
                <artifactId>vmf</artifactId><version>{dep}</version></dependency></dependencies></project>"""

        bundle.verify_pom(pom("0.6.0", "0.6.0"), bundle.MAVEN_PLUGIN, "0.6.0")
        for version, dep in [("${revision}", "0.6.0"), ("0.6.0", "0.5.1-SNAPSHOT"), ("0.6.0", "0.5.0")]:
            with self.assertRaises(ValueError):
                bundle.verify_pom(pom(version, dep), bundle.MAVEN_PLUGIN, "0.6.0")

    def test_release_checks_module_hashes_and_dependencies(self):
        with TemporaryDirectory() as work:
            folder = Path(work)
            module = folder / "vmf-0.6.0.module"
            (folder / "vmf-0.6.0.pom").write_bytes(b"pom")
            assets = []
            for suffix in bundle.JARS:
                jar = folder / ("vmf-0.6.0" + suffix)
                jar.write_bytes(b"jar")
                assets.append({"url": jar.name, "sha256": hashlib.sha256(b"jar").hexdigest()})
            dependency = {"group": bundle.GROUP, "module": "vmf-runtime", "version": {"requires": "0.6.0"}}
            metadata = {"component": {"group": bundle.GROUP, "module": "vmf", "version": "0.6.0"},
                        "variants": [{"files": assets, "dependencies": [dependency]}]}
            module.write_text(json.dumps(metadata))
            self.assertEqual(len(bundle.gradle_files(folder, "vmf", "0.6.0")), 5)
            for constraint in [None, {"strictly": "0.6.0"}, {"prefers": "0.6.0"}]:
                if constraint is None:
                    dependency.pop("version")
                else:
                    dependency["version"] = constraint
                module.write_text(json.dumps(metadata))
                with self.assertRaisesRegex(ValueError, "vmf: Gradle dependency eu.mihosoft.vmf:vmf-runtime"):
                    bundle.gradle_files(folder, "vmf", "0.6.0")
            dependency["version"] = {"requires": "0.5.1-SNAPSHOT"}
            module.write_text(json.dumps(metadata))
            with self.assertRaisesRegex(ValueError, "mismatched Gradle"):
                bundle.gradle_files(folder, "vmf", "0.6.0")
            dependency["version"]["requires"] = "0.6.0"
            module.write_text(json.dumps(metadata))
            (folder / "vmf-0.6.0.jar").write_bytes(b"stale")
            with self.assertRaisesRegex(ValueError, "jar does not match"):
                bundle.gradle_files(folder, "vmf", "0.6.0")

    def test_sync_is_optional_and_advanced_projects_stay_out(self):
        with TemporaryDirectory() as work:
            root = Path(work)
            target = root / "maven-plugin/target"
            target.mkdir(parents=True)
            (target / ".flattened-pom.xml").write_bytes(b"pom")
            for suffix in bundle.JARS:
                (target / f"vmf-maven-plugin-0.6.0{suffix}").write_bytes(b"jar")

            revisions = {}

            def payload(folder, name, version):
                data = {f"{name}-{version}.pom": b"pom"}
                if name != bundle.MARKER:
                    revision = revisions.get(name, "a" * 40)
                    data[f"{name}-{version}.jar"] = jar(f"Build-Revision: {revision}\r\n")
                return data

            with patch.object(bundle, "gradle_files", side_effect=payload), patch.object(bundle, "verify_pom"):
                base = {p.parent.parent.name for p in bundle.collect(root, "0.6.0")}
                optional = {p.parent.parent.name for p in bundle.collect(root, "0.6.0", include_sync=True)}
                revisions["vmf-sync"] = "b" * 40
                with self.assertRaisesRegex(ValueError, "vmf-sync-0.6.0.jar: Build-Revision"):
                    bundle.collect(root, "0.6.0", include_sync=True)
                bundle.collect(root, "0.6.0")
                revisions["vmf-jackson"] = "c" * 40
                with self.assertRaisesRegex(ValueError, "vmf-jackson-0.6.0.jar: Build-Revision"):
                    bundle.collect(root, "0.6.0")
            self.assertEqual(base, {"vmf", "vmf-runtime", "vmf-gradle-plugin", "eu.mihosoft.vmf.gradle.plugin",
                                    "vmf-maven-plugin", "vmf-jackson", "vmf-protobuf"})
            self.assertEqual(optional, base | {"vmf-sync"})

    def test_unsigned_layout_and_estimate(self):
        with TemporaryDirectory() as work:
            folder = Path(work) / "staging"
            files = {Path("example/model.jar"): b"sample"}
            bundle.prepare(files, folder)
            jar = folder / "example/model.jar"
            self.assertEqual(jar.read_bytes(), b"sample")
            self.assertEqual(jar.with_suffix(".jar.sha256").read_text(), hashlib.sha256(b"sample").hexdigest())
            staged = list(jar.parent.iterdir())
            self.assertEqual(len(staged), 5)
            self.assertEqual(bundle.estimate(files, 2),
                             (2, 12, 2 * (sum(p.stat().st_size for p in staged) + bundle.SIGNATURE_ALLOWANCE)))
            with self.assertRaises(FileExistsError):
                bundle.prepare(files, folder)

    def test_each_limit_is_checked_before_staging(self):
        with patch.object(bundle, "collect", return_value={Path("demo.jar"): b"sample"}), \
                patch.object(bundle, "prepare") as stage, redirect_stdout(StringIO()), redirect_stderr(StringIO()):
            for limit in [("0", "6", "1"), ("1", "5", "1"), ("1", "6", "0.001")]:
                self.assertEqual(bundle.main(["--prepare", "out", "--remaining", *limit]), 1)
            self.assertEqual(bundle.main(["--releases", "2", "--remaining", "1", "12", "1"]), 1)
            stage.assert_not_called()
            self.assertEqual(bundle.main(["--remaining", "1", "6", "1"]), 0)
            with self.assertRaises(SystemExit):
                bundle.main(["--remaining", "1", "6", "NaN"])


if __name__ == "__main__":
    unittest.main()
