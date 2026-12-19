"""Check defined DEX entry points used by the launcher, JNI and providers."""

import argparse
import re
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile


REQUIRED = {
    "Lcom/devxrohan/nuvora/MainActivity;": set(),
    "Lcom/devxrohan/nuvora/SplashActivity;": set(),
    "Ldev/devxrohan/cs3engine/android/ExtensionHostApplication;": set(),
    "Lcom/lagradost/cloudstream3/plugins/Plugin;": {("$stable", "I")},
    "Lcom/devxrohan/nuvora/javascript/JavaScriptHost;": {("dispatch", "(Ljava/lang/String;[B)[B")},
    "Lcom/devxrohan/nuvora/javascript/QuickJsRuntime;": {
        ("nativeEvaluate", "([BILcom/devxrohan/nuvora/javascript/JavaScriptHost;)[B"),
    },
    "Lcom/lingjhf/vlc_player/VlcNativeSubtitles;": {("nativeDrawnOnDisplay", "(J)Z")},
    "Lcom/lingjhf/vlc_player/VlcNativeGeometry;": {("nativeSetCropGeometry", "(JLjava/lang/String;)Z")},
    "Lorg/videolan/libvlc/LibVLC;": set(),
    "LtorrServer/TorrServer;": set(),
}


def defined_members(dexdump, dex_file):
    classes = {}
    owner = None
    member = None
    with subprocess.Popen([dexdump, dex_file], stdout=subprocess.PIPE,
                          encoding="utf-8", errors="replace") as dump:
        for line in dump.stdout:
            label, _, value = line.strip().partition(":")
            if label.rstrip() == "Class descriptor":
                owner = value.strip().strip("'")
                member = None
                if owner in REQUIRED:
                    classes[owner] = set()
            elif owner in classes and label.rstrip() == "name":
                member = value.strip().strip("'")
            elif owner in classes and label.rstrip() == "type" and member is not None:
                classes[owner].add((member, value.strip().strip("'")))
                member = None
        if dump.wait():
            raise RuntimeError(f"dexdump failed for {dex_file.name}")
    return classes


def verify(apk_path, dexdump):
    found = {}
    with ZipFile(apk_path) as apk, TemporaryDirectory(prefix="nuvora-dex-") as folder:
        for name in apk.namelist():
            if re.fullmatch(r"classes(?:[0-9]+)?\.dex", name):
                found.update(defined_members(dexdump, Path(apk.extract(name, folder))))

    for owner, members in REQUIRED.items():
        if owner not in found:
            raise SystemExit(f"Required R8 class definition missing: {owner}")
        missing = members - found[owner]
        if missing:
            raise SystemExit(f"Required R8 members missing from {owner}: {sorted(missing)}")
    print(f"Verified {len(REQUIRED)} required DEX classes in {apk_path.name}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("apk", type=Path)
    parser.add_argument("--dexdump", type=Path, required=True)
    args = parser.parse_args()
    verify(args.apk, args.dexdump)
