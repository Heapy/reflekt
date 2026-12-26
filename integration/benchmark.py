"""Run from the checkout. Use --smoke for a short functional check of every benchmark."""
from pathlib import Path
import subprocess
import statistics
import shutil
import sys
import time

root = Path(__file__).resolve().parents[1]
folder = root / "build" / "benchmark"
shutil.copytree(root / "integration", folder, dirs_exist_ok=True, ignore=shutil.ignore_patterns("build", ".gradle", ".kotlin"))
module = folder / "benchmarks"
smoke = "--smoke" in sys.argv

def build(*tasks):
    start = time.perf_counter()
    subprocess.run([root / "gradlew", "-p", folder, "--console=plain", "-Pkotlin.incremental=true",
                    *[":benchmarks:" + task for task in tasks]], check=True)
    return time.perf_counter() - start

build("help")
clean = build("clean", "jar", "benchmarkClasspath")
target = module / "src/main/kotlin/perf/Target.kt"
target.write_text(target.read_text().replace("number: Int)", "number: Int) { val next get() = number + 1 }"))
incremental = build("jar", "benchmarkClasspath")
print(f"Gradle wall clock: clean {clean:.2f}s, incremental {incremental:.2f}s")
for jar in (module / "build/libs").glob("*.jar"):
    print(jar.name, jar.stat().st_size, "bytes")
classpath = (module / "build/classpath.txt").read_text()
java = ["java", "-Xmx384m", "-cp", classpath]
for case in ("direct", "java", "kotlin", "lite", "indexedLite", "typed", "adapter"):
    times = []
    for _ in range(1 if smoke else 9):
        start = time.perf_counter()
        subprocess.run(java + ["perf.Cold", case], check=True)
        times.append(1000 * (time.perf_counter() - start))
    print(f"{case} cold process median {statistics.median(times):.1f} ms", flush=True)
args = ["-wi", "1", "-i", "1", "-w", "100ms", "-r", "100ms", "-f", "1"] if smoke else []
subprocess.run(java + ["org.openjdk.jmh.Main", "perf.Construct", "-foe", "true",
                       "-rf", "json", "-rff", str(folder / "jmh.json"), *args], check=True)
