"""Exercise the VMF Gradle header checks without editing repository sources."""

from datetime import date
from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[1]
WRAPPER = [str(ROOT / "gradlew.bat")] if os.name == "nt" else ["sh", str(ROOT / "gradlew")]


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


def verify(project):
    scripts = project.parent / "gradle"
    scripts.mkdir()
    for name in ("license-headers.gradle", "license-headers.xml"):
        shutil.copyfile(ROOT / "gradle" / name, scripts / name)
    write(project / "settings.gradle", "rootProject.name = 'fixture'\n")
    write(project / "build.gradle", """plugins { id 'java' }
repositories { mavenCentral() }
apply from: '../gradle/license-headers.gradle'
""")
    template = project / "config/HEADER"
    text = "Copyright ${yearSince1}-${yearCurrent} ${author1}.\n\n181–192. ${author3}\n"
    write(template, text)
    title = f"Copyright 2017-{date.today().year} Michael Hoffer <info@michaelhoffer.de>."
    code = f"/*\n * {title}\n *\n * 181–192. Samuel Michaelis\n */\n"
    xml = f"<!--\n\n    {title}\n\n    181–192. Samuel Michaelis\n\n-->\n<Pane/>\n"
    sources = {
        "src/main/java/Sample.java": code + "class Sample {}\n",
        "src/main/groovy/Task.groovy": code + "class Task {}\n",
        "src/test/vmf/Model.java": code + "interface Model {}\n",
        "src/main/resources/Pane.fxml": xml,
        "src/main/resources/View.fxml": '<?xml version="1.0"?>\n' + xml,
    }
    for path, content in sources.items():
        write(project / path, content)
    write(project / "src/main/resources/Icon.svg", "<svg/>")
    write(project / "build/generated/Generated.java", "class Generated {}")

    def check(strict, violations):
        command = WRAPPER + ["-p", str(project), "--warning-mode=fail", "--continue",
                             "--configuration-cache", "--console=plain", "license"] + sys.argv[1:]
        if strict:
            command.append("-PvmfStrictHeaders=true")
        result = subprocess.run(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        if bool(result.returncode) != (strict and violations):
            sys.stdout.buffer.write(result.stdout)
            raise RuntimeError("Unexpected Gradle exit code for header check")
        actual = {}
        for source_set in ("main", "test"):
            report = project / f"build/reports/checkstyle/{source_set}.xml"
            for entry in ET.parse(report).findall("file"):
                path = Path(entry.attrib["name"]).relative_to(project).as_posix()
                actual[path] = entry.find("error") is not None
        if actual != dict.fromkeys(sources, violations):
            raise AssertionError(f"Unexpected header results: {actual}")
        for path, content in sources.items():
            if (project / path).read_text(encoding="utf-8") != content:
                raise AssertionError(f"Check rewrote {path}")

    check(strict=True, violations=False)
    # Changing the template must invalidate cached expectations for unchanged files.
    write(template, text.replace("181", "182"))
    check(strict=True, violations=True)
    check(strict=False, violations=True)
    check(strict=True, violations=True)


if __name__ == "__main__":
    (ROOT / "build").mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as directory:
        verify(Path(directory) / "fixture")
    print("Verified VMF header formats, source selection, template changes and failure modes.")
