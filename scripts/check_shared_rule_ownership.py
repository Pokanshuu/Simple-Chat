#!/usr/bin/env python3
"""Guard shared-rule ownership across the Kotlin -> Rust boundary.

This is the executable half of `docs/SHARED-RULES.md` section 5 ("防回归机制建议").
The manifest `scripts/shared-rule-ownership.tsv` classifies every production
`.kt` file under the audit roots (`data/**`, `net/**`, `ui/chat`, `ui/history`,
`ui/settings`). See `docs/SHARED-RULE-OWNERSHIP.md` for the full contract.

Checks:
1. Coverage: every production `.kt` under the audit roots is registered, every
   registered path exists, no duplicates. New files must be classified first.
2. Owners: `RUST_WRAPPER | KEEP_PLATFORM | UI_STATE | SHARED_RULE_PENDING`.
   - `KEEP_PLATFORM` reasons must start with one of the fixed enum codes:
     ui-state / compose-layout / room-io / net-transport / tts-audio /
     platform-format / localization / image-codec.
   - `SHARED_RULE_PENDING` reasons must start with a migration id from
     `docs/SHARED-RULES.md` (e.g. `P0-2:`), must be inside the frozen
     `PENDING_BASELINE`, and the PENDING count must not exceed
     `PENDING_BUDGET`. The baseline is shrink-only: default runs never extend
     it, and `--update-baseline` only removes entries.
3. `RUST_WRAPPER` files must reference `com.simplechat.core`, every listed
   Rust module must exist under `crates/`, and every listed FFI name
   (top-level generated function `foo`, or object method `Type.method`) must
   exist in the generated Kotlin bindings.
4. Relocation review (section 5.3): files whose comments say `formerly Rust`,
   `former Rust`, `from the former Rust` or `原 Rust` must be classified as
   `UI_STATE` / `KEEP_PLATFORM` with a `rule-relocation` justification in the
   reason column, or tracked as `SHARED_RULE_PENDING` with a migration id.
   `RUST_WRAPPER` may not carry a relocation marker.
5. Double implementation (section 5.2, `--strict-duplicates` to fail): a small
   table of exact probes, one per already-Rust-owned rule. A warning is only
   raised when the Rust production source really owns the implementation AND
   the Kotlin production source still defines/uses the old symbol. No
   heuristic "contains if/for" guessing and no prose-only matches (comments
   are stripped before matching).

Usage:
    python scripts/check_shared_rule_ownership.py
    python scripts/check_shared_rule_ownership.py --verbose
    python scripts/check_shared_rule_ownership.py --strict-duplicates
    python scripts/check_shared_rule_ownership.py --update-baseline

Exit code 0 on success, 1 on any violation. No third-party dependencies.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APP_SOURCE = ROOT / "app" / "src" / "main" / "java" / "com" / "simplechat" / "app"
AUDIT_ROOTS = ("data", "net", "ui/chat", "ui/history", "ui/settings")
MANIFEST = ROOT / "scripts" / "shared-rule-ownership.tsv"
BINDING = ROOT / "bindings" / "kotlin" / "com" / "simplechat" / "core" / "chat_core_ffi.kt"
CRATES_DIR = ROOT / "crates"
SHARED_RULES_DOC = ROOT / "docs" / "SHARED-RULES.md"
APP_PREFIX = "app/src/main/java/com/simplechat/app/"
SCRIPT = Path(__file__).resolve()

OWNERS = ("RUST_WRAPPER", "KEEP_PLATFORM", "UI_STATE", "SHARED_RULE_PENDING")
KEEP_PLATFORM_REASONS = (
    "ui-state",
    "compose-layout",
    "room-io",
    "net-transport",
    "tts-audio",
    "platform-format",
    "localization",
    "image-codec",
)
RELOCATION_TOKEN = "rule-relocation"
RELOCATION_RE = re.compile(r"former(?:ly)?\s+Rust|from the former Rust|原\s*Rust", re.IGNORECASE)
PENDING_ID_RE = re.compile(r"^(P[012]-\d+):")
MODULE_RE = re.compile(r"^[a-z][a-z0-9_]*(?:::[a-z][a-z0-9_]*)*$")
RUST_CRATE_DIRS = {
    "chat_runtime": "chat-runtime",
    "chat_core": "chat-core",
    "chat_core_ffi": "chat-core-ffi",
}

# ---------------------------------------------------------------------------
# Frozen PENDING baseline (shrink-only ratchet).
#
# PENDING_BUDGET is the maximum number of SHARED_RULE_PENDING rows allowed.
# PENDING_BASELINE is the exact frozen allowlist: a new PENDING row that is not
# already in this set is a hard failure even if the budget would allow it.
# `--update-baseline` rewrites both constants to the current PENDING set only
# when that set is a subset of the old baseline (i.e. it can only shrink).
# Adding a genuinely new PENDING file requires an explicit, justified edit of
# this block in the same PR (the lead owns it); never raise it from CI.
# ---------------------------------------------------------------------------
PENDING_BUDGET = 39

PENDING_BASELINE = frozenset(
    {
        "app/src/main/java/com/simplechat/app/data/Backup.kt",
        "app/src/main/java/com/simplechat/app/data/ChatRepositoryParts/ChatRepositoryConversations.kt",
        "app/src/main/java/com/simplechat/app/data/ChatRepositoryParts/ChatRepositoryExport.kt",
        "app/src/main/java/com/simplechat/app/data/ChatRepositoryParts/ChatRepositoryImportSessions.kt",
        "app/src/main/java/com/simplechat/app/data/ChatRepositoryParts/ChatRepositoryShared.kt",
        "app/src/main/java/com/simplechat/app/data/ConversationTitle.kt",
        "app/src/main/java/com/simplechat/app/data/Pricing.kt",
        "app/src/main/java/com/simplechat/app/data/archive/DeepSeekArchive.kt",
        "app/src/main/java/com/simplechat/app/data/import/DeepSeekHistory.kt",
        "app/src/main/java/com/simplechat/app/data/import/DeepSeekHistoryMessage.kt",
        "app/src/main/java/com/simplechat/app/data/import/DeepSeekHistoryOpen.kt",
        "app/src/main/java/com/simplechat/app/data/import/DeepSeekHistoryPlan.kt",
        "app/src/main/java/com/simplechat/app/data/import/DeepSeekHistoryScan.kt",
        "app/src/main/java/com/simplechat/app/data/import/DeepSeekMessageReader.kt",
        "app/src/main/java/com/simplechat/app/data/import/DeepSeekShare.kt",
        "app/src/main/java/com/simplechat/app/net/NetworkErrors.kt",
        "app/src/main/java/com/simplechat/app/net/RequestBudget.kt",
        "app/src/main/java/com/simplechat/app/net/SearchAugmentation.kt",
        "app/src/main/java/com/simplechat/app/net/SearchConsistency.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/AutoReadAloud.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/ChatPresentation.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/ChatPresentationParts1.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/ChatPresentationParts2.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/ChatPresentationParts3.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/ChatPresentationParts4.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/ChatViewModelPartsCompaction.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/CompactionResponse.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/ContextCompaction.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/ContinuePolicy.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/MessageIndexModel.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/MessageOutline.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/MessageShare.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/ShareRenderBlocks.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/ShareRenderPlan.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/SpeechChunks.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/TextChunks.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/TextLayoutCore.kt",
        "app/src/main/java/com/simplechat/app/ui/chat/TurnToolPolicy.kt",
        "app/src/main/java/com/simplechat/app/ui/settings/SettingsProfileNames.kt",
    }
)

# ---------------------------------------------------------------------------
# Exact double-implementation probes (section 5.2).
#
# Each probe fires only when BOTH sides match production code (comments
# stripped): the Rust side owns the rule and the Kotlin side still carries the
# old symbol. Probes whose Rust side does not exist yet stay dormant, so
# PENDING files never produce false positives. Add one probe when a rule lands
# in Rust and the Kotlin copy is supposed to disappear in the same change.
# ---------------------------------------------------------------------------
DUPLICATE_PROBES = (
    {
        "id": "BAN_ENGLISH_THINKING_PROMPT",
        "rust": r"\bBAN_ENGLISH_THINKING_PROMPT\b",
        "kotlin": r"\bBAN_ENGLISH_THINKING_PROMPT\b",
        "note": "P0-5：禁英文提示词已由 Rust prompt_assembly 拥有，Kotlin 不得保留文本副本",
    },
    {
        "id": "AUTO_TITLES",
        "rust": r"\bpub\s+fn\s+is_auto_title\b",
        "kotlin": r"\bAUTO_TITLES\b",
        "note": "P2-10：Rust conversation_title::is_auto_title 已存在，Kotlin AUTO_TITLES 为重复死常量",
    },
    {
        "id": "chatShareGroups / messageShareGroupsResponse / deletionMessageIdsResponse",
        "rust": r"\bpub\s+fn\s+(?:chat_)?share_groups\b|\bpub\s+fn\s+deletion_message_ids\b",
        "kotlin": r"\b(?:chatShareGroups|messageShareGroupsResponse|chatDeletionMessageIds|deletionMessageIdsResponse)\b",
        "note": "P1-4：分享分组/多选删除回迁 Rust 后，Kotlin 旧 helper 必须删除",
    },
    {
        "id": "speechChunks",
        "rust": r"\bpub\s+fn\s+speech_chunks\b",
        "kotlin": r"\bspeechChunks\b",
        "note": "P2-3：语音分块迁入 Rust 后，Kotlin 副本必须删除",
    },
    {
        "id": "uniqueProfileName",
        "rust": r"\bpub\s+fn\s+unique_profile_name\b",
        "kotlin": r"\buniqueProfileName\b",
        "note": "P1-5：配置默认命名迁入 Rust 后，Kotlin 副本必须删除",
    },
    {
        "id": "publicPage",
        "rust": r"\bpub\s+fn\s+public_page\b",
        "kotlin": r"\bpublicPage\b",
        "note": "P1-1：公网 URL 规则迁入 Rust 后，Kotlin 副本必须删除",
    },
    {
        "id": "resolveTurnToolPolicy",
        "rust": r"\bpub\s+fn\s+(?:resolve_turn_tool_policy|turn_tool_policy_plan)\b",
        "kotlin": r"\bresolveTurnToolPolicy\b",
        "note": "P1-1：整轮工具路由组合迁入 Rust 后，Kotlin 副本必须删除",
    },
    {
        "id": "targetDivisor / targetMaxChars",
        "rust": r"\btarget_divisor\b|\btarget_max_chars\b",
        "kotlin": r"\btargetDivisor\b|\btargetMaxChars\b",
        "note": "P2-9：压缩档位目标预算迁入 Rust 后，Kotlin 常量/公式必须删除",
    },
)

# Rust production roots used by the double-implementation probes (tests are
# excluded: a test that names the old Kotlin symbol is not a second impl).
RUST_PROBE_DIRS = (
    CRATES_DIR / "chat-runtime" / "src",
    CRATES_DIR / "chat-core" / "src",
)


def fail(message: str) -> None:
    print(f"FAIL: {message}", file=sys.stderr)
    raise SystemExit(1)


def strip_comments(text: str) -> str:
    """Remove // and /* */ comments while preserving line numbers."""
    text = re.sub(
        r"/\*.*?\*/",
        lambda match: "\n" * match.group(0).count("\n"),
        text,
        flags=re.DOTALL,
    )
    return re.sub(r"//[^\n]*", "", text)


