"""Reading Unreal Engine 3 packages: LZO1X decompression of package chunks and a little-endian field reader
(tools/launcher_art.py reads Arkham City's v805 packages with them)."""
import struct


def lzo1x(src, size):
    out = bytearray()
    ip = 0

    def literal(n):
        nonlocal ip
        out.extend(src[ip:ip + n]); ip += n

    def copy(pos, n):
        d = len(out) - pos
        if d >= n:
            out.extend(out[pos:pos + n])
        else:
            for k in range(n):
                out.append(out[pos + k])

    state = 'loop'
    t = 0
    if src[0] > 17:
        t = src[0] - 17; ip = 1
        if t < 4:
            state = 'match_next'
        else:
            literal(t); state = 'first'
    while True:
        if state == 'loop':
            t = src[ip]; ip += 1
            if t >= 16:
                state = 'match'; continue
            if t == 0:
                while src[ip] == 0:
                    t += 255; ip += 1
                t += 15 + src[ip]; ip += 1
            literal(t + 3)
            state = 'first'
        if state == 'first':
            t = src[ip]; ip += 1
            if t >= 16:
                state = 'match'
            else:
                pos = len(out) - (1 + 0x800) - (t >> 2) - (src[ip] << 2); ip += 1
                copy(pos, 3)
                state = 'done'
        if state == 'match':
            if t >= 64:
                pos = len(out) - 1 - ((t >> 2) & 7) - (src[ip] << 3); ip += 1
                copy(pos, (t >> 5) - 1 + 2)
            elif t >= 32:
                t &= 31
                if t == 0:
                    while src[ip] == 0:
                        t += 255; ip += 1
                    t += 31 + src[ip]; ip += 1
                pos = len(out) - 1 - ((src[ip] >> 2) + (src[ip + 1] << 6)); ip += 2
                copy(pos, t + 2)
            elif t >= 16:
                pos = len(out) - ((t & 8) << 11)
                t &= 7
                if t == 0:
                    while src[ip] == 0:
                        t += 255; ip += 1
                    t += 7 + src[ip]; ip += 1
                pos -= (src[ip] >> 2) + (src[ip + 1] << 6); ip += 2
                if pos == len(out):
                    break
                pos -= 0x4000
                copy(pos, t + 2)
            else:
                pos = len(out) - 1 - (t >> 2) - (src[ip] << 2); ip += 1
                copy(pos, 2)
            state = 'done'
        if state == 'done':
            t = src[ip - 2] & 3
            if t == 0:
                state = 'loop'; continue
            state = 'match_next'
        if state == 'match_next':
            literal(t)
            t = src[ip]; ip += 1
            state = 'match'
    if len(out) != size:
        raise ValueError(f'LZO size {len(out)} != {size}')
    return bytes(out)


class Reader:
    def __init__(self, data, pos=0):
        self.d, self.p = data, pos

    def i32(self):
        v = struct.unpack_from('<i', self.d, self.p)[0]; self.p += 4; return v

    def u32(self):
        v = struct.unpack_from('<I', self.d, self.p)[0]; self.p += 4; return v

    def u64(self):
        v = struct.unpack_from('<Q', self.d, self.p)[0]; self.p += 8; return v

    def fstring(self):
        n = self.i32()
        if n == 0:
            return ''
        if n > 0:
            s = self.d[self.p:self.p + n - 1].decode('latin-1'); self.p += n; return s
        n = -n
        s = self.d[self.p:self.p + 2 * (n - 1)].decode('utf-16-le'); self.p += 2 * n; return s
