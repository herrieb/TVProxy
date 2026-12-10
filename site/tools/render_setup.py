"""Writes the four first-run pages (app/setup.py) as setup/*.html for shoot_setup.js.

    python3 render_setup.py          (from site/tools; needs aiohttp, like the server)
"""
import asyncio, os, sys
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
sys.path.insert(0, ROOT)
from app import setup as S  # noqa: E402

S._csrf = lambda r: ""
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "setup")
os.makedirs(OUT, exist_ok=True)
ICON = "file://" + os.path.join(ROOT, "app", "static", "berrie-icon.svg")


def save(name, resp):
    with open(os.path.join(OUT, name + ".html"), "w") as f:
        f.write(resp.text.replace("/brand/berrie-icon.svg", ICON))


class Req(dict):
    headers = {}
    host = "192.168.1.20:8081"
    scheme = "http"


class Conns:
    async def list_all(self): return []


class Settings:
    async def get(self, k): return None


save("account", S._page("account", S._account_form(email="alex@example.com", name="Alex")))
r = Req(admin_user={"display_name": "Alex"})
r.app = {"connections": Conns(), "settings_store": Settings()}
for step in ("server", "provider", "apps"):
    r.query = {"step": step}
    save(step, asyncio.run(S.admin_setup_get(r)))
print("written to", OUT)
