"""Open an indexed fixture item on Aura using its normal Android deep link."""

import argparse
import os
from pathlib import Path
import subprocess
from urllib.parse import quote

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("type", help="Aura/Jellyfin item type, e.g. MusicAlbum or MusicArtist")
parser.add_argument("id", help="Jellyfin item ID from the disposable server")
args = parser.parse_args()

sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
adb = str(Path(sdk) / "platform-tools" / "adb") if sdk else "adb"
link = f"aura://item/{quote(args.type, safe='')}/{quote(args.id, safe='')}"
subprocess.run([adb, "shell", "am", "start", "-W", "-a", "android.intent.action.VIEW",
                "-d", link, "com.hans.aura/.MainActivity"], check=True)
