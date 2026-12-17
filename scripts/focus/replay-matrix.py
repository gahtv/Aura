"""Replay a JSON D-pad plan on Android TV and write trace-backed matrix cells.

A plan is an array of objects: {"target": "Albums / Title", "keys": {
  "up": {"setup": ["up"], "source": "/library#", "expect": "Albums tab",
         "evidence": "after=Albums/action:"}
}}. Setups are relative to the previous case's end state, in plan order.
Source and evidence are regexes matched against the decision's source and the
post-input trace respectively. Instead of evidence, use "routing": "move"
to check that the proposed handoff succeeded (not which target was proposed),
or "routing": "stay" to check that the coordinator held focus in place.
All six keys appear in the table;
unplanned cells are explicitly marked not replayed.
"""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import time


KEYS = dict(up=19, down=20, left=21, right=22, ok=23, back=4)
DECISION = re.compile(r"decision keyName=(\w+) owner=\S+ source=(\S+) proposed=(\S+)")
OUTCOME = re.compile(r"event=focus .*? after=(\S+)|handoff result=(\S+)(?: target=(\S+))?|top=(\S+) stack=")


def adb(*args):
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
    binary = str(Path(sdk) / "platform-tools" / "adb") if sdk else "adb"
    return subprocess.check_output([binary, *args], text=True)


def send(keys, gap):
    for key in keys:
        if key.startswith("wait"):
            time.sleep(float(key[4:]))
        else:
            adb("shell", "input", "keyevent", str(KEYS[key]))
            time.sleep(gap)


def replay(case, key, gap, trace):
    send(case.get("setup", []), gap)
    adb("logcat", "-c")
    send([key], gap)
    time.sleep(case.get("settle", 0.35))
    result = adb("logcat", "-d", "-s", "AuraFocus:D", "AURA_NAV:D", "AURA_MIX:D",
                 "AURA_AZ:D", "AURA_ATMOS:D", "AURA_FAV:D", "*:S")
    trace.write_text(result, encoding="utf-8")
    decision = DECISION.search(result)
    if decision is None:
        return case["expect"] + " → no coordinator decision", False, None
    name, source, proposed = decision.groups()
    after = result[decision.end():]
    observations = ["/".join(x for x in match.groups() if x) for match in OUTCOME.finditer(after)]
    actual = ", ".join(observations) or "no focus or navigation change logged"
    if case.get("routing") == "move":
        target = proposed.removeprefix("Move:")
        outcome = proposed.startswith("Move:") and re.search(
            rf"handoff result=accepted target={re.escape(target)}(?:\s|$)", after
        ) is not None
    elif case.get("routing") == "stay":
        outcome = proposed == "Stay" and "routing edge=Stay" in after and not observations
    else:
        outcome = re.search(case["evidence"], after) is not None
    passed = name.lower() == key and re.search(case["source"], source) is not None and outcome
    return f"{case['expect']} → {actual} ({source}: {proposed})", passed, source


def table(rows):
    def cell(value):
        return value.replace("|", "\\|").replace("\n", " ")

    lines = ["# Android TV D-pad matrix", "", "| Target | UP | DOWN | LEFT | RIGHT | OK | BACK |",
             "|---|---|---|---|---|---|---|"]
    for target, results in rows:
        lines.append("| " + " | ".join(map(cell, [target, *[results.get(k, "not replayed") for k in KEYS]])) + " |")
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("plan", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--gap", type=float, default=0.23)
    args = parser.parse_args()
    plan = json.loads(args.plan.read_text(encoding="utf-8"))
    traces = args.output / "matrix-traces"
    traces.mkdir(parents=True, exist_ok=True)
    rows = [(row["target"], {}) for row in plan]
    matrix = args.output / "matrix.md"
    matrix.write_text(table(rows), encoding="utf-8")
    checked = matched = 0
    for index, (row, (_, results)) in enumerate(zip(plan, rows), 1):
        origin = None
        for key, case in row["keys"].items():
            if key not in KEYS:
                raise ValueError(f"Unknown matrix key: {key}")
            result, passed, source = replay(case, key, args.gap, traces / f"{index:04}-{key}.log")
            if passed and origin is None:
                origin = source.partition("/")[2] or source
            elif source is None or (source.partition("/")[2] or source) != origin:
                passed = False
            results[key] = result + (" ✓" if passed else " **check**")
            checked += 1
            matched += passed
            matrix.write_text(table(rows), encoding="utf-8")
        print(f"{index}/{len(rows)} {row['target']}: {matched}/{checked} cells matched", flush=True)
    return int(checked != matched)


if __name__ == "__main__":
    raise SystemExit(main())
