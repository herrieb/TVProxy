"""DVB subtitles injected into a live MPEG-TS stream (ETSI EN 300 743).

Used by the media relay to show "● Recording X on Y starts in 7 min" on TV
players that do not run our app (SS IPTV on the LG). The video is not touched
(no re-encoding, which the Pi could not do): we add one elementary stream.

- The PMT gets an extra entry: stream_type 0x06 with a subtitling_descriptor
  (language "dut", composition page 1), CRC recomputed.
- The subtitle's PTS is taken from the video PES headers, so it shows at once.
- Each display set is one bitmap region with 4 colours (2-bit run-length
  coding), refreshed every few seconds with a short page time-out, so it
  disappears by itself when we stop sending.
- Text is drawn with a pre-rendered bitmap font (app/subfont.py); the Pi has
  no text renderer.
"""
from __future__ import annotations

import time

from . import subfont

TS = 188
SUB_PID_DEFAULT = 0x1FF0
PAGE_ID = 1
DISPLAY_W, DISPLAY_H = 720, 576      # DVB default display (players scale it)
REFRESH_S = 4.0
PAGE_TIMEOUT_S = 7

# colours of the 2-bit CLUT: (Y, Cr, Cb, T); T = transparency (0 = opaque)
CLUT = [
    (16, 128, 128, 0x50),    # 0 background: black, ~70 % opaque
    (235, 128, 128, 0),      # 1 text: white
    (16, 128, 128, 0),       # 2 outline: black
    (81, 240, 90, 0),        # 3 red (the ● dot)
]
VIDEO_TYPES = {0x01, 0x02, 0x10, 0x1B, 0x24, 0x42}


# --- CRC-32/MPEG-2 ----------------------------------------------------------------

def _crc_table() -> list[int]:
    table = []
    for i in range(256):
        c = i << 24
        for _ in range(8):
            c = ((c << 1) ^ 0x04C11DB7) if c & 0x80000000 else (c << 1)
        table.append(c & 0xFFFFFFFF)
    return table


_CRC = _crc_table()


def crc32_mpeg(data: bytes) -> int:
    crc = 0xFFFFFFFF
    for b in data:
        crc = ((crc << 8) & 0xFFFFFFFF) ^ _CRC[((crc >> 24) ^ b) & 0xFF]
    return crc


# --- text to bitmap -----------------------------------------------------------------

def _glyph(ch: str):
    g = subfont.GLYPHS.get(ch)
    if g is None:
        import unicodedata
        base = unicodedata.normalize("NFKD", ch).encode("ascii", "ignore").decode() or "?"
        g = subfont.GLYPHS.get(base[0], subfont.GLYPHS["?"])
    return g


def _text_width(text: str) -> int:
    return sum(_glyph(c)[0] for c in text)


def fit(text: str, max_w: int) -> str:
    if _text_width(text) <= max_w:
        return text
    while text and _text_width(text + "…") > max_w:
        text = text[:-1]
    return text.rstrip() + "…"


def render(text: str, pad_x: int = 14, pad_y: int = 6) -> tuple[int, int, list[bytearray]]:
    """Bitmap of colour indexes: background 0, text 1, outline 2, ● in red 3."""
    import base64
    text = fit(text, DISPLAY_W - 2 * pad_x - 40)
    h = subfont.HEIGHT + 2 * pad_y
    w = _text_width(text) + 2 * pad_x
    w += w % 2
    h += h % 2
    rows = [bytearray(w) for _ in range(h)]
    x = pad_x
    for ch in text:
        adv, gw, data = _glyph(ch)
        raw = base64.b64decode(data)
        bpr = (gw + 7) // 8
        colour = 3 if ch == "●" else 1
        for gy in range(subfont.HEIGHT):
            bits = int.from_bytes(raw[gy * bpr:(gy + 1) * bpr], "big")
            if not bits:
                continue
            row = rows[pad_y + gy]
            for gx in range(gw):
                if (bits >> (gw - 1 - gx)) & 1:
                    px = x + gx
                    if 0 <= px < w:
                        row[px] = colour
        x += adv
    # 1-pixel black outline around the letters
    out = [bytearray(r) for r in rows]
    for y in range(h):
        for x in range(w):
            if rows[y][x] == 0 and any(
                0 <= y + dy < h and 0 <= x + dx < w and rows[y + dy][x + dx] in (1, 3)
                for dy in (-1, 0, 1) for dx in (-1, 0, 1)
            ):
                out[y][x] = 2
    return w, h, out


