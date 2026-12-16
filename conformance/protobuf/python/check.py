"""Check wire vectors with the same inputs as the Java and C# runners."""
from dataclasses import replace
import json
import math
import sys
from pathlib import Path
import unittest

from eu.mihosoft.vmf.portable.collections import model as collections
from eu.mihosoft.vmf.portable.documents import model as documents
from eu.mihosoft.vmf.portable.generics import model as generics
from eu.mihosoft.vmf.portable.scalars import model as scalars
from eu.mihosoft.vmf.portable.tree import model as tree
from vmf_runtime import SnapshotProtobuf as codec, SnapshotRegistry
from vmf_runtime.wire_protobuf import Input, MASK, Output

ROOT = Path(__file__).resolve().parents[1]


class ProtobufChecks(unittest.TestCase):
    def test_primitives(self):
        rows = json.loads((ROOT / "primitives.json").read_text(encoding="utf-8"))
        for kind, text, hex_bytes in rows:
            out = Output(100, 1)
            src = Input(memoryview(bytes.fromhex(hex_bytes)), 1)
            if kind == "utf8":
                out.text(text)
                self.assertEqual(src.text(), text)
            elif kind in ("fixed32", "fixed64"):
                width = 4 if kind == "fixed32" else 8
                out.fixed(int(text) & MASK, width)
                self.assertEqual(src.fixed(width), int(text) & MASK)
            elif kind in ("varint", "zigzag"):
                out.signed(int(text), kind == "zigzag")
                self.assertEqual(src.signed(kind == "zigzag"), int(text))
            else:
                self.fail(kind)
            self.assertFalse(src)
            self.assertEqual(out.data.hex(), hex_bytes)
        with self.assertRaises(ValueError):
            Output(10, 1).text("\ud800")
        with self.assertRaises(ValueError):
            Input(memoryview(b"\x01\xff"), 1).text()
        with self.assertRaises(ValueError):
            Input(memoryview(bytes([255] * 10)), 1).signed()
        print(f"Python verified {len(rows)} shared primitive vectors.")

    def test_graph(self):
        registry = documents.ModelSnapshot.registry
        source = (FOLDER / ("cpp-reply.pb" if CPP else "catalog.pb")).read_bytes()
        catalog = codec.read(source, documents.Catalog, registry)
        items = catalog.main.items
        self.assertEqual(catalog.serial, 9007199254740993)
        self.assertEqual(list(catalog.serials), [-(1 << 63), -1, 0, (1 << 63) - 1])
        self.assertEqual(catalog.ratio, 0)
        self.assertLess(math.copysign(1, catalog.ratio), 0)
        self.assertIs(catalog.active, CPP)
        self.assertEqual(catalog.optional, None if CPP else 0)
        self.assertIsInstance(items[0], documents.Tool)
        self.assertEqual(items[0].size, 23 if CPP else 17)
        self.assertIs(catalog.favorite, items[1 if CPP else 0])
        self.assertEqual(len(catalog.highlights), 2)
        for tool in catalog.highlights:
            self.assertIs(tool, items[0])
        self.assertEqual(codec.write(catalog, registry), source)
        variant = codec.write(items[0], registry, declared_type=documents.Item)
        self.assertEqual(codec.read(variant, documents.Item, registry).size, items[0].size)

        codes = (FOLDER / ("cpp-codes.pb" if CPP else "codes.pb")).read_bytes()
        slot = codec.read(codes, generics.CodeSlot, generics.ModelSnapshot.registry)
        self.assertIs(slot.value, slot.history[0])
        self.assertIs(slot.value, slot.history[2])
        self.assertIsNot(slot.value, slot.history[1])
        self.assertEqual(slot.value.name, "ruby" if CPP else "red")
        self.assertEqual(slot.history[1].name, "red")

        # A reordering of declarations must not move the definition past its first wire occurrence.
        generic = generics.ModelSnapshot.registry
        reordered = SnapshotRegistry([
            replace(t, properties=t.properties[::-1]) if t.runtime_type is generics.CodeSlot else t
            for t in generic.types
        ])
        self.assertEqual(codec.write(slot, reordered), codec.write(slot, generic))

        for limits in (dict(max_bytes=len(source) - 1), dict(max_depth=3)):
            with self.assertRaises((ValueError, TypeError)):
                codec.read(source, documents.Catalog, registry, **limits)
            with self.assertRaises((ValueError, TypeError)):
                codec.write(catalog, registry, **limits)

        # Flip every bit. Valid mutations must still be readable after encoding.
        for bit in range(8 * len(source)):
            mutation = bytearray(source)
            mutation[bit // 8] ^= 1 << (bit % 8)
            try:
                copy = codec.read(mutation, documents.Catalog, registry)
            except (ValueError, TypeError):
                continue
            codec.read(codec.write(copy, registry), documents.Catalog, registry)
        print("Python checked the", "C++" if CPP else "Java", "models and", len(source) * 8, "mutations.")

    def test_robustness(self):
        def reject(model, root_type, data, **options):
            with self.assertRaises((ValueError, TypeError), msg=data):
                codec.read(bytes.fromhex(data), root_type, model.ModelSnapshot.registry, **options)

        alternate = codec.read(bytes.fromhex("5001520202035004a006011081000800"),
                               documents.Catalog, documents.ModelSnapshot.registry)
        self.assertEqual(alternate.count, 1)
        self.assertEqual(list(alternate.serials), [1, 2, 3, 4])
        for invalid in (ROOT / "invalid-catalog.txt").read_text(encoding="ascii").splitlines():
            reject(documents, documents.Catalog, invalid)
        for invalid in ("508002", "40808004", "08808004"):
            reject(scalars, scalars.Scalars, invalid)
        reject(documents, documents.Item, "12001a00")
        reject(collections, collections.Catalog, "2202080022020800")
        reject(collections, collections.Catalog, "12020101")
        reject(tree, tree.Box, "0a080a060a040a020a00", max_depth=4)


if __name__ == "__main__":
    FOLDER = Path(sys.argv[1])
    CPP = "--cpp" in sys.argv
    unittest.main(argv=sys.argv[:1])