def collect_audit_files() -> dict[str, Path]:
    files: dict[str, Path] = {}
    for root in AUDIT_ROOTS:
        directory = APP_SOURCE / root
        if not directory.is_dir():
            fail(f"audit root missing: {directory.relative_to(ROOT)}")
        for path in sorted(directory.rglob("*.kt")):
            files[path.relative_to(ROOT).as_posix()] = path
    return files


def parse_bindings() -> tuple[set[str], dict[str, set[str]]]:
    """Return (top-level generated function names, interface -> method names)."""
    if not BINDING.is_file():
        fail(f"generated Kotlin bindings missing: {BINDING.relative_to(ROOT)}")
    text = BINDING.read_text(encoding="utf-8")
    interfaces: dict[str, set[str]] = {}
    spans: list[tuple[int, int]] = []
    for match in re.finditer(r"^public interface ([A-Za-z0-9_]+)Interface \{", text, re.MULTILINE):
        name = match.group(1)
        start = match.start()
        companion = text.find("\ncompanion object", match.end())
        end = text.find("\n}\n", companion if companion != -1 else match.end())
        if end == -1:
            end = len(text)
        block = text[start:end]
        interfaces[name] = set(re.findall(r"fun `([A-Za-z0-9_]+)`\(", block))
        spans.append((start, min(end + 3, len(text))))
    masked = list(text)
    for start, end in spans:
        for index in range(start, end):
            if masked[index] != "\n":
                masked[index] = " "
    top_level = set(re.findall(r"fun `([A-Za-z0-9_]+)`\(", "".join(masked)))
    return top_level, interfaces


