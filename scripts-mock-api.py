"""Fake App API for desktop screenshots: the real answers saved by the contract test, moved to 'now'."""
import json, os, sys, time
from http.server import BaseHTTPRequestHandler, HTTPServer
D = os.path.join(os.path.dirname(os.path.abspath(__file__)), "android/app/src/test/resources/api")
load = lambda n: json.load(open(os.path.join(D, n + ".json")))
SHIFT = time.time() - load("status")["at"]
KEYS = {"start", "end", "at", "since", "from", "to", "updated_at", "last_seen_at"}
def moved(v):
    if isinstance(v, list): return [moved(x) for x in v]
    if isinstance(v, dict): return {k: (x + SHIFT if k in KEYS and isinstance(x, (int, float)) else moved(x)) for k, x in v.items()}
    return v
ROUTES = {"/login": ("login", 201), "/me": ("me", 200), "/channels": ("channels", 200), "/guide/now": ("guide_now", 200),
          "/guide": ("guide", 200), "/status": ("status", 200), "/library": ("library", 200), "/upcoming": ("upcoming", 200),
          "/guide/search": ("search", 200)}
class H(BaseHTTPRequestHandler):
    def _do(self):
        p = self.path.split("?")[0].replace("/api/app/v1", "")
        name, code = ROUTES.get(p, (None, 404))
        body = json.dumps(moved(load(name)) if name else {"error": {"code": "NOT_FOUND", "message": "not here"}}).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(body))); self.end_headers()
        self.wfile.write(body)
    do_GET = do_POST = do_PUT = _do
    def log_message(self, *a): pass
HTTPServer(("127.0.0.1", int(sys.argv[1]) if len(sys.argv) > 1 else 8765), H).serve_forever()
