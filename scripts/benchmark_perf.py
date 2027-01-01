#!/usr/bin/env python3
"""On-emulator performance benchmark: our build vs main reference build.

The phone is never touched; serial must be an emulator.  Both apps are
installed side by side and should start from a comparable data state (empty
conversation DB + the same copied settings/wallpaper is what the current
reference run used).

Usage:
    python scripts/benchmark_perf.py --serial emulator-5554 \
        --rounds 8 --out artifacts/benchmark-perf.json
"""
from __future__ import annotations

import argparse
import json
import os
import re
import statistics
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_ADB = r"D:\Android\platform-tools\adb.exe"

OURS_PKG = "com.simplechat.rust"
MAIN_PKG = "com.simplechat.rust.main"

# Device pixels on the reference Pixel 8 Pro emulator (1344x2992).
# Composer "+" button centres (measured from the current screens).
PLUS_POINT = {
    OURS_PKG: (1092, 2792),
    MAIN_PKG: (1080, 2812),
}


def run(cmd, timeout=60, check=False) -> str:
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout,
                       encoding="utf-8", errors="replace")
    if check and p.returncode != 0:
        raise RuntimeError(f"command failed ({p.returncode}): {' '.join(cmd)}\n{p.stderr}")
    return (p.stdout or "") + (p.stderr or "")


