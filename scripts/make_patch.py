#!/usr/bin/env python3
"""
Generates a compact binary delta patch (ELPATCH1, GZIP-compressed) from old.apk to new.apk
so Android clients can reconstruct the exact byte-for-byte signed new APK from their
installed base.apk (context.applicationInfo.sourceDir) while downloading only ~0.5-2 MB.

Format (inside GZIP stream):
  magic:      8 bytes  b"ELPATCH1"
  old_size:   8 bytes  big-endian uint64
  new_size:   8 bytes  big-endian uint64
  old_sha256: 32 bytes
  new_sha256: 32 bytes
  instructions until EOF:
    op == 0x01 (COPY): offset (8B BE uint64) + length (4B BE uint32)
    op == 0x02 (DATA): length (4B BE uint32) + raw bytes[length]
    op == 0x00 (END)
"""

import bisect
import gzip
import hashlib
import struct
import sys
import zipfile
from pathlib import Path

MAGIC = b"ELPATCH1"
OP_END = 0
OP_COPY = 1
OP_DATA = 2
BLOCK_SIZE = 4096


def sha256_bytes(data: bytes) -> bytes:
    return hashlib.sha256(data).digest()


def build_zip_entry_map(data: bytes) -> dict[tuple[int, int, str], tuple[int, int]]:
    """Maps (crc, compress_size, filename) -> (local_header_offset, total_entry_span) in old APK."""
    entries: dict[tuple[int, int, str], tuple[int, int]] = {}
    try:
        from io import BytesIO
        with zipfile.ZipFile(BytesIO(data), "r") as zf:
            infos = sorted(zf.infolist(), key=lambda i: i.header_offset)
            for idx, info in enumerate(infos):
                start = info.header_offset
                # Exact local entry span up to next local header (safe check against actual bytes)
                if idx + 1 < len(infos):
                    end = infos[idx + 1].header_offset
                else:
                    end = start + 30 + len(info.filename.encode("utf-8")) + info.compress_size
                if 0 <= start < end <= len(data):
                    entries[(info.CRC, info.compress_size, info.filename)] = (start, end - start)
    except Exception:
        pass
    return entries


def build_block_index(old_data: bytes) -> dict[bytes, int]:
    """Indexes 4KB aligned blocks of old_data by fast 16-byte blake2s digest -> offset."""
    idx: dict[bytes, int] = {}
    n = len(old_data)
    for off in range(0, n - BLOCK_SIZE + 1, BLOCK_SIZE):
        h = hashlib.blake2s(old_data[off : off + BLOCK_SIZE], digest_size=12).digest()
        if h not in idx:
            idx[h] = off
    return idx


