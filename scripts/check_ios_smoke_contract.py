#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Zero-dependency iOS docs / Swift smoke contract check (no Mac required).

What it verifies
================
1. ``bindings/swift/ChatCoreFFI.swift`` (the generated, read-only binding) is
   parsed for the public UniFFI surface:
     * top-level Swift functions exported by the core (FfiConverter* and
       uniffi* codegen helpers excluded),
     * UniFFI objects (``open class``) and their protocol methods,
     * records (``public struct`` minus FfiConverter structs), enums and
       ``Swift.Error`` enums.
2. ``docs/IOS-PORT-PLAN.md`` contains machine-checked inventories:
     * ``ios-ffi-inventory``  -- every top-level export exactly once, grouped
       by domain; each group heading carries its expected count.
     * ``ios-ffi-objects``    -- every UniFFI object and exactly its methods.
     * ``ios-ffi-types``      -- records / enums / errors.
3. ``docs/IOS.md``, ``docs/IOS-PORT-PLAN.md`` and
   ``ios/SwiftUISmoke/README.md`` carry an ``ios-ffi-summary`` marker whose
   counts match the parsed binding.
4. Every name in an ``ios-ffi-refs`` HTML comment (any of the three docs)
   exists in the binding (top-level function, object, type, or
   ``Object.method``) and is actually mentioned in that document.  Markers are
   intentional: this script does not regex-scan prose because the docs also
   name Kotlin / Compose symbols that are *not* Swift FFI.
5. ``ios/SwiftUISmoke/ChatCoreSmokeView.swift``:
     * its ``ios-smoke-contract`` marker lists top-level functions that all
       exist and are actually called,
     * the required core smoke calls are all present, and
     * no other binding top-level function is called without being declared.

Exit code 0 prints ``IOS_SMOKE_CONTRACT_PASS``; any failure prints
``IOS_SMOKE_CONTRACT_FAIL`` plus one line per problem and exits 1.

Usage (from the repo root, any OS with Python 3.8+):
    python scripts/check_ios_smoke_contract.py
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BINDING = ROOT / "bindings" / "swift" / "ChatCoreFFI.swift"
PORT_PLAN = ROOT / "docs" / "IOS-PORT-PLAN.md"
IOS_DOC = ROOT / "docs" / "IOS.md"
SMOKE = ROOT / "ios" / "SwiftUISmoke" / "ChatCoreSmokeView.swift"
SMOKE_README = ROOT / "ios" / "SwiftUISmoke" / "README.md"

SUMMARY_DOCS = (IOS_DOC, PORT_PLAN, SMOKE_README)
REF_DOCS = (IOS_DOC, PORT_PLAN, SMOKE_README)

# The smoke must cover these core areas. Extra declared calls are allowed.
REQUIRED_SMOKE_APIS = (
    "parseModelListing",
    "contextStatsPlan",
    "resolveModelInfo",
    "deepseekShareId",
    "toolDefinitionsPlan",
    "toolPolicyPlan",
    "toolContractPlan",
    "promptPlan",
)

SUMMARY_KEYS = (
    "top-level",
    "objects",
    "object-methods",
    "records",
    "enums",
    "error-enums",
)

ERRORS = []
INFOS = []


def fail(message: str) -> None:
    ERRORS.append(message)


def read(path: Path) -> str:
    try:
        return path.read_text(encoding="utf-8")
    except OSError as error:
        fail("cannot read {}: {}".format(path.relative_to(ROOT), error))
        return ""


def block(text: str, tag: str):
    """Return all fenced blocks whose info string is exactly ``tag``."""
    pattern = re.compile(
        r"^```" + re.escape(tag) + r"[ \t]*\r?\n(.*?)^```[ \t]*$",
        re.MULTILINE | re.DOTALL,
    )
    return [match.group(1) for match in pattern.finditer(text)]


def one_block(text: str, tag: str, label: str):
    blocks = block(text, tag)
    if len(blocks) != 1:
        fail(
            "{}: expected exactly one ```{}``` block, found {}".format(
                label, tag, len(blocks)
            )
        )
        return None
    return blocks[0]