class Bench:
    def __init__(self, adb: str, serial: str, outdir: Path):
        self.adb = adb
        self.serial = serial
        self.outdir = outdir
        self.outdir.mkdir(parents=True, exist_ok=True)
        self.components = {
            OURS_PKG: self.resolve(OURS_PKG),
            MAIN_PKG: self.resolve(MAIN_PKG),
        }

    def sh(self, *args, timeout=60):
        return run([self.adb, "-s", self.serial, "shell", *args], timeout=timeout)

    def resolve(self, pkg: str) -> str:
        out = self.sh("cmd", "package", "resolve-activity", "--brief", pkg)
        for line in out.splitlines():
            line = line.strip()
            if "/" in line and line.startswith(pkg):
                return line
        raise RuntimeError(f"cannot resolve launcher for {pkg}: {out}")

    def grant(self, pkg: str):
        self.sh("pm", "grant", pkg, "android.permission.POST_NOTIFICATIONS")

    def force_stop(self, pkg: str):
        self.sh("am", "force-stop", pkg)

    def launch(self, pkg: str, stop_first: bool, timeout=30):
        if stop_first:
            self.force_stop(pkg)
            time.sleep(0.8)
        out = self.sh("am", "start", "-W", "-n", self.components[pkg], timeout=timeout)
        total = re.search(r"TotalTime:\s*(\d+)", out)
        wait = re.search(r"WaitTime:\s*(\d+)", out)
        return {
            "total_ms": int(total.group(1)) if total else None,
            "wait_ms": int(wait.group(1)) if wait else None,
            "ok": "Status: ok" in out,
        }

    def screenshot_check(self, pkg: str, name: str):
        """Capture a screenshot and measure non-black pixel ratio (via PNG size/mean proxy)."""
        local = self.outdir / f"bench-{name}.png"
        self.sh("screencap", "-p", "/data/local/tmp/bench.png")
        run([self.adb, "-s", self.serial, "pull", "/data/local/tmp/bench.png", str(local)])
        self.sh("rm", "/data/local/tmp/bench.png")
        # Pure stdlib PNG mean is overkill: file size > 50KB and not a pure black image.
        # Decode by invoking python's cv2 when available; fall back to file size.
        try:
            import cv2  # type: ignore
            import numpy as np  # type: ignore
            img = cv2.imread(str(local))
            if img is None:
                return {"path": str(local), "black": True, "mean": 0}
            return {"path": str(local), "black": float(img.mean()) < 2.0,
                    "mean": round(float(img.mean()), 2)}
        except Exception:
            return {"path": str(local), "black": local.stat().st_size < 20000,
                    "bytes": local.stat().st_size}

    def gfx_reset(self, pkg: str):
        self.sh("dumpsys", "gfxinfo", pkg, "reset")

    def gfx(self, pkg: str):
        out = self.sh("dumpsys", "gfxinfo", pkg)
        def num(pattern, cast=int):
            m = re.search(pattern, out)
            return cast(m.group(1)) if m else None
        return {
            "frames": num(r"Total frames rendered:\s*(\d+)"),
            "janky": num(r"Janky frames:\s*(\d+)"),
            "p50": num(r"50th percentile:\s*(\d+)ms"),
            "p90": num(r"90th percentile:\s*(\d+)ms"),
            "p95": num(r"95th percentile:\s*(\d+)ms"),
            "p99": num(r"99th percentile:\s*(\d+)ms"),
            "slow_ui": num(r"Number Slow UI thread:\s*(\d+)"),
            "slow_draw": num(r"Number Slow issue draw commands:\s*(\d+)"),
        }

    def mem_total(self, pkg: str):
        out = self.sh("dumpsys", "meminfo", pkg)
        m = re.search(r"TOTAL PSS:\s*(\d+)", out) or re.search(r"TOTAL\s+(\d+)", out)
        return int(m.group(1)) if m else None

    def bring_chat(self, pkg: str):
        self.force_stop(pkg)
        self.launch(pkg, stop_first=False)
        time.sleep(2.0)

    def prepare_device(self):
        """Keep the emulator awake: a sleeping screen produces bogus 0-frame runs."""
        self.sh("svc", "power", "stayon", "true")
        self.sh("input", "keyevent", "KEYCODE_WAKEUP")
        self.sh("wm", "dismiss-keyguard")
        self.sh("settings", "put", "system", "screen_off_timeout", "1800000")
        time.sleep(1.0)

    # ------------------------- metrics -------------------------
    def cold_starts(self, rounds: int):
        self.grant(OURS_PKG)
        self.grant(MAIN_PKG)
        for pkg in (OURS_PKG, MAIN_PKG):
            self.launch(pkg, stop_first=True)  # warmup
            time.sleep(1.2)
        result = {OURS_PKG: [], MAIN_PKG: []}
        order = [OURS_PKG, MAIN_PKG]
        for i in range(rounds):
            if i % 2 == 1:
                order = [MAIN_PKG, OURS_PKG]
            else:
                order = [OURS_PKG, MAIN_PKG]
            for pkg in order:
                self.force_stop(pkg)
                time.sleep(0.8)
                r = self.launch(pkg, stop_first=False)
                r["round"] = i + 1
                result[pkg].append(r)
                time.sleep(0.7)
        # Verify both screens are not black after a cold start.
        screens = {}
        for pkg, name in ((OURS_PKG, "ours-cold"), (MAIN_PKG, "main-cold")):
            self.force_stop(pkg)
            time.sleep(0.6)
            self.launch(pkg, stop_first=False)
            time.sleep(1.2)
            screens[pkg] = self.screenshot_check(pkg, name)
        return {"runs": result, "screens": screens}

    def warm_starts(self, rounds: int):
        result = {OURS_PKG: [], MAIN_PKG: []}
        for i in range(rounds):
            order = [MAIN_PKG, OURS_PKG] if i % 2 else [OURS_PKG, MAIN_PKG]
            for pkg in order:
                self.launch(pkg, stop_first=False)
                time.sleep(1.0)
                self.sh("input", "keyevent", "3")  # HOME
                time.sleep(0.7)
                r = self.launch(pkg, stop_first=False)
                r["round"] = i + 1
                result[pkg].append(r)
                time.sleep(0.5)
        return result

    def drawer_cycle(self, pkg: str, runs: int = 3):
        self.bring_chat(pkg)
        samples = []
        for _ in range(runs):
            self.gfx_reset(pkg)
            # open, wait for settle, close, wait for settle
            self.sh("input", "swipe", "90", "1500", "900", "1500", "520")
            time.sleep(0.9)
            self.sh("input", "swipe", "900", "1500", "90", "1500", "420")
            time.sleep(0.9)
            samples.append(self.gfx(pkg))
        return samples

    def drawer_steady(self, pkg: str, runs: int = 2):
        self.bring_chat(pkg)
        samples = []
        for _ in range(runs):
            p = subprocess.Popen([self.adb, "-s", self.serial, "shell", "input",
                                  "swipe", "80", "1500", "650", "1500", "3600"],
                                 stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            time.sleep(0.9)
            self.gfx_reset(pkg)
            time.sleep(1.7)
            samples.append(self.gfx(pkg))
            p.wait(timeout=10)
            time.sleep(0.4)
            self.sh("input", "swipe", "900", "1500", "80", "1500", "350")
            time.sleep(0.9)
        return samples

    def input_panel_cycle(self, pkg: str, runs: int = 2):
        self.bring_chat(pkg)
        x, y = PLUS_POINT[pkg]
        samples = []
        for _ in range(runs):
            self.gfx_reset(pkg)
            self.sh("input", "tap", str(x), str(y))
            time.sleep(0.75)
            self.sh("input", "keyevent", "4")  # close panel (Back)
            time.sleep(0.75)
            samples.append(self.gfx(pkg))
            # If Back also left the app, bring it back for the next cycle.
            time.sleep(0.3)
            self.launch(pkg, stop_first=False)
            time.sleep(0.8)
        return samples

    def memory(self):
        out = {}
        for pkg in (OURS_PKG, MAIN_PKG):
            self.bring_chat(pkg)
            time.sleep(1.0)
            out[pkg] = self.mem_total(pkg)
        return out


def median_runs(runs, key):
    vals = [r[key] for r in runs if r.get(key) is not None]
    return round(statistics.median(vals), 2) if vals else None


def summarize_gfx(samples):
    keys = ["frames", "janky", "p50", "p90", "p95", "p99", "slow_ui", "slow_draw"]
    return {k: (round(statistics.median([s[k] for s in samples if s.get(k) is not None]), 2)
                if any(s.get(k) is not None for s in samples) else None) for k in keys}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--adb", default=DEFAULT_ADB)
    ap.add_argument("--serial", default="emulator-5554")
    ap.add_argument("--rounds", type=int, default=8)
    ap.add_argument("--out", default=str(ROOT / "artifacts" / "benchmark-perf.json"))
    ap.add_argument("--skip-flows", action="store_true")
    args = ap.parse_args()

    if not args.serial.startswith("emulator-"):
        sys.exit("Refusing to run on a physical device; pass an emulator serial.")
    out = Path(args.out)
    b = Bench(args.adb, args.serial, out.parent)
    b.prepare_device()
    data = {
        "serial": args.serial,
        "timestamp": time.strftime("%Y-%m-%d %H:%M:%S"),
        "components": b.components,
        "cold": b.cold_starts(args.rounds),
        "warm": b.warm_starts(max(3, args.rounds // 2)),
    }
    if not args.skip_flows:
        data["drawer_open_close"] = {
            "ours": b.drawer_cycle(OURS_PKG),
            "main": b.drawer_cycle(MAIN_PKG),
        }
        data["drawer_steady_drag"] = {
            "ours": b.drawer_steady(OURS_PKG),
            "main": b.drawer_steady(MAIN_PKG),
        }
        data["input_panel_toggle"] = {
            "ours": b.input_panel_cycle(OURS_PKG),
            "main": b.input_panel_cycle(MAIN_PKG),
        }
        data["memory_pss_kb"] = b.memory()

    # ------------------------- summary -------------------------
    summary = {"cold": {}, "warm": {}, "flows": {}, "memory_pss_kb": {}}
    for pkg in (OURS_PKG, MAIN_PKG):
        tag = "ours" if pkg == OURS_PKG else "main"
        cold = data["cold"]["runs"][pkg]
        summary["cold"][tag] = {
            "median_total_ms": median_runs(cold, "total_ms"),
            "median_wait_ms": median_runs(cold, "wait_ms"),
            "min_total_ms": min(r["total_ms"] for r in cold if r["total_ms"] is not None),
            "max_total_ms": max(r["total_ms"] for r in cold if r["total_ms"] is not None),
            "runs": [r["total_ms"] for r in cold],
            "screen": data["cold"]["screens"][pkg],
        }
        warm = data["warm"][pkg]
        summary["warm"][tag] = {
            "median_total_ms": median_runs(warm, "total_ms"),
            "runs": [r["total_ms"] for r in warm],
        }
        if not args.skip_flows:
            for flow in ("drawer_open_close", "drawer_steady_drag", "input_panel_toggle"):
                summary["flows"].setdefault(flow, {})[tag] = summarize_gfx(data[flow][tag])
            summary["memory_pss_kb"][tag] = data["memory_pss_kb"][pkg]

    data["summary"] = summary
    out.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")

    # Markdown rendering
    lines = [f"# Benchmark — {args.serial} — {data['timestamp']}", ""]
    lines += ["## Cold start (`am start -W -n <launcher>`, force-stop before each run)", "",
              "| metric | ours | main |", "| --- | ---: | ---: |"]
    c_o, c_m = summary["cold"]["ours"], summary["cold"]["main"]
    lines += [f"| median TotalTime (ms) | {c_o['median_total_ms']} | {c_m['median_total_ms']} |",
              f"| min–max (ms) | {c_o['min_total_ms']}–{c_o['max_total_ms']} | {c_m['min_total_ms']}–{c_m['max_total_ms']} |",
              f"| runs (ms) | {c_o['runs']} | {c_m['runs']} |",
              f"| screen not black | {not c_o['screen'].get('black')} (mean {c_o['screen'].get('mean')}) | {not c_m['screen'].get('black')} (mean {c_m['screen'].get('mean')}) |", ""]
    lines += ["## Warm start (HOME, then start without force-stop)", "",
              "| metric | ours | main |", "| --- | ---: | ---: |",
              f"| median TotalTime (ms) | {summary['warm']['ours']['median_total_ms']} | {summary['warm']['main']['median_total_ms']} |",
              f"| runs (ms) | {summary['warm']['ours']['runs']} | {summary['warm']['main']['runs']} |", ""]
    if not args.skip_flows:
        lines += ["## UI flows (gfxinfo medians; lower janky/p95/p99 is better)", "",
                  "| flow | app | frames | janky | p50 | p90 | p95 | p99 | slow UI | slow draw |",
                  "| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"]
        for flow in ("drawer_open_close", "drawer_steady_drag", "input_panel_toggle"):
            for tag in ("ours", "main"):
                s = summary["flows"][flow][tag]
                lines.append(f"| {flow} | {tag} | {s['frames']} | {s['janky']} | {s['p50']} | {s['p90']} | {s['p95']} | {s['p99']} | {s['slow_ui']} | {s['slow_draw']} |")
        lines += ["", "## Memory (total PSS after chat settled, KB)", "",
                  f"- ours: {summary['memory_pss_kb']['ours']} / main: {summary['memory_pss_kb']['main']}", ""]
    md = out.with_suffix(".md")
    md.write_text("\n".join(lines), encoding="utf-8")
    print("\n".join(lines))
    print(f"\nJSON: {out}\nMD:   {md}")


if __name__ == "__main__":
    main()
