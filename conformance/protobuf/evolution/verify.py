"""Exchange Inventory snapshots and replay a Panel journal across separate model revisions."""
from functools import lru_cache
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path.cwd()
SRC = Path(__file__).resolve().parent
BUILD = Path(sys.argv[1])
PROTOC, JAVA, JAVA_DEPS = sys.argv[2:5]
MODELS = BUILD / "models"
CPP = "--cpp" in sys.argv

# Keep these v1 bytes independent of both current schemas and implementations.
# The editor must still be able to open a saved document after a generator upgrade.
ARCHIVE = {
    "named": "0800120512030a01611a0562656e636822046b6565702819320161",
    "clear": "0800120512030a01612819320161fa7f020304",
}

# Sender text and the expected VMF projection after the other revision edits it.
# Field 3 is renamed. The old note and integer price (4 and 5) are retired.
ITEM = 'items:{item:{id:"a"}} selected:"a" '
CASES = {
    "v1": {
        "named": (ITEM + 'name:"bench" note:"keep" price:25', ITEM + 'label:"bench" active:true'),
        "clear": (ITEM + 'price:25 _vmf_cleared:[3,4]', ITEM + 'active:true _vmf_cleared:3'),
    },
    "v2": {
        "named": (ITEM + 'label:"bench" active:false price:"25.00"', ITEM + 'name:"bench" note:"legacy" price:0'),
        "clear": (ITEM + 'active:false price:"25.00" _vmf_cleared:3',
                  ITEM + 'note:"legacy" price:0 _vmf_cleared:3'),
        "sensor": ('items:{sensor:{id:"a" range:17}} selected:"a" label:"bench" active:true', None),
    },
}


def run(*command, **kwargs):
    return subprocess.run(command, timeout=120, check=True, **kwargs)


@lru_cache(None)
def oracle(version, mode, data, root="demo.stock.Inventory"):
    schema = root.rsplit(".", 1)[0].replace(".", "/") + "/model.proto"
    return run(PROTOC, f"--{mode}={root}", schema,
               cwd=MODELS / version / "protobuf", input=data, stdout=subprocess.PIPE).stdout


def encode(version, count, text):
    return oracle(version, "encode", f"count:{count} {text}".encode())


def clients(work, version):
    model = MODELS / version
    java_path = os.pathsep.join([str(BUILD / "classes" / version), JAVA_DEPS])
    py_path = os.pathsep.join(map(str, (model / "python", ROOT / "targets/python/runtime/src")))

    net = work / version / "dotnet"
    run("dotnet", "build", SRC / "Editor.csproj", "-c", "Release", "--nologo", "--warnaserror",
        "--artifacts-path", net, f"-p:ModelDir={model}")

    # Resolve the generated code and the driver against the same local TypeScript runtime.
    js = work / version / "js"
    js.mkdir()
    shutil.copyfile(SRC / "editor.mjs", js / "editor.mjs")
    shutil.copyfile(SRC / "segments.mjs", js / "segments.mjs")
    shutil.copytree(model / "typescript", js / "src")
    compiler = ROOT / "conformance/portable/typescript/node_modules/typescript/bin/tsc"
    run("node", compiler, "--strict", "--target", "ES2022", "--module", "NodeNext",
        "--rootDir", "src", "--outDir", ".", "src/demo/stock/model.g.ts", "src/probe/plant/model.g.ts",
        "src/probe/board/model.g.ts", cwd=js)

    peers = {
        "java": ([JAVA, "-cp", java_path, "Editor"], {}),
        "csharp": (["dotnet", net / "bin/Editor/release/Editor.dll"], {}),
        "typescript": (["node", js / "editor.mjs"], {}),
        "python": ([sys.executable, SRC / "editor.py"], {"PYTHONPATH": py_path}),
    }
    if CPP:
        native = ["wsl.exe", "--exec"] if os.name == "nt" else []
        peers["cpp"] = ([*native, (BUILD / "native" / version / "editor").relative_to(ROOT).as_posix()], {})
    return peers


