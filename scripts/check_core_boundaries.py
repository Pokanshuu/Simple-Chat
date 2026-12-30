#!/usr/bin/env python3
"""Enforce the W3/W5 contracts for the new shared core crate.

Checks:
1. `chat-core-ffi` declares exactly `crate-type = ["lib", "staticlib", "cdylib"]`
   (the `cdylib` is the single Android `libchat_core_ffi.so`).
2. Its direct dependencies stay limited to `chat-core`, `chat-runtime`,
   `thiserror`, `uniffi`.
3. Its normal dependency graph excludes storage/network/UI/legacy bridge crates.
4. Pure-core sources (`chat-core`, the host-driven `chat-runtime` state machines
   and `chat-core-ffi`) contain no filesystem, environment, network, thread,
   clock or random APIs. Host-driven runtime slices receive time/events/inputs
   from the adapter rather than reading platform state themselves.
"""

from pathlib import Path
import re
import subprocess
import sys
import tomllib

ROOT = Path(__file__).resolve().parent.parent
FFI_DIR = ROOT / "crates" / "chat-core-ffi"
CORE_SOURCE_DIRS = [
    ROOT / "crates" / "chat-core" / "src",
    ROOT / "crates" / "chat-runtime" / "src",
    FFI_DIR / "src",
]
ALLOWED_DIRECT_DEPS = {"chat-core", "chat-runtime", "thiserror", "uniffi"}
FORBIDDEN_GRAPH_CRATES = {
    "chat-storage",
    "chat-net",
    "chat-ui",
    "chat-markdown",
    "android-bridge",
    "reqwest",
    "jni",
    "tokio",
}
FORBIDDEN_PATTERNS = [
    r"\bstd::fs\b",
    r"\bstd::env\b",
    r"\bstd::net\b",
    r"\bstd::process\b",
    r"\bstd::thread\b",
    r"\bstd::time\b",
    r"\bSystemTime\b",
    r"\bInstant::now\b",
    r"\breqwest\b",
    r"\brand::",
    r"\bthread_rng\b",
    r"\bgetrandom\b",
    r"\bOpenOptions\b",
    r"\bFile::open\b",
    r"\bFile::create\b",
    r"\bTcpStream\b",
    r"\bUdpSocket\b",
]


def fail(message: str) -> None:
    print(f"FAIL: {message}", file=sys.stderr)
    raise SystemExit(1)


def check_manifest() -> None:
    manifest = tomllib.loads((FFI_DIR / "Cargo.toml").read_text(encoding="utf-8"))
    crate_types = manifest.get("lib", {}).get("crate-type")
    if crate_types != ["lib", "staticlib", "cdylib"]:
        fail(f"chat-core-ffi crate-type must be ['lib', 'staticlib', 'cdylib'], got {crate_types!r}")
    deps = set(manifest.get("dependencies", {}))
    if deps != ALLOWED_DIRECT_DEPS:
        fail(
            f"chat-core-ffi direct dependencies must be exactly {sorted(ALLOWED_DIRECT_DEPS)}, "
            f"got {sorted(deps)}"
        )


def check_source_purity() -> None:
    forbidden = [(pattern, re.compile(pattern)) for pattern in FORBIDDEN_PATTERNS]
    hits = []
    for directory in CORE_SOURCE_DIRS:
        for path in sorted(directory.rglob("*.rs")):
            for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
                for label, pattern in forbidden:
                    if pattern.search(line):
                        hits.append(f"{path.relative_to(ROOT)}:{number}: {label} -> {line.strip()}")
    if hits:
        fail("forbidden platform APIs in pure core sources:\n  " + "\n  ".join(hits))
    print(
        f"source purity: scanned {len(CORE_SOURCE_DIRS)} core src dirs, "
        f"no clock/fs/env/net/thread/random APIs"
    )


def check_dependency_graph() -> None:
    result = subprocess.run(
        [
            "cargo",
            "tree",
            "-p",
            "chat-core-ffi",
            "--offline",
            "-e",
            "normal",
            "--prefix",
            "none",
            "--format",
            "{p}",
        ],
        cwd=ROOT,
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode != 0:
        fail("cargo tree failed:\n" + result.stderr.strip())
    packages = {
        line.split()[0]
        for line in result.stdout.splitlines()
        if line.strip() and " v" in line
    }
    forbidden = sorted(packages & FORBIDDEN_GRAPH_CRATES)
    if forbidden:
        fail(f"forbidden runtime dependencies in chat-core-ffi graph: {forbidden}")
    print(
        f"dependency graph: {len(packages)} normal packages, "
        f"no storage/network/UI/JNI/runtime crates"
    )


def main() -> int:
    check_manifest()
    check_source_purity()
    check_dependency_graph()
    print("CORE_BOUNDARY_CHECKS_PASSED")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
