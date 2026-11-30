"""DVB subtitle injection (app/dvbsub.py)."""
from app import dvbsub


def test_crc_mpeg2_check_value():
    assert dvbsub.crc32_mpeg(b"123456789") == 0x0376E6E7


def _pat_pmt() -> bytes:
    pat = bytearray(b"\x00\xb0\x0d\x00\x01\xc1\x00\x00\x00\x01\xf0\x00")      # program 1 -> PMT PID 0x1000
    pat += dvbsub.crc32_mpeg(bytes(pat)).to_bytes(4, "big")
    pmt = bytearray(b"\x02\xb0\x17\x00\x01\xc1\x00\x00\xe1\x00\xf0\x00"            # PCR PID 0x100
                    b"\x1b\xe1\x00\xf0\x00"                                         # H.264 on 0x100
                    b"\x0f\xe1\x01\xf0\x00")                                        # AAC on 0x101
    pmt += dvbsub.crc32_mpeg(bytes(pmt)).to_bytes(4, "big")
    def pkt(pid, section):
        body = bytes([0x47, 0x40 | (pid >> 8), pid & 0xFF, 0x10, 0x00]) + section
        return body + b"\xff" * (188 - len(body))
    return pkt(0, bytes(pat)) + pkt(0x1000, bytes(pmt))


def _video_pes(pts: int) -> bytes:
    p = pts
    pts_b = bytes([0x21 | ((p >> 29) & 0x0E), (p >> 22) & 0xFF, 0x01 | ((p >> 14) & 0xFE), (p >> 7) & 0xFF, 0x01 | ((p << 1) & 0xFE)])
    body = bytes([0x47, 0x41, 0x00, 0x10]) + b"\x00\x00\x01\xe0\x00\x00\x80\x80\x05" + pts_b
    return body + b"\x00" * (188 - len(body))


def test_pmt_gets_a_subtitle_stream_with_valid_crc():
    inj = dvbsub.Injector(clock=lambda: 0.0)
    out = inj.feed(_pat_pmt())
    pmt = out[188:376]
    s = 5
    length = ((pmt[s + 1] & 0x0F) << 8) | pmt[s + 2]
    section = pmt[s:s + 3 + length]
    assert dvbsub.crc32_mpeg(section[:-4]).to_bytes(4, "big") == section[-4:]
    assert b"\x06\xff\xf0" in section and b"\x59\x08dut\x10\x00\x01\x00\x01" in section
    assert inj.video_pid == 0x100 and inj.ready


def test_subtitle_packets_follow_the_video_clock_and_stop():
    t = [0.0]
    inj = dvbsub.Injector(clock=lambda: t[0])
    inj.feed(_pat_pmt())
    assert inj.feed(_video_pes(900000)) == _video_pes(900000)          # no text: untouched
    inj.text = "● Recording PSV – AZ on ESPN 1 starts in 7 min"
    out = inj.feed(_video_pes(900000))
    extra = out[188:]
    assert len(extra) % 188 == 0 and len(extra) > 188
    assert all(extra[i] == 0x47 and ((extra[i + 1] & 0x1F) << 8 | extra[i + 2]) == 0x1FF0 for i in range(0, len(extra), 188))
    assert extra[4:10] == b"\x00\x00\x01\xbd" + extra[8:10]           # private stream 1 PES
    assert inj.feed(_video_pes(900000)) == _video_pes(900000)          # not again before the refresh
    assert inj.feed(_video_pes(990000)) == _video_pes(990000)          # 1 s of video later: not yet
    assert len(inj.feed(_video_pes(900000 + 5 * 90000))) > 188         # 5 s of video later: refreshed
    inj.text = None
    assert inj.feed(_video_pes(900000 + 20 * 90000)) == _video_pes(900000 + 20 * 90000)


def test_chunks_of_any_size_pass_through_intact():
    data = _pat_pmt() + b"".join(_video_pes(i * 3600) for i in range(50))
    inj = dvbsub.Injector(clock=lambda: 0.0)
    out = b""
    for i in range(0, len(data), 1000):
        out += inj.feed(data[i:i + 1000])
    out += inj.rest
    assert len(out) == len(data) and out[376:] == data[376:]


def _decode_lines(data: bytes, width: int) -> list[list[int]]:
    """Reference decoder for 2-bit object lines (EN 300 743 7.2.5.2)."""
    pos, out = 0, []
    while pos < len(data):
        assert data[pos] == 0x10
        bits = "".join(f"{b:08b}" for b in data[pos + 1:])
        i, px = 0, []
        def take(n):
            nonlocal i
            v = int(bits[i:i + n], 2); i += n
            return v
        while True:
            c = take(2)
            if c:
                px.append(c); continue
            if take(1):
                n = take(3) + 3; px += [take(2)] * n; continue
            if take(1):
                px.append(0); continue
            sw = take(2)
            if sw == 0:
                break
            if sw == 1:
                px += [0, 0]
            elif sw == 2:
                n = take(4) + 12; px += [take(2)] * n
            else:
                n = take(8) + 29; px += [take(2)] * n
        pos += 1 + (i + 7) // 8
        assert data[pos] == 0xF0                        # end of object line
        pos += 1
        assert len(px) == width
        out.append(px)
    return out


def test_run_length_coding_round_trips():
    w, h, rows = dvbsub.render("● Recording Galatasaray – Fenerbahçe on beIN 1 starts in 3 min")
    assert w <= dvbsub.DISPLAY_W and h % 2 == 0
    assert _decode_lines(dvbsub.encode_lines(rows), w) == [list(r) for r in rows]
    assert any(3 in r for r in rows) and any(1 in r for r in rows)     # red dot and white text


def test_long_titles_are_shortened():
    w, _, _ = dvbsub.render("● Recording " + "Very long programme title " * 10)
    assert w <= dvbsub.DISPLAY_W