def rust_module_exists(module: str) -> bool:
    """Resolve a Rust module path (crate::a::b) to a source file under crates/."""
    segments = module.split("::")
    crate_dir = RUST_CRATE_DIRS.get(segments[0])
    if crate_dir is None:
        return False
    base = CRATES_DIR / crate_dir / "src"
    rest = segments[1:]
    if not rest:
        return (base / "lib.rs").is_file()
    target = base.joinpath(*rest)
    return target.with_suffix(".rs").is_file() or (target / "mod.rs").is_file()


def read_migration_ids() -> set[str]:
    if not SHARED_RULES_DOC.is_file():
        fail(
            "docs/SHARED-RULES.md is missing; SHARED_RULE_PENDING migration ids "
            "are validated against its section 3 migration list"
        )
    return set(re.findall(r"P[012]-\d+", SHARED_RULES_DOC.read_text(encoding="utf-8")))


def parse_manifest() -> tuple[list[dict[str, object]], list[str]]:
    if not MANIFEST.is_file():
        fail(f"manifest missing: {MANIFEST.relative_to(ROOT)}")
    if not APP_SOURCE.is_dir():
        fail(f"app source root missing: {APP_SOURCE.relative_to(ROOT)}")
    entries: list[dict[str, object]] = []
    errors: list[str] = []
    seen: dict[str, int] = {}
    for lineno, raw in enumerate(MANIFEST.read_text(encoding="utf-8").splitlines(), 1):
        line = raw.rstrip("\r")
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        cells = [cell.strip() for cell in line.split("\t")]
        if len(cells) != 4:
            errors.append(
                f"{MANIFEST.relative_to(ROOT)}:{lineno}: expected 4 tab-separated columns "
                f"(path, owner, rust_module_or_ffi, reason/test), got {len(cells)}"
            )
            continue
        path, owner, refs, reason = cells
        if not path:
            errors.append(f"{MANIFEST.relative_to(ROOT)}:{lineno}: empty path")
            continue
        if "\\" in path or path.startswith("./") or ".." in path.split("/"):
            errors.append(f"{MANIFEST.relative_to(ROOT)}:{lineno}: path must be repo-relative POSIX: {path!r}")
            continue
        if path in seen:
            errors.append(
                f"{path}: duplicated in manifest at lines {seen[path]} and {lineno}"
            )
            continue
        seen[path] = lineno
        entries.append(
            {"line": lineno, "path": path, "owner": owner, "refs": refs, "reason": reason}
        )
    return entries, errors