def edit(peer, output, inputs):
    command, env = peer
    output.mkdir(parents=True)
    # Pass relative, forward-slash paths so the same invocations work through WSL.
    paths = [p.relative_to(ROOT).as_posix() for p in (output, *inputs)]
    run(*command, *paths, env=dict(os.environ, **env))


def check(path, expected):
    actual = path.read_bytes()
    if actual != expected:
        raise AssertionError(f"{path}: expected {expected.hex()}, got {actual.hex()}")


def check_edit(reader, path, source, text, target, projection, count):
    if reader == "cpp":
        # Native messages preserve unknown fields but may reorder them. The original
        # descriptor can check the values even when the editor cannot see those fields.
        original = oracle(source, "decode", encode(source, count, text))
        if oracle(source, "decode", path.read_bytes()) != original:
            raise AssertionError(f"{path}: C++ changed a field other than count")
    else:
        check(path, encode(target, count, projection))


def exchange(work, peers, source, target):
    samples = work / source / "samples"
    samples.mkdir()
    for case, (text, _) in CASES[source].items():
        path = samples / f"{case}.pb"
        data = encode(source, 0, text)
        if source == "v1":
            path.write_bytes(bytes.fromhex(ARCHIVE[case]))
            check(path, data)
        else:
            path.write_bytes(data)

    # Each sender must first produce a valid, independently checked message.
    messages = {}
    for writer, peer in peers[source].items():
        out = work / source / writer
        edit(peer, out, sorted(samples.glob("*.pb")))
        for case, (text, projection) in CASES[source].items():
            sent = out / f"{case}.pb"
            check(sent, encode(source, 1, text))
            name = ("reject-" if projection is None else "") + f"{writer}-{case}.pb"
            sent.rename(out / name)
            messages[out / name] = (writer, case)

    returns = {writer: {} for writer in peers[source]}
    rejected = 0
    for reader, peer in peers[target].items():
        out = work / target / "received" / reader
        edit(peer, out, messages)
        for path, (writer, case) in messages.items():
            text, projection = CASES[source][case]
            reply = out / path.name
            if projection is None:
                if reply.exists():
                    raise AssertionError(f"{reader} accepted an unknown variant from {path}")
                rejected += 1
                continue
            check_edit(reader, reply, source, text, target, projection, 2)

            # A native relay kept the original document. A VMF relay emitted its own
            # revision, so the first editor now has to supply defaults for the lost fields.
            back = reply.rename(out / f"{reader}-{path.name}")
            if reader == "cpp":
                returns[writer][back] = (source, text, text)
            else:
                returns[writer][back] = (target, projection, CASES[target][case][1])

    for writer, replies in returns.items():
        out = work / source / "returned" / writer
        edit(peers[source][writer], out, replies)
        for path, (revision, text, projection) in replies.items():
            check_edit(writer, out / path.name, revision, text, source, projection, 3)

    pairs = len(peers[source]) * len(peers[target])
    trips = sum(map(len, returns.values()))
    print(f"{source} -> {target} -> {source}: {pairs} language pairs, {trips} round trips, "
          f"{rejected} unsupported variants rejected")


def panel(version, levels, location=False):
    key = "level_mm" if version == "v1" else "height_mm"
    gauges = " ".join(f'gauges:{{id:"gauge-{i}" {key}:{value}}}' for i, value in enumerate(levels))
    model = 'id:"panel" ' + gauges + (' location:"line-2"' if location else "")
    return oracle(version, "encode", model.encode(), "probe.plant.Panel")


def journal_proto(mode, data):
    return run(PROTOC, f"--{mode}=vmf.journal.v1.Journal", "journal-v1.proto",
               cwd=ROOT / "resources/schema", input=data, stdout=subprocess.PIPE).stdout


