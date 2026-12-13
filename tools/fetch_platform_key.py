import base64
import ssl
import urllib.request
from pathlib import Path

OUT = Path(r"C:\project\xingrui-manager\keystore")
BASE = "https://android.googlesource.com/platform/build/+/refs/heads/main/target/product/security/"
CTX = ssl.create_default_context()
CTX.check_hostname = False
CTX.verify_mode = ssl.CERT_NONE

for name in ("platform.pk8", "platform.x509.pem"):
    try:
        req = urllib.request.Request(BASE + name + "?format=TEXT",
                                     headers={"User-Agent": "python"})
        raw = urllib.request.urlopen(req, timeout=40, context=CTX).read()
        data = base64.b64decode(raw)
        (OUT / name).write_bytes(data)
        print(f"{name}: {len(data)} bytes")
    except Exception as e:  # noqa: BLE001
        print(f"{name} FAIL {e}")