def validate(strict_duplicates: bool = False) -> tuple[list[str], list[str], dict[str, object]]:
    entries, errors = parse_manifest()
    warnings: list[str] = []
    audit_files = collect_audit_files()
    top_level, interfaces = parse_bindings()
    migration_ids = read_migration_ids()

    registered = {str(entry["path"]) for entry in entries}
    actual = set(audit_files)

    unregistered = sorted(actual - registered)
    if unregistered:
        errors.append(
            f"{len(unregistered)} unregistered production .kt file(s) under audit roots; "
            "classify each in scripts/shared-rule-ownership.tsv first:\n      "
            + "\n      ".join(unregistered)
        )
    stale = sorted(registered - actual)
    for path in stale:
        errors.append(f"{path}: registered in manifest but file does not exist (stale row)")

    pending_paths: list[str] = []
    owners_count = {owner: 0 for owner in OWNERS}
    rust_modules: set[str] = set()
    rust_ffi: set[str] = set()
    rust_files = 0
    relocation_marked: list[str] = []
    relocation_justified = 0
    relocation_pending = 0

    for entry in entries:
        path = str(entry["path"])
        owner = str(entry["owner"])
        refs = str(entry["refs"])
        reason = str(entry["reason"])
        line = int(entry["line"])
        where = f"{MANIFEST.relative_to(ROOT)}:{line}"

        if owner not in OWNERS:
            errors.append(
                f"{path}: unknown owner {owner!r} (allowed: {', '.join(OWNERS)}) [{where}]"
            )
            continue
        owners_count[owner] += 1
        if not reason or reason == "-":
            errors.append(f"{path}: reason/test column must not be empty [{where}]")
            continue
        if not refs:
            errors.append(f"{path}: rust_module_or_ffi column must not be empty (use '-' when not applicable) [{where}]")
            continue
        if not path.startswith(APP_PREFIX):
            errors.append(f"{path}: path must live under {APP_PREFIX} [{where}]")
            continue
        relative = path[len(APP_PREFIX):]
        if not any(relative.startswith(root + "/") for root in AUDIT_ROOTS) or not path.endswith(".kt"):
            errors.append(
                f"{path}: path must be a .kt under one of the audit roots ({', '.join(AUDIT_ROOTS)}) [{where}]"
            )
            continue
        file_path = audit_files.get(path)
        if file_path is None:
            continue
        text = file_path.read_text(encoding="utf-8")
        marked = bool(RELOCATION_RE.search(text))

        if owner == "KEEP_PLATFORM":
            match = re.match(r"^([a-z-]+)(?::|\s|$)", reason)
            if match is None or match.group(1) not in KEEP_PLATFORM_REASONS:
                errors.append(
                    f"{path}: KEEP_PLATFORM reason must start with one of "
                    f"{', '.join(KEEP_PLATFORM_REASONS)} followed by ':' "
                    f"(got {reason.split(':')[0][:60]!r}) [{where}]"
                )
        elif owner == "SHARED_RULE_PENDING":
            pending_paths.append(path)
            match = PENDING_ID_RE.match(reason)
            if match is None:
                errors.append(
                    f"{path}: SHARED_RULE_PENDING reason must start with a migration id "
                    f"from docs/SHARED-RULES.md section 3 (e.g. 'P0-2: ...') [{where}]"
                )
            elif match.group(1) not in migration_ids:
                errors.append(
                    f"{path}: migration id {match.group(1)} is not in docs/SHARED-RULES.md "
                    f"[{where}]"
                )
        elif owner == "RUST_WRAPPER":
            rust_files += 1
            if "com.simplechat.core" not in text:
                errors.append(
                    f"{path}: RUST_WRAPPER must reference com.simplechat.core "
                    "(import or qualified use) [{where}]"
                )
            if refs.count("|") != 1:
                errors.append(
                    f"{path}: RUST_WRAPPER rust_module_or_ffi must be "
                    "'<module>[, <module>...] | <FFI>[, <FFI>...]' [{where}]"
                )
            else:
                module_part, ffi_part = (part.strip() for part in refs.split("|", 1))
                modules = [item.strip() for item in module_part.split(",") if item.strip()]
                ffi_names = [item.strip() for item in ffi_part.split(",") if item.strip()]
                if not modules:
                    errors.append(f"{path}: RUST_WRAPPER must list at least one Rust module [{where}]")
                if not ffi_names:
                    errors.append(f"{path}: RUST_WRAPPER must list at least one FFI name [{where}]")
                for module in modules:
                    rust_modules.add(module)
                    if not MODULE_RE.match(module):
                        errors.append(
                            f"{path}: malformed Rust module path {module!r} "
                            "(use crate::module::submodule) [{where}]"
                        )
                    elif not rust_module_exists(module):
                        errors.append(
                            f"{path}: Rust module {module!r} not found under crates/ "
                            "(expected crates/<crate>/src/<path>.rs or <path>/mod.rs) [{where}]"
                        )
                for ffi in ffi_names:
                    rust_ffi.add(ffi)
                    if "." in ffi:
                        type_name, _, method = ffi.partition(".")
                        if type_name not in interfaces or method not in interfaces[type_name]:
                            errors.append(
                                f"{path}: FFI method {ffi!r} not found in generated Kotlin bindings "
                                f"(expected generated interface {type_name}Interface with method {method!r}) [{where}]"
                            )
                    elif ffi not in top_level:
                        errors.append(
                            f"{path}: FFI {ffi!r} not found in generated Kotlin bindings "
                            f"({BINDING.relative_to(ROOT).as_posix()}) [{where}]"
                        )

        if marked:
            relocation_marked.append(path)
            if owner == "SHARED_RULE_PENDING":
                relocation_pending += 1
            elif owner in ("UI_STATE", "KEEP_PLATFORM"):
                if RELOCATION_TOKEN in reason:
                    relocation_justified += 1
                else:
                    errors.append(
                        f"{path}: contains a Rust relocation marker (formerly/原 Rust) but is "
                        f"{owner}; add a '{RELOCATION_TOKEN}:' justification to the reason column "
                        "or track it as SHARED_RULE_PENDING with a migration id "
                        "(docs/SHARED-RULES.md section 5.3)"
                    )
            elif owner == "RUST_WRAPPER":
                errors.append(
                    f"{path}: RUST_WRAPPER claims the rules live in Rust, but the file carries a "
                    "Rust relocation marker (formerly/原 Rust); either delete the ported Kotlin "
                    "code and marker, or classify it UI_STATE/KEEP_PLATFORM with a "
                    f"'{RELOCATION_TOKEN}:' reason, or SHARED_RULE_PENDING"
                )

    # --- SHARED_RULE_PENDING baseline (frozen allowlist + shrink-only budget) ---
    pending_set = set(pending_paths)
    growth = sorted(pending_set - PENDING_BASELINE)
    if growth:
        errors.append(
            f"{len(growth)} SHARED_RULE_PENDING entr{'y is' if len(growth) == 1 else 'ies are'} "
            "not in the frozen PENDING_BASELINE (the baseline is shrink-only; adding PENDING "
            "requires an explicit lead edit of both PENDING_BASELINE and PENDING_BUDGET with a "
            "migration id from docs/SHARED-RULES.md):\n      " + "\n      ".join(growth)
        )
    if len(pending_paths) > PENDING_BUDGET:
        errors.append(
            f"SHARED_RULE_PENDING count {len(pending_paths)} exceeds PENDING_BUDGET = "
            f"{PENDING_BUDGET}; pending work must not grow (migrate or reclassify)"
        )
    stale_baseline = sorted(PENDING_BASELINE - pending_set)
    if stale_baseline:
        warnings.append(
            f"[baseline] {len(stale_baseline)} path(s) in PENDING_BASELINE are no longer "
            "SHARED_RULE_PENDING; run 'python scripts/check_shared_rule_ownership.py "
            "--update-baseline' to shrink the ratchet:\n      " + "\n      ".join(stale_baseline)
        )
    if len(pending_paths) < PENDING_BUDGET:
        warnings.append(
            f"[baseline] PENDING count {len(pending_paths)} is below PENDING_BUDGET = "
            f"{PENDING_BUDGET}; run --update-baseline to tighten it (default runs never expand it)"
        )

    # --- double implementation probes ---
    kotlin_sources: list[tuple[str, str]] = []
    for path in sorted((ROOT / "app" / "src" / "main" / "java").rglob("*.kt")):
        kotlin_sources.append(
            (path.relative_to(ROOT).as_posix(), strip_comments(path.read_text(encoding="utf-8")))
        )
    rust_sources: list[tuple[str, str]] = []
    for directory in RUST_PROBE_DIRS:
        if not directory.is_dir():
            continue
        for path in sorted(directory.rglob("*.rs")):
            if path.name.endswith("_tests.rs") or path.name == "tests.rs":
                continue
            rust_sources.append(
                (path.relative_to(ROOT).as_posix(), strip_comments(path.read_text(encoding="utf-8")))
            )
    probe_status: list[str] = []
    duplicate_warnings: list[str] = []
    duplicate_hits = 0
    for probe in DUPLICATE_PROBES:
        rust_pattern = re.compile(probe["rust"])
        kotlin_pattern = re.compile(probe["kotlin"])
        rust_hits = [
            f"{name}:{content.count(chr(10), 0, match.start()) + 1}"
            for name, content in rust_sources
            for match in [rust_pattern.search(content)]
            if match is not None
        ]
        kotlin_hits = []
        for name, content in kotlin_sources:
            for match in kotlin_pattern.finditer(content):
                kotlin_hits.append((name, content.count("\n", 0, match.start()) + 1))
        if not rust_hits:
            probe_status.append(f"{probe['id']}: dormant (Rust production source does not own it yet)")
            continue
        if not kotlin_hits:
            probe_status.append(f"{probe['id']}: clear (Rust owns it; no Kotlin leftover)")
            continue
        shown = ", ".join(f"{name}:{line}" for name, line in kotlin_hits[:6])
        if len(kotlin_hits) > 6:
            shown += f", ... (+{len(kotlin_hits) - 6} more)"
        message = (
            f"[dual-implementation] {probe['id']}: Rust production already owns the rule "
            f"({', '.join(rust_hits[:3])}), but Kotlin production still defines/uses it "
            f"({shown}) — {probe['note']}"
        )
        probe_status.append(f"{probe['id']}: DUPLICATE ({len(kotlin_hits)} Kotlin hit(s))")
        duplicate_hits += 1
        if strict_duplicates:
            errors.append(message)
        else:
            duplicate_warnings.append(message)
    warnings = duplicate_warnings + warnings

    stats: dict[str, object] = {
        "total": len(entries),
        "owners": owners_count,
        "rust_files": rust_files,
        "rust_module_refs": len(rust_modules),
        "rust_ffi_refs": len(rust_ffi),
        "pending": len(pending_paths),
        "pending_paths": sorted(pending_paths),
        "budget": PENDING_BUDGET,
        "baseline": len(PENDING_BASELINE),
        "relocation_marked": len(relocation_marked),
        "relocation_justified": relocation_justified,
        "relocation_pending": relocation_pending,
        "duplicate_hits": duplicate_hits,
        "duplicate_warnings": len(duplicate_warnings),
        "probe_status": probe_status,
        "strict_duplicates": strict_duplicates,
    }
    return errors, warnings, stats


