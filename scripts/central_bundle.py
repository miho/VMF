"""Rehearse one Maven Central deployment locally. Never sign, upload or read publishing credentials."""

import argparse
from decimal import Decimal, InvalidOperation
import hashlib
from io import BytesIO
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET
from zipfile import BadZipFile, ZipFile

ROOT = Path(__file__).resolve().parents[1]
GROUP = "eu.mihosoft.vmf"
MARKER = "eu.mihosoft.vmf.gradle.plugin"
MAVEN_PLUGIN = "vmf-maven-plugin"
GRADLE = {
    "vmf": "core",
    "vmf-runtime": "targets/java/runtime",
    "vmf-gradle-plugin": "gradle-plugin",
    MARKER: "gradle-plugin",
    "vmf-jackson": "targets/java/jackson",
    "vmf-protobuf": "targets/java/protobuf",
}
JARS = (".jar", "-sources.jar", "-javadoc.jar")
CHECKSUMS = ("md5", "sha1", "sha256", "sha512")
SIGNATURE_ALLOWANCE = 2048  # estimated ASCII-armored bytes per payload, not a Portal limit


def jar_revision(filename, data):
    try:
        with ZipFile(BytesIO(data)) as jar:
            manifest = jar.read("META-INF/MANIFEST.MF")
    except (BadZipFile, KeyError) as error:
        raise ValueError(f"{filename}: cannot read JAR manifest") from error
    # Only the main section identifies the build. Unfold continuation lines before reading it.
    main = manifest.replace(b"\r\n", b"\n").partition(b"\n\n")[0].replace(b"\n ", b"")
    revisions = re.findall(rb"^Build-Revision: (.*)$", main, re.M | re.I)
    if len(revisions) != 1 or not re.fullmatch(rb"[0-9a-f]{40}(?:[0-9a-f]{24})?", revisions[0]):
        raise ValueError(f"{filename}: expected a single full Git hash in Build-Revision")
    return revisions[0].decode("ascii")


def verify_pom(data, name, version):
    model = ET.fromstring(data)
    if tuple(model.findtext("{*}" + key) for key in ("groupId", "artifactId", "version")) != (GROUP, name, version):
        raise ValueError(f"{name}: wrong or unresolved POM coordinates")
    for dep in model.findall("./{*}dependencies/{*}dependency"):
        required = dep.findtext("{*}version", "")
        if dep.findtext("{*}groupId") == GROUP and required != version:
            raise ValueError(f"{name}: mismatched VMF dependency {required}")
        if not version.endswith("-SNAPSHOT") and required.endswith("-SNAPSHOT"):
            raise ValueError(f"{name}: snapshot dependency in release POM")


def gradle_files(folder, name, version):
    # Gradle keeps older timestamped snapshots in the same directory.
    resolved = version
    if version.endswith("-SNAPSHOT"):
        meta = ET.parse(folder / "maven-metadata.xml")
        if (meta.findtext("groupId"), meta.findtext("artifactId"), meta.findtext("version")) != (GROUP, name, version):
            raise ValueError(f"{name}: unexpected snapshot metadata")
        stamp = meta.findtext("versioning/snapshot/timestamp", "")
        build = meta.findtext("versioning/snapshot/buildNumber", "")
        if not re.fullmatch(r"[0-9]{8}\.[0-9]{6}", stamp) or not build.isdecimal():
            raise ValueError(f"{name}: invalid snapshot timestamp or build number")
        resolved = f"{version.removesuffix('-SNAPSHOT')}-{stamp}-{build}"
    suffixes = (".pom",) if name == MARKER else (".pom", ".module", *JARS)
    result = {f"{name}-{version}{s}": (folder / f"{name}-{resolved}{s}").read_bytes() for s in suffixes}
    if name != MARKER:
        module = json.loads(result[f"{name}-{version}.module"])
        component = module["component"]
        if (component["group"], component["module"], component["version"]) != (GROUP, name, version):
            raise ValueError(f"{name}: wrong Gradle module coordinates")
        verified = set()
        for variant in module["variants"]:
            for dep in variant.get("dependencies", []):
                coordinate = f"{dep['group']}:{dep['module']}"
                constraint = dep.get("version")
                required = constraint.get("requires") if isinstance(constraint, dict) else None
                if not isinstance(required, str) or not required.strip():
                    raise ValueError(f"{name}: Gradle dependency {coordinate} needs an explicit version.requires")
                if dep["group"] == GROUP and required != version:
                    raise ValueError(f"{name}: mismatched Gradle dependency {coordinate}:{required}")
                if not version.endswith("-SNAPSHOT") and required.endswith("-SNAPSHOT"):
                    raise ValueError(f"{name}: snapshot dependency in release module: {coordinate}:{required}")
            for f in variant.get("files", []):
                if hashlib.sha256(result[f["url"]]).hexdigest() != f["sha256"]:
                    raise ValueError(f"{name}: jar does not match Gradle module metadata")
                verified.add(f["url"])
        if verified != {filename for filename in result if filename.endswith(".jar")}:
            raise ValueError(f"{name}: Gradle module does not cover all jars")
    return result


