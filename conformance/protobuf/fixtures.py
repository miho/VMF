"""Verify the documented bytes against independent text-format messages."""
from collections import Counter
import json
from pathlib import Path
import re
import subprocess
import sys

compiler, generated, mode = sys.argv[1:]
path = Path(__file__).resolve().parents[1] / "portable/scenarios/protobuf.json"
original = path.read_text(encoding="utf-8")
suite = json.loads(original)
# Require two distinct scenarios for every wire rule, including numbering and canonical writes.
coverage = Counter(rule for case in suite["scenarios"] for rule in set(case["rules"]))
for i in range(1, 10):
    if coverage[f"P{i}"] < 2:
        raise SystemExit(f"P{i} needs at least two portable Protobuf scenarios")

results = []
for scenario in suite["scenarios"]:
    package = "eu.mihosoft.vmf.portable." + scenario.get("model", suite["model"])
    for step in scenario["steps"]:
        if "protoBytes" not in step:
            continue
        data = subprocess.run(
            [compiler, "--encode=" + package + "." + step["type"], package.replace(".", "/") + "/model.proto"],
            cwd=generated, input=step["text"].encode("utf-8"), stdout=subprocess.PIPE, check=True
        ).stdout.hex()
        if mode == "verify" and data != step["hex"]:
            raise SystemExit(f"{scenario['id']}: protoc produced {data}, expected {step['hex']}")
        results.append(data)

if mode == "update":
    values = iter(results)
    updated, count = re.subn(r'"hex": "[0-9a-f]*"', lambda m: '"hex": "' + next(values) + '"', original)
    if count != len(results):
        raise SystemExit("Expected one hex field for each protoBytes step")
    path.write_bytes(updated.encode("utf-8"))
print(f"protoc confirmed {len(results)} portable snapshot fixtures.")
