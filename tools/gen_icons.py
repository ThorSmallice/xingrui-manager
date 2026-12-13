#!/usr/bin/env python3
"""Generate Android vector drawables from the design's 24x24 stroke icon paths."""
import re
import pathlib

OUT = pathlib.Path(__file__).resolve().parent.parent / "apps/xingrui-manager/src/main/res/drawable"

ICONS = {
    "home": '<path d="M4 10.5 12 4l8 6.5V20a1 1 0 0 1-1 1h-4.5v-6h-5v6H5a1 1 0 0 1-1-1z"/>',
    "folder": '<path d="M3.5 7.5A2 2 0 0 1 5.5 5.5h3.2a2 2 0 0 1 1.5.7l.9 1.1a2 2 0 0 0 1.5.7h5.4a2 2 0 0 1 2 2v6.5a2 2 0 0 1-2 2H5.5a2 2 0 0 1-2-2z"/>',
    "file": '<path d="M13.5 3.5H7a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V9z"/><path d="M13.5 3.5V9H19"/>',
    "apk": '<rect x="4" y="3.5" width="16" height="17" rx="3.5"/><path d="M8.5 12.2 11 14.6l4.6-4.4"/>',
    "install": '<path d="M12 4v9.5"/><path d="m8.2 10.2 3.8 3.8 3.8-3.8"/><path d="M5 16.5v1.5a2.5 2.5 0 0 0 2.5 2.5h9a2.5 2.5 0 0 0 2.5-2.5v-1.5"/>',
    "bluetooth": '<path d="M8 7.5 16.5 16 12 20.5V3.5L16.5 8 8 16.5"/>',
    "transfer": '<path d="M4 8.5h13"/><path d="m14 5 3.5 3.5L14 12"/><path d="M20 15.5H7"/><path d="m10 12 -3.5 3.5L10 19"/>',
    "share": '<circle cx="17.5" cy="6" r="2.5"/><circle cx="6.5" cy="12" r="2.5"/><circle cx="17.5" cy="18" r="2.5"/><path d="m8.7 10.8 6.6-3.6M8.7 13.2l6.6 3.6"/>',
    "phone": '<rect x="6.5" y="2.5" width="11" height="19" rx="3"/><path d="M10.5 18.5h3"/>',
    "left": '<path d="M14.5 5.5 8 12l6.5 6.5"/>',
    "chevron": '<path d="M9.5 6 15 12l-5.5 6"/>',
    "search": '<circle cx="11" cy="11" r="6.5"/><path d="m16 16 4 4"/>',
    "storage": '<ellipse cx="12" cy="6.5" rx="7" ry="3"/><path d="M5 6.5v11c0 1.7 3.1 3 7 3s7-1.3 7-3v-11"/><path d="M5 12c0 1.7 3.1 3 7 3s7-1.3 7-3"/>',
    "apps": '<rect x="3.5" y="3.5" width="7" height="7" rx="2"/><rect x="13.5" y="3.5" width="7" height="7" rx="2"/><rect x="3.5" y="13.5" width="7" height="7" rx="2"/><rect x="13.5" y="13.5" width="7" height="7" rx="2"/>',
    "settings": '<circle cx="12" cy="12" r="3"/><path d="M19.4 14.5a1.7 1.7 0 0 0 .3 1.9l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.9-.3 1.7 1.7 0 0 0-1 1.5v.2a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.9.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.9 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.9l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.9.3H10a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.9-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.9V10a1.7 1.7 0 0 0 1.5 1h.2a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"/>',
    "clock": '<circle cx="12" cy="12" r="8.5"/><path d="M12 7.5V12l3 2"/>',
    "check": '<path d="m5 12.5 4.5 4.5L19 7.5"/>',
    "close": '<path d="m6.5 6.5 11 11M17.5 6.5l-11 11"/>',
    "plus": '<path d="M12 5v14M5 12h14"/>',
    "upload": '<path d="M12 20V9"/><path d="m7.8 12.8 4.2-4 4.2 4"/><path d="M4.5 6.5V5A1.5 1.5 0 0 1 6 3.5h12a1.5 1.5 0 0 1 1.5 1.5v1.5"/>',
    "download": '<path d="M12 4v11"/><path d="m7.8 11 4.2 4 4.2-4"/><path d="M4.5 17.5V19A1.5 1.5 0 0 0 6 20.5h12a1.5 1.5 0 0 0 1.5-1.5v-1.5"/>',
    "shield": '<path d="M12 3.5 5 6.2v5.3c0 4.2 2.9 7.6 7 9 4.1-1.4 7-4.8 7-9V6.2z"/><path d="m9 12 2.2 2.2L15.5 10"/>',
    "info": '<circle cx="12" cy="12" r="8.5"/><path d="M12 11v5.5"/><circle cx="12" cy="8" r=".9" fill="currentColor" stroke="none"/>',
    "trash": '<path d="M4.5 7h15"/><path d="M9.5 7V5.5a1.5 1.5 0 0 1 1.5-1.5h2a1.5 1.5 0 0 1 1.5 1.5V7"/><path d="M6.5 7l.8 12a2 2 0 0 0 2 1.9h5.4a2 2 0 0 0 2-1.9l.8-12"/>',
    "more": '<circle cx="6" cy="12" r="1.2" fill="currentColor" stroke="none"/><circle cx="12" cy="12" r="1.2" fill="currentColor" stroke="none"/><circle cx="18" cy="12" r="1.2" fill="currentColor" stroke="none"/>',
    "grid": '<rect x="4" y="4" width="6.5" height="6.5" rx="2"/><rect x="13.5" y="4" width="6.5" height="6.5" rx="2"/><rect x="4" y="13.5" width="6.5" height="6.5" rx="2"/><rect x="13.5" y="13.5" width="6.5" height="6.5" rx="2"/>',
    "list": '<path d="M4 6.5h16M4 12h16M4 17.5h16"/>',
    "car": '<path d="M4.5 15.5 6 9.5a2.5 2.5 0 0 1 2.4-1.9h7.2A2.5 2.5 0 0 1 18 9.5l1.5 6"/><path d="M3.5 15.5h17v2.6a1.4 1.4 0 0 1-1.4 1.4h-1.2a1.4 1.4 0 0 1-1.4-1.4v-.6H7.5v.6a1.4 1.4 0 0 1-1.4 1.4H4.9a1.4 1.4 0 0 1-1.4-1.4z"/><path d="M7 12.5h10"/>',
    "memory": '<rect x="3" y="7" width="18" height="10" rx="2.5"/><path d="M7 7V4.5M12 7V4.5M17 7V4.5M7 19.5V17M12 19.5V17M17 19.5V17"/><rect x="7.5" y="10.5" width="3" height="3" rx=".6"/><rect x="13.5" y="10.5" width="3" height="3" rx=".6"/>',
    "hdd": '<rect x="3" y="6" width="18" height="12" rx="3"/><path d="M3 13h18"/><circle cx="16.5" cy="16" r="1" fill="currentColor" stroke="none"/>',
    "sd": '<path d="M7 3.5h7l4 4V20a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 20V5a1.5 1.5 0 0 1 1-1.5z"/><path d="M10 7v3M13 7v3"/>',
    "usb": '<path d="M12 21V8"/><circle cx="12" cy="6" r="2"/><path d="m8.5 13.5 3.5-3 3.5 3"/><rect x="7" y="13.5" width="3" height="3" rx=".8"/><circle cx="16.5" cy="15" r="1.6"/>',
    "power": '<path d="M12 3.5v8"/><path d="M7.2 6.4a7.5 7.5 0 1 0 9.6 0"/>',
    "eye": '<path d="M2.8 12S6 5.5 12 5.5 21.2 12 21.2 12 18 18.5 12 18.5 2.8 12 2.8 12z"/><circle cx="12" cy="12" r="3"/>',
    "edit": '<path d="M15.5 4.5 19.5 8.5 8 20H4v-4z"/><path d="m13.5 6.5 4 4"/>',
    "copy": '<rect x="8.5" y="8.5" width="11" height="11" rx="2.5"/><path d="M15.5 8.5V6a1.5 1.5 0 0 0-1.5-1.5H6A1.5 1.5 0 0 0 4.5 6v8A1.5 1.5 0 0 0 6 15.5h2.5"/>',
    "back": '<path d="M10 6.5 4.5 12l5.5 5.5"/><path d="M4.5 12H20"/>',
    "sort": '<path d="M4 7h12M4 12h8M4 17h4"/>',
    "play": '<path d="M7.5 5.2 18.5 12l-11 6.8z"/>',
    "pause": '<path d="M8.5 5.5v13M15.5 5.5v13"/>',
    "refresh": '<path d="M20 11a8 8 0 1 0-.8 4.5"/><path d="M20 4.5V11h-6.5"/>',
    "external": '<path d="M14 4.5h5.5V10"/><path d="M19.5 4.5 11 13"/><path d="M18 14v4.5a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 4 18.5v-11A1.5 1.5 0 0 1 5.5 6H10"/>',
    "wifi": '<path d="M3.6 9.2a13 13 0 0 1 16.8 0"/><path d="M6.7 12.5a8.5 8.5 0 0 1 10.6 0"/><path d="M9.7 15.7a4 4 0 0 1 4.6 0"/><circle cx="12" cy="19" r="1.1" fill="currentColor" stroke="none"/>',
    "speed": '<path d="M4 17.5a9 9 0 1 1 16 0"/><path d="m12 12 4-3.5"/><circle cx="12" cy="12" r="1.4" fill="currentColor" stroke="none"/>',
    "volume": '<path d="M4 9.5h3l4-3.5v12l-4-3.5H4z"/><path d="M14.5 9a4.5 4.5 0 0 1 0 6"/><path d="M17.2 6.4a8 8 0 0 1 0 11.2"/>',
    "dot": '<circle cx="12" cy="12" r="4" fill="currentColor" stroke="none"/>',
}