def generate_patch(old_path: Path, new_path: Path, out_path: Path) -> None:
    old_data = old_path.read_bytes()
    new_data = new_path.read_bytes()
    old_len = len(old_data)
    new_len = len(new_data)

    ops: list[tuple[int, int, int | bytes]] = []  # (OP_COPY, old_off, length) or (OP_DATA, 0, bytes)

    def emit_copy(old_off: int, length: int) -> None:
        if length <= 0:
            return
        if ops and ops[-1][0] == OP_COPY:
            _, prev_off, prev_len = ops[-1]
            if prev_off + prev_len == old_off and prev_len + length <= 0x7FFF_FFFF:
                ops[-1] = (OP_COPY, prev_off, prev_len + length)
                return
        ops.append((OP_COPY, old_off, length))

    def emit_data(chunk: bytes) -> None:
        if not chunk:
            return
        if ops and ops[-1][0] == OP_DATA and len(ops[-1][2]) + len(chunk) <= 1_048_576:
            ops[-1] = (OP_DATA, 0, ops[-1][2] + chunk)
            return
        ops.append((OP_DATA, 0, chunk))

    # Build fast lookup maps
    old_entries = build_zip_entry_map(old_data)
    old_blocks = build_block_index(old_data)

    # First locate exact ZIP entry ranges in new_data for instant whole-entry COPYs
    new_entry_spans: dict[int, tuple[int, int]] = {}  # new_start -> (old_start, length)
    try:
        from io import BytesIO
        with zipfile.ZipFile(BytesIO(new_data), "r") as zf:
            infos = sorted(zf.infolist(), key=lambda i: i.header_offset)
            for idx, info in enumerate(infos):
                key = (info.CRC, info.compress_size, info.filename)
                if key not in old_entries:
                    continue
                old_start, old_span = old_entries[key]
                new_start = info.header_offset
                new_end = infos[idx + 1].header_offset if idx + 1 < len(infos) else new_len
                span = min(old_span, new_end - new_start)
                if span > 64 and old_data[old_start : old_start + span] == new_data[new_start : new_start + span]:
                    new_entry_spans[new_start] = (old_start, span)
    except Exception:
        pass

    sorted_entry_starts = sorted(new_entry_spans.keys())
    pos = 0
    lit_start = 0

    def flush_lit(end_pos: int) -> None:
        nonlocal lit_start
        if end_pos > lit_start:
            emit_data(new_data[lit_start:end_pos])
            lit_start = end_pos

    while pos < new_len:
        # 1) Whole unchanged ZIP entry hit (e.g. 22MB .so or 18MB dex in 1 instruction!)
        hit = new_entry_spans.get(pos)
        if hit is not None:
            flush_lit(pos)
            old_off, span = hit
            # Extend forward while bytes still match
            while pos + span < new_len and old_off + span < old_len and new_data[pos + span] == old_data[old_off + span]:
                span += 1
            emit_copy(old_off, span)
            pos += span
            lit_start = pos
            continue

        # 2) 4KB block hash match against old APK
        if pos + BLOCK_SIZE <= new_len:
            h = hashlib.blake2s(new_data[pos : pos + BLOCK_SIZE], digest_size=12).digest()
            old_off = old_blocks.get(h)
            if old_off is not None and old_data[old_off : old_off + BLOCK_SIZE] == new_data[pos : pos + BLOCK_SIZE]:
                # Extend backwards into current literal buffer if possible
                back = 0
                while back < (pos - lit_start) and old_off - back > 0 and new_data[pos - back - 1] == old_data[old_off - back - 1]:
                    back += 1
                flush_lit(pos - back)
                start_old = old_off - back
                start_new = pos - back
                # Extend forward as far as bytes match
                span = BLOCK_SIZE + back
                while start_new + span < new_len and start_old + span < old_len and new_data[start_new + span] == old_data[start_old + span]:
                    span += 1
                emit_copy(start_old, span)
                pos = start_new + span
                lit_start = pos
                continue

        # Never step past the next unchanged ZIP entry offset!
        next_idx = bisect.bisect_right(sorted_entry_starts, pos)
        next_entry_pos = sorted_entry_starts[next_idx] if next_idx < len(sorted_entry_starts) else new_len
        pos = min(pos + 256, next_entry_pos)

    flush_lit(new_len)

    out_path.parent.mkdir(parents=True, exist_ok=True)
    with gzip.open(out_path, "wb", compresslevel=6) as gz:
        gz.write(MAGIC)
        gz.write(struct.pack(">QQ", old_len, new_len))
        gz.write(sha256_bytes(old_data))
        gz.write(sha256_bytes(new_data))
        for op, off, val in ops:
            if op == OP_COPY:
                gz.write(struct.pack(">BQI", OP_COPY, off, val))
            else:
                assert isinstance(val, bytes)
                gz.write(struct.pack(">BI", OP_DATA, len(val)))
                gz.write(val)
        gz.write(struct.pack(">B", OP_END))

    patch_size = out_path.stat().st_size
    ratio = (patch_size / max(1, new_len)) * 100.0
    print(f"Patch created: {out_path} ({patch_size / (1024*1024):.2f} MB vs full {new_len / (1024*1024):.2f} MB, {ratio:.1f}%)")


def apply_patch(old_path: Path, patch_path: Path, out_path: Path) -> None:
    old_data = old_path.read_bytes()
    out = bytearray()
    with gzip.open(patch_path, "rb") as gz:
        magic = gz.read(8)
        assert magic == MAGIC, f"Bad magic: {magic}"
        old_size, new_size = struct.unpack(">QQ", gz.read(16))
        old_sha = gz.read(32)
        new_sha = gz.read(32)
        assert old_size == len(old_data), f"old_size mismatch: {len(old_data)} != {old_size}"
        assert old_sha == sha256_bytes(old_data), "old_sha256 mismatch"
        while True:
            b = gz.read(1)
            if not b or b[0] == OP_END:
                break
            op = b[0]
            if op == OP_COPY:
                off, length = struct.unpack(">QI", gz.read(12))
                out.extend(old_data[off : off + length])
            elif op == OP_DATA:
                (length,) = struct.unpack(">I", gz.read(4))
                out.extend(gz.read(length))
            else:
                raise ValueError(f"Unknown op {op}")
    result = bytes(out)
    assert len(result) == new_size, f"Size mismatch: {len(result)} != {new_size}"
    assert sha256_bytes(result) == new_sha, "Reconstructed SHA-256 mismatch!"
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(result)
    print(f"Applied patch -> {out_path} ({len(result)} bytes, SHA-256 verified!)")


def verify_patch(old_path: Path, patch_path: Path, expected_new_path: Path) -> None:
    import tempfile
    with tempfile.NamedTemporaryFile(delete=True) as tmp:
        out_p = Path(tmp.name)
        apply_patch(old_path, patch_path, out_p)
        assert out_p.read_bytes() == expected_new_path.read_bytes(), "Byte-for-byte comparison failed!"
    print("Verified: reconstructed APK matches new APK 100% byte-for-byte!")


if __name__ == "__main__":
    if len(sys.argv) >= 5 and sys.argv[1] == "--apply":
        apply_patch(Path(sys.argv[2]), Path(sys.argv[3]), Path(sys.argv[4]))
        sys.exit(0)
    if len(sys.argv) < 4:
        print("Usage: make_patch.py <old.apk> <new.apk> <out.elpatch> [--verify] | make_patch.py --apply <old.apk> <patch.elpatch> <out.apk>", file=sys.stderr)
        sys.exit(1)
    old_p, new_p, out_p = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
    generate_patch(old_p, new_p, out_p)
    if "--verify" in sys.argv[4:]:
        verify_patch(old_p, out_p, new_p)
