"""Refresh a reusable Gradle consumer without retaining removed source files."""
from pathlib import Path
import re
import shutil
import sys

STATE = ("build", ".gradle", ".kotlin", "__pycache__")


def _prune(source, target, *, top=False):
    for entry in target.iterdir():
        original = source / entry.name
        if entry.is_symlink():
            entry.unlink()
        elif entry.name in STATE:
            continue
        elif entry.is_dir():
            if original.is_dir():
                _prune(original, entry)
            else:
                shutil.rmtree(entry)
        elif top and entry.suffix in (".log", ".txt", ".bytecode"):
            continue  # Diagnostics and fresh Full/Lite output shared by scripts in this run.
        elif not original.is_file():
            entry.unlink()


def sync(project, root=Path(__file__).resolve().parents[1]):
    if (project.parent != root / "build" or project.parent.is_symlink() or project.is_symlink()
            or not re.fullmatch(r"(consumer|abi|annotation-replacement|binary-members|query-history|legacy-service|provider-history|constructor-history)-[0-9]+\.[0-9]+\.[0-9]+", project.name)):
        raise ValueError(f"Refusing to prune unexpected fixture directory {project}")
    source = root / "integration"
    project.mkdir(parents=True, exist_ok=True)
    _prune(source, project, top=True)
    shutil.copytree(source, project, dirs_exist_ok=True, ignore=shutil.ignore_patterns(*STATE))


if __name__ == "__main__":
    sync(Path(sys.argv[1]).absolute())
