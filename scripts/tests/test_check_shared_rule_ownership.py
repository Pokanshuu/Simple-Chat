#!/usr/bin/env python3
"""Regression tests for scripts/check_shared_rule_ownership.py.

Zero third-party dependencies. Each test builds a tiny fixture repository in a
temporary directory, copies the real checker into it (with its PENDING
baseline rewritten to the fixture's two pending files) and runs it as a
subprocess, so both the CLI and the failure paths are exercised end to end.

Run:
    python scripts/tests/test_check_shared_rule_ownership.py
    python -m unittest discover -s scripts/tests -p "test_*.py"
"""

from __future__ import annotations

import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REAL_ROOT = Path(__file__).resolve().parents[2]
REAL_SCRIPT = REAL_ROOT / "scripts" / "check_shared_rule_ownership.py"
APP_PREFIX = "app/src/main/java/com/simplechat/app/"
BINDING_REL = "bindings/kotlin/com/simplechat/core/chat_core_ffi.kt"

FIXTURE_BINDING = """package com.simplechat.core

fun `fooPlan`(`requestJson`: kotlin.String): kotlin.String? {
    return null
}

fun `barPlan`(`requestJson`: kotlin.String): kotlin.String? {
    return null
}

public interface SettingsCoreInterface {
    fun `decode`(`payloadJson`: kotlin.String): kotlin.String
    fun `plan`(`command`: kotlin.String): kotlin.String
    companion object
}
"""

FIXTURE_SHARED_RULES = """# Shared rules (fixture)

## 3. 违规清单

**P0-2 自有备份格式**
**P1-1 工具/请求路由组合**
**P2-10 新建会话默认标题**

## 4. 近期新代码专项
"""

WRAPPER = """package com.simplechat.app.data

import com.simplechat.core.fooPlan

internal fun wrapperPlan(request: String): String? = fooPlan(request)
"""

WRAPPER_OBJ = """package com.simplechat.app.data

import com.simplechat.core.SettingsCore

internal val settingsCore = SettingsCore(null)

internal fun decodeSettings(payload: String): String = settingsCore.decode(payload)
"""

PLATFORM = """package com.simplechat.app.data

internal fun platformThing(): Int = 1
"""

MARKED = """package com.simplechat.app.data

/**
 * Pure Kotlin UI state ported from the former Rust chat_ui module.
 */
internal fun markedThing(): Int = 1
"""

PENDING_ONE = """package com.simplechat.app.data

internal fun pendingOne(): Int = 1
"""

PENDING_TWO = """package com.simplechat.app.data

internal fun pendingTwo(): Int = 1
"""

TITLE_WITH_AUTO_TITLES = """package com.simplechat.app.data

internal val AUTO_TITLES = setOf("x")
"""

RUST_TITLE = """// The rule really lives here.
pub fn is_auto_title(title: &str) -> bool {
    false
}
"""


def row(path: str, owner: str, refs: str, reason: str) -> str:
    return "\t".join([APP_PREFIX + path, owner, refs, reason])


BASE_ROWS = [
    row(
        "data/Wrapper.kt",
        "RUST_WRAPPER",
        "chat_runtime::p13_content::foo | fooPlan",
        "RUST 规则薄适配：fixture plan；无 Kotlin 规则 fallback；test: FixtureTest",
    ),
    row(
        "data/WrapperObj.kt",
        "RUST_WRAPPER",
        "chat_runtime::p13_content::foo | SettingsCore.decode",
        "RUST 规则薄适配：fixture object method；test: FixtureTest",
    ),
    row(
        "data/Platform.kt",
        "KEEP_PLATFORM",
        "-",
        "compose-layout: fixture 平台内容；test: 无",
    ),
    row(
        "data/Marked.kt",
        "UI_STATE",
        "-",
        "UI 状态/编排：fixture 回迁状态；rule-relocation: 原 Rust chat_ui 回迁，留平台；test: 无",
    ),
    row(
        "data/PendingOne.kt",
        "SHARED_RULE_PENDING",
        "-",
        "P0-2: fixture 待迁规则一；基线内；test: 无",
    ),
    row(
        "data/PendingTwo.kt",
        "SHARED_RULE_PENDING",
        "-",
        "P1-1: fixture 待迁规则二；基线内；test: 无",
    ),
]