# --- 2-bit run-length coding (EN 300 743 §7.2.5.2) ------------------------------------

class _Bits:
    def __init__(self):
        self.buf = bytearray()
        self.acc = 0
        self.n = 0

    def put(self, value: int, bits: int):
        for i in range(bits - 1, -1, -1):
            self.acc = (self.acc << 1) | ((value >> i) & 1)
            self.n += 1
            if self.n == 8:
                self.buf.append(self.acc)
                self.acc = self.n = 0

    def align(self):
        while self.n:
            self.put(0, 1)


def _encode_run(b: _Bits, colour: int, length: int):
    while length > 0:
        if length >= 29:
            n = min(length, 284)
            b.put(0b0000, 4); b.put(0b11, 2); b.put(n - 29, 8); b.put(colour, 2)
        elif length >= 12:
            n = min(length, 27)
            b.put(0b0000, 4); b.put(0b10, 2); b.put(n - 12, 4); b.put(colour, 2)
        elif length >= 3:
            n = min(length, 10)
            b.put(0b001, 3); b.put(n - 3, 3); b.put(colour, 2)
        elif colour == 0:
            n = length
            if n == 2:
                b.put(0b0000, 4); b.put(0b01, 2)
            else:
                b.put(0b0001, 4)
        else:
            n = 1
            b.put(colour, 2)
        length -= n


def encode_lines(rows: list[bytearray]) -> bytes:
    out = bytearray()
    for row in rows:
        b = _Bits()
        b.buf.append(0x10)                       # 2-bit/pixel code string
        x = 0
        while x < len(row):
            c = row[x]
            n = 1
            while x + n < len(row) and row[x + n] == c:
                n += 1
            _encode_run(b, c, n)
            x += n
        b.put(0, 6)                              # end of string: 00 0 0 00
        b.align()
        out += b.buf
        out.append(0xF0)                         # end of object line
    return bytes(out)


# --- segments, PES, TS packets -----------------------------------------------------------

def _segment(seg_type: int, data: bytes) -> bytes:
    return bytes([0x0F, seg_type]) + PAGE_ID.to_bytes(2, "big") + len(data).to_bytes(2, "big") + data


def display_set(text: str, version: int) -> bytes:
    """Page + region + CLUT + object + end segments for one line of text."""
    w, h, rows = render(text)
    rx, ry = (DISPLAY_W - w) // 2, DISPLAY_H - h - 48
    v = version & 0x0F
    page = bytes([PAGE_TIMEOUT_S, (v << 4) | (2 << 2) | 0b11]) + bytes([0, 0xFF]) + rx.to_bytes(2, "big") + ry.to_bytes(2, "big")
    region = (bytes([0, (v << 4) | 0b0111]) + w.to_bytes(2, "big") + h.to_bytes(2, "big")
              + bytes([(1 << 5) | (1 << 2) | 0b11, 0, 0, 0b0011])
              + (0).to_bytes(2, "big") + (0x0000 | 0).to_bytes(2, "big") + (0xF000 | 0).to_bytes(2, "big"))
    clut = bytes([0, (v << 4) | 0x0F]) + b"".join(bytes([i, 0x9F, y, cr, cb, t]) for i, (y, cr, cb, t) in enumerate(CLUT))
    top = encode_lines(rows[0::2])
    bottom = encode_lines(rows[1::2])
    obj = (bytes([0, 0, (v << 4) | 0b0000 | 0b0001]) + len(top).to_bytes(2, "big") + len(bottom).to_bytes(2, "big") + top + bottom)
    return (_segment(0x10, page) + _segment(0x11, region) + _segment(0x12, clut)
            + _segment(0x13, obj) + _segment(0x80, b""))


