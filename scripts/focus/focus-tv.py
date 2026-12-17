"""Send remote keys to a disposable Android TV and capture focus evidence."""

import argparse
import os
from pathlib import Path
import subprocess
import time
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--output", type=Path, default=Path.home(), help="artifact parent directory")
sub = parser.add_subparsers(dest="mode", required=True)
sub.add_parser("dump")
sub.add_parser("shot").add_argument("name")
trace_parser = sub.add_parser("trace")
trace_parser.add_argument("name")
trace_parser.add_argument("keys", nargs="+", help="up/down/left/right/ok/back/menu, hold-ok, wait0.5")
args = parser.parse_args()

sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
adb = str(Path(sdk) / "platform-tools" / "adb") if sdk else "adb"
codes = dict(up=19, down=20, left=21, right=22, ok=23, back=4, menu=82)


def command(*params):
    return subprocess.check_output([adb, *map(str, params)])


def output(folder, suffix):
    path = args.output / folder / (args.name + suffix)
    path.parent.mkdir(parents=True, exist_ok=True)
    return path


if args.mode == "dump":
    dump = "/sdcard/aura-audit.xml"
    command("shell", "uiautomator", "dump", dump)
    for node in ET.fromstring(command("exec-out", "cat", dump)).iter("node"):
        a = node.attrib
        if a["password"] == "true":
            continue
        if a["text"] or a["content-desc"] or a["focusable"] == "true" or a["focused"] == "true":
            print("*" if a["focused"] == "true" else " ", a["bounds"],
                  a["class"].split(".")[-1], a["text"] or a["content-desc"])
elif args.mode == "shot":
    path = output("focus-shots", ".png")
    path.write_bytes(command("exec-out", "screencap", "-p"))
    print(path)
else:
    for key in args.keys:
        if not key.startswith("wait") and key.removeprefix("hold-") not in codes:
            parser.error(f"Unknown key: {key}")
    command("logcat", "-c")
    for key in args.keys:
        if key.startswith("wait"):
            time.sleep(float(key[4:]))
        elif key.startswith("hold-"):
            command("shell", "input", "keyevent", "--longpress", codes[key[5:]])
        else:
            command("shell", "input", "keyevent", codes[key])
        time.sleep(0.32)
    time.sleep(0.4)
    trace = command("logcat", "-d", "-s", "AuraFocus:D", "*:S")
    output("focus-traces", ".log").write_bytes(trace)
    print(trace.decode(), end="")
