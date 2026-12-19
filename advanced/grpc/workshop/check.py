"""Check both directions over HTTP/2 with process-local transports and fresh loopback ports."""
from contextlib import contextmanager
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

EXAMPLE = Path("advanced/grpc/workshop")
OUTPUT = Path("core/build/grpc")


@contextmanager
def serve(command, port_file):
    process = subprocess.Popen([*command, "serve", str(port_file)], stdin=subprocess.PIPE)
    try:
        until = time.monotonic() + 30
        while time.monotonic() < until:
            if process.poll() is not None:
                raise RuntimeError(f"Server exited on startup with code {process.returncode}")
            if port_file.exists() and (port := port_file.read_text().strip()):
                yield f"127.0.0.1:{int(port)}"
                break
            time.sleep(0.05)
        else:
            raise TimeoutError("Server did not bind a loopback port")
    finally:
        # EOF shuts down the example server even when a client failed.
        process.stdin.close()
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()
            raise
    if process.returncode:
        raise RuntimeError(f"Server stopped with code {process.returncode}")


def main():
    java = [sys.argv[1], "-cp", sys.argv[2], "eu.mihosoft.vmf.examples.grpc.Workshop"]
    dotnet = ["dotnet", str(EXAMPLE / "csharp/bin/Release/net10.0/Workshop.dll")]
    if "--aot" in sys.argv:
        binary = "Workshop.exe" if os.name == "nt" else "Workshop"
        dotnet = [str(OUTPUT / "native" / binary)]
        print("Using the published NativeAOT client and server", flush=True)
    cpp = "--cpp" in sys.argv
    native = ["wsl.exe", "--exec"] if os.name == "nt" else []
    if cpp:
        subprocess.run([*native, "bash", (EXAMPLE / "cpp/build.sh").as_posix()], check=True, timeout=300)

    hosts = [("Java", java, dotnet), (".NET", dotnet, java)]
    if "--java-only" in sys.argv:
        hosts = [("Java", java, java)]
    OUTPUT.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=OUTPUT) as temp:
        for host, server, client in hosts:
            with serve(server, Path(temp) / (host + ".port")) as address:
                print(f"Testing {host} gRPC server", flush=True)
                subprocess.run([*client, "check", address], check=True, timeout=40)
                if "--polyglot" in sys.argv:
                    subprocess.run(["node", "advanced/grpc/typescript/examples/workshop.mjs", address], check=True, timeout=40)
                    subprocess.run([sys.executable, "advanced/grpc/python/examples/workshop.py", address], check=True, timeout=40)
                    subprocess.run([sys.executable, "advanced/grpc/python/examples/transport.py", address], check=True, timeout=55)
                if cpp:
                    subprocess.run([*native, (OUTPUT / "cpp/client").as_posix(), address], check=True, timeout=40)


if __name__ == "__main__":
    main()
