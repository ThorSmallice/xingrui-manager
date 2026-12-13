#!/usr/bin/env python3
"""Minimal APK inspector: parses binary AndroidManifest.xml and scans the
signing certificate for identifying strings. No external dependencies."""
import struct
import sys
import zipfile

RES_STRING_POOL = 0x0001
RES_XML_START_ELEMENT = 0x0102
RES_XML_END_ELEMENT = 0x0103
RES_XML_RESOURCE_MAP = 0x0180

TYPE_REFERENCE = 0x01
TYPE_STRING = 0x03
TYPE_INT_DEC = 0x10
TYPE_INT_HEX = 0x11
TYPE_INT_BOOLEAN = 0x12


def read_string_pool(data, off):
    _, hsize, size = struct.unpack_from("<HHI", data, off)
    count, style_count, flags, strings_start, styles_start = struct.unpack_from("<IIIII", data, off + 8)
    utf8 = bool(flags & (1 << 8))
    offsets = struct.unpack_from("<%dI" % count, data, off + hsize)
    base = off + strings_start
    out = []
    for o in offsets:
        p = base + o
        if utf8:
            n = data[p]
            p += 2 if n & 0x80 else 1
            n = data[p]
            if n & 0x80:
                n = ((n & 0x7F) << 8) | data[p + 1]
                p += 2
            else:
                p += 1
            out.append(data[p:p + n].decode("utf-8", "replace"))
        else:
            n = struct.unpack_from("<H", data, p)[0]
            p += 2
            if n & 0x8000:
                n = ((n & 0x7FFF) << 16) | struct.unpack_from("<H", data, p)[0]
                p += 2
            out.append(data[p:p + n * 2].decode("utf-16-le", "replace"))
    return out


def parse_manifest(data):
    strings = []
    res_map = []
    elements = []
    off = 8  # skip file header
    total = len(data)
    while off < total - 8:
        ctype, hsize, csize = struct.unpack_from("<HHI", data, off)
        if csize <= 0:
            break
        if ctype == RES_STRING_POOL:
            strings = read_string_pool(data, off)
        elif ctype == RES_XML_RESOURCE_MAP:
            n = (csize - hsize) // 4
            res_map = list(struct.unpack_from("<%dI" % n, data, off + hsize))
        elif ctype == RES_XML_START_ELEMENT:
            sl = strings
            p = off + hsize
            _, name_idx, attr_start, attr_size, attr_count, _, _, _ = struct.unpack_from("<IIHHHHHH", data, p)
            attrs = []
            ap = p + attr_start
            for _i in range(attr_count):
                ns, aname, raw, vsize, _, dtype, dval = struct.unpack_from("<IIIHBBI", data, ap)
                key = sl[aname] if aname < len(sl) else "?"
                if dtype == TYPE_STRING:
                    val = sl[dval] if dval < len(sl) else "?"
                elif dtype in (TYPE_INT_DEC, TYPE_INT_HEX, TYPE_REFERENCE):
                    val = dval if dtype != TYPE_INT_HEX else hex(dval)
                elif dtype == TYPE_INT_BOOLEAN:
                    val = bool(dval)
                else:
                    val = dval
                attrs.append((key, val))
                ap += attr_size
            elements.append((sl[name_idx] if name_idx < len(sl) else "?", attrs))
        elif ctype == RES_XML_END_ELEMENT:
            pass
        off += csize
    return elements


def main(path):
    print("=" * 70)
    print("APK:", path)
    z = zipfile.ZipFile(path)
    manifest = z.read("AndroidManifest.xml")
    els = parse_manifest(manifest)
    perms = []
    for name, attrs in els:
        if name == "manifest":
            print("[manifest]")
            for k, v in attrs:
                print(f"   {k} = {v}")
        elif name == "uses-permission" or name == "uses-permission-sdk-23":
            d = dict(attrs).get("name")
            if d:
                perms.append(str(d))
        elif name == "uses-sdk":
            print("[uses-sdk]", dict(attrs))
        elif name in ("application",):
            print("[application]")
            for k, v in attrs:
                print(f"   {k} = {v}")
    print(f"[permissions] {len(perms)}")
    for p in perms:
        print("   ", p)
    print("[native libs]", sorted({n.split("/")[1] for n in z.namelist() if n.startswith("lib/")}))
    print("[dex]", [n for n in z.namelist() if n.endswith(".dex")])
    for cert in [n for n in z.namelist() if n.startswith("META-INF/") and n.endswith((".RSA", ".DSA", ".EC"))]:
        der = z.read(cert)
        print(f"[cert] {cert} {len(der)} bytes")
        for needle in (b"Android", b"Google", b"TestKey", b"testkey", b"platform", b"Meizu", b"Geely", b"ECARX", b"Flyme"):
            if needle in der:
                print(f"   contains {needle!r}")


if __name__ == "__main__":
    main(sys.argv[1])