def summary_lines(stats: dict[str, object]) -> list[str]:
    owners = stats["owners"]
    lines = [
        f"manifest: {stats['total']} production .kt files under audit roots "
        f"({', '.join(AUDIT_ROOTS)})",
        "owners: "
        + ", ".join(f"{owner}={owners[owner]}" for owner in OWNERS),
        f"RUST_WRAPPER: {stats['rust_files']} files verified (com.simplechat.core reference + "
        f"{stats['rust_module_refs']} Rust module(s) exist under crates/ + "
        f"{stats['rust_ffi_refs']} FFI name(s) exist in {BINDING.relative_to(ROOT).as_posix()})",
        f"relocation review: {stats['relocation_marked']} file(s) carry a "
        "'formerly/原 Rust' marker -> "
        f"{stats['relocation_justified']} justified as UI_STATE/KEEP_PLATFORM "
        f"(rule-relocation), {stats['relocation_pending']} tracked as SHARED_RULE_PENDING",
        f"pending baseline: {stats['pending']} / {stats['budget']} "
        f"(frozen allowlist {stats['baseline']} path(s); shrink-only)",
        (
            f"double implementation: {stats['duplicate_hits']} duplicate(s) treated as "
            f"failures (--strict-duplicates); {len(DUPLICATE_PROBES)} exact probe(s) armed"
            if stats["strict_duplicates"]
            else f"double implementation: {stats['duplicate_hits']} warning(s); "
            f"{len(DUPLICATE_PROBES)} exact probe(s) armed"
        ),
    ]
    return lines


