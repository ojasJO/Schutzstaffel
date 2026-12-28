"""Convert the supplied Scott Buckley MP3s with FFmpeg. Run from any directory."""

import argparse
from pathlib import Path
import subprocess


ROOT = Path(__file__).resolve().parents[2]
OUTPUT = ROOT / "app/src/main/res/raw"
# Start and end in source seconds. The overlap joins the tail to the head.
CUES = (
    ("Machina", "music_home", 9, 67, 2.2, 0),
    ("Decoherence", "music_lobby", 15, 73, 2.2, 2),
    ("Nightfall", "music_loading", 6, 20, 0, 0),
    ("Petrichor", "music_credits", 48, 132, 3.5, 3),
)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, default=ROOT / "presentation/tools/music-source")
    parser.add_argument("--ffmpeg", default="ffmpeg")
    args = parser.parse_args()
    OUTPUT.mkdir(parents=True, exist_ok=True)

    for title, resource, start, end, overlap, gain in CUES:
        if overlap:
            # End on the head of the cue so the codec loop wraps back into contiguous source audio.
            filters = (
                f"[0:a]asplit=3[m][t][h];"
                f"[m]atrim=start={start + overlap}:end={end - overlap},asetpts=PTS-STARTPTS[mid];"
                f"[t]atrim=start={end - overlap}:end={end},asetpts=PTS-STARTPTS[tail];"
                f"[h]atrim=start={start}:end={start + overlap},asetpts=PTS-STARTPTS[head];"
                f"[tail][head]acrossfade=d={overlap}:c1=qsin:c2=qsin[seam];"
                f"[mid][seam]concat=n=2:v=0:a=1,volume={gain}dB,alimiter=limit=0.9:level=0:latency=1[out]"
            )
        else:
            filters = (
                f"[0:a]atrim=start={start}:end={end},asetpts=PTS-STARTPTS,"
                f"afade=d=0.2,afade=t=out:st={end - start - 0.8}:d=0.8[out]"
            )
        subprocess.run(
            [
                args.ffmpeg, "-v", "error", "-y", "-i", str(args.source / f"{title}.mp3"),
                "-filter_complex", filters, "-map", "[out]", "-map_metadata", "-1",
                "-metadata", "artist=Scott Buckley", "-metadata", f"title={title}",
                "-metadata", "license=https://creativecommons.org/licenses/by/4.0/",
                "-ar", "32000", "-ac", "2", "-c:a", "libvorbis", "-q:a", "2",
                str(OUTPUT / f"{resource}.ogg"),
            ],
            check=True,
        )


if __name__ == "__main__":
    main()
