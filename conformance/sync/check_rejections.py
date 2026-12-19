"""Check the same journal errors at the Java and C# session boundary."""

import json
from pathlib import Path
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "journal"))
from rejections import rejection_cases


def main():
    java, classpath, dotnet = sys.argv[1:]
    jvm = [java, "-cp", classpath]
    panel = subprocess.check_output([*jvm, "Exchange", "record", "model", "3.45", "4.15"], timeout=30)
    cases = rejection_cases(json.loads(panel))
    for reader in ([*jvm, "SyncScenarios"], ["dotnet", dotnet]):
        subprocess.run([*reader, "--rejections"], input=json.dumps(cases).encode(), check=True, timeout=30)
    print(f"Java and C# sessions distinguished {len(cases['malformed'])} malformed documents from "
          f"{len(cases['conflicts'])} conflicts and preserved the checkpoint.")


if __name__ == "__main__":
    main()
