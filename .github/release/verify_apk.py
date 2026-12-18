"""Verify the public JVM names required by native code and provider DEX files."""
import sys
from zipfile import ZipFile


with ZipFile(sys.argv[1]) as apk:
    dex = [apk.read(name) for name in apk.namelist() if name.startswith("classes") and name.endswith(".dex")]
    for symbol in (
        "Lcom/lagradost/cloudstream3/plugins/Plugin;",
        "Lcom/devxrohan/nuvora/javascript/JavaScriptHost;",
        "Lcom/devxrohan/nuvora/javascript/QuickJsRuntime;",
        "Lcom/lingjhf/vlc_player/VlcNativeSubtitles;",
        "LtorrServer/TorrServer;",
        "nativeEvaluate", "dispatch",
    ):
        if not any(symbol.encode() + b"\x00" in image for image in dex):
            raise SystemExit(f"Required R8 entry point missing: {symbol}")