def parse_binding(text: str):
    public_funcs = re.findall(r"^public func ([A-Za-z0-9_]+)\(", text, re.MULTILINE)
    helpers = [
        name
        for name in public_funcs
        if name.startswith("FfiConverter") or name.startswith("uniffi")
    ]
    top_level = [name for name in public_funcs if name not in helpers]

    objects = re.findall(r"^open class ([A-Za-z0-9_]+)", text, re.MULTILINE)
    protocols = {}
    for match in re.finditer(
        r"^public protocol ([A-Za-z0-9_]+?)Protocol[^{]*\{(.*?)^\}",
        text,
        re.MULTILINE | re.DOTALL,
    ):
        name = match.group(1)
        protocols[name] = set(
            re.findall(r"^\s*func ([A-Za-z0-9_]+)\(", match.group(2), re.MULTILINE)
        )
    methods = {}
    for name in objects:
        if name not in protocols:
            fail("binding: open class {} has no {}Protocol".format(name, name))
            methods[name] = set()
        else:
            methods[name] = protocols[name]
    for name in protocols:
        if name not in objects:
            fail("binding: protocol {}Protocol has no open class".format(name))

    structs = re.findall(r"^public\s+struct ([A-Za-z0-9_]+)", text, re.MULTILINE)
    records = [name for name in structs if not name.startswith("FfiConverter")]
    enums = re.findall(r"^public\s+enum ([A-Za-z0-9_]+)", text, re.MULTILINE)
    error_enums = re.findall(
        r"^public\s+enum ([A-Za-z0-9_]+)\s*:\s*Swift\.Error", text, re.MULTILINE
    )
    plain_enums = [name for name in enums if name not in error_enums]

    counts = {
        "top-level": len(top_level),
        "objects": len(objects),
        "object-methods": sum(len(value) for value in methods.values()),
        "records": len(records),
        "enums": len(enums),
        "error-enums": len(error_enums),
    }
    return {
        "public_funcs": public_funcs,
        "helpers": helpers,
        "top_level": top_level,
        "objects": objects,
        "methods": methods,
        "records": records,
        "enums": enums,
        "plain_enums": plain_enums,
        "error_enums": error_enums,
        "counts": counts,
    }


def parse_summary(text: str, label: str, counts):
    markers = re.findall(
        r"<!--\s*ios-ffi-summary:\s*(.*?)\s*-->", text, re.DOTALL | re.IGNORECASE
    )
    if not markers:
        fail("{}: missing <!-- ios-ffi-summary: ... --> marker".format(label))
        return
    if len(markers) > 1:
        fail("{}: expected one ios-ffi-summary marker, found {}".format(label, len(markers)))
    for marker in markers:
        pairs = dict(re.findall(r"([a-z-]+)=(\d+)", marker))
        for key in SUMMARY_KEYS:
            if key not in pairs:
                fail("{}: ios-ffi-summary missing {}=".format(label, key))
            elif pairs[key] != str(counts[key]):
                fail(
                    "{}: ios-ffi-summary {}={} but binding has {}".format(
                        label, key, pairs[key], counts[key]
                    )
                )


def parse_sections(block_text: str, label: str):
    """Parse '# heading (count)' sections whose entries are identifiers."""
    sections = []
    current = None
    for raw in block_text.splitlines():
        line = raw.strip()
        if not line:
            continue
        if line.startswith("#"):
            heading = line.lstrip("#").strip()
            count_match = re.search(r"[（(](\d+)[）)]\s*$", heading)
            current = {
                "heading": heading,
                "expected": int(count_match.group(1)) if count_match else None,
                "names": [],
            }
            sections.append(current)
            continue
        name_match = re.match(r"^([A-Za-z_][A-Za-z0-9_]*)", line)
        if not name_match:
            fail("{}: cannot parse line: {!r}".format(label, raw))
            continue
        if current is None:
            fail("{}: entry {!r} appears before any group heading".format(label, line))
            continue
        current["names"].append(name_match.group(1))
    return sections


def check_inventory(plan_text: str, parsed_binding):
    label = "docs/IOS-PORT-PLAN.md ios-ffi-inventory"
    block_text = one_block(plan_text, "ios-ffi-inventory", label)
    if block_text is None:
        return
    sections = parse_sections(block_text, label)
    seen = []
    for section in sections:
        names = section["names"]
        if section["expected"] is not None and section["expected"] != len(names):
            fail(
                "{}: group {!r} heading says {} entries but lists {}".format(
                    label, section["heading"], section["expected"], len(names)
                )
            )
        seen.extend(names)
    duplicates = sorted({name for name in seen if seen.count(name) > 1})
    if duplicates:
        fail("{}: duplicate entries: {}".format(label, ", ".join(duplicates)))
    expected = set(parsed_binding["top_level"])
    seen_set = set(seen)
    missing = sorted(expected - seen_set)
    extra = sorted(seen_set - expected)
    if missing:
        fail("{}: missing exports: {}".format(label, ", ".join(missing)))
    if extra:
        fail("{}: names not exported by binding: {}".format(label, ", ".join(extra)))
    INFOS.append(
        "inventory: {} top-level exports in {} groups ({} listed)".format(
            len(expected), len(sections), len(seen)
        )
    )


