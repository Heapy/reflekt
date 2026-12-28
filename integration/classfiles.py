"""Read packaged JVM classfiles with the standalone ASM verifier."""
from dataclasses import dataclass
import os
from pathlib import Path
import shutil
import subprocess
import warnings

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / "integration/bytecode"
JAVA = Path(os.environ["JAVA_HOME"]) / "bin/java" if os.environ.get("JAVA_HOME") else "java"
CODE_WARNING = 48 * 1024
POOL_WARNING = 50_000
# Number of tab-separated columns, including the record type.
WIDTH = {"CLASS": 4, "SOURCE": 3, "METHOD": 6, "FIELD": 6, "SIGNATURE": 3, "CALL": 6, "HANDLE": 6,
         "INDY": 4, "ALLOC": 4, "JAR": 3, "ACCESS": 6, "PUSH": 3, "CONTROL": 3, "TYPE": 4}


def prepare_verifier():
    subprocess.run([ROOT / "gradlew", "-p", TOOLS, "--console=plain", "test", "installDist"], cwd=ROOT, check=True)


def settings(project: Path, *modules: str):
    base = ROOT / "integration"
    repositories = (base / "settings.gradle.kts").read_text().split("rootProject.name", 1)[0]
    includes = ", ".join(f'"{name}"' for name in modules)
    (project / "settings.gradle.kts").write_text(
        repositories + f'rootProject.name = "reflekt-bytecode-probe"\ninclude({includes})\n')
    shutil.copyfile(base / "gradle.properties", project / "gradle.properties")


def generated(owner):
    return owner.split("/")[-1].startswith(("ReflektIndex_", "ReflektDirectory_"))


@dataclass(frozen=True)
class Report:
    rows: tuple[tuple[str, ...], ...]

    def entries(self, kind):
        return [row[1:] for row in self.rows if row[0] == kind]

    @classmethod
    def parse(cls, output, mode, jars):
        rows = tuple(tuple(line.split("\t")) for line in output.splitlines())
        for row in rows:
            if WIDTH.get(row[0]) != len(row):
                raise ValueError(f"Malformed ASM row: {row}")
        result = cls(rows)
        archives = result.entries("JAR")
        if not archives or [name for name, _ in archives] != [p.name for p in jars]:
            raise ValueError(f"Incomplete ASM scan: {archives}")
        if mode != "runtime":
            owners = [owner for owner, *_ in result.entries("CLASS")]
            if len(owners) != sum(int(count) for _, count in archives) or len(set(owners)) != len(owners):
                raise ValueError("Missing or repeated class in ASM scan")
        return result

    def summary(self):
        classes = self.entries("CLASS")
        methods = self.entries("METHOD")
        return {
            "classes": len(classes),
            "syntheticClasses": sum(bool(int(flags) & 0x1000) for _, flags, _ in classes),
            "syntheticMethods": sum(bool(int(flags) & 0x1000) for *_, flags, _ in methods),
            "generatedClasses": sum(generated(owner) for owner, *_ in classes),
        }

    def limits(self):
        pools = [(int(size), owner) for owner, _, size in self.entries("CLASS") if generated(owner)]
        bodies = [(int(size), owner + "." + name + desc)
                  for owner, name, desc, _, size in self.entries("METHOD") if generated(owner)]
        if not pools or not bodies:
            raise ValueError("No generated classes or methods in the packaged consumer")
        for size, name in pools:
            if size >= POOL_WARNING:
                warnings.warn(f"{name} uses {size} constant-pool slots", RuntimeWarning)
        for size, name in bodies:
            if size >= CODE_WARNING:
                warnings.warn(f"{name} contains {size} bytes of code", RuntimeWarning)
        return {"maxGeneratedCodeBytes": max(bodies)[0], "maxGeneratedPoolSlots": max(pools)[0]}


def inspect(mode, *jars, save=None):
    libraries = TOOLS / "build/install/reflekt-bytecode/lib"
    cmd = [JAVA, "-Xverify:all", "-cp", str(libraries / "*"), "io.heapy.reflekt.check.Audit", mode, *jars]
    output = subprocess.check_output(cmd, text=True, cwd=ROOT)
    if save is not None:
        save.write_text(output)
    return Report.parse(output, mode, jars)