def collect(root, version, include_sync=False):
    projects = dict(GRADLE)
    if include_sync:
        projects["vmf-sync"] = "targets/java/sync"
    files = {}
    revision = None
    for name in (*projects, MAVEN_PLUGIN):
        relative = Path(*GROUP.split("."), name, version)
        if name == MAVEN_PLUGIN:
            target = root / "maven-plugin/target"
            group = {f"{name}-{version}.pom": (target / ".flattened-pom.xml").read_bytes()}
            for suffix in JARS:
                filename = f"{name}-{version}{suffix}"
                group[filename] = (target / filename).read_bytes()
        else:
            group = gradle_files(root / projects[name] / "build/artifacts" / relative, name, version)
            # Only Gradle's primary JARs carry Build-Revision. The plugin marker has just a POM.
            if name != MARKER:
                filename = f"{name}-{version}.jar"
                current = jar_revision(filename, group[filename])
                if revision is not None and current != revision:
                    raise ValueError(f"{filename}: Build-Revision {current} differs from vmf {revision}")
                revision = current
        verify_pom(group[f"{name}-{version}.pom"], name, version)
        files.update((relative / filename, data) for filename, data in group.items())
    return files


def prepare(files, destination):
    destination.mkdir(parents=True, exist_ok=False)
    for path, data in files.items():
        target = destination / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
        for alg in CHECKSUMS:
            digest = hashlib.new(alg, data, usedforsecurity=False).hexdigest()
            target.with_name(target.name + "." + alg).write_bytes(digest.encode("ascii"))


def estimate(files, releases):
    checksums = sum(2 * hashlib.new(alg, usedforsecurity=False).digest_size for alg in CHECKSUMS)
    count = len(files) * (2 + len(CHECKSUMS))  # payload, detached signature and checksums
    size = sum(map(len, files.values())) + len(files) * (SIGNATURE_ALLOWANCE + checksums)
    return releases, count * releases, size * releases


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--prepare", type=Path, metavar="NEW_DIR", help="stage one unsigned Maven tree with checksums")
    parser.add_argument("--include-sync", action="store_true", help="include the optional Java Sync preview")
    parser.add_argument("--releases", type=int, choices=(1, 2), default=1, help="model one or two same-sized releases")
    parser.add_argument("--remaining", nargs=3, metavar=("EVENTS", "FILES", "MB"),
                        help="remaining organization allowance from the Usage Center, decimal MB")
    args = parser.parse_args(argv)
    properties = (ROOT / "config/common.properties").read_text(encoding="utf-8")
    match = re.search(r"^publication\.version\s*=\s*(\S+)", properties, re.M)
    if not match or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+(?:-SNAPSHOT)?", match[1]):
        parser.error("expected a numeric release or -SNAPSHOT in config/common.properties")
    version = match[1]
    try:
        files = collect(ROOT, version, args.include_sync)
        events, count, size = estimate(files, args.releases)
        coordinates = len({p.parent for p in files})
        print(f"VMF {version} rehearsal, {coordinates} coordinates, {len(files)} payloads per release.")
        print(f"One combined upload per release. Estimated total: {events} event(s), {count} files, "
              f"{size:,} bytes ({size / 1_000_000:.6f} MB), allowing {SIGNATURE_ALLOWANCE} bytes per signature.")
        if args.remaining:
            remaining_events, available, mb = int(args.remaining[0]), int(args.remaining[1]), Decimal(args.remaining[2])
            if not mb.is_finite() or min(remaining_events, available, mb) < 0:
                parser.error("remaining capacity must be finite and nonnegative")
            if events > remaining_events or count > available or Decimal(size) / 1_000_000 > mb:
                print("Projected usage exceeds the supplied remaining capacity.", file=sys.stderr)
                return 1
            print("Estimate fits the supplied capacity. Recheck signed totals and Usage Center before uploading.")
        else:
            print("Live capacity unknown. Check the organization in the Central Usage Center before publishing.")
        if args.prepare:
            prepare(files, args.prepare)
            print(f"Unsigned files staged in {args.prepare}. Nothing uploaded.")
    except (OSError, KeyError, ValueError, InvalidOperation, ET.ParseError) as error:
        parser.error(str(error))
    return 0


if __name__ == "__main__":
    sys.exit(main())