def reject_extended_records(work, writers, archive):
    """The extended JSON readers accept these records. A portable binary writer must fail without data loss."""
    first = archive["transactions"][0]
    _, edit = first["operations"]
    external = dict(kind="EXTERNAL", codec="java.uuid/v1", text="d47fa7df-e99f-4f69-be09-80f02aec8b12")

    def frame(operation):
        return dict(archive, transactions=[dict(first, operations=[operation])])

    cases = {
        "external": (frame(dict(edit, before=[external], after=[dict(kind="NULL", text=None)])),
                     b"unsupported portable value"),
        "sequence": (dict(archive, base=dict(archive["base"], sequence=2**53), transactions=[]),
                     b"sequence exceeds portable range"),
    }
    for name, (doc, reason) in cases.items():
        source = work / f"extended-{name}.json"
        source.write_text(json.dumps(doc), encoding="utf-8")
        for writer in ("java", "csharp"):
            command, env = writers[writer]
            output = work / f"{writer}-extended-{name}.pb"
            result = subprocess.run([*command, "--encode", source, output], env=dict(os.environ, **env),
                                    timeout=30, capture_output=True)
            if result.returncode == 0 or output.exists() or reason not in result.stderr.lower():
                raise AssertionError(f"{writer} did not reject {name} at binary encoding: {result.stderr[:500]!r}")
    print("Java and C# rejected external values and sequences at binary encoding.")


def reject_invalid(work, readers, start, good):
    # Every failure must occur before an edited model can be returned. Keep the final
    # value message the same size when replacing one double with two oneof members.
    if good[-9] != 0x41:
        raise AssertionError("Expected the last encoded double")
    cases = {
        "truncated": (good[:-1], b"truncated"),
        "duplicate-version": (good + b"\x08\x01", b"duplicate journal field"),
        "unknown-field": (good + b"\x40\x01", b"unknown journal field"),
        "multiple-values": (good[:-9] + b"\x10\x01\x52\x05hello", b"multiple alternatives"),
        "stale-position": (good, b"base sequence"),
    }
    for name, (data, reason) in cases.items():
        position = "39" if name == "stale-position" else "40"
        bad = work / f"{name}.pb"
        bad.write_bytes(data)
        for reader in ("java", "csharp", "typescript", "python"):
            command, env = readers[reader]
            result = work / f"invalid-{reader}-{name}.pb"
            check_args = [*command, "--replay", start, "base", position, bad, result]
            process = subprocess.run(check_args, env=dict(os.environ, **env), timeout=30, capture_output=True)
            if process.returncode == 0 or result.exists():
                raise AssertionError(f"{reader} accepted {name}")
            if reason not in process.stderr.lower():
                raise AssertionError(f"{reader} failed for the wrong reason on {name}: {process.stderr[-500:]!r}")
    print(f"All four readers rejected {len(cases)} invalid binary journals.")