def pes(payload: bytes, pts: int) -> bytes:
    data = bytes([0x20, 0x00]) + payload + b"\xFF"
    p = pts & ((1 << 33) - 1)
    pts_bytes = bytes([
        0x21 | ((p >> 29) & 0x0E), (p >> 22) & 0xFF, 0x01 | ((p >> 14) & 0xFE),
        (p >> 7) & 0xFF, 0x01 | ((p << 1) & 0xFE),
    ])
    header = bytes([0x80, 0x80, 5]) + pts_bytes
    length = len(header) + len(data)
    return b"\x00\x00\x01\xBD" + length.to_bytes(2, "big") + header + data


def packets(pid: int, payload: bytes, cc: int) -> tuple[bytes, int]:
    out = bytearray()
    first = True
    while payload:
        chunk, payload = payload[:184], payload[184:]
        head = bytes([0x47, (0x40 if first else 0) | (pid >> 8), pid & 0xFF])
        if len(chunk) == 184:
            out += head + bytes([0x10 | cc]) + chunk
        else:
            af = 183 - len(chunk)
            adapt = bytes([af]) + (bytes([0x00]) + b"\xFF" * (af - 1) if af > 0 else b"")
            out += head + bytes([0x30 | cc]) + adapt + chunk
        cc = (cc + 1) & 0x0F
        first = False
    return bytes(out), cc


def _payload_offset(pkt: bytes) -> int | None:
    afc = (pkt[3] >> 4) & 0x3
    if afc == 1:
        return 4
    if afc == 3:
        return 5 + pkt[4]
    return None


def _pes_pts(pkt: bytes) -> int | None:
    off = _payload_offset(pkt)
    if off is None or off + 14 > TS or pkt[off:off + 3] != b"\x00\x00\x01":
        return None
    if not pkt[off + 7] & 0x80:
        return None
    b = pkt[off + 9:off + 14]
    return (((b[0] >> 1) & 0x07) << 30) | (b[1] << 22) | ((b[2] >> 1) << 15) | (b[3] << 7) | (b[4] >> 1)


# --- the stream filter ----------------------------------------------------------------------

