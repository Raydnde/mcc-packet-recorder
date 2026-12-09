#!/usr/bin/env python3
"""Checks a packetrec recording: gzip readable to its last complete line (a live or crashed file too), every line JSON
with valid base64, each body's packet id varint the same for each (dir, state, type), times in order. Bodies are the
frames the game decoded (inbound: vanilla's decoder throws on any byte left over, so a recorded frame parsed exactly)."""
import base64, collections, json, sys, zlib

def varint(b):
    v = s = i = 0
    while True:
        if i >= len(b): raise ValueError('truncated varint')
        c = b[i]; v |= (c & 0x7f) << s; i += 1; s += 7
        if c < 0x80: return v, i
        if s > 35: raise ValueError('varint too long')

for path in sys.argv[1:]:
    d = zlib.decompressobj(31); data = b''
    with open(path, 'rb') as f:
        while chunk := f.read(1 << 20):
            data += d.decompress(chunk)
    lines = data.split(b'\n'); tail = lines.pop()  # the last, unterminated line of a file still being written
    meta = json.loads(lines[0])['meta']
    ids = collections.defaultdict(collections.Counter); bad = []; n = 0; size = 0; lastT = -1; back = 0
    per = collections.Counter(); byState = collections.Counter(); empty = collections.Counter()
    for ln, l in enumerate(lines[1:], 2):
        try:
            o = json.loads(l); b = base64.b64decode(o['b64'], validate=True)
        except Exception as e:
            bad.append((ln, repr(e)[:80])); continue
        n += 1; size += len(b); per[(o['dir'], o['type'])] += 1; byState[(o['dir'], o['state'])] += 1
        if o['t'] < lastT: back += 1
        lastT = o['t']
        if not b: empty[o['type']] += 1; continue
        try: pid, _ = varint(b)
        except ValueError as e: bad.append((ln, str(e))); continue
        if o['type'] != 'undecoded': ids[(o['dir'], o['state'], o['type'])][pid] += 1
    mixed = {k: dict(v) for k, v in ids.items() if len(v) > 1}
    print(f'{path}\n  meta {meta}\n  {n} packets, {size / 1e6:.1f} MB raw, {lastT / 60000:.1f} min, partial tail {len(tail)} B')
    print(f'  by dir/state: {dict(byState)}')
    print(f'  {len(per)} packet types; bad lines {len(bad)} {bad[:5]}; types with more than one id {len(mixed)} {list(mixed.items())[:5]}; times backwards {back}; empty bodies {dict(empty)}')
    print('  top:', ', '.join(f'{d} {t.replace("minecraft:", "")} {c}' for (d, t), c in per.most_common(12)))