def replay_checkpoints(work, peers):
    archive = ROOT / "conformance/journal/fixtures/panel-0.5.0.json"
    document = json.loads(archive.read_bytes())
    frames = document["transactions"]

    def replay(version, language, checkpoint, name, sequence, journal, expected, *snapshot):
        command, env = peers[version][language]
        result = work / f"{version}-{language}-{checkpoint.stem}-{journal.stem}.pb"
        run(*command, "--replay", checkpoint, name, str(sequence), journal, result, *snapshot, env=dict(os.environ, **env))
        check(result, expected)
        return result

    # Panel acquired a binary checkpoint after the .NET archive was captured.
    start = work / "start.pb"
    start.write_bytes(bytes.fromhex("0a120a0767617567652d3011000000000000e83f120570616e656c"))
    cut, end = (3.45, 4.15), (3.45, 1.25)
    languages = ("java", "csharp", "typescript", "python")
    for version in ("v1", "v2"):
        check(start, panel(version, (0.75,)))
        snapshots = [work / f"{version}-{language}.json" for language in languages]
        for language, snapshot in zip(languages, snapshots):
            replay(version, language, start, "base", 40, archive, panel(version, end), snapshot)
        command, _ = peers[version]["java"]
        schemas = BUILD / "schemas" / version
        schemas.mkdir(parents=True, exist_ok=True)
        run(*command[:-1], "SchemaCheck", schemas / "Panel.schema.json",
            ROOT / "resources/schema/journal-v1.schema.json", archive,
            ROOT / "conformance/fixtures/scalar-journal.json", *snapshots)
        print(f"Draft-07 validated journal fixtures and all four {version} JSON snapshots.")

    def resume(count):
        position = frames[count - 1]["sequence"]
        name = f"at-{position}"
        prefix, suffix = work / f"through-{position}.json", work / f"after-{position}.json"
        prefix.write_text(json.dumps(dict(document, transactions=frames[:count])), encoding="utf-8")
        suffix.write_text(json.dumps(dict(document, base=dict(checkpoint=name, sequence=position),
                                          transactions=frames[count:])), encoding="utf-8")
        for writer in languages:
            saved = replay("v1", writer, start, "base", 40, prefix, panel("v1", cut))
            for reader in languages:
                replay("v2", reader, saved, name, position, suffix, panel("v2", end))
        print(f"Panel resumed at {position} across {len(languages) ** 2} writer/reader pairs.")
        return suffix

    # Frame 42 undoes its own changes. Equal model bytes can have different positions.
    resume(1)
    last_frame = resume(2)

    # Java and .NET encode the original records. Node and Python record equivalent live edits.
    expected = journal_proto("encode", (archive.parent / "panel-41.textproto").read_bytes())
    for writer in languages:
        command, env = peers["v1"][writer]
        encoded = work / f"{writer}-41.pb"
        if writer in ("java", "csharp"):
            docs = [(work / "through-41.json", encoded), (archive, work / f"{writer}-archive.pb"),
                    (ROOT / "conformance/fixtures/scalar-journal.json", work / f"{writer}-scalar.pb")]
            run(*command, "--encode", *(path for pair in docs for path in pair), env=dict(os.environ, **env))
            for source, output in docs:
                if json.loads(Path(str(output) + ".json").read_bytes()) != json.loads(source.read_bytes()):
                    raise AssertionError(f"Lost records from {source} in {writer}")
                data = output.read_bytes()
                check(output, journal_proto("encode", journal_proto("decode", data)))
            for reader in languages:
                replay("v2", reader, start, "base", 40, docs[1][1], panel("v2", end))
        else:
            run(*command, "--record", start, encoded, env=dict(os.environ, **env))
        check(encoded, expected)
        if CPP:
            command, _ = peers["v2"]["cpp"]
            run(*command, "--journal", encoded.relative_to(ROOT).as_posix())
        for reader in languages:
            replay("v2", reader, start, "base", 40, encoded, panel("v2", cut))
    print("All 16 binary journal pairs matched protoc and replayed the renamed reading.")
    reject_invalid(work, peers["v2"], start, expected)
    reject_extended_records(work, peers["v1"], document)

    # Preserve a new root field when the last frame changes a child.
    extended = work / "extended.pb"
    extended.write_bytes(panel("v2", cut, location=True))
    for reader in languages:
        final = replay("v2", reader, extended, "at-42", 42, last_frame, panel("v2", end, location=True))
        if CPP:
            for version in ("v1", "v2"):
                command, _ = peers[version]["cpp"]
                edited = work / f"{reader}-{version}-native.pb"
                run(*command, "--panel", final.relative_to(ROOT).as_posix(), edited.relative_to(ROOT).as_posix())
                # C++ may serialize unknown fields in a different order. Check presence and sign too.
                expected = panel("v2", (-0.0, 1.25), location=True)
                actual = oracle("v2", "decode", edited.read_bytes(), "probe.plant.Panel")
                if actual != oracle("v2", "decode", expected, "probe.plant.Panel"):
                    raise AssertionError(f"{edited} lost a field or changed another reading")
    if CPP:
        print("Both C++ revisions edited all four replay results and kept the added field.")
    print("All four targets replayed the 0.5.0 archive on both Panel revisions and resumed after a field rename.")


