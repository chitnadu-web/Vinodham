"""Repack unsigned APKs and remove native debug metadata before signing."""
import argparse
import copy
import hashlib
import shutil
import subprocess
from tempfile import TemporaryDirectory
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile


def contents(apk):
    with ZipFile(apk) as archive:
        hashes = {}
        for entry in archive.infolist():
            if entry.filename in hashes:
                raise ValueError(f"Duplicate APK entry: {entry.filename}")
            with archive.open(entry) as source:
                hashes[entry.filename] = (entry.compress_type, hashlib.file_digest(source, "sha256").digest())
        return hashes


def native_payload(entry, data, strip_tool):
    if strip_tool is None or not entry.filename.startswith("lib/") or not entry.filename.endswith(".so"):
        return data
    if not data.startswith(b"\x7fELF") or b".debug_info\x00" not in data:
        return data
    with TemporaryDirectory(prefix="nuvora-elf-") as folder:
        library = Path(folder, "library.so")
        library.write_bytes(data)
        subprocess.run([strip_tool, "--strip-debug", library], check=True)
        stripped = library.read_bytes()
    return stripped if len(stripped) < len(data) else data


def repack(source, output, strip_tool):
    if output.exists():
        raise FileExistsError(output)
    expected = contents(source)
    try:
        with ZipFile(source) as apk, ZipFile(output, "x") as packed:
            for entry in apk.infolist():
                if entry.compress_type not in (ZIP_STORED, ZIP_DEFLATED):
                    raise ValueError(f"Unsupported compression method: {entry.filename}")
                metadata = copy.copy(entry)
                metadata.extra = b""  # zipalign restores APK-specific padding before signing.
                payload = native_payload(entry, apk.read(entry), strip_tool)
                expected[entry.filename] = (entry.compress_type, hashlib.sha256(payload).digest())
                packed.writestr(metadata, payload, compresslevel=9)
        if contents(output) != expected:
            raise ValueError("Recompression changed APK contents")
        if output.stat().st_size >= source.stat().st_size:
            shutil.copyfile(source, output)
        print(f"{output.name}: {source.stat().st_size:,} to {output.stat().st_size:,} bytes")
    except Exception:
        output.unlink(missing_ok=True)
        raise


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--strip-tool", type=Path)
    args = parser.parse_args()
    repack(args.source, args.output, args.strip_tool)
