"""CLI entry point for Python Workshop JSON interchange verification."""

from __future__ import annotations

import json
import sys
from pathlib import Path

from scenarios import round_trip_inventory, verify_invalid_snapshots, verify_snapshots, write_snapshots


def _read(directory: str, filename: str) -> str:
    return (Path(directory) / filename).read_text(encoding="utf-8")


def main(argv: list[str]) -> int:
    command, fixtures, *directories = argv
    external_inventory = _read(fixtures, "inventory.json")

    if command == "write":
        out_dir = Path(directories[0])
        out_dir.mkdir(parents=True, exist_ok=True)
        payload = write_snapshots()
        assert payload == write_snapshots(), "Python snapshots must be deterministic"
        for name, text in payload.items():
            (out_dir / f"{name}.json").write_text(text, encoding="utf-8")
        (out_dir / "inventory.json").write_text(round_trip_inventory(external_inventory), encoding="utf-8")
        return 0

    if command == "read":
        expected_inv = json.loads(external_inventory)
        for directory in (fixtures, *directories):
            verify_snapshots(_read(directory, "workshops.json"), _read(directory, "catalog.json"))
            inventory = _read(directory, "inventory.json")
            assert json.loads(inventory) == expected_inv, f"Plain external JSON shape mismatch in {directory}"
            assert json.loads(round_trip_inventory(inventory)) == expected_inv, (
                f"Plain JSON re-export mismatch in {directory}"
            )
        verify_invalid_snapshots(_read(fixtures, "workshops.json"), _read(fixtures, "catalog.json"))
        return 0

    raise ValueError(f"Unknown conformance command '{command}'")


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