def check_objects(plan_text: str, parsed_binding, counts):
    label = "docs/IOS-PORT-PLAN.md ios-ffi-objects"
    block_text = one_block(plan_text, "ios-ffi-objects", label)
    if block_text is None:
        return
    listed = {}
    for raw in block_text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        match = re.match(r"^([A-Za-z_][A-Za-z0-9_]*)\s*:\s*(.*)$", line)
        if not match:
            fail("{}: expected 'Object: method, method', got {!r}".format(label, line))
            continue
        name = match.group(1)
        if name in listed:
            fail("{}: duplicate object {}".format(label, name))
        listed[name] = {part.strip() for part in match.group(2).split(",") if part.strip()}
    expected_objects = set(parsed_binding["objects"])
    missing_objects = sorted(expected_objects - set(listed))
    extra_objects = sorted(set(listed) - expected_objects)
    if missing_objects:
        fail("{}: missing objects: {}".format(label, ", ".join(missing_objects)))
    if extra_objects:
        fail("{}: not a UniFFI object: {}".format(label, ", ".join(extra_objects)))
    for name in sorted(expected_objects & set(listed)):
        expected_methods = parsed_binding["methods"][name]
        listed_methods = listed[name]
        missing = sorted(expected_methods - listed_methods)
        extra = sorted(listed_methods - expected_methods)
        if missing:
            fail("{}: {} missing methods: {}".format(label, name, ", ".join(missing)))
        if extra:
            fail("{}: {} lists non-methods: {}".format(label, name, ", ".join(extra)))
    INFOS.append(
        "objects: {}/{} objects, {}/{} methods".format(
            len(expected_objects & set(listed)),
            len(expected_objects),
            sum(
                len(listed[name] & parsed_binding["methods"][name])
                for name in expected_objects & set(listed)
            ),
            counts["object-methods"],
        )
    )


def check_types(plan_text: str, parsed_binding, counts):
    label = "docs/IOS-PORT-PLAN.md ios-ffi-types"
    block_text = one_block(plan_text, "ios-ffi-types", label)
    if block_text is None:
        return
    sections = parse_sections(block_text, label)
    for section in sections:
        if section["expected"] is not None and section["expected"] != len(section["names"]):
            fail(
                "{}: group {!r} heading says {} entries but lists {}".format(
                    label, section["heading"], section["expected"], len(section["names"])
                )
            )
    expected_groups = {
        "records": set(parsed_binding["records"]),
        "enums": set(parsed_binding["plain_enums"]),
        "errors": set(parsed_binding["error_enums"]),
    }
    for key, expected_set in expected_groups.items():
        matched = [s for s in sections if key in s["heading"].lower()]
        if len(matched) != 1:
            fail(
                "{}: expected exactly one section matching {!r}, found {}".format(
                    label, key, len(matched)
                )
            )
            continue
        names = set(matched[0]["names"])
        missing = sorted(expected_set - names)
        extra = sorted(names - expected_set)
        if missing:
            fail("{} [{}]: missing: {}".format(label, key, ", ".join(missing)))
        if extra:
            fail("{} [{}]: not defined in binding: {}".format(label, key, ", ".join(extra)))
    INFOS.append(
        "types: records={} enums={} errors={}".format(
            len(parsed_binding["records"]),
            len(parsed_binding["plain_enums"]),
            len(parsed_binding["error_enums"]),
        )
    )


def check_refs(doc_path: Path, text: str, parsed_binding):
    label = str(doc_path.relative_to(ROOT))
    top = set(parsed_binding["top_level"])
    objects = set(parsed_binding["objects"])
    methods = parsed_binding["methods"]
    types = set(parsed_binding["records"]) | set(parsed_binding["enums"])
    marker_re = re.compile(r"<!--\s*ios-ffi-refs:\s*(.*?)\s*-->", re.DOTALL | re.IGNORECASE)
    refs = []
    for raw in marker_re.findall(text):
        refs.extend(re.findall(r"[A-Za-z_][A-Za-z0-9_.]*", raw))
    if not refs:
        fail("{}: missing <!-- ios-ffi-refs: ... --> marker".format(label))
        return 0
    body = marker_re.sub("", text)
    for ref in refs:
        if "." in ref:
            object_name, method_name = ref.split(".", 1)
            if object_name not in objects or method_name not in methods.get(object_name, set()):
                fail("{}: ref {!r} is not a UniFFI object method".format(label, ref))
                continue
            probe = object_name
        elif ref in top or ref in objects or ref in types:
            probe = ref
        else:
            fail("{}: ref {!r} is not a Swift UniFFI export/type".format(label, ref))
            continue
        if not re.search(r"(?<![A-Za-z0-9_])" + re.escape(probe) + r"(?![A-Za-z0-9_])", body):
            fail(
                "{}: ref {!r} is listed in ios-ffi-refs but never mentioned in the document".format(
                    label, ref
                )
            )
    return len(refs)