BASE_FILES = {
    "data/Wrapper.kt": WRAPPER,
    "data/WrapperObj.kt": WRAPPER_OBJ,
    "data/Platform.kt": PLATFORM,
    "data/Marked.kt": MARKED,
    "data/PendingOne.kt": PENDING_ONE,
    "data/PendingTwo.kt": PENDING_TWO,
    "crates/chat-runtime/src/p13_content/foo.rs": "pub fn plan() {}\n",
    "crates/chat-core/src/lib.rs": "\n",
    BINDING_REL: FIXTURE_BINDING,
    "docs/SHARED-RULES.md": FIXTURE_SHARED_RULES,
}


class OwnershipGuardTest(unittest.TestCase):
    maxDiff = None

    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory(prefix="ownership-guard-")
        self.root = Path(self._tmp.name)
        self.script = self.root / "scripts" / "check_shared_rule_ownership.py"
        self.manifest = self.root / "scripts" / "shared-rule-ownership.tsv"
        self.script.parent.mkdir(parents=True)
        self.rows = list(BASE_ROWS)
        self.files = dict(BASE_FILES)
        self._install()

    def tearDown(self) -> None:
        self._tmp.cleanup()

    # -- fixture plumbing -------------------------------------------------
    def _install(self) -> None:
        """(Re)write all fixture files and the copied checker."""
        for relative, content in self.files.items():
            if not relative.startswith(("app/", "crates/", "bindings/", "docs/", "scripts/")):
                relative = APP_PREFIX + relative
            target = self.root / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(content, encoding="utf-8", newline="\n")
        # The checker requires every audit root to exist, even when it is empty.
        for root_name in ("data", "net", "ui/chat", "ui/history", "ui/settings"):
            (self.root / APP_PREFIX / root_name).mkdir(parents=True, exist_ok=True)
        self.manifest.write_text(
            "# fixture ownership manifest\n" + "\n".join(self.rows) + "\n",
            encoding="utf-8",
            newline="\n",
        )
        source = REAL_SCRIPT.read_text(encoding="utf-8")
        source, budget_subs = re.subn(
            r"^PENDING_BUDGET = \d+$",
            "PENDING_BUDGET = 2",
            source,
            count=1,
            flags=re.MULTILINE,
        )
        baseline = (
            "PENDING_BASELINE = frozenset(\n"
            "    {\n"
            f'        "{APP_PREFIX}data/PendingOne.kt",\n'
            f'        "{APP_PREFIX}data/PendingTwo.kt",\n'
            "    }\n"
            ")\n"
        )
        source, baseline_subs = re.subn(
            # The real checker may have an empty baseline (PENDING 0):
            # `frozenset(\n    {\n    }\n)`. The optional group keeps the
            # fixture substitution working for both empty and non-empty
            # allowlists.
            r"PENDING_BASELINE = frozenset\(\n    \{\n(?:.*?\n)?    \}\n\)\n",
            baseline,
            source,
            count=1,
            flags=re.DOTALL,
        )
        if budget_subs != 1 or baseline_subs != 1:
            raise AssertionError("real checker no longer has the expected PENDING constants")
        self.script.write_text(source, encoding="utf-8", newline="\n")

    def rewrite(self) -> None:
        """Rewrite manifest/script only; files already written by the test."""
        self.manifest.write_text(
            "# fixture ownership manifest\n" + "\n".join(self.rows) + "\n",
            encoding="utf-8",
            newline="\n",
        )

    def run_checker(self, *args: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            [sys.executable, str(self.script), *args],
            cwd=self.root,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )

    def replace_row(self, path: str, owner: str, refs: str, reason: str) -> None:
        full = APP_PREFIX + path
        self.rows = [
            row(path, owner, refs, reason) if line.startswith(full + "\t") else line
            for line in self.rows
        ]
        self.rewrite()

    def add_file(self, path: str, content: str) -> None:
        target = self.root / APP_PREFIX / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8", newline="\n")
        self.files[APP_PREFIX + path] = content

    def remove_file(self, path: str) -> None:
        (self.root / APP_PREFIX / path).unlink()
        self.files.pop(APP_PREFIX + path, None)

    def add_rust_file(self, relative: str, content: str) -> None:
        target = self.root / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8", newline="\n")

    # -- positive / structural cases --------------------------------------
    def test_valid_fixture_passes(self) -> None:
        result = self.run_checker()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("SHARED_RULE_OWNERSHIP_CHECKS_PASSED", result.stdout)
        self.assertIn("RUST_WRAPPER=2", result.stdout)
        self.assertIn("SHARED_RULE_PENDING=2", result.stdout)
        self.assertIn("pending baseline: 2 / 2", result.stdout)
        self.assertNotIn("FAIL", result.stderr)

    def test_verbose_lists_pending_and_probes(self) -> None:
        result = self.run_checker("--verbose")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("PENDING paths (2):", result.stdout)
        self.assertIn("data/PendingOne.kt", result.stdout)
        self.assertIn("AUTO_TITLES: dormant", result.stdout)

    def test_unregistered_file_fails(self) -> None:
        self.add_file("data/NewThing.kt", "package com.simplechat.app.data\n\ninternal fun brandNew(): Int = 1\n")
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("unregistered production .kt file", result.stderr)
        self.assertIn("data/NewThing.kt", result.stderr)

    def test_stale_manifest_row_fails(self) -> None:
        self.remove_file("data/Platform.kt")
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("stale row", result.stderr)
        self.assertIn("data/Platform.kt", result.stderr)

    def test_duplicate_manifest_row_fails(self) -> None:
        self.rows.append(self.rows[0])
        self.rewrite()
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("duplicated in manifest", result.stderr)

    def test_unknown_owner_fails(self) -> None:
        self.replace_row("data/Platform.kt", "MIGRATE", "-", "compose-layout: x")
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("unknown owner", result.stderr)

    # -- RUST_WRAPPER verification ----------------------------------------
    def test_rust_wrapper_requires_core_reference(self) -> None:
        self.files[APP_PREFIX + "data/Wrapper.kt"] = (
            "package com.simplechat.app.data\n\ninternal fun wrapperPlan(x: String): String? = null\n"
        )
        self._install()
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("must reference com.simplechat.core", result.stderr)
        self.assertIn("data/Wrapper.kt", result.stderr)

    def test_rust_wrapper_requires_existing_module(self) -> None:
        self.replace_row(
            "data/Wrapper.kt",
            "RUST_WRAPPER",
            "chat_runtime::p13_content::missing | fooPlan",
            "RUST 规则薄适配：fixture；test: FixtureTest",
        )
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("not found under crates/", result.stderr)
        self.assertIn("p13_content::missing", result.stderr)

    def test_rust_wrapper_rejects_malformed_module(self) -> None:
        self.replace_row(
            "data/Wrapper.kt",
            "RUST_WRAPPER",
            "chat_runtime::p13_content::foo:: | fooPlan",
            "RUST 规则薄适配：fixture；test: FixtureTest",
        )
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("malformed Rust module path", result.stderr)

    def test_rust_wrapper_requires_ffi_in_bindings(self) -> None:
        self.replace_row(
            "data/Wrapper.kt",
            "RUST_WRAPPER",
            "chat_runtime::p13_content::foo | missingPlan",
            "RUST 规则薄适配：fixture；test: FixtureTest",
        )
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("FFI 'missingPlan' not found", result.stderr)

    def test_rust_wrapper_checks_object_methods(self) -> None:
        self.replace_row(
            "data/WrapperObj.kt",
            "RUST_WRAPPER",
            "chat_runtime::p13_content::foo | SettingsCore.missing",
            "RUST 规则薄适配：fixture；test: FixtureTest",
        )
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("FFI method 'SettingsCore.missing' not found", result.stderr)

    def test_rust_wrapper_requires_module_and_ffi_columns(self) -> None:
        self.replace_row(
            "data/Wrapper.kt",
            "RUST_WRAPPER",
            "chat_runtime::p13_content::foo",
            "RUST 规则薄适配：fixture；test: FixtureTest",
        )
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("must be '<module>[, <module>...] | <FFI>[, <FFI>...]'", result.stderr)

    # -- KEEP_PLATFORM / PENDING enums ------------------------------------
    def test_keep_platform_reason_enum(self) -> None:
        self.replace_row("data/Platform.kt", "KEEP_PLATFORM", "-", "because-ui: 理由不在枚举内")
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("KEEP_PLATFORM reason must start with one of", result.stderr)

    def test_pending_requires_valid_migration_id(self) -> None:
        self.replace_row(
            "data/PendingOne.kt",
            "SHARED_RULE_PENDING",
            "-",
            "P0-9: 迁移清单里不存在的条目",
        )
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("P0-9 is not in docs/SHARED-RULES.md", result.stderr)

    def test_pending_requires_id_prefix(self) -> None:
        self.replace_row(
            "data/PendingOne.kt",
            "SHARED_RULE_PENDING",
            "-",
            "以后再说：没有迁移编号",
        )
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("must start with a migration id", result.stderr)

    # -- PENDING ratchet ---------------------------------------------------
    def test_new_pending_file_is_rejected_even_when_count_fits(self) -> None:
        self.add_file("data/PendingThree.kt", "package com.simplechat.app.data\n\ninternal fun three(): Int = 3\n")
        self.rows.append(
            row(
                "data/PendingThree.kt",
                "SHARED_RULE_PENDING",
                "-",
                "P2-10: fixture 新待迁；基线内；test: 无",
            )
        )
        self.rewrite()
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("PENDING_BUDGET", result.stderr)
        self.assertIn("not in the frozen PENDING_BASELINE", result.stderr)
        self.assertIn("data/PendingThree.kt", result.stderr)

    def test_swap_pending_file_is_rejected(self) -> None:
        # Same count as the budget, but PendingTwo was replaced by a new path.
        self.remove_file("data/PendingTwo.kt")
        self.add_file("data/PendingThree.kt", "package com.simplechat.app.data\n\ninternal fun three(): Int = 3\n")
        self.rows = [line for line in self.rows if "data/PendingTwo.kt" not in line]
        self.rows.append(
            row("data/PendingThree.kt", "SHARED_RULE_PENDING", "-", "P1-1: fixture 替换；test: 无")
        )
        self.rewrite()
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("not in the frozen PENDING_BASELINE", result.stderr)
        self.assertIn("data/PendingThree.kt", result.stderr)

    def test_update_baseline_shrinks_only(self) -> None:
        # PendingTwo migrated: delete the file and its row.
        self.remove_file("data/PendingTwo.kt")
        self.rows = [line for line in self.rows if "data/PendingTwo.kt" not in line]
        self.rewrite()
        stale = self.run_checker()
        self.assertEqual(stale.returncode, 0, stale.stderr)
        self.assertIn("no longer SHARED_RULE_PENDING", stale.stdout)
        updated = self.run_checker("--update-baseline")
        self.assertEqual(updated.returncode, 0, updated.stderr)
        self.assertIn("PENDING baseline tightened: 1 path(s)", updated.stdout)
        self.assertIn("removed 1 path(s); added 0", updated.stdout)
        script_text = self.script.read_text(encoding="utf-8")
        self.assertIn("PENDING_BUDGET = 1", script_text)
        self.assertNotIn("data/PendingTwo.kt", script_text)
        again = self.run_checker()
        self.assertEqual(again.returncode, 0, again.stderr)
        self.assertIn("pending baseline: 1 / 1", again.stdout)
        tight = self.run_checker("--update-baseline")
        self.assertEqual(tight.returncode, 0, tight.stderr)
        self.assertIn("already tight", tight.stdout)

    def test_update_baseline_refuses_growth(self) -> None:
        self.add_file("data/PendingThree.kt", "package com.simplechat.app.data\n\ninternal fun three(): Int = 3\n")
        self.rows.append(
            row("data/PendingThree.kt", "SHARED_RULE_PENDING", "-", "P2-10: fixture 新待迁；test: 无")
        )
        self.rewrite()
        original = self.script.read_text(encoding="utf-8")
        result = self.run_checker("--update-baseline")
        self.assertEqual(result.returncode, 1)
        self.assertIn("refusing to update", result.stderr)
        self.assertEqual(self.script.read_text(encoding="utf-8"), original)
        self.assertIn("PENDING_BUDGET = 2", original)

    def test_update_baseline_refuses_while_manifest_is_broken(self) -> None:
        self.rows = [line for line in self.rows if "data/PendingTwo.kt" not in line]
        self.add_file("data/Unregistered.kt", "package com.simplechat.app.data\n\ninternal fun u(): Int = 0\n")
        self.rewrite()
        original = self.script.read_text(encoding="utf-8")
        result = self.run_checker("--update-baseline")
        self.assertEqual(result.returncode, 1)
        self.assertIn("unregistered production .kt file", result.stderr)
        self.assertEqual(self.script.read_text(encoding="utf-8"), original)

    # -- relocation review -------------------------------------------------
    def test_relocation_marker_needs_rule_relocation_reason(self) -> None:
        self.files[APP_PREFIX + "data/Platform.kt"] = PLATFORM.replace(
            "internal fun platformThing", "// Ported from the former Rust chat_ui module.\ninternal fun platformThing"
        )
        self._install()
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("Rust relocation marker", result.stderr)
        self.assertIn("rule-relocation", result.stderr)
        self.assertIn("data/Platform.kt", result.stderr)

    def test_relocation_marker_allowed_with_reason_token(self) -> None:
        self.files[APP_PREFIX + "data/Platform.kt"] = PLATFORM.replace(
            "internal fun platformThing", "// 原 Rust 状态机迁回 Kotlin。\ninternal fun platformThing"
        )
        self._install()
        self.replace_row(
            "data/Platform.kt",
            "KEEP_PLATFORM",
            "-",
            "compose-layout: fixture 平台内容；rule-relocation: 原 Rust 状态机回迁，留平台；test: 无",
        )
        result = self.run_checker()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("justified as UI_STATE/KEEP_PLATFORM", result.stdout)

    def test_relocation_marker_on_rust_wrapper_fails(self) -> None:
        self.files[APP_PREFIX + "data/Wrapper.kt"] = (
            "/** formerly Rust chat_ui helper; now delegates to Rust again. */\n" + WRAPPER
        )
        self._install()
        result = self.run_checker()
        self.assertEqual(result.returncode, 1)
        self.assertIn("RUST_WRAPPER claims the rules live in Rust", result.stderr)

    def test_relocation_marker_allowed_on_pending(self) -> None:
        self.files[APP_PREFIX + "data/PendingOne.kt"] = (
            "/** 原 Rust chat_ui 模块，待迁回。 */\n" + PENDING_ONE
        )
        self._install()
        result = self.run_checker()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("1 tracked as SHARED_RULE_PENDING", result.stdout)

    # -- double implementation probes --------------------------------------
    def test_duplicate_probe_warns_by_default_and_fails_when_strict(self) -> None:
        self.add_file("data/Title.kt", TITLE_WITH_AUTO_TITLES)
        self.rows.append(
            row(
                "data/Title.kt",
                "UI_STATE",
                "-",
                "UI 状态/编排：fixture 标题常量；不承载共享业务规则；test: 无",
            )
        )
        self.rewrite()
        self.add_rust_file("crates/chat-runtime/src/conversation_title.rs", RUST_TITLE)
        default = self.run_checker()
        self.assertEqual(default.returncode, 0, default.stderr)
        self.assertIn("WARN [dual-implementation] AUTO_TITLES", default.stdout)
        self.assertIn("data/Title.kt", default.stdout)
        strict = self.run_checker("--strict-duplicates")
        self.assertEqual(strict.returncode, 1)
        self.assertIn("[dual-implementation] AUTO_TITLES", strict.stderr)
        self.assertIn("FAIL: shared-rule ownership check found", strict.stderr)

    def test_duplicate_probe_is_dormant_without_rust_owner(self) -> None:
        self.add_file("data/Title.kt", TITLE_WITH_AUTO_TITLES)
        self.rows.append(
            row(
                "data/Title.kt",
                "UI_STATE",
                "-",
                "UI 状态/编排：fixture 标题常量；不承载共享业务规则；test: 无",
            )
        )
        self.rewrite()
        # No conversation_title.rs with `pub fn is_auto_title` in this fixture.
        result = self.run_checker("--strict-duplicates")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertNotIn("dual-implementation", result.stdout)

    def test_duplicate_probe_ignores_comments_on_both_sides(self) -> None:
        self.add_file(
            "data/Title.kt",
            "package com.simplechat.app.data\n\n// AUTO_TITLES was removed; this comment must not fire.\nval note = 1\n",
        )
        self.rows.append(
            row("data/Title.kt", "UI_STATE", "-", "UI 状态/编排：注释-only fixture；test: 无")
        )
        self.rewrite()
        self.add_rust_file(
            "crates/chat-runtime/src/conversation_title.rs",
            "// pub fn is_auto_title would be here, but only in a comment.\n",
        )
        result = self.run_checker("--strict-duplicates")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertNotIn("dual-implementation", result.stdout)


if __name__ == "__main__":
    unittest.main(verbosity=2)
