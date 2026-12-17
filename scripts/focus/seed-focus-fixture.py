"""Generate synthetic music, artwork and timed lyrics for a local server."""

import argparse
from pathlib import Path
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("directory", type=Path, nargs="?", default=Path.home() / "focus-fixture" / "Music")
parser.add_argument("--matrix-grids", action="store_true", help="Generate short tracks for multi-page grids")
args = parser.parse_args()
root = args.directory

if args.matrix_grids:
    for index in range(1, 67):
        artist = f"Matrix Artist {index:02}"
        album = f"Matrix Album {index:02}"
        genre = "Matrix Grid" if index <= 62 else f"Matrix Genre {index - 62}"
        folder = root / artist / album
        folder.mkdir(parents=True, exist_ok=True)
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
                        "sine=frequency=330:sample_rate=22050:duration=3",
                        "-metadata", f"title={album} Track", "-metadata", f"album={album}",
                        "-metadata", f"artist={artist}", "-metadata", f"album_artist={artist}",
                        "-metadata", f"genre={genre}", str(folder / "01.mp3")], check=True)
    print(f"Generated 66 grid fixture albums in {root}")
    raise SystemExit(0)

for album, artist, count, genre, hue in [
    ("Long D-pad Record", "Amber Ensemble", 26, "Jazz", "orange"),
    ("Second Shelf", "Amber Ensemble", 4, "Jazz", "yellow"),
    ("Scrolling Signals", "Blue Quartet", 6, "Rock", "steelblue"),
    ("Test Patterns", "Cedar Trio", 5, "Classical", "forestgreen"),
]:
    folder = root / artist / album
    folder.mkdir(parents=True, exist_ok=True)
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
                    f"color=c={hue}:s=352x352", "-frames:v", "1", "-threads", "1",
                    str(folder / "cover.jpg")], check=True)
    for index in range(1, count + 1):
        title = f"{album} Track {index:02}"
        target = folder / f"{index:02} - {title}"
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
                        f"sine=frequency={190 + index * 12}:sample_rate=22050:duration=92",
                        "-c:a", "libmp3lame", "-b:a", "32k", "-metadata", f"title={title}",
                        "-metadata", f"album={album}", "-metadata", f"artist={artist}",
                        "-metadata", f"album_artist={artist}", "-metadata", f"genre={genre}",
                        "-metadata", f"track={index}/{count}", str(target) + ".mp3"], check=True)
        Path(str(target) + ".lrc").write_text("\n".join(
            f"[{seconds // 60:02}:{seconds % 60:02}.00]Fixture lyric line {number:02}"
            for number, seconds in enumerate(range(2, 90, 4), start=1)
        ) + "\n", encoding="utf-8")

print(f"Generated 41 tracks in {root}")