def check_smoke(smoke_text: str, parsed_binding, counts):
    label = "ios/SwiftUISmoke/ChatCoreSmokeView.swift"
    if "SWIFT_UNIFFI_SMOKE_PASS" not in smoke_text:
        fail("{}: missing SWIFT_UNIFFI_SMOKE_PASS output token".format(label))
    marker_re = re.compile(
        r"^\s*//[/!]?\s*ios-smoke-contract:\s*(.+?)\s*$", re.MULTILINE
    )
    marker = marker_re.search(smoke_text)
    if not marker:
        fail("{}: missing '// ios-smoke-contract: ...' marker".format(label))
        return
    declared = [
        name for name in re.findall(r"[A-Za-z_][A-Za-z0-9_]*", marker.group(1))
    ]
    if not declared:
        fail("{}: ios-smoke-contract marker is empty".format(label))
        return
    top = set(parsed_binding["top_level"])
    declared_set = set(declared)
    for name in declared:
        if name not in top:
            fail("{}: ios-smoke-contract names unknown function {!r}".format(label, name))
    for name in REQUIRED_SMOKE_APIS:
        if name not in declared_set:
            fail("{}: ios-smoke-contract must include required call {!r}".format(label, name))
    for name in sorted(declared_set & top):
        if not re.search(r"(?<![A-Za-z0-9_])" + re.escape(name) + r"\s*\(", smoke_text):
            fail("{}: declared smoke call {!r} is not called in the source".format(label, name))

    called_binding_funcs = sorted(
        name
        for name in top
        if re.search(r"(?<![A-Za-z0-9_])" + re.escape(name) + r"\s*\(", smoke_text)
    )
    undeclared = sorted(set(called_binding_funcs) - declared_set)
    if undeclared:
        fail(
            "{}: binding functions called without ios-smoke-contract entry: {}".format(
                label, ", ".join(undeclared)
            )
        )
    INFOS.append(
        "smoke: {} declared, {} required, {} binding calls ({} undeclared)".format(
            len(declared_set),
            len(REQUIRED_SMOKE_APIS),
            len(called_binding_funcs),
            len(undeclared),
        )
    )


def main() -> int:
    binding_text = read(BINDING)
    if not binding_text:
        print("IOS_SMOKE_CONTRACT_FAIL")
        for error in ERRORS:
            print("  FAIL: " + error)
        return 1

    parsed_binding = parse_binding(binding_text)
    counts = parsed_binding["counts"]
    if counts["top-level"] == 0 or counts["objects"] == 0:
        fail("binding: parsed no exports from {}".format(BINDING.relative_to(ROOT)))

    texts = {}
    for path in (PORT_PLAN, IOS_DOC, SMOKE, SMOKE_README):
        texts[path] = read(path)

    plan_text = texts[PORT_PLAN]
    check_inventory(plan_text, parsed_binding)
    check_objects(plan_text, parsed_binding, counts)
    check_types(plan_text, parsed_binding, counts)

    for path in SUMMARY_DOCS:
        if texts.get(path):
            parse_summary(texts[path], str(path.relative_to(ROOT)), counts)

    for path in REF_DOCS:
        if texts.get(path):
            ref_count = check_refs(path, texts[path], parsed_binding)
            INFOS.append("refs: {} -> {} checked".format(path.relative_to(ROOT), ref_count))

    if texts.get(SMOKE):
        check_smoke(texts[SMOKE], parsed_binding, counts)

    if ERRORS:
        print("IOS_SMOKE_CONTRACT_FAIL")
        for error in ERRORS:
            print("  FAIL: " + error)
        return 1

    print("IOS_SMOKE_CONTRACT_PASS")
    print(
        "binding: top-level={top-level} objects={objects} object-methods={object-methods} "
        "records={records} enums={enums} error-enums={error-enums}".format(**counts)
    )
    print(
        "binding: {} public func declarations, {} codegen helpers excluded".format(
            len(parsed_binding["public_funcs"]), len(parsed_binding["helpers"])
        )
    )
    for info in INFOS:
        print(info)
    return 0


if __name__ == "__main__":
    sys.exit(main())
