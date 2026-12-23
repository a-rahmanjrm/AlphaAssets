"""
two_step.py: the codes of authenticator apps (TOTP, RFC 6238) and the QR code that
sets them up. Standard library only, and nothing is sent anywhere.

    python3 two_step.py off NAME     on the server: for an owner who lost their phone and codes
"""

import base64
import hashlib
import hmac
import os
import secrets
import struct
import sys
import time
from urllib.parse import quote

STEP = 30
DRIFT = 1   # a phone's clock may be one step off


def new_secret() -> str:
    return base64.b32encode(secrets.token_bytes(20)).decode()


def code_at(secret: str, step: int) -> str:
    digest = hmac.new(base64.b32decode(secret), struct.pack(">Q", step), hashlib.sha1).digest()
    start = digest[-1] & 15
    return f"{(struct.unpack('>I', digest[start:start + 4])[0] & 0x7FFFFFFF) % 1_000_000:06d}"


def matching_step(secret: str, code: str, after: int = 0, now: float | None = None) -> int | None:
    """The time step *code* belongs to, or None. A step up to *after* was used before."""
    code = "".join(c for c in code if c.isdigit() and c.isascii())
    if len(code) != 6:
        return None
    current = int((time.time() if now is None else now) // STEP)
    good = None
    for step in range(current - DRIFT, current + DRIFT + 1):
        if hmac.compare_digest(code_at(secret, step), code) and step > after:
            good = step
    return good


def address(secret: str, username: str, issuer: str = "AlphaAssets") -> str:
    """What the QR code says."""
    return f"otpauth://totp/{quote(issuer)}:{quote(username)}?secret={secret}&issuer={quote(issuer)}"


# ── QR code (byte mode, error correction L, versions 1 to 9) ─────────────────

# version: (error correction bytes per block, blocks, data bytes per block, alignment positions)
_VERSIONS = {1: (7, 1, 19, ()), 2: (10, 1, 34, (6, 18)), 3: (15, 1, 55, (6, 22)), 4: (20, 1, 80, (6, 26)),
             5: (26, 1, 108, (6, 30)), 6: (18, 2, 68, (6, 34)), 7: (20, 2, 78, (6, 22, 38)),
             8: (24, 2, 97, (6, 24, 42)), 9: (30, 2, 116, (6, 26, 46))}
_MASKS = (lambda r, c: (r + c) % 2, lambda r, c: r % 2, lambda r, c: c % 3, lambda r, c: (r + c) % 3,
          lambda r, c: (r // 2 + c // 3) % 2, lambda r, c: r * c % 2 + r * c % 3,
          lambda r, c: (r * c % 2 + r * c % 3) % 2, lambda r, c: ((r + c) % 2 + r * c % 3) % 2)


def _times(a: int, b: int) -> int:
    out = 0
    while b:
        out ^= a * (b & 1)
        a, b = (a << 1) ^ (0x11D if a & 0x80 else 0), b >> 1
    return out


def _correction(data: bytes, count: int) -> list[int]:
    generator, root = [1], 1
    for _ in range(count):
        generator = [x ^ _times(y, root) for x, y in zip(generator + [0], [0] + generator)]
        root = _times(root, 2)
    rest = [0] * count
    for byte in data:
        lead = byte ^ rest[0]
        rest = [x ^ _times(g, lead) for x, g in zip(rest[1:] + [0], generator[1:])]
    return rest


def _check_bits(value: int, length: int, poly: int) -> int:
    rest = value << length
    while rest.bit_length() > length:
        rest ^= poly << (rest.bit_length() - length - 1)
    return value << length | rest


def qr(text: str) -> list[list[bool]]:
    """Rows of dark (True) and light modules, without the quiet border."""
    payload = text.encode()
    version = next((v for v, (_, blocks, size, _a) in _VERSIONS.items() if len(payload) + 2 <= blocks * size), None)
    if version is None:
        raise ValueError("too long for a QR code")
    ec, blocks, size, align = _VERSIONS[version]
    bits = "0100" + f"{len(payload):08b}" + "".join(f"{b:08b}" for b in payload)
    bits += "0" * min(4, blocks * size * 8 - len(bits))
    bits += "0" * (-len(bits) % 8)
    data = [int(bits[i:i + 8], 2) for i in range(0, len(bits), 8)]
    data += [(0xEC, 0x11)[i % 2] for i in range(blocks * size - len(data))]
    parts = [data[i * size:(i + 1) * size] for i in range(blocks)]
    checks = [_correction(p, ec) for p in parts]
    stream = [b for column in zip(*parts) for b in column] + [b for column in zip(*checks) for b in column]

    n = 17 + 4 * version
    grid: list[list] = [[None] * n for _ in range(n)]

    def put(r, c, dark):
        if 0 <= r < n and 0 <= c < n:
            grid[r][c] = bool(dark)

    for top, left in ((0, 0), (0, n - 7), (n - 7, 0)):
        for r in range(-1, 8):
            for c in range(-1, 8):
                put(top + r, left + c, max(abs(r - 3), abs(c - 3)) in (0, 1, 3))
    for r in align:
        for c in align:
            if (r, c) not in ((6, 6), (6, n - 7), (n - 7, 6)):
                for i in range(-2, 3):
                    for j in range(-2, 3):
                        put(r + i, c + j, max(abs(i), abs(j)) != 1)
    for i in range(8, n - 8):
        put(6, i, i % 2 == 0)
        put(i, 6, i % 2 == 0)

    def form(mask):
        value = _check_bits(1 << 3 | mask, 10, 0x537) ^ 0x5412
        for i in range(15):
            dark = value >> i & 1
            put(*((i, 8) if i < 6 else (i + 1, 8) if i < 8 else (n - 15 + i, 8)), dark)
            put(*((8, n - 1 - i) if i < 8 else (8, 7) if i == 8 else (8, 14 - i)), dark)
        put(n - 8, 8, True)

    form(0)
    if version >= 7:
        value = _check_bits(version, 12, 0x1F25)
        for i in range(18):
            put(i // 3, n - 11 + i % 3, value >> i & 1)
            put(n - 11 + i % 3, i // 3, value >> i & 1)

    cells, up = [], True
    for right in (c for c in range(n - 1, 0, -2)):
        right -= right <= 6
        for r in (range(n - 1, -1, -1) if up else range(n)):
            cells += [(r, c) for c in (right, right - 1) if grid[r][c] is None]
        up = not up
    flow = "".join(f"{b:08b}" for b in stream).ljust(len(cells), "0")

    def score():
        lines = [*grid, *map(list, zip(*grid))]
        total = 0
        for line in lines:
            row = "".join("#" if x else "." for x in line)
            total += 40 * (row.count("#.###.#....") + row.count("....#.###.#"))
            run = 1
            for a, b in zip(line, line[1:] + [None]):
                run, total = (run + 1, total) if a == b else (1, total + (run - 2 if run >= 5 else 0))
        total += 3 * sum(grid[r][c] == grid[r + 1][c] == grid[r][c + 1] == grid[r + 1][c + 1]
                         for r in range(n - 1) for c in range(n - 1))
        return total + int(abs(sum(map(sum, grid)) * 20 / n / n - 10)) * 10

    def paint(mask):
        for (r, c), bit in zip(cells, flow):
            grid[r][c] = (bit == "1") != (_MASKS[mask](r, c) == 0)
        form(mask)
        return score()
    paint(min(range(8), key=paint))
    return grid


def qr_svg(text: str) -> str:
    grid = qr(text)
    n = len(grid) + 8
    path = "".join(f"M{c + 4} {r + 4}h1v1h-1z" for r, row in enumerate(grid) for c, dark in enumerate(row) if dark)
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {n} {n}" role="img" '
            f'aria-label="QR code for your authenticator app" shape-rendering="crispEdges">'
            f'<path fill="#fff" d="M0 0h{n}v{n}H0z"/><path fill="#000" d="{path}"/></svg>')


def main(args: list[str]) -> int:
    if len(args) != 2 or args[0] != "off":
        print(__doc__)
        return 2
    from auth_store import AuthStore
    auth = AuthStore(os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "auth.db"))
    user = auth.get_user_by_name(args[1])
    if not user:
        print("Nobody has that username.")
        return 1
    auth.two_step_off(user["id"])
    auth.end_all_sessions(user["id"])
    auth.log("server", "turned off two-step sign-in", user["username"])
    print("Off. They sign in with the password alone, and should set it up again now.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
