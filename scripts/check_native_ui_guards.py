#!/usr/bin/env python3
"""Static guards for the post-cutover native UI boundary.

The hand-written JNI bridge (`crates/android-bridge`), the Rust UI crate
(`crates/chat-ui`) and `NativeCore` were deleted after P1-3 moved the last
exports to `chat-core-ffi`. The app now ships only `libchat_core_ffi.so` (the
UniFFI cdylib) plus JNA's `libjnidispatch.so`. This script locks that state and
the earlier Simple_UI/Liquid removal.

Checks:
1. `dev.simpleui` must not appear anywhere under `app/`, `android-app/` or the
   Gradle build files (`settings.gradle.kts`, `build.gradle.kts`,
   `android-app/build.gradle.kts`, `gradle/libs.versions.toml`).
2. Retired Liquid/Simple style symbols (`UiStylePreset`, `ui_style_liquid`,
   `theme_liquid_*`) must not reappear in Kotlin sources/tests/manifests.
3. Gradle build files must not reference the removed Simple_UI project/pin
   (`:simple-ui-android`, `simpleUiRoot`, `expectedSimpleUiCommit`,
   `SIMPLE_UI_ROOT`); the app must build without a sibling checkout.
4. Retired bridge paths are gone: `crates/android-bridge`, `crates/chat-ui`
   and `app/src/main/java/com/simplechat/app/data/NativeCore.kt` must not exist,
   and the root `Cargo.toml` must not list either crate as a workspace member.
5. No hand-written JNI / legacy bridge residue: `app/`, `android-app/` and
   `crates/` contain no `external fun`, no `Java_com_simplechat_app_data_NativeCore_`
   and no Rust `extern "system" fn Java_` exports; `NativeCore`, `android_bridge`,
   `libandroid_bridge`, `android-bridge` and `RUST_ENABLED` must not appear in
   `app/`, `android-app/` or the Gradle build files.
6. The only application native library is `chat_core_ffi`: Gradle builds
   `-p chat-core-ffi` and packages `libchat_core_ffi.so`, the generated Kotlin
   binding's `findLibraryName` returns `chat_core_ffi`, and the checked-in
   bindings contain no `android_bridge` reference.
7. JNI baseline is 0: hand-written JNI exports and `external fun` declarations
   must both be zero. The bridge is retired; do not raise this baseline.
   (The `chat-core-ffi` cdylib + generated bindings are the only FFI path.)

Usage:
    python scripts/check_native_ui_guards.py

Exit code 0 on success, 1 on any violation. No third-party dependencies.
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

# Hand-written JNI is retired: no exports and no `external fun` may remain.
NATIVE_UI_BASELINE = 0

APP_DIR = ROOT / "app"
ANDROID_APP_DIR = ROOT / "android-app"
CRATES_DIR = ROOT / "crates"
BINDINGS_DIR = ROOT / "bindings"
GRADLE_FILES = [
    ROOT / "settings.gradle.kts",
    ROOT / "build.gradle.kts",
    ROOT / "android-app" / "build.gradle.kts",
    ROOT / "gradle" / "libs.versions.toml",
]
GRADLE_APP_FILE = ROOT / "android-app" / "build.gradle.kts"
ROOT_CARGO_TOML = ROOT / "Cargo.toml"
RETIRED_PATHS = [
    CRATES_DIR / "android-bridge",
    CRATES_DIR / "chat-ui",
    APP_DIR / "src" / "main" / "java" / "com" / "simplechat" / "app" / "data" / "NativeCore.kt",
]
KOTLIN_BINDING = BINDINGS_DIR / "kotlin" / "com" / "simplechat" / "core" / "chat_core_ffi.kt"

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
EXTERNAL_FUN_RE = re.compile(r"\bexternal\s+fun\b")
LEGACY_JNI_PREFIX_RE = re.compile(r"Java_com_simplechat_app_data_NativeCore_")
RUST_JNI_EXPORT_RE = re.compile(r'pub\s+extern\s+"system"\s+fn\s+Java_[A-Za-z0-9_]+')
LEGACY_BRIDGE_REST_RE = re.compile(r"NativeCore|android_bridge|libandroid_bridge|android-bridge|RUST_ENABLED")
FIND_LIBRARY_RE = re.compile(
    r"private fun findLibraryName\(componentName: String\): String \{.*?return \"([^\"]+)\"",
    re.DOTALL,
)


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


def crate_files():
    yield from iter_files(CRATES_DIR)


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


def check_retired_paths_gone() -> None:
    present = [str(path.relative_to(ROOT)) for path in RETIRED_PATHS if path.exists()]
    if present:
        fail("retired bridge paths reappeared: " + ", ".join(present))
    members = ROOT_CARGO_TOML.read_text(encoding="utf-8")
    for retired in ("crates/android-bridge", "crates/chat-ui"):
        if retired in members:
            fail(f"root Cargo.toml still lists retired workspace member {retired!r}")
    print("retired bridge paths: crates/android-bridge, crates/chat-ui, NativeCore.kt absent")


def check_hand_written_jni_gone() -> None:
    hits = []
    for label, pattern, files in (
        ("external fun", EXTERNAL_FUN_RE, source_files()),
        ("legacy JNI symbol", LEGACY_JNI_PREFIX_RE, source_files()),
        ("legacy JNI symbol", LEGACY_JNI_PREFIX_RE, crate_files()),
        ("hand-written JNI export", RUST_JNI_EXPORT_RE, crate_files()),
    ):
        for hit in search(files, pattern):
            hits.append(f"[{label}] {hit}")
    if hits:
        duplicates = sorted(set(hits))
        fail("hand-written JNI / NativeCore residue is forbidden:\n  " + "\n  ".join(duplicates))
    externals = sum(len(EXTERNAL_FUN_RE.findall(path.read_text(encoding="utf-8", errors="replace")))
                    for path in source_files())
    exports = sum(len(RUST_JNI_EXPORT_RE.findall(path.read_text(encoding="utf-8", errors="replace")))
                  for path in crate_files())
    if externals > NATIVE_UI_BASELINE or exports > NATIVE_UI_BASELINE:
        fail(
            f"JNI baseline is {NATIVE_UI_BASELINE}: {externals} external fun, {exports} JNI exports; "
            "the hand-written bridge is retired — use UniFFI"
        )
    print(
        f"hand-written JNI: {exports} Rust JNI exports, {externals} external fun, "
        f"<= baseline {NATIVE_UI_BASELINE}"
    )


def check_legacy_library_name_gone() -> None:
    gradle_files = [path for path in GRADLE_FILES if path.is_file()]
    hits = []
    hits += [f"[app] {hit}" for hit in search(source_files(), LEGACY_BRIDGE_REST_RE)]
    hits += [f"[gradle] {hit}" for hit in search(gradle_files, LEGACY_BRIDGE_REST_RE)]
    hits += [f"[crates] {hit}" for hit in search(crate_files(), LEGACY_BRIDGE_REST_RE)]
    if hits:
        fail("legacy bridge/library-name residue is forbidden:\n  " + "\n  ".join(sorted(set(hits))))
    print(
        "legacy names: 0 NativeCore / RUST_ENABLED / android_bridge / android-bridge "
        "references in app/, android-app/, Gradle files and crates/"
    )


def check_single_uniffi_library() -> None:
    app_gradle = GRADLE_APP_FILE.read_text(encoding="utf-8")
    required_gradle = [
        '"-p", "chat-core-ffi"',
        "libchat_core_ffi.so",
        'System.mapLibraryName("chat_core_ffi")',
    ]
    missing = [needle for needle in required_gradle if needle not in app_gradle]
    if missing:
        fail("android-app/build.gradle.kts lost the chat-core-ffi wiring: " + ", ".join(missing))
    if app_gradle.count('"chat-core-ffi"') < 3:
        fail("android-app/build.gradle.kts must build chat-core-ffi for rustBuild*, hostBridge and Uniffi tooling")
    if not KOTLIN_BINDING.is_file():
        fail(f"missing generated Kotlin binding {KOTLIN_BINDING.relative_to(ROOT)}")
    binding_text = KOTLIN_BINDING.read_text(encoding="utf-8")
    match = FIND_LIBRARY_RE.search(binding_text)
    if not match:
        fail("could not locate findLibraryName in the generated Kotlin binding")
    if match.group(1) != "chat_core_ffi":
        fail(f"generated Kotlin findLibraryName must return 'chat_core_ffi', got {match.group(1)!r}")
    binding_hits = search(iter_files(BINDINGS_DIR), re.compile(r"android_bridge|libandroid_bridge"))
    if binding_hits:
        fail("legacy android_bridge library name reappeared in bindings:\n  " + "\n  ".join(binding_hits))
    print(
        "single native library: Gradle -> libchat_core_ffi.so, "
        "Kotlin findLibraryName -> chat_core_ffi, bindings free of android_bridge"
    )


def main() -> int:
    check_simple_ui_removed()
    check_legacy_style_symbols()
    check_gradle_wiring()
    check_retired_paths_gone()
    check_hand_written_jni_gone()
    check_legacy_library_name_gone()
    check_single_uniffi_library()
    print("NATIVE_UI_GUARDS_PASSED")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
