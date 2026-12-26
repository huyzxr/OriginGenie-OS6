#!/usr/bin/env python3
"""4-byte aligns uncompressed ZIP entries (resources.arsc, classes*.dex) for Android 11+ APKs."""
import struct
import sys
import zipfile

src_path, dst_path = sys.argv[1], sys.argv[2]

with zipfile.ZipFile(src_path, "r") as zin, zipfile.ZipFile(dst_path, "w") as zout:
    for info in zin.infolist():
        data = zin.read(info.filename)
        # Skip old signature blocks; apksigner will write fresh v2/v3 signatures
        if info.filename.startswith("META-INF/") and (
            info.filename.endswith((".SF", ".RSA", ".DSA", ".EC"))
            or info.filename == "META-INF/MANIFEST.MF"
        ):
            continue

        new_info = zipfile.ZipInfo(info.filename, date_time=info.date_time)
        new_info.flag_bits = info.flag_bits & ~0x8  # no data descriptor
        new_info.create_system = info.create_system
        new_info.external_attr = info.external_attr

        keep_stored = info.compress_type == zipfile.ZIP_STORED or info.filename.endswith(
            (".arsc", ".dex")
        )
        if keep_stored:
            new_info.compress_type = zipfile.ZIP_STORED
            align = 4096 if info.filename.endswith(".so") else 4
            # Local file header size = 30 + len(filename) + len(extra)
            current_pos = zout.fp.tell()
            name_bytes = new_info.filename.encode("utf-8")
            header_len = 30 + len(name_bytes)
            rem = (current_pos + header_len) % align
            pad = (align - rem) % align
            new_info.extra = b"\x00" * pad
        else:
            new_info.compress_type = zipfile.ZIP_DEFLATED
            new_info.extra = b""

        zout.writestr(new_info, data)

# Verify alignment of every stored entry directly from local headers
with open(dst_path, "rb") as f:
    with zipfile.ZipFile(f, "r") as zchk:
        for info in zchk.infolist():
            if info.compress_type == zipfile.ZIP_STORED:
                f.seek(info.header_offset)
                sig, _, _, _, _, _, _, _, _, nlen, elen = struct.unpack("<IHHHHHIIIHH", f.read(30))
                assert sig == 0x04034B50
                data_offset = info.header_offset + 30 + nlen + elen
                align = 4096 if info.filename.endswith(".so") else 4
                assert data_offset % align == 0, f"{info.filename} misaligned at {data_offset}"
print(f"Aligned APK written and verified: {dst_path}")
