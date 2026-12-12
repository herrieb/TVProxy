"""A tiny QR code encoder (byte mode, error correction level M, versions 1-10) that
draws an SVG: the QR code of the /dl link on the website's /apps page, made on the
server, so the page needs no QR service and no JavaScript.

After Project Nayuki's QR Code generator (MIT), cut down to what the page needs."""

import html

# error correction level M: ECC codewords per block and the number of blocks, versions 1..10
_ECC_PER_BLOCK = (None, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26)
_BLOCKS = (None, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5)
_FORMAT_M = 0  # the format bits of level M

# GF(256) with the polynomial 0x11D
_EXP = [0] * 512
_LOG = [0] * 256
_v = 1
for _i in range(255):
    _EXP[_i] = _v
    _LOG[_v] = _i
    _v <<= 1
    if _v & 0x100:
        _v ^= 0x11D
for _i in range(255, 512):
    _EXP[_i] = _EXP[_i - 255]


def _mul(a: int, b: int) -> int:
    return 0 if a == 0 or b == 0 else _EXP[_LOG[a] + _LOG[b]]


def _rs_remainder(data: list[int], degree: int) -> list[int]:
    gen = [0] * (degree - 1) + [1]                 # the generator, highest power first, without its leading 1
    root = 1
    for _ in range(degree):
        for j in range(degree):
            gen[j] = _mul(gen[j], root)
            if j + 1 < degree:
                gen[j] ^= gen[j + 1]
        root = _mul(root, 2)
    rem = [0] * degree
    for b in data:
        factor = b ^ rem.pop(0)
        rem.append(0)
        for j in range(degree):
            rem[j] ^= _mul(gen[j], factor)
    return rem


def _raw_modules(ver: int) -> int:
    n = (16 * ver + 128) * ver + 64
    if ver >= 2:
        align = ver // 7 + 2
        n -= (25 * align - 10) * align - 55
        if ver >= 7:
            n -= 36
    return n


def _data_codewords(ver: int) -> int:
    return _raw_modules(ver) // 8 - _ECC_PER_BLOCK[ver] * _BLOCKS[ver]


def _align_positions(ver: int) -> list[int]:
    if ver == 1:
        return []
    count = ver // 7 + 2
    step = (ver * 8 + count * 3 + 5) // (count * 4 - 4) * 2
    size = ver * 4 + 17
    return [6] + [size - 7 - i * step for i in reversed(range(count - 1))]


