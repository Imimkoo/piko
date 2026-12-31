#!/usr/bin/env python3
"""Download and validate the selected official X 12.54.3 APKMirror APKM bundle.

Uses APKMirror's normal release/interstitial flow. Requests may expose the file
URL either as an HTTP redirect or as a visible direct link. No CAPTCHA or
authentication is bypassed.
"""
from __future__ import annotations

import hashlib
import re
import sys
import zipfile
from pathlib import Path
from urllib.parse import urljoin

import requests

PAGE = "https://www.apkmirror.com/apk/x-corp/twitter/x-12-54-3-prod-01-release/x-12-54-3-prod-01-android-apk-download/"
EXPECTED_SIZE = 135_812_554
OUT = Path("build/input/X-12.54.3-prod.01-original.apkm")
UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36"
DIRECT_PATH = "/wp-content/themes/APKMirror/download.php"


def find_download_page(html: str, base: str) -> str:
    patterns = (
        r"""href=["']([^"']*?/download/\?key=[^"']+)["']""",
        r"""(https://www\.apkmirror\.com/[^"'<>\s]+/download/\?key=[^"'<>\s]+)""",
    )
    for pattern in patterns:
        matches = re.findall(pattern, html, flags=re.I)
        if matches:
            return urljoin(base, matches[0].replace("&amp;", "&"))
    raise RuntimeError("APKMirror did not expose its ordinary download interstitial link.")


def find_direct_link(html: str, base: str) -> str:
    patterns = (
        r"""href=["']([^"']*?/wp-content/themes/APKMirror/download\.php\?[^"']+)["']""",
        r"""(https://www\.apkmirror\.com/wp-content/themes/APKMirror/download\.php\?[^"'<>\s]+)""",
    )
    for pattern in patterns:
        matches = re.findall(pattern, html, flags=re.I)
        if matches:
            return urljoin(base, matches[0].replace("&amp;", "&"))
    raise RuntimeError("APKMirror did not expose a direct download link or redirect.")


def save_and_validate(response: requests.Response) -> tuple[int, str, int]:
    content_type = response.headers.get("Content-Type", "")
    if "text/html" in content_type.lower():
        raise RuntimeError(
            "APKMirror returned an HTML page instead of the APKM file "
            f"(URL={response.url}, status={response.status_code})."
        )

    OUT.parent.mkdir(parents=True, exist_ok=True)
    digest = hashlib.sha256()
    total = 0
    with OUT.open("wb") as output:
        for chunk in response.iter_content(chunk_size=1024 * 1024):
            if not chunk:
                continue
            output.write(chunk)
            digest.update(chunk)
            total += len(chunk)

    if total != EXPECTED_SIZE:
        raise RuntimeError(f"Bundle size mismatch: expected {EXPECTED_SIZE}, got {total}.")
    if not zipfile.is_zipfile(OUT):
        raise RuntimeError("Downloaded file is not a valid APKM/ZIP archive.")

    with zipfile.ZipFile(OUT) as archive:
        bad = archive.testzip()
        if bad:
            raise RuntimeError(f"Corrupt archive member: {bad}")
        members = archive.namelist()
        apks = [name for name in members if name.lower().endswith(".apk")]
        if len(apks) < 20:
            raise RuntimeError(f"Expected a split bundle, found only {len(apks)} APK entries.")
        if not any(Path(name).name.lower() == "base.apk" for name in apks):
            raise RuntimeError("No base.apk entry found in the bundle.")

    return total, digest.hexdigest(), len(apks)


def main() -> int:
    session = requests.Session()
    session.headers.update({"User-Agent": UA, "Accept-Language": "en-US,en;q=0.9"})

    page = session.get(PAGE, timeout=45)
    page.raise_for_status()
    interstitial = find_download_page(page.text, page.url)

    # APKMirror commonly redirects this page directly to download.php. Requests
    # follows that ordinary redirect and leaves the binary response available.
    inter = session.get(
        interstitial,
        headers={"Referer": page.url},
        stream=True,
        timeout=(30, 180),
        allow_redirects=True,
    )
    inter.raise_for_status()

    if DIRECT_PATH in inter.url:
        download_response = inter
    else:
        inter_html = inter.text
        inter.close()
        file_url = find_direct_link(inter_html, inter.url)
        download_response = session.get(
            file_url,
            headers={"Referer": interstitial},
            stream=True,
            timeout=(30, 180),
            allow_redirects=True,
        )
        download_response.raise_for_status()

    with download_response:
        total, sha256, apk_count = save_and_validate(download_response)

    print(f"FILE={OUT}")
    print(f"BYTES={total}")
    print(f"SHA256={sha256}")
    print(f"APK_ENTRIES={apk_count}")
    print("ARCHIVE_VALID=true")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        raise
