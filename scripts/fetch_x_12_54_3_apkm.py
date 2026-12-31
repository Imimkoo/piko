#!/usr/bin/env python3
"""Download and validate the selected official X 12.54.3 APKMirror APKM bundle.

The script follows APKMirror's ordinary release -> interstitial -> download flow.
It does not bypass CAPTCHA, authentication, or other access controls.
"""
from __future__ import annotations

import hashlib
import re
import sys
import time
import zipfile
from pathlib import Path
from urllib.parse import urljoin

import requests

PAGE = "https://www.apkmirror.com/apk/x-corp/twitter/x-12-54-3-prod-01-release/x-12-54-3-prod-01-android-apk-download/"
EXPECTED_SIZE = 135_812_554
OUT = Path("build/input/X-12.54.3-prod.01-original.apkm")
UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36"


def find_download_page(html: str, base: str) -> str:
    matches = re.findall(r'href=["\\']([^"\\']*?/download/\\?key=[^"\\']+)["\\']', html, flags=re.I)
    if not matches:
        matches = re.findall(r'(https://www\\.apkmirror\\.com/[^"\\'<> ]+/download/\\?key=[^"\\'<> ]+)', html, flags=re.I)
    if not matches:
        raise RuntimeError("APKMirror did not expose its ordinary download interstitial link.")
    return urljoin(base, matches[0].replace("&amp;", "&"))


def find_file_url(html: str) -> str:
    match = re.search(
        r'(https://www\\.apkmirror\\.com/wp-content/themes/APKMirror/download\\.php\\?id=\\d+&amp;key=[a-f0-9]+|https://www\\.apkmirror\\.com/wp-content/themes/APKMirror/download\\.php\\?id=\\d+&key=[a-f0-9]+)',
        html,
        flags=re.I,
    )
    if not match:
        raise RuntimeError("APKMirror interstitial did not expose its direct file link.")
    return match.group(1).replace("&amp;", "&")


def main() -> int:
    session = requests.Session()
    session.headers.update({"User-Agent": UA, "Accept-Language": "en-US,en;q=0.9"})
    page = session.get(PAGE, timeout=45)
    page.raise_for_status()
    interstitial = find_download_page(page.text, page.url)

    inter = session.get(interstitial, headers={"Referer": page.url}, timeout=45)
    inter.raise_for_status()
    file_url = find_file_url(inter.text)

    OUT.parent.mkdir(parents=True, exist_ok=True)
    digest = hashlib.sha256()
    total = 0
    with session.get(file_url, headers={"Referer": interstitial}, stream=True, timeout=(30, 180)) as response:
        response.raise_for_status()
        content_type = response.headers.get("Content-Type", "")
        if "text/html" in content_type.lower():
            raise RuntimeError("APKMirror returned HTML instead of the APKM bundle.")
        with OUT.open("wb") as output:
            for chunk in response.iter_content(chunk_size=1024 * 1024):
                if not chunk:
                    continue
                output.write(chunk)
                digest.update(chunk)
                total += len(chunk)

    if total < 100_000_000:
        raise RuntimeError(f"Downloaded file is unexpectedly small: {total} bytes.")
    if not zipfile.is_zipfile(OUT):
        raise RuntimeError("Downloaded file is not a valid APKM/ZIP archive.")

    with zipfile.ZipFile(OUT) as archive:
        bad = archive.testzip()
        if bad:
            raise RuntimeError(f"Corrupt archive member: {bad}")
        entries = archive.namelist()
        apks = [name for name in entries if name.lower().endswith(".apk")]
        if len(apks) < 20:
            raise RuntimeError(f"Expected a split bundle, found only {len(apks)} APK entries.")
        if not any("base" in name.lower() for name in apks):
            raise RuntimeError("No base APK entry found in the bundle.")

    print(f"FILE={OUT}")
    print(f"BYTES={total}")
    print(f"EXPECTED_BYTES={EXPECTED_SIZE}")
    print(f"SHA256={digest.hexdigest()}")
    print(f"APK_ENTRIES={len(apks)}")
    print("ARCHIVE_VALID=true")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        raise