_MASKS = (
    lambda x, y: (x + y) % 2 == 0,
    lambda x, y: y % 2 == 0,
    lambda x, y: x % 3 == 0,
    lambda x, y: (x + y) % 3 == 0,
    lambda x, y: (x // 3 + y // 2) % 2 == 0,
    lambda x, y: x * y % 2 + x * y % 3 == 0,
    lambda x, y: (x * y % 2 + x * y % 3) % 2 == 0,
    lambda x, y: ((x + y) % 2 + x * y % 3) % 2 == 0,
)


def encode(text: str) -> list[list[bool]]:
    """The QR code of text as rows of modules (True = dark), without the quiet zone."""
    data = text.encode("utf-8")
    for ver in range(1, 11):
        count_bits = 8 if ver < 10 else 16
        if 4 + count_bits + 8 * len(data) <= _data_codewords(ver) * 8:
            break
    else:
        raise ValueError("text too long for this QR encoder")
    capacity = _data_codewords(ver) * 8
    bits = [0, 1, 0, 0] + [(len(data) >> i) & 1 for i in reversed(range(count_bits))]
    for b in data:
        bits += [(b >> i) & 1 for i in reversed(range(8))]
    bits += [0] * min(4, capacity - len(bits))
    bits += [0] * (-len(bits) % 8)
    words = [int("".join(map(str, bits[i:i + 8])), 2) for i in range(0, len(bits), 8)]
    pad = 0xEC
    while len(words) < capacity // 8:
        words.append(pad)
        pad ^= 0xEC ^ 0x11

    # split into blocks, add the error correction, interleave
    blocks_n, ecc_len = _BLOCKS[ver], _ECC_PER_BLOCK[ver]
    raw = _raw_modules(ver) // 8
    short_n = blocks_n - raw % blocks_n
    short_len = raw // blocks_n - ecc_len
    blocks, k = [], 0
    for i in range(blocks_n):
        n = short_len + (0 if i < short_n else 1)
        blocks.append(words[k:k + n])
        k += n
    eccs = [_rs_remainder(b, ecc_len) for b in blocks]
    out = []
    for i in range(short_len + 1):
        out += [b[i] for b in blocks if i < len(b)]
    for i in range(ecc_len):
        out += [e[i] for e in eccs]

    size = ver * 4 + 17
    mod = [[False] * size for _ in range(size)]
    fixed = [[False] * size for _ in range(size)]

    def put(x: int, y: int, dark: bool) -> None:
        mod[y][x] = dark
        fixed[y][x] = True

    for i in range(size):                                   # timing patterns
        put(6, i, i % 2 == 0)
        put(i, 6, i % 2 == 0)
    for cx, cy in ((3, 3), (size - 4, 3), (3, size - 4)):   # finder patterns and their separators
        for dy in range(-4, 5):
            for dx in range(-4, 5):
                x, y = cx + dx, cy + dy
                if 0 <= x < size and 0 <= y < size:
                    put(x, y, max(abs(dx), abs(dy)) not in (2, 4))
    pos = _align_positions(ver)
    last = len(pos) - 1
    for i, ax in enumerate(pos):                            # alignment patterns
        for j, ay in enumerate(pos):
            if (i, j) in ((0, 0), (0, last), (last, 0)):
                continue
            for dy in range(-2, 3):
                for dx in range(-2, 3):
                    put(ax + dx, ay + dy, max(abs(dx), abs(dy)) != 1)
    _format(put, size, 0)                                   # reserve the format area (drawn again later)
    if ver >= 7:                                            # version information
        rem = ver
        for _ in range(12):
            rem = (rem << 1) ^ ((rem >> 11) * 0x1F25)
        vbits = ver << 12 | rem
        for i in range(18):
            dark = (vbits >> i) & 1 == 1
            a, b = size - 11 + i % 3, i // 3
            put(a, b, dark)
            put(b, a, dark)

    # the codewords, in the zigzag
    i, total = 0, len(out) * 8
    right = size - 1
    while right >= 1:
        if right == 6:
            right = 5
        for vert in range(size):
            for j in range(2):
                x = right - j
                y = size - 1 - vert if ((right + 1) & 2) == 0 else vert
                if not fixed[y][x] and i < total:
                    mod[y][x] = (out[i >> 3] >> (7 - (i & 7))) & 1 == 1
                    i += 1
        right -= 2

    best, best_score = None, None
    for m, fn in enumerate(_MASKS):
        grid = [[mod[y][x] ^ (not fixed[y][x] and fn(x, y)) for x in range(size)] for y in range(size)]
        _format(lambda x, y, d: grid[y].__setitem__(x, d), size, m)
        score = _penalty(grid)
        if best_score is None or score < best_score:
            best, best_score = grid, score
    return best


def _format(put, size: int, mask: int) -> None:
    data = _FORMAT_M << 3 | mask
    rem = data
    for _ in range(10):
        rem = (rem << 1) ^ ((rem >> 9) * 0x537)
    bits = (data << 10 | rem) ^ 0x5412
    bit = lambda i: (bits >> i) & 1 == 1
    for i in range(6):
        put(8, i, bit(i))
    put(8, 7, bit(6))
    put(8, 8, bit(7))
    put(7, 8, bit(8))
    for i in range(9, 15):
        put(14 - i, 8, bit(i))
    for i in range(8):
        put(size - 1 - i, 8, bit(i))
    for i in range(8, 15):
        put(8, size - 15 + i, bit(i))
    put(8, size - 8, True)


def _penalty(grid: list[list[bool]]) -> int:
    size = len(grid)
    score = 0
    lines = grid + [list(col) for col in zip(*grid)]
    finder_a = [True, False, True, True, True, False, True, False, False, False, False]
    finder_b = finder_a[::-1]
    for line in lines:
        run = 1
        for i in range(1, size + 1):
            if i < size and line[i] == line[i - 1]:
                run += 1
            else:
                if run >= 5:
                    score += run - 2
                run = 1
        for i in range(size - 10):
            if line[i:i + 11] in (finder_a, finder_b):
                score += 40
    for y in range(size - 1):
        for x in range(size - 1):
            c = grid[y][x]
            if c == grid[y][x + 1] == grid[y + 1][x] == grid[y + 1][x + 1]:
                score += 3
    dark = sum(map(sum, grid))
    total = size * size
    score += ((abs(dark * 20 - total * 10) + total - 1) // total - 1) * 10
    return score


def svg(text: str, label: str = "") -> str:
    """The QR code of text as an SVG (dark on white, with the quiet zone), scalable."""
    grid = encode(text)
    n = len(grid) + 8
    path = "".join(f"M{x + 4} {y + 4}h1v1h-1z" for y, row in enumerate(grid) for x, dark in enumerate(row) if dark)
    title = f"<title>{html.escape(label)}</title>" if label else ""
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {n} {n}" shape-rendering="crispEdges" role="img">{title}'
            f'<rect width="{n}" height="{n}" fill="#fff"/><path fill="#000" d="{path}"/></svg>')
