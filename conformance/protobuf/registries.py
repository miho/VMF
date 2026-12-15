"""Verify every concrete TS and Python registry entry against the package lock."""
from importlib import import_module
import json
from pathlib import Path
import subprocess
import sys

models, js = map(Path, sys.argv[1:])
locks = {}
for path in sorted(models.rglob("vmf-wire.lock")):
    lines = path.read_text(encoding="utf-8").splitlines()
    locks[lines[1].split()[1]] = [line.split() for line in lines[2:] if line and not line.startswith("retired ")]

typescript = json.loads(subprocess.check_output(
    ["node", str(Path(__file__).with_suffix(".mjs")), str(js), *locks]
))


def export(plan):
    data = {"number": plan.number, "signature": plan.signature}
    if plan.enum_numbers:
        data["enumNumbers"] = dict(plan.enum_numbers)
    return data


count = 0
for package, slots in locks.items():
    module = import_module(package + ".model")
    types = {t.wire_name: t for t in module.ModelSnapshot.registry.types}
    enums = {}
    for scope, number, name, _ in slots:
        if scope.startswith("enum."):
            enums.setdefault(scope[5:], {})[name] = int(number)
    for scope, number, name, signature in slots:
        if scope.startswith("enum."):
            continue
        owner = package + "." + (name if scope == "type" else scope[6:])
        if scope == "type":
            py = types[owner].protobuf
            ts = typescript[owner]["type"]
        else:
            py = next(p.protobuf for p in types[owner].properties if p.name == name)
            ts = typescript[owner]["fields"][name]
        if py is None or export(py) != ts or py.number != int(number) or not (
            py.signature == signature or py.signature.startswith(signature + "/")
        ):
            raise ValueError(f"{owner}.{name}: expected {number} {signature}, got {py} and {ts}")
        if "/enum:" in signature and dict(py.enum_numbers) != enums[signature.split("enum:")[1]]:
            raise ValueError(f"{owner}.{name}: wrong enum numbers")
        count += 1
if not count:
    raise ValueError("No locked entries checked")
print(f"Verified {count} locked type and field assignments in both Python and TypeScript.")
