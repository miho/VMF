"""Edit real Protobuf snapshots between two separately compiled revisions of demo.stock."""
from functools import lru_cache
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
def oracle(version, mode, data):
    return run(PROTOC, f"--{mode}=demo.stock.Inventory", "demo/stock/model.proto",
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
    shutil.copytree(model / "typescript", js / "src")
    compiler = ROOT / "conformance/portable/typescript/node_modules/typescript/bin/tsc"
    run("node", compiler, "--strict", "--target", "ES2022", "--module", "NodeNext",
        "--rootDir", "src", "--outDir", ".", "src/demo/stock/model.g.ts", cwd=js)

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


def main():
    with tempfile.TemporaryDirectory(dir=BUILD) as temp:
        work = Path(temp)
        (work / "package.json").write_text('{"private":true,"type":"module"}', encoding="utf-8")
        package = work / "node_modules/@mihosoft/vmf-runtime"
        shutil.copytree(ROOT / "targets/typescript/runtime/dist", package / "dist")
        shutil.copyfile(ROOT / "targets/typescript/runtime/package.json", package / "package.json")
        peers = {version: clients(work, version) for version in CASES}
        print("Checking both model revisions with", ", ".join(peers["v1"]), flush=True)
        exchange(work, peers, "v1", "v2")
        exchange(work, peers, "v2", "v1")


if __name__ == "__main__":
    main()
