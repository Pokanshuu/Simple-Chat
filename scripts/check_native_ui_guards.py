#!/usr/bin/env python3
"""Static guards for the native (post-Simple_UI) UI dependency boundary.

B5 removed the last `dev.simpleui.*` imports, the theme/ripple bridges, the
debug gallery and the Gradle project pin/dependency.  This script keeps that
state from silently regressing and locks the hand-written JNI bridge boundary
while P1-2 retires exports.

Checks:
1. `dev.simpleui` must not appear anywhere under `app/`, `android-app/` or the
   Gradle build files (`settings.gradle.kts`, `build.gradle.kts`,
   `android-app/build.gradle.kts`, `gradle/libs.versions.toml`).
2. Retired Liquid/Simple style symbols (`UiStylePreset`, `ui_style_liquid`,
   `theme_liquid_*`) must not reappear in Kotlin sources/tests/manifests.
3. Gradle build files must not reference the removed Simple_UI project/pin
   (`:simple-ui-android`, `simpleUiRoot`, `expectedSimpleUiCommit`,
   `SIMPLE_UI_ROOT`); the app must build without a sibling checkout.
4. The hand-written JNI bridge (`crates/android-bridge/src/lib.rs`) and
   `NativeCore`'s `external fun` declarations must describe the same set of
   functions, and the count must not exceed `NATIVE_UI_BASELINE`.
   P1-2 is expected to keep retiring exports; when the count drops, run
   `python scripts/check_native_ui_guards.py --update-baseline` to ratchet the
   baseline down.  Raising the baseline requires `--update-baseline --force`
   and should be rare (the bridge is frozen).

Usage:
    python scripts/check_native_ui_guards.py
    python scripts/check_native_ui_guards.py --update-baseline [--force]

Exit code 0 on success, 1 on any violation.  No third-party dependencies.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

# Number of hand-written JNI exports == NativeCore `external fun` declarations
# when B5 landed (2.0.0-r, 2026-12-30).  This is a ceiling, not an exact target:
# P1-2 may lower it (then ratchet with --update-baseline); it must never grow.
NATIVE_UI_BASELINE = 285

APP_DIR = ROOT / "app"
ANDROID_APP_DIR = ROOT / "android-app"
GRADLE_FILES = [
    ROOT / "settings.gradle.kts",
    ROOT / "build.gradle.kts",
    ROOT / "android-app" / "build.gradle.kts",
    ROOT / "gradle" / "libs.versions.toml",
]
NATIVE_CORE_KT = APP_DIR / "src" / "main" / "java" / "com" / "simplechat" / "app" / "data" / "NativeCore.kt"
ANDROID_BRIDGE_RS = ROOT / "crates" / "android-bridge" / "src" / "lib.rs"
JNI_PREFIX = "Java_com_simplechat_app_data_NativeCore_"

SKIP_DIR_NAMES = {"build", ".gradle", ".kotlin", ".cxx", "target", "__pycache__", ".git"}
SKIP_FILE_SUFFIXES = {
    ".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".ico", ".pdf", ".zip", ".gz",
    ".apk", ".aab", ".dex", ".class", ".jar", ".so", ".dll", ".dylib", ".a", ".o",
    ".ttf", ".otf", ".woff", ".woff2", ".mp3", ".mp4", ".webm", ".bin",
}

DEV_SIMPLEUI_RE = re.compile(r"dev\.simpleui")
LEGACY_STYLE_PATTERNS = {
    "UiStylePreset": re.compile(r"\bUiStylePreset\b"),
    "ui_style_liquid": re.compile(r"\bui_style_liquid\b"),
    "theme_liquid_*": re.compile(r"\btheme_liquid_[A-Za-z0-9_]*\b"),
}
GRADLE_SIMPLE_UI_RE = re.compile(r"simple-ui|simpleUi|SIMPLE_UI|SimpleUi|simple_ui")
NATIVE_EXTERNAL_RE = re.compile(r"^\s*external\s+fun\s+([A-Za-z_][A-Za-z0-9_]*)", re.MULTILINE)
JNI_EXPORT_RE = re.compile(r'pub\s+extern\s+"system"\s+fn\s+(Java_[A-Za-z0-9_]+)')


def fail(message: str) -> None:
    print(f"FAIL: {message}", file=sys.stderr)
    raise SystemExit(1)


def is_text_file(path: Path) -> bool:
    if path.suffix.lower() in SKIP_FILE_SUFFIXES:
        return False
    try:
        head = path.read_bytes()[:4096]
    except OSError:
        return False
    return b"\x00" not in head


def iter_files(base: Path):
    """Yield text files below base, skipping build outputs and binaries."""
    if base.is_file():
        if is_text_file(base):
            yield base
        return
    if not base.is_dir():
        return
    for path in sorted(base.rglob("*")):
        if any(part in SKIP_DIR_NAMES for part in path.relative_to(base).parts):
            continue
        if path.is_symlink() or not path.is_file():
            continue
        if is_text_file(path):
            yield path


def source_files():
    yield from iter_files(APP_DIR)
    yield from iter_files(ANDROID_APP_DIR)


def search(files, pattern: re.Pattern):
    hits = []
    for path in files:
        try:
            text = path.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        for number, line in enumerate(text.splitlines(), 1):
            if pattern.search(line):
                hits.append(f"{path.relative_to(ROOT)}:{number}: {line.strip()}")
    return hits


def check_simple_ui_removed() -> None:
    gradle_files = [path for path in GRADLE_FILES if path.is_file()]
    hits = search(source_files(), DEV_SIMPLEUI_RE) + search(gradle_files, DEV_SIMPLEUI_RE)
    if hits:
        fail("`dev.simpleui` references are forbidden:\n  " + "\n  ".join(hits))
    print("simple-ui imports: 0 dev.simpleui references in app/, android-app/ and Gradle files")


def check_legacy_style_symbols() -> None:
    hits = []
    for label, pattern in LEGACY_STYLE_PATTERNS.items():
        for hit in search(source_files(), pattern):
            hits.append(f"[{label}] {hit}")
    if hits:
        fail("retired Liquid/Simple style symbols reappeared:\n  " + "\n  ".join(hits))
    print("legacy style symbols: 0 UiStylePreset / ui_style_liquid / theme_liquid_* references")


def check_gradle_wiring() -> None:
    hits = search([path for path in GRADLE_FILES if path.is_file()], GRADLE_SIMPLE_UI_RE)
    if hits:
        fail("Simple_UI project/pin wiring reappeared in Gradle files:\n  " + "\n  ".join(hits))
    print("gradle wiring: no Simple_UI module/include/pin in settings/build/libs.versions.toml")


def unescape_jni_name(suffix: str) -> str:
    """Decode JNI short-name escaping (only the characters valid in Kotlin names)."""
    out = []
    index = 0
    while index < len(suffix):
        char = suffix[index]
        if char == "_" and index + 1 < len(suffix) and suffix[index + 1] in "123":
            code = suffix[index + 1]
            if code == "1":
                out.append("_")
            elif code == "2":
                out.append(";")
            elif code == "3":
                out.append("[")
            index += 2
            continue
        out.append(char)
        index += 1
    return "".join(out)


def read_native_bridge():
    if not NATIVE_CORE_KT.is_file():
        fail(f"missing {NATIVE_CORE_KT.relative_to(ROOT)}")
    if not ANDROID_BRIDGE_RS.is_file():
        fail(f"missing {ANDROID_BRIDGE_RS.relative_to(ROOT)}")
    kt_text = NATIVE_CORE_KT.read_text(encoding="utf-8")
    rust_text = ANDROID_BRIDGE_RS.read_text(encoding="utf-8")

    externals = NATIVE_EXTERNAL_RE.findall(kt_text)
    exports = JNI_EXPORT_RE.findall(rust_text)

    # Duplicate declarations would silently skew the count; surface them.
    for label, names in (("NativeCore external fun", externals), ("android-bridge JNI export", exports)):
        duplicates = sorted({name for name in names if names.count(name) > 1})
        if duplicates:
            fail(f"duplicate {label} names: {duplicates}")

    foreign = [name for name in exports if not name.startswith(JNI_PREFIX)]
    if foreign:
        fail(
            "JNI exports outside NativeCore; extend this guard if another class is intended:\n  "
            + "\n  ".join(foreign)
        )
    exported_functions = [unescape_jni_name(name[len(JNI_PREFIX):]) for name in exports]
    return externals, exported_functions


def check_native_bridge(update_baseline: bool, force: bool) -> None:
    externals, exported = read_native_bridge()
    external_set, exported_set = set(externals), set(exported)

    if external_set != exported_set:
        missing_in_rust = sorted(external_set - exported_set)
        missing_in_kotlin = sorted(exported_set - external_set)
        details = []
        if missing_in_rust:
            details.append("NativeCore external without JNI export: " + ", ".join(missing_in_rust))
        if missing_in_kotlin:
            details.append("JNI export without NativeCore external: " + ", ".join(missing_in_kotlin))
        fail("JNI bridge and NativeCore are out of sync:\n  " + "\n  ".join(details))

    if len(externals) != len(exported):
        fail(f"JNI bridge count mismatch: {len(exported)} Rust exports vs {len(externals)} NativeCore externals")

    count = len(externals)
    if update_baseline:
        if count > NATIVE_UI_BASELINE and not force:
            fail(
                f"refusing to raise JNI baseline {NATIVE_UI_BASELINE} -> {count} without --force "
                "(the hand-written bridge is frozen; use UniFFI for new APIs)"
            )
        script = Path(__file__).resolve()
        text = script.read_text(encoding="utf-8")
        updated, replaced = re.subn(
            r"^NATIVE_UI_BASELINE = \d+$",
            f"NATIVE_UI_BASELINE = {count}",
            text,
            count=1,
            flags=re.MULTILINE,
        )
        if replaced != 1:
            fail("could not find `NATIVE_UI_BASELINE = <n>` in this script")
        script.write_text(updated, encoding="utf-8", newline="\n")
        print(f"JNI baseline updated: {NATIVE_UI_BASELINE} -> {count}")
        return

    if count > NATIVE_UI_BASELINE:
        fail(
            f"{count} JNI exports exceed the locked baseline {NATIVE_UI_BASELINE}; "
            "new hand-written JNI is frozen (extend via UniFFI) or run --update-baseline --force"
        )
    note = ""
    if count < NATIVE_UI_BASELINE:
        note = f" (below baseline {NATIVE_UI_BASELINE}; ratchet with --update-baseline)"
    print(
        f"JNI bridge: {count} Rust exports == {count} NativeCore external fun, "
        f"<= baseline {NATIVE_UI_BASELINE}{note}"
    )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument(
        "--update-baseline",
        action="store_true",
        help="rewrite NATIVE_UI_BASELINE in this script to the current JNI count (only lowers unless --force)",
    )
    parser.add_argument(
        "--force",
        action="store_true",
        help="with --update-baseline, allow raising the baseline (frozen bridge: avoid)",
    )
    args = parser.parse_args()
    if args.force and not args.update_baseline:
        parser.error("--force is only meaningful with --update-baseline")

    check_simple_ui_removed()
    check_legacy_style_symbols()
    check_gradle_wiring()
    check_native_bridge(args.update_baseline, args.force)
    print("NATIVE_UI_GUARDS_PASSED")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
