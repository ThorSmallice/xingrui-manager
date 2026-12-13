#!/usr/bin/env python3
"""把 design/*.html 渲染为 1920x1080 的 PNG 设计图。

Edge headless 的 --window-size 包含窗口装饰，实测 1944x1219 才能得到
1920x1080 的视口，因此渲染后统一裁切到左上角 1920x1080。
"""
import subprocess
import sys
from pathlib import Path

from PIL import Image

EDGE = r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe"
ROOT = Path(__file__).resolve().parent
OUT = ROOT / "preview"
PROFILE = ROOT / ".edge-profile"

PAGES = [
    "01-home",
    "02-files",
    "03-apk",
    "04-hotspot",
    "05-transfer",
    "06-settings",
    "07-light",
]


def render(name: str) -> bool:
    src = ROOT / f"{name}.html"
    if not src.exists():
        print(f"skip {name} (missing)")
        return False

    png = OUT / f"{name}.png"
    if png.exists():
        png.unlink()

    subprocess.run(
        [
            EDGE,
            "--headless=new",
            "--no-sandbox",
            "--disable-gpu",
            "--hide-scrollbars",
            "--no-first-run",
            "--no-default-browser-check",
            "--disable-crash-reporter",
            f"--user-data-dir={PROFILE}",
            "--force-device-scale-factor=1",
            "--window-size=1944,1219",
            f"--screenshot={png}",
            "--virtual-time-budget=4000",
            src.as_uri(),
        ],
        capture_output=True,
        timeout=120,
    )

    if not png.exists():
        print(f"FAIL {name}")
        return False

    with Image.open(png) as im:
        im.convert("RGB").crop((0, 0, 1920, 1080)).save(png, "PNG", optimize=True)

    print(f"OK   {name}  ({png.stat().st_size // 1024} KB)")
    return True


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    names = sys.argv[1:] or PAGES
    ok = sum(1 for n in names if render(n))
    print(f"\n{ok}/{len(names)} rendered -> {OUT}")
    return 0 if ok == len(names) else 1


if __name__ == "__main__":
    raise SystemExit(main())
