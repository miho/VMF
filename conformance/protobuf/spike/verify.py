"""Independent proto3 probes. Keep the expected bytes independent of VMF's writer."""
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parent
PROTOC = Path(sys.argv[1]).resolve()


def convert(schema, message, mode, data):
    return subprocess.run([PROTOC, f"--{mode}=spike.{schema}.{message}", f"{schema}.proto"],
                          cwd=ROOT, input=data, stdout=subprocess.PIPE, check=True).stdout


def check(schema, message, text, expected):
    encoded = convert(schema, message, "encode", text.encode())
    if encoded != bytes.fromhex(expected):
        raise AssertionError(f"{message} {text}: {encoded.hex()} != {expected}")
    decoded = convert(schema, message, "decode", encoded)
    if convert(schema, message, "encode", decoded) != encoded:
        raise AssertionError(f"Unstable {message} {text}")


check("values", "WithDefaultValues", "", "")
check("values", "WithDefaultValues", 'visible: false name: "" answer: 0', "080012001800")
check("values", "WithDefaultValues", "_vmf_cleared: 2", "fa7f0102")
check("values", "Numbers", "narrow: -1 count: -1 code_unit: 0 ratio: 0 distance: -0.0",
      "0801 10ffffffffffffffffff01 1800 2500000000 290000000000000080")
check("collections", "Presets", "_vmf_cleared: 1", "fa7f0101")
check("collections", "Catalog", 'samples: [0, 7] stages: ["a", ""]', "120200071a01611a00")
check("collections", "Catalog", 'ports {key:"a"}', "0a030a0161")
for kind in ("Catalog", "Native"):
    check("collections", kind, 'ports { key: "a" value: 0 }', "0a050a01611000")
check("documents", "Catalog", 'main { items { tool { size: 7 _vmf_id:"1" } } } favorite:"1"',
      "0a0131 1a0a 0a08 2206 1007 f27f0131")
check("documents", "Catalog", 'highlights: ["1", "1"] main { items { item { _vmf_id:"1" } } }',
      "120131120131 1a08 0a06 1204 f27f0131")
print("protoc confirmed presence, scalar widths, clears, packing, map entries, variants and IDs.")
