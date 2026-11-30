"""Compiles and imports every generated stock Python model package to verify syntax, MRO, and registration."""

from __future__ import annotations

import importlib
import py_compile
import sys
from pathlib import Path


def main(argv: list[str]) -> int:
    generated_root = Path(argv[0]).resolve()
    model_files = sorted(generated_root.rglob("model.py"))
    if not model_files:
        raise RuntimeError(f"No generated model.py files found under {generated_root}")

    for file_path in model_files:
        py_compile.compile(str(file_path), doraise=True)

    imported = 0
    for file_path in model_files:
        rel = file_path.relative_to(generated_root).with_suffix("")
        module_name = ".".join(rel.parts)
        mod = importlib.import_module(module_name)
        assert hasattr(mod, "ModelSnapshot"), f"{module_name} missing ModelSnapshot"
        assert mod.ModelSnapshot.registry is not None, f"{module_name} missing SnapshotRegistry"
        imported += 1

    print(f"Compiled and imported {imported} stock Python model packages cleanly.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
