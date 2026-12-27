"""Record the emulator toolchain and reject drift from the selected Android images."""
import json
import os
from pathlib import Path
import sys
from xml.etree import ElementTree

IMAGES = {"26": "1", "36": "2"}
TOOLS = {"platforms;android-36": "2", "emulator": "37.3.10", "platform-tools": "37.0.3"}


def revision(root, package):
    xml = root.joinpath(*package.split(";"), "package.xml")
    data = ElementTree.parse(xml)
    [item] = [node for node in data.iter() if node.tag.rsplit("}", 1)[-1] == "localPackage"
              and node.attrib.get("path") == package]
    block = item.find("{*}revision")
    parts = {node.tag.split("}")[-1]: node.text for node in block}
    return ".".join(parts[key] for key in ("major", "minor", "micro") if key in parts)


if __name__ == "__main__":
    api = sys.argv[1]
    sdk = Path(os.environ["ANDROID_HOME"])
    image = f"system-images;android-{api};default;x86_64"
    packages = {**TOOLS, image: IMAGES[api]}
    actual = {name: revision(sdk, name) for name in packages}
    Path("build/closed/android-tools.json").write_text(json.dumps(actual, indent=2) + "\n")
    for package, version in packages.items():
        if actual[package] not in {version, version + ".0", version + ".0.0"}:
            raise SystemExit(f"Review the new revision of {package}: expected {version}, got {actual[package]}")
