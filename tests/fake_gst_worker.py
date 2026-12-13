"""A stand-in for app/gst_compose.py in tests: the same stdin/stdout protocol, no GStreamer.

It writes a growing HLS playlist (a segment every 0.1 s), logs every command to $FAKE_GST_LOG and answers an input
with loading then playing (a src with "broken" in it: loading, then reconnecting). $FAKE_GST_NOTHING=1: it starts but
never writes a segment; $FAKE_GST_NOVA=1: the GPU mode ends at once; $FAKE_GST_EXIT_AFTER=n: it dies after n
segments (as hlssink, it wrote ENDLIST).
"""

import argparse
import json
import os
import sys
import threading
import time


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out")
    ap.add_argument("--mode", default="va")
    ap.add_argument("--probe", action="store_true")
    a = ap.parse_args()
    if a.probe:
        print(json.dumps({"ev": "probe", "ok": True}))
        return 0
    log = os.environ.get("FAKE_GST_LOG")
    if a.mode == "va" and os.environ.get("FAKE_GST_NOVA"):
        print(json.dumps({"ev": "fatal", "error": "no GPU here"}), flush=True)
        return 3
    lock = threading.Lock()
    done = threading.Event()

    def out(**ev):
        with lock:
            sys.stdout.write(json.dumps(ev) + "\n")
            sys.stdout.flush()

    def segments():
        n = 0
        while not done.is_set():
            if not os.environ.get("FAKE_GST_NOTHING"):
                with open(os.path.join(a.out, f"s{n:05d}.ts"), "wb") as f:
                    f.write(b"\x47" * 188)
                first = max(0, n - 7)
                lines = ["#EXTM3U", "#EXT-X-VERSION:3", f"#EXT-X-MEDIA-SEQUENCE:{first}", "#EXT-X-TARGETDURATION:2"]
                for i in range(first, n + 1):
                    lines += ["#EXTINF:2,", f"s{i:05d}.ts"]
                tmp = os.path.join(a.out, "index.m3u8.tmp")
                with open(tmp, "w") as f:
                    f.write("\n".join(lines) + "\n")
                os.replace(tmp, os.path.join(a.out, "index.m3u8"))
                n += 1
                if n == int(os.environ.get("FAKE_GST_EXIT_AFTER") or 0):     # a worker that dies after n segments
                    with open(os.path.join(a.out, "index.m3u8"), "a") as f:
                        f.write("#EXT-X-ENDLIST\n")
                    with open(os.path.join(a.out, f"s{n:05d}.ts"), "wb") as f:     # the one it was writing
                        f.write(b"\x47")
                    os._exit(1)
            time.sleep(0.1)

    threading.Thread(target=segments, daemon=True).start()
    out(ev="started", encoder=a.mode)
    for line in sys.stdin:
        try:
            msg = json.loads(line)
        except ValueError:
            continue
        if log:
            with open(log, "a") as f:
                f.write(json.dumps(dict(msg, mode=a.mode)) + "\n")
        if msg.get("op") == "input":
            slot, req = msg["slot"], msg.get("req", 0)
            out(ev="input", slot=slot, state="loading", gen=1, req=req)
            if "broken" in str(msg.get("src")):
                out(ev="input", slot=slot, state="loading", gen=1, req=req, error="Could not connect")
            else:
                time.sleep(0.05)
                out(ev="input", slot=slot, state="playing", gen=1, req=req)
        elif msg.get("op") == "stop":
            break
    done.set()
    out(ev="stopped")
    return 0


if __name__ == "__main__":
    sys.exit(main())
