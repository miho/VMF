"""Loopback-only presentation. Both snapshot readers use the bytes emitted by the replay process."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import subprocess
import sys
import webbrowser

from interop import ROOT, exchange, run

sys.path.insert(0, str(ROOT / "python"))
from probe.plant.model import ModelSnapshot, Panel

DIST = ROOT / "node_modules/@mihosoft/vmf-runtime/dist"
MODULES = {"/runtime/" + f.name: f for f in DIST.glob("*.js")}
MODULES["/model.g.js"] = ROOT / "model.g.js"


def read_snapshot(*args):
    result = exchange(*args)
    panel = ModelSnapshot.read(result["snapshotText"], Panel)
    if json.loads(ModelSnapshot.write(panel)) != result["snapshot"]:
        raise ValueError("Python changed the snapshot")
    result["peak"] = max(g.level_mm for g in panel.gauges)
    return result


def verify_readers():
    # Run the same generated ES module that drives the gauges in the browser.
    script = """
        import { ModelSnapshot, Panel } from './model.g.js';
        import { readFileSync } from 'node:fs';
        const panel = ModelSnapshot.read(readFileSync(0, 'utf8'), Panel);
        console.log(ModelSnapshot.write(panel));
    """
    for writer in ("java", "csharp"):
        result = read_snapshot(writer, "wire", 3.45, 4.15)
        browser = run(["node", "--input-type=module", "-e", script], data=result["snapshotText"].encode())
        if json.loads(browser.stdout) != result["snapshot"] or result["peak"] != 4.15:
            raise ValueError(f"{writer} exchange failed the snapshot readers")
        print(f"{writer} exchange verified by Python and TypeScript")


class Demo(BaseHTTPRequestHandler):
    def reply(self, body, content_type="application/json", status=200):
        self.send_response(status)
        self.send_header("Content-Type", content_type + "; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Frame-Options", "DENY")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/":
            self.reply((ROOT / "index.html").read_bytes(), "text/html")
        elif self.path in MODULES:
            self.reply(MODULES[self.path].read_bytes(), "text/javascript")
        elif self.path == "/model":
            self.reply((ROOT / "Panel.java").read_bytes(), "text/plain")
        else:
            self.send_error(404)

    def do_POST(self):
        host = f"127.0.0.1:{self.server.server_port}"
        if (self.path != "/exchange" or self.headers.get("Host") != host
                or self.headers.get("Origin") != "http://" + host
                or self.headers.get("Content-Type") != "application/json"):
            self.send_error(403)
            return
        try:
            count = int(self.headers.get("Content-Length", "0"))
            if not 0 < count <= 1024:
                raise ValueError("Invalid request length")
            req = json.loads(self.rfile.read(count))
            result = read_snapshot(req["writer"], req["mode"], float(req["existing"]), float(req["added"]),
                                   req.get("conflict") is True)
        except (ValueError, KeyError, TypeError) as error:
            self.reply(json.dumps({"error": str(error)}).encode(), status=400)
        except (OSError, RuntimeError, subprocess.SubprocessError) as error:
            print(error, file=sys.stderr)
            self.reply(b'{"error":"Runtime check failed. See the demo terminal for details."}', status=500)
        else:
            self.reply(json.dumps(result).encode())


if __name__ == "__main__":
    if sys.argv[1:2] == ["verify"]:
        verify_readers()
    else:
        with ThreadingHTTPServer(("127.0.0.1", 0), Demo) as server:
            url = f"http://127.0.0.1:{server.server_port}/"
            print(f"VMF journal exchange at {url}   Press Ctrl+C to stop.", flush=True)
            if "--no-browser" not in sys.argv:
                webbrowser.open(url)
            try:
                server.serve_forever()
            except KeyboardInterrupt:
                pass