def segments(work, clients):
    peers = {name: peer for name, peer in clients.items() if name != "cpp"}
    schema = ROOT / "resources/schema/journal-v1.schema.json"
    for writer, (cmd, env) in peers.items():
        folder = work / writer
        folder.mkdir()
        for mode in (["write"] if writer in ("java", "csharp") else ["json", "pb"]):
            run(*cmd, "--segments", folder, mode, env=dict(os.environ, **env))
        paths = [folder / f"{i}.json" for i in range(4)]
        run(*peers["java"][0][:-1], "SchemaCheck", "--segments", schema, *paths)
        for i, path in enumerate(paths):
            doc = json.loads(path.read_bytes())
            assert doc["base"] == {"checkpoint": "start", "sequence": i}
            assert [t["sequence"] for t in doc["transactions"]] == [i + 1]
            data = path.with_suffix(".pb").read_bytes()
            check(path.with_suffix(".pb"), journal_proto("encode", journal_proto("decode", data)))
        for command, options in peers.values():
            run(*command, "--segments", folder, "read", env=dict(os.environ, **options))
    print("All 16 pairs replayed JSON and binary segments including sets, maps, opposites and undo.")

    bad = work / "invalid-segments"
    bad.mkdir()
    source = work / "java"
    for case in ("duplicate-key", "duplicate-set", "wrong-type", "stale", "absent", "missing-set", "wrong-opposite"):
        doc = json.loads((source / "0.json").read_bytes())
        doc["transactions"].extend(json.loads((source / "1.json").read_bytes())["transactions"])
        first = doc["transactions"][0]["operations"][0]["created"][0]
        edits = {}
        for op in doc["transactions"][1]["operations"]:
            edits.setdefault(op["kind"], op)
        if case == "duplicate-key":
            first["typedMapProperties"][0]["entries"] *= 2
        elif case == "duplicate-set":
            edits["SET_EDIT"]["after"] *= 2
        elif case == "wrong-type":
            edits["TYPED_MAP_EDIT"]["beforeEntries"][0]["typedKey"]["kind"] = "LONG"
        elif case == "stale":
            edits["MAP_EDIT"]["beforeEntries"][0]["value"] = dict(kind="INT", text="0")
        elif case == "absent":
            edits["MAP_EDIT"]["beforeEntries"].clear()
        elif case == "missing-set":
            del first["setProperties"]
        else:
            edits["SET"]["before"] = [dict(kind="NULL", text=None)]
        (bad / f"{case}.json").write_text(json.dumps(doc), encoding="utf-8")
    # Use protoc to produce a well-formed wire message with half a map entry.
    text = journal_proto("decode", (source / "0.pb").read_bytes()).replace(b"\r", b"")
    entry = b'values {\n          int_value: -1\n        }'
    assert entry in text
    (bad / "half-entry.pb").write_bytes(journal_proto("encode", text.replace(entry, b"", 1)))
    for command, options in peers.values():
        run(*command, "--segments", bad, "reject", env=dict(os.environ, **options))
    print("All readers rejected invalid membership and stale values without changing the starting model.")


def main():
    with tempfile.TemporaryDirectory(dir=BUILD) as temp:
        work = Path(temp)
        (work / "package.json").write_text('{"private":true,"type":"module"}', encoding="utf-8")
        package = work / "node_modules/@mihosoft/vmf-runtime"
        shutil.copytree(ROOT / "targets/typescript/runtime/dist", package / "dist")
        shutil.copyfile(ROOT / "targets/typescript/runtime/package.json", package / "package.json")
        peers = {version: clients(work, version) for version in CASES}
        print("Checking both model revisions with", ", ".join(peers["v1"]), flush=True)
        segments(work, peers["v2"])
        exchange(work, peers, "v1", "v2")
        exchange(work, peers, "v2", "v1")
        replay_checkpoints(work, peers)


if __name__ == "__main__":
    main()