class Injector:
    """Feed it the relay's chunks; set [text] to show a line, None to stop."""

    def __init__(self, clock=time.monotonic):
        self.text: str | None = None
        self.clock = clock
        self.rest = b""
        self.pmt_pid: int | None = None
        self.video_pid: int | None = None
        self.sub_pid = SUB_PID_DEFAULT
        self.pmt_cache: dict[bytes, bytes | None] = {}
        self.last_pts: int | None = None
        self.cc = 0
        self.version = 0
        self.shown: str | None = None
        self.segments = b""
        self.sent_pts: int | None = None
        self.ready = False          # PMT rewritten at least once

    def feed(self, chunk: bytes) -> bytes:
        data = self.rest + chunk
        self.rest = b""
        start = 0
        if data[:1] != b"\x47":
            start = self._sync(data)
            if start < 0:
                return data          # not (yet) recognisable as TS: pass it on untouched
        n = start + (len(data) - start) // TS * TS
        body, self.rest = data[:n], data[n:]
        out = None
        for i in range(start, n, TS):
            pid = ((body[i + 1] & 0x1F) << 8) | body[i + 2]
            if pid == 0 and body[i + 1] & 0x40:
                self._pat(body[i:i + TS])
            elif pid == self.pmt_pid and body[i + 1] & 0x40:
                new = self._pmt(body[i:i + TS])
                if new is not None:
                    if out is None:
                        out = bytearray(body)
                    out[i:i + TS] = new
            elif pid == self.video_pid and body[i + 1] & 0x40:
                pts = _pes_pts(body[i:i + TS])
                if pts is not None:
                    self.last_pts = pts
        result = bytes(out) if out is not None else body
        return result + self._maybe_subtitle()

    def _sync(self, data: bytes) -> int:
        for i in range(min(len(data) - 2 * TS, 2 * TS)):
            if data[i] == 0x47 and data[i + TS] == 0x47 and data[i + 2 * TS] == 0x47:
                return i
        return -1

    def _pat(self, pkt: bytes):
        off = _payload_offset(pkt)
        if off is None:
            return
        s = off + 1 + pkt[off]
        if pkt[s] != 0x00:
            return
        length = ((pkt[s + 1] & 0x0F) << 8) | pkt[s + 2]
        for j in range(s + 8, min(s + 3 + length - 4, TS - 3), 4):
            program = (pkt[j] << 8) | pkt[j + 1]
            if program != 0:
                self.pmt_pid = ((pkt[j + 2] & 0x1F) << 8) | pkt[j + 3]
                return

    def _pmt(self, pkt: bytes) -> bytes | None:
        off = _payload_offset(pkt)
        if off is None:
            return None
        s = off + 1 + pkt[off]
        if s + 3 > TS or pkt[s] != 0x02:
            return None
        length = ((pkt[s + 1] & 0x0F) << 8) | pkt[s + 2]
        end = s + 3 + length
        if end > TS:
            return None                       # PMT over several packets: leave it alone
        section = bytes(pkt[s:end])
        if section not in self.pmt_cache:
            self.pmt_cache[section] = self._rewrite(section)
        new_section = self.pmt_cache[section]
        if new_section is None or s + len(new_section) > TS:
            return None
        self.ready = True
        return bytes(pkt[:s]) + new_section + b"\xFF" * (TS - s - len(new_section))

    def _rewrite(self, section: bytes) -> bytes | None:
        length = ((section[1] & 0x0F) << 8) | section[2]
        pil = ((section[10] & 0x0F) << 8) | section[11]
        j = 12 + pil
        end = 3 + length - 4
        pids = set()
        while j + 5 <= end:
            st = section[j]
            pid = ((section[j + 1] & 0x1F) << 8) | section[j + 2]
            esl = ((section[j + 3] & 0x0F) << 8) | section[j + 4]
            pids.add(pid)
            if st in VIDEO_TYPES and self.video_pid is None:
                self.video_pid = pid
            j += 5 + esl
        while self.sub_pid in pids:
            self.sub_pid -= 1
        lang = b"dut"
        desc = bytes([0x59, 8]) + lang + bytes([0x10]) + PAGE_ID.to_bytes(2, "big") + PAGE_ID.to_bytes(2, "big")
        es = bytes([0x06, 0xE0 | (self.sub_pid >> 8), self.sub_pid & 0xFF, 0xF0 | (len(desc) >> 8), len(desc) & 0xFF]) + desc
        body = bytearray(section[:end]) + es
        new_len = len(body) - 3 + 4
        body[1] = (section[1] & 0xF0) | ((new_len >> 8) & 0x0F)
        body[2] = new_len & 0xFF
        return bytes(body) + crc32_mpeg(bytes(body)).to_bytes(4, "big")

    def _maybe_subtitle(self) -> bytes:
        if self.text is None or not self.ready or self.last_pts is None:
            return b""
        # refresh by stream time, not wall time: the relay sends its start buffer in one burst
        if self.text == self.shown and self.sent_pts is not None:
            elapsed = (self.last_pts - self.sent_pts) % (1 << 33)
            if elapsed < REFRESH_S * 90000:
                return b""
        if self.text != self.shown:
            self.version += 1
            self.shown = self.text
            self.segments = display_set(self.text, self.version)   # rendered once per text (~40 ms)
        self.sent_pts = self.last_pts
        data, self.cc = packets(self.sub_pid, pes(self.segments, self.last_pts), self.cc)
        return data
