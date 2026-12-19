"""Report public VMF package metadata without reading publisher credentials."""

import argparse
import json
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPException
from pathlib import Path
import re
import sys
from urllib.error import HTTPError
from urllib.request import urlopen
import xml.etree.ElementTree as ET

from central_bundle import GRADLE, MAVEN_PLUGIN

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "targets/python/runtime"))
from build_wheel import semver_to_pep440


def packages(version, require_runtime=None):
    if require_runtime:
        for row in target_packages("runtime", version):
            if require_runtime in ("all", row[0].lower()):
                yield row
        return
    for artifact in (*GRADLE, MAVEN_PLUGIN, "vmf-grpc", "vmf-sync"):
        path = f"eu/mihosoft/vmf/{artifact}"
        if version.endswith("-SNAPSHOT"):
            url = f"https://central.sonatype.com/repository/maven-snapshots/{path}/{version}/maven-metadata.xml"
        else:
            url = f"https://repo.maven.apache.org/maven2/{path}/maven-metadata.xml"
        yield "Maven", artifact, version, url
    for library in ("runtime", "grpc", "sync"):
        yield from target_packages(library, version)


def target_packages(library, version):
    name = f"Mihosoft.Vmf.{library.capitalize()}"
    yield "NuGet", name, version, f"https://api.nuget.org/v3-flatcontainer/{name.lower()}/index.json"
    name = f"@mihosoft/vmf-{library}"
    yield "npm", name, version, f"https://registry.npmjs.org/@mihosoft%2fvmf-{library}"
    name = f"mihosoft-vmf-{library}"
    yield "PyPI", name, semver_to_pep440(version), f"https://pypi.org/pypi/{name}/json"


def versions(registry, name, data):
    if registry == "Maven":
        root = ET.fromstring(data)
        if root.findtext("groupId") != "eu.mihosoft.vmf" or root.findtext("artifactId") != name:
            raise ValueError("unexpected Maven coordinates")
        if root.find("versioning/snapshot") is not None:
            return [root.findtext("version")]
        return [v.text for v in root.findall("versioning/versions/version")]
    metadata = json.loads(data)
    if registry == "NuGet":
        return metadata["versions"]
    if registry == "npm":
        if metadata["name"] != name:
            raise ValueError("unexpected npm package")
        return list(metadata["versions"].keys())
    if metadata["info"]["name"] != name:
        raise ValueError("unexpected PyPI project")
    return [v for v, files in metadata["releases"].items() if files]


def lookup(package):
    registry, name, version, url = package
    try:
        with urlopen(url, timeout=15) as response:
            published = versions(registry, name, response.read())
        if not isinstance(published, list) or not published or not all(isinstance(v, str) and v for v in published):
            raise ValueError("missing version metadata")
        if registry == "NuGet":
            # The flat container normalizes prerelease labels to lowercase.
            version = version.lower()
            published = [v.lower() for v in published]
        return ("version listed" if version in published else "package listed, version absent"), True
    except HTTPError as error:
        if error.code == 404:
            return "no public listing (404)", True
        return f"unknown (HTTP {error.code})", False
    except (HTTPException, OSError, ValueError, KeyError, TypeError, AttributeError, ET.ParseError) as error:
        return f"unknown ({error})", False


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", help="VMF version to inspect (defaults to config/common.properties)")
    parser.add_argument("--require-runtime", choices=("nuget", "npm", "pypi", "all"),
                        help="Check only matching runtimes and fail if any selected registry lacks this version")
    args = parser.parse_args(argv)
    properties = (ROOT / "config/common.properties").read_text(encoding="utf-8")
    version = args.version or re.search(r"^publication\.version\s*=\s*(\S+)", properties, re.M)[1]
    try:
        rows = list(packages(version, args.require_runtime))
    except ValueError as error:
        parser.error(str(error))

    print("Public registry metadata only. Ownership, name availability and publisher permissions are unverified.")
    if version.endswith("-SNAPSHOT") and not args.require_runtime:
        print("Maven checks the snapshot repository. NuGet, npm and PyPI snapshots are local test artifacts only.")
    complete = bool(rows)
    with ThreadPoolExecutor(max_workers=4) as pool:
        for (registry, name, requested, _), (result, known) in zip(rows, pool.map(lookup, rows)):
            print(f"{registry:6}  {name:24}  {requested:20}  {result}")
            complete &= known and (not args.require_runtime or result == "version listed")
    return 0 if complete else 1


if __name__ == "__main__":
    sys.exit(main())