TEMPLATE = '''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"
    android:viewportWidth="24"
    android:viewportHeight="24">
{body}
</vector>
'''


def shape_to_path(tag: str, a: dict) -> str:
    f = lambda v: float(v)
    if tag == "circle":
        cx, cy, r = f(a["cx"]), f(a["cy"]), f(a["r"])
        return (f"M{cx - r:g},{cy:g} a{r:g},{r:g} 0 1 0 {2 * r:g},0 "
                f"a{r:g},{r:g} 0 1 0 {-2 * r:g},0 Z")
    if tag == "ellipse":
        cx, cy = f(a["cx"]), f(a["cy"])
        rx, ry = f(a["rx"]), f(a["ry"])
        return (f"M{cx - rx:g},{cy:g} a{rx:g},{ry:g} 0 1 0 {2 * rx:g},0 "
                f"a{rx:g},{ry:g} 0 1 0 {-2 * rx:g},0 Z")
    if tag == "rect":
        x, y = f(a["x"]), f(a["y"])
        w, h = f(a["width"]), f(a["height"])
        r = min(f(a.get("rx", 0)), w / 2, h / 2)
        if r <= 0:
            return f"M{x:g},{y:g} h{w:g} v{h:g} h{-w:g} Z"
        return (f"M{x + r:g},{y:g} H{x + w - r:g} A{r:g},{r:g} 0 0 1 {x + w:g},{y + r:g} "
                f"V{y + h - r:g} A{r:g},{r:g} 0 0 1 {x + w - r:g},{y + h:g} "
                f"H{x + r:g} A{r:g},{r:g} 0 0 1 {x:g},{y + h - r:g} "
                f"V{y + r:g} A{r:g},{r:g} 0 0 1 {x + r:g},{y:g} Z")
    return a.get("d", "")


def convert(body: str) -> str:
    out = []
    for tag, attrs in re.findall(r"<(path|circle|rect|ellipse)\b([^>]*)/>", body):
        a = dict(re.findall(r'([a-zA-Z-]+)="([^"]*)"', attrs))
        filled = a.get("fill") == "currentColor"
        d = shape_to_path(tag, a)
        lines = ["    <path", f'        android:pathData="{d}"']
        if filled:
            lines.append('        android:fillColor="#FF000000"')
        else:
            lines.append('        android:fillColor="#00000000"')
            lines.append('        android:strokeColor="#FF000000"')
            lines.append('        android:strokeWidth="1.6"')
            lines.append('        android:strokeLineCap="round"')
            lines.append('        android:strokeLineJoin="round"')
        lines.append("    />")
        out.append("\n".join(lines))
    return "\n".join(out)


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    n = 0
    for name, body in ICONS.items():
        xml = TEMPLATE.format(body=convert(body))
        (OUT / f"ic_{name}.xml").write_text(xml, encoding="utf-8")
        n += 1
    print(f"generated {n} vector drawables -> {OUT}")


if __name__ == "__main__":
    main()