def report_failure(errors: list[str]) -> None:
    print(
        f"FAIL: shared-rule ownership check found {len(errors)} violation(s):",
        file=sys.stderr,
    )
    for error in errors:
        print(f"  - {error}", file=sys.stderr)


def update_baseline() -> int:
    global PENDING_BUDGET, PENDING_BASELINE

    errors, warnings, stats = validate(strict_duplicates=False)
    if errors:
        report_failure(errors)
        print(
            "refusing to update the PENDING baseline while the manifest has violations; "
            "fix them first (the baseline can only shrink)",
            file=sys.stderr,
        )
        return 1
    current = sorted(stats["pending_paths"])
    if PENDING_BASELINE == frozenset(current) and PENDING_BUDGET == len(current):
        print(
            f"PENDING baseline already tight: {len(current)} path(s), budget {PENDING_BUDGET}"
        )
        return 0
    source = SCRIPT.read_text(encoding="utf-8")
    updated, budget_subs = re.subn(
        r"^PENDING_BUDGET = \d+$",
        f"PENDING_BUDGET = {len(current)}",
        source,
        count=1,
        flags=re.MULTILINE,
    )
    block = (
        "PENDING_BASELINE = frozenset(\n"
        "    {\n"
        + "".join(f'        "{path}",\n' for path in current)
        + "    }\n"
        ")\n"
    )
    updated, baseline_subs = re.subn(
        r"PENDING_BASELINE = frozenset\(\n    \{\n.*?\n    \}\n\)\n",
        block,
        updated,
        count=1,
        flags=re.DOTALL,
    )
    if budget_subs != 1 or baseline_subs != 1:
        fail(
            "could not locate PENDING_BUDGET / PENDING_BASELINE constants in this script; "
            "refusing to write a partial baseline"
        )
    SCRIPT.write_text(updated, encoding="utf-8", newline="\n")
    removed = len(PENDING_BASELINE - set(current))
    print(
        f"PENDING baseline tightened: {len(current)} path(s) (budget {len(current)}), "
        f"removed {removed} path(s); added 0 (shrink-only)"
    )
    # Re-validate in memory with the tightened constants.
    PENDING_BUDGET = len(current)
    PENDING_BASELINE = frozenset(current)
    errors, warnings, stats = validate(strict_duplicates=False)
    if errors:
        report_failure(errors)
        return 1
    for warning in warnings:
        print(f"WARN {warning}")
    print("SHARED_RULE_OWNERSHIP_CHECKS_PASSED")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Guard file-level ownership of shared rules across the Kotlin -> Rust boundary."
    )
    parser.add_argument(
        "--verbose",
        action="store_true",
        help="list every SHARED_RULE_PENDING path and the status of each duplicate probe",
    )
    parser.add_argument(
        "--strict-duplicates",
        action="store_true",
        help="treat double-implementation warnings as failures (PR/CI gate)",
    )
    parser.add_argument(
        "--update-baseline",
        action="store_true",
        help="shrink PENDING_BASELINE/PENDING_BUDGET to the current PENDING set (never grows)",
    )
    args = parser.parse_args(argv)

    if args.update_baseline:
        return update_baseline()

    errors, warnings, stats = validate(strict_duplicates=args.strict_duplicates)
    for line in summary_lines(stats):
        print(line)
    for warning in warnings:
        print(f"WARN {warning}")
    if args.verbose:
        print(f"PENDING paths ({stats['pending']}):")
        for path in stats["pending_paths"]:
            print(f"  {path}")
        print("duplicate probes:")
        for status in stats["probe_status"]:
            print(f"  {status}")
    if errors:
        report_failure(errors)
        return 1
    print("SHARED_RULE_OWNERSHIP_CHECKS_PASSED")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
