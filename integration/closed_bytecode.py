"""Check the Android-sensitive call sites in the packaged consumer on every K2 lane."""
from pathlib import Path
import re
import subprocess
import sys
from zipfile import ZipFile


def disassemble(jar, signal, prefix="", *, verbose=False):
    with ZipFile(jar) as source:
        names = [name[:-6].replace("/", ".") for name in source.namelist()
                 if name.startswith(prefix) and name.endswith(".class") and signal in source.read(name)]
    if not names:
        return ""
    return subprocess.check_output(["javap", "-p", "-v" if verbose else "-c", "-classpath", jar, *names], text=True)


def check_construction(code, target):
    lines = [s.strip() for s in code.splitlines() if not re.fullmatch(r"\s*\d+:\s+nop", s)]
    sites = [i for i, line in enumerate(lines) if re.fullmatch(r"\d+: new\s+#\d+\s+// class " + target, line)]
    if not sites:
        raise ValueError(f"No allocation site for {target}")
    for i in sites:
        if (i < 2 or not re.fullmatch(r"\d+: ldc(?:_w)?\s+#\d+\s+// class " + target, lines[i - 2])
                or not re.fullmatch(r"\d+: invokestatic\s+#\d+\s+// Method io/heapy/reflekt/invocation/"
                                    r"SharedReferencesKt\.prepareConstruction:\(Ljava/lang/Class;\)V", lines[i - 1])):
            raise ValueError(f"Expected prepareConstruction for {target} immediately before {lines[i]}")


def verify(root):
    # The full index also has rows for the literal and factory classes. Those cannot prove either direct path.
    for role, caller in (("Indexed", "demo/ReflektIndex_"), ("Literal", "demo/Closed.class"),
                         ("Factory", "demo/Closed$")):
        target = f"demo/Closed{role}Failure"
        check_construction(disassemble(root / "app.jar", target.encode(), caller), target)
    for artifact in ("core", "runtime", "dsl"):
        jar, = root.glob(f"reflekt-{artifact}-*.jar")
        if "java/lang/Class.getPackageName:()Ljava/lang/String;" in disassemble(jar, b"getPackageName", verbose=True):
            raise ValueError(f"{jar.name} uses Class.getPackageName(), which requires Android API 31")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
