#!/usr/bin/env python3
"""Normalize UniFFI-generated bindings for reproducible, clean diffs.

UniFFI's templates emit trailing spaces and a blank line at EOF. This helper
only removes line-end whitespace and normalizes the final newline; it never
changes code tokens or generated APIs.
"""

from pathlib import Path
import sys

SUFFIXES = {".kt", ".swift", ".h"}


def clean_file(path: Path) -> bool:
    original = path.read_text(encoding="utf-8")
    lines = [line.rstrip(" \t") for line in original.splitlines()]
    while lines and lines[-1] == "":
        lines.pop()
    cleaned = "\n".join(lines) + "\n"
    if cleaned != original:
        path.write_text(cleaned, encoding="utf-8", newline="\n")
        return True
    return False


def main(roots: list[str]) -> int:
    changed = 0
    for root in roots:
        path = Path(root)
        if not path.exists():
            print(f"clean_generated_bindings: missing path: {path}", file=sys.stderr)
            return 1
        files = [path] if path.is_file() else sorted(path.rglob("*"))
        for file in files:
            if file.is_file() and (file.suffix in SUFFIXES or file.name.endswith(".modulemap")):
                changed += int(clean_file(file))
    print(f"clean_generated_bindings: normalized {changed} file(s)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
