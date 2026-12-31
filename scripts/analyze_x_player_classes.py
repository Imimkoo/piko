#!/usr/bin/env python3
"""Extract the X APKM base APK and index decompiled inline-player classes."""
from __future__ import annotations

import argparse
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

TERMS = (
    "seekTo(",
    "getCurrentPosition(",
    "getBufferedPosition(",
    "getDuration(",
    "setPlaybackParameters(",
    "setPlaybackSpeed(",
    "setPlayWhenReady(",
    "setLoadControl(",
    "DefaultLoadControl",
    "LoadControl",
    "ExoPlayer",
    "MediaPlayer",
    "PlayerView",
    "TextureView",
    "SurfaceView",
    "VideoView",
)

def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--apkm", required=True, type=Path)
    parser.add_argument("--jadx", required=True, type=Path)
    parser.add_argument("--out", default=Path("build/x-player-analysis"), type=Path)
    args = parser.parse_args()

    args.out.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(args.apkm) as archive:
        apk_names = [n for n in archive.namelist() if n.lower().endswith(".apk")]
        if not apk_names:
            raise RuntimeError("The APKM archive contains no APK files.")
        base_name = next((n for n in apk_names if Path(n).name.lower() == "base.apk"), None)
        if base_name is None:
            base_name = next((n for n in apk_names if "base" in Path(n).name.lower()), None)
        if base_name is None:
            raise RuntimeError("Could not identify base.apk in the APKM archive.")
        base_apk = args.out / "base.apk"
        with archive.open(base_name) as src, base_apk.open("wb") as dst:
            shutil.copyfileobj(src, dst)

    decoded = args.out / "decoded"
    command = [
        str(args.jadx),
        "--no-res",
        "--no-debug-info",
        "--show-bad-code",
        "--threads-count",
        "4",
        "-d",
        str(decoded),
        str(base_apk),
    ]
    completed = subprocess.run(command, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (args.out / "jadx.log").write_text(completed.stdout, encoding="utf-8", errors="replace")
    if completed.returncode != 0 and not (decoded / "sources").exists():
        raise RuntimeError(f"JADX failed with exit code {completed.returncode}; see jadx.log.")

    sources = decoded / "sources"
    candidates = []
    for file in sources.rglob("*.java"):
        try:
            body = file.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        hits = [term for term in TERMS if term in body]
        if not hits:
            continue
        rel = file.relative_to(sources)
        path_hint = str(rel).lower()
        score = len(hits) * 10
        if any(word in path_hint for word in ("player", "video", "media", "timeline")):
            score += 30
        if any(word in hits for word in ("seekTo(", "getCurrentPosition(", "getBufferedPosition(", "setPlaybackSpeed(", "DefaultLoadControl")):
            score += 50
        candidates.append((score, str(rel), hits, file))

    candidates.sort(key=lambda item: (-item[0], item[1]))
    selected = candidates[:300]
    candidate_root = args.out / "candidates"
    candidate_root.mkdir(parents=True, exist_ok=True)
    lines = []
    for score, rel, hits, file in selected:
        destination = candidate_root / rel
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(file, destination)
        lines.append(f"{score}\t{rel}\t{', '.join(hits)}")

    (args.out / "candidate-index.tsv").write_text(
        "score\tclass_path\tmatched_symbols\n" + "\n".join(lines) + "\n",
        encoding="utf-8",
    )
    (args.out / "analysis-summary.txt").write_text(
        "\n".join([
            f"APKM: {args.apkm}",
            f"Base APK member: {base_name}",
            f"Decompiled source root: {sources}",
            f"Java source files: {sum(1 for _ in sources.rglob('*.java')) if sources.exists() else 0}",
            f"Candidate classes: {len(candidates)}",
            f"Copied candidate classes: {len(selected)}",
            f"JADX exit code: {completed.returncode}",
            "",
            "The candidate source files are an index for player, seeking, buffering, and inline video UI hooks.",
        ]) + "\n",
        encoding="utf-8",
    )
    if not selected:
        raise RuntimeError("JADX produced no likely player/seek/buffer source candidates.")
    print((args.out / "analysis-summary.txt").read_text(encoding="utf-8"))
    return 0

if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        raise
