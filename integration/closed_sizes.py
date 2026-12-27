"""Fingerprint exactly the classpath passed to R8 or Native Image and count its output."""
import argparse
import json
from pathlib import Path
import re
import struct
import subprocess
from zipfile import ZipFile

from replay import ROOT, digest, toolchain


def artifact(path):
    return {"name": path.name, "bytes": path.stat().st_size, "sha256": digest(path)}


def input_files(paths):
    if not paths or len({p.name for p in paths}) != len(paths):
        raise ValueError(f"Expected a non-empty classpath with unique JAR names: {paths}")
    return [artifact(path) for path in paths]


def dex_header(data):
    # https://source.android.com/docs/core/runtime/dex-format#header-item
    # The pinned R8 target uses standalone little-endian DEX files, not DEX 041 containers.
    if len(data) < 112 or not re.fullmatch(rb"dex\n0(35|3[789]|40)\0", data[:8]):
        raise ValueError("Unexpected DEX header")
    if struct.unpack_from("<III", data, 32) != (len(data), 112, 0x12345678):
        raise ValueError("Unexpected DEX length, header size or byte order")
    methods, method_off, classes, class_off = struct.unpack_from("<IIII", data, 88)
    for count, start, width in ((methods, method_off, 8), (classes, class_off, 32)):
        if not count or start < 112 or start + count * width > len(data):
            raise ValueError("Empty or out-of-range DEX table")
    return {"version": data[4:7].decode(), "methodIds": methods, "classDefs": classes}


def dex_files(archive):
    with ZipFile(archive) as source:
        names = [name for name in source.namelist() if name.endswith(".dex")]
        order = ["classes.dex"] + [f"classes{i}.dex" for i in range(2, len(names) + 1)]
        if sorted(names) != sorted(order):
            raise ValueError(f"Unexpected DEX inventory: {names}")
        files = []
        for name in order:
            info = source.getinfo(name)
            files.append({"name": name, "bytes": info.file_size, "compressedBytes": info.compress_size,
                          **dex_header(source.read(info))})
    counts = {key: sum(item[key] for item in files) for key in ("bytes", "compressedBytes", "methodIds", "classDefs")}
    return {"files": files, **counts}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=("android", "native"))
    parser.add_argument("kotlin")
    parser.add_argument("jars", nargs="+", type=Path)
    parser.add_argument("--r8")
    parser.add_argument("--min-api", type=int)
    args = parser.parse_args()
    output = ROOT / "build/closed"
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    result = {"schema": 1, "revision": revision, "target": args.target, "kotlin": args.kotlin,
              "host": toolchain(), "inputs": input_files(args.jars)}
    if args.target == "android":
        if not args.r8 or not args.min_api:
            parser.error("Provide the R8 version and minimum API")
        result.update(r8=args.r8, minApi=args.min_api, rules=digest(ROOT / "integration/closed.pro"),
                      shrunk=artifact(output / "shrunk.jar"), archive=artifact(output / "app.zip"),
                      dex=dex_files(output / "app.zip"))
    else:
        version = subprocess.check_output(["native-image", "--version"], text=True).strip()
        result.update(nativeImage=version, executable=artifact(output / "app"))
    path = output / f"{args.target}.json"
    path.write_text(json.dumps(result, indent=2) + "\n")
    print(path.read_text())


if __name__ == "__main__":
    main()
