#!/usr/bin/env python3
"""Selectively fetch NDK sysroot entries from official zip via HTTP Range (parallel)."""
import os, struct, subprocess, threading, zlib
from concurrent.futures import ThreadPoolExecutor

URL = "https://dl.google.com/android/repository/android-ndk-r27c-linux.zip"
SIZE = 663987688
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "ndk-extract")

def fetch_range(start, end):
    for attempt in range(6):
        r = subprocess.run(["curl", "-s", "--fail", "--max-time", "300",
                            "-r", f"{start}-{end}", URL], capture_output=True)
        if r.returncode == 0 and len(r.stdout) == end - start + 1:
            return r.stdout
    raise RuntimeError(f"range fetch failed {start}-{end}")

tail_len = 8 * 1024 * 1024
tail = fetch_range(SIZE - tail_len, SIZE - 1)
eocd = tail.rfind(b"PK\x05\x06"); assert eocd >= 0
cd_size, cd_off = struct.unpack_from("<II", tail, eocd + 12)
n = struct.unpack_from("<H", tail, eocd + 10)[0]
print(f"entries={n} cd_off={cd_off} cd_size={cd_size}", flush=True)
s = cd_off - (SIZE - tail_len)
cd = tail[s:s+cd_size] if s >= 0 else fetch_range(cd_off, cd_off + cd_size - 1)
assert len(cd) == cd_size

entries, pos = [], 0
while pos < len(cd):
    assert cd[pos:pos+4] == b"PK\x01\x02"
    method = struct.unpack_from("<H", cd, pos + 10)[0]
    csize, usize = struct.unpack_from("<II", cd, pos + 20)
    nlen, elen, clen = struct.unpack_from("<HHH", cd, pos + 28)
    lho = struct.unpack_from("<I", cd, pos + 42)[0]
    name = cd[pos+46:pos+46+nlen].decode()
    entries.append((name, method, csize, usize, lho))
    pos += 46 + nlen + elen + clen

PRE = "android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64/"
def wanted(name):
    if not name.startswith(PRE) or name.endswith("/"):
        return False
    rel = name[len(PRE):]
    if rel.startswith("sysroot/usr/include/"):
        return True
    if rel.startswith("sysroot/usr/lib/aarch64-linux-android/"):
        rest = rel[len("sysroot/usr/lib/aarch64-linux-android/"):]
        return "/" not in rest or rest.startswith("31/")
    return "libclang_rt.builtins-aarch64" in rel

todo = [e for e in entries if wanted(e[0])]
print(f"wanted {len(todo)} files, compressed {sum(e[2] for e in todo)/1e6:.1f} MB, "
      f"uncompressed {sum(e[3] for e in todo)/1e6:.1f} MB", flush=True)
for e in todo:
    if e[2] > 3_000_000:
        print("  big:", e[0], e[2], flush=True)

os.makedirs(OUT, exist_ok=True)
done = 0; lock = threading.Lock()

def process(entry):
    global done
    name, method, csize, usize, lho = entry
    dest = os.path.join(OUT, name)
    if not (os.path.exists(dest) and os.path.getsize(dest) == usize):
        hdr = fetch_range(lho, lho + 29)
        assert hdr[:4] == b"PK\x03\x04", name
        lnlen, lelen = struct.unpack_from("<HH", hdr, 26)
        data_off = lho + 30 + lnlen + lelen
        raw = fetch_range(data_off, data_off + csize - 1) if csize else b""
        data = zlib.decompress(raw, -15) if method == 8 else raw
        assert len(data) == usize, (name, len(data), usize)
        os.makedirs(os.path.dirname(dest), exist_ok=True)
        with open(dest, "wb") as f:
            f.write(data)
    with lock:
        done += 1
        if done % 200 == 0:
            print(f"  {done}/{len(todo)}", flush=True)

with ThreadPoolExecutor(max_workers=24) as ex:
    list(ex.map(process, todo))
print(f"DONE {done}/{len(todo)} -> {OUT}", flush=True)
