#!/usr/bin/env python3
"""Inspect X DEX bytecode for inline-player, seek, and buffer call sites."""
from __future__ import annotations

import argparse
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

TERMS = (
    "seekTo",
    "getCurrentPosition",
    "getBufferedPosition",
    "getDuration",
    "setPlaybackParameters",
    "setPlaybackSpeed",
    "setLoadControl",
    "DefaultLoadControl",
    "LoadControl",
    "ExoPlayer",
    "PlayerView",
    "TextureView",
    "SurfaceView",
    "VideoView",
    "MediaCodec",
    "MediaSource",
    "MediaPeriod",
    "shouldContinueLoading",
)

def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--apkm", required=True, type=Path)
    parser.add_argument("--dexdump", required=True, type=Path)
    parser.add_argument("--out", default=Path("build/x-player-analysis"), type=Path)
    args = parser.parse_args()

    if not args.dexdump.is_file():
        raise RuntimeError(f"dexdump executable not found: {args.dexdump}")

    args.out.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(args.apkm) as bundle:
        apk_names = [n for n in bundle.namelist() if n.lower().endswith(".apk")]
        if not apk_names:
            raise RuntimeError("APKM archive contains no APKs.")
        base_name = next((n for n in apk_names if Path(n).name.lower() == "base.apk"), None)
        if base_name is None:
            base_name = next((n for n in apk_names if "base" in Path(n).name.lower()), None)
        if base_name is None:
            raise RuntimeError("Could not identify base.apk in APKM.")
        base_apk = args.out / "base.apk"
        with bundle.open(base_name) as src, base_apk.open("wb") as dst:
            shutil.copyfileobj(src, dst)

    with zipfile.ZipFile(base_apk) as apk:
        dex_names = sorted(
            (n for n in apk.namelist()
             if re.fullmatch(r"classes(?:\d+)?\.dex", Path(n).name)),
            key=lambda n: (0 if Path(n).name == "classes.dex" else int(re.search(r"\d+", Path(n).name).group())),
        )
        if not dex_names:
            raise RuntimeError("Base APK contains no classes*.dex files.")
        dex_dir = args.out / "dex"
        dex_dir.mkdir(parents=True, exist_ok=True)
        for name in dex_names:
            (dex_dir / Path(name).name).write_bytes(apk.read(name))

    all_hits = []
    dump_paths = []
    for dex_path in sorted(dex_dir.glob("classes*.dex")):
        completed = subprocess.run(
            [str(args.dexdump), "-d", str(dex_path)],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            errors="replace",
            timeout=240,
        )
        dump_path = args.out / f"{dex_path.stem}.dexdump.txt"
        dump_path.write_text(completed.stdout, encoding="utf-8", errors="replace")
        dump_paths.append(dump_path)
        if completed.returncode != 0:
            raise RuntimeError(
                f"dexdump failed for {dex_path.name} ({completed.returncode}). "
                f"See {dump_path}."
            )

        body = completed.stdout
        class_pattern = re.compile(r"Class descriptor\s*:\s*'([^']+)'")
        method_pattern = re.compile(r"\bname\s*:\s*'([^']+)'")
        positions = []
        for term in TERMS:
            start = 0
            while True:
                pos = body.find(term, start)
                if pos < 0:
                    break
                positions.append((pos, term))
                start = pos + len(term)

        for pos, term in positions:
            class_matches = list(class_pattern.finditer(body, 0, pos))
            class_name = class_matches[-1].group(1) if class_matches else "unknown"
            method_matches = list(method_pattern.finditer(body, class_matches[-1].end() if class_matches else 0, pos))
            method_name = method_matches[-1].group(1) if method_matches else "unknown"
            before = body[max(0, pos - 450):pos]
            after = body[pos:min(len(body), pos + 900)]
            score = 10
            if term in ("seekTo", "getCurrentPosition", "getBufferedPosition", "setPlaybackParameters", "setPlaybackSpeed"):
                score += 80
            if term in ("shouldContinueLoading", "setLoadControl", "DefaultLoadControl", "LoadControl"):
                score += 100
            if any(token in class_name.lower() for token in ("video", "player", "media", "timeline", "feed")):
                score += 40
            all_hits.append((score, dex_path.name, class_name, method_name, term, before + term + after))

    all_hits.sort(key=lambda row: (-row[0], row[1], row[2], row[3], row[4]))
    # Deduplicate exact class/method/symbol triples while preserving best score.
    unique = []
    seen = set()
    for row in all_hits:
        key = row[1:5]
        if key in seen:
            continue
        seen.add(key)
        unique.append(row)

    index_lines = ["score\tdex\tclass_descriptor\tmethod\tsymbol"]
    candidates_dir = args.out / "candidates"
    candidates_dir.mkdir(parents=True, exist_ok=True)
    for i, (score, dex, cls, method, term, context) in enumerate(unique[:500], 1):
        index_lines.append(f"{score}\t{dex}\t{cls}\t{method}\t{term}")
        (candidates_dir / f"{i:04d}-{term}.txt").write_text(context, encoding="utf-8")
    (args.out / "candidate-index.tsv").write_text("\n".join(index_lines) + "\n", encoding="utf-8")

    summary = [
        f"APKM: {args.apkm}",
        f"Base APK member: {base_name}",
        f"DEX files: {len(dex_names)}",
        f"Matched call-site references: {len(all_hits)}",
        f"Unique class/method/symbol candidates: {len(unique)}",
        f"Indexed candidates: {min(len(unique), 500)}",
        "",
        "Top candidate references:",
        *[f"{row[0]}\t{row[2]}\t{row[3]}\t{row[4]}" for row in unique[:80]],
        "",
        "DEX dump files:",
        *[str(p) for p in dump_paths],
    ]
    summary_path = args.out / "analysis-summary.txt"
    summary_path.write_text("\n".join(summary) + "\n", encoding="utf-8")
    if not unique:
        raise RuntimeError("No seek/buffer/player references were found in base APK DEX files.")
    print(summary_path.read_text(encoding="utf-8"))
    return 0

if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        raise
