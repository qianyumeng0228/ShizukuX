#!/usr/bin/env python3
"""Mirror the ShizukuX module/app catalogs and their packages to Tencent COS.

The app used to depend on raw.githubusercontent.com / jsDelivr / gh-proxy.com.
All three routinely fail on mainland networks without a proxy.  The Tencent
COS bucket behind cos.shizukux.xyz is already used for APK distribution and is
directly reachable from China, so this worker copies the catalogs and every
referenced package there:

    store/modules.json
    store/community.json
    store/apps.json
    store/modules/<zip name>
    store/apps/<apk name>

The catalogs are rewritten so their downloadUrl points at COS while the
original GitHub/jsDelivr URL is kept as fallbackUrl.  The Android client also
rewrites a GitHub asset to its COS basename before trying the old mirrors, so
even a stale catalog still gets the domestic copy on a second refresh.

Run manually:
    python ops/store-sync/sync_store.py --no-upload
    python ops/store-sync/sync_store.py --uploader rclone \
        --rclone-remote cos:shizukux-updates-1442128143 --upload

The workflow in .github/workflows/sync-store.yml runs it every six hours and
on demand.  Credentials come from the same COS_* repository secrets used by
sync-cos.yml; this script never prints them.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from urllib.parse import unquote, urlparse
from urllib.request import Request, urlopen

COS_BASE = "https://cos.shizukux.xyz/store"
MODULES_REPO = "https://github.com/qianyumeng0228/shizukux-modules.git"
APPS_REPO = "https://github.com/qianyumeng0228/shizukux-apps.git"
UA = "ShizukuX-StoreSync/1.0"
MAX_MODULE_BYTES = 32 * 1024 * 1024
MAX_APP_BYTES = 512 * 1024 * 1024


def log(message: str) -> None:
    print(message, flush=True)


def basename(url: str) -> str:
    path = unquote(urlparse(url).path)
    name = path.rsplit("/", 1)[-1]
    # Reject path traversal / empty names before they reach a COS key.
    if not name or name in {".", ".."} or "/" in name or "\\" in name:
        return ""
    return name


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def download(url: str, target: Path, max_bytes: int, sha256_expected: str | None,
             size_expected: int | None) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    request = Request(url, headers={"User-Agent": UA, "Accept": "*/*"})
    with urlopen(request, timeout=60) as response:
        status = getattr(response, "status", 200)
        if status < 200 or status >= 300:
            raise RuntimeError(f"HTTP {status} for {url}")
        length = response.headers.get("Content-Length")
        declared = int(length) if length and length.isdigit() else None
        if declared and declared > max_bytes:
            raise RuntimeError(f"refusing {declared} bytes from {url}")
        with target.open("wb") as output:
            written = 0
            while True:
                chunk = response.read(1024 * 1024)
                if not chunk:
                    break
                written += len(chunk)
                if written > max_bytes:
                    raise RuntimeError(f"download exceeded {max_bytes} bytes: {url}")
                output.write(chunk)
    if target.stat().st_size == 0:
        raise RuntimeError(f"empty download: {url}")
    if size_expected and size_expected > 0 and target.stat().st_size != size_expected:
        raise RuntimeError(
            f"size mismatch for {target.name}: expected {size_expected}, got {target.stat().st_size}"
        )
    if sha256_expected:
        actual = sha256(target)
        if actual.lower() != sha256_expected.lower():
            raise RuntimeError(
                f"SHA-256 mismatch for {target.name}: expected {sha256_expected}, got {actual}"
            )


class Uploader:
    def __init__(self, args: argparse.Namespace) -> None:
        self.kind = args.uploader
        self.coscmd = args.coscmd
        self.rclone = args.rclone
        self.rclone_config = args.rclone_config
        self.rclone_remote = args.rclone_remote.rstrip("/")

    def upload(self, local: Path, key: str) -> None:
        if self.kind == "rclone":
            if not self.rclone_remote:
                raise RuntimeError("--rclone-remote is required for the rclone uploader")
            command = [self.rclone]
            if self.rclone_config:
                command += ["--config", self.rclone_config]
            command += [
                "copyto", str(local), f"{self.rclone_remote}/{key}",
                "--s3-no-check-bucket", "--s3-acl", "public-read",
            ]
        else:
            command = [self.coscmd, "upload", "-f", str(local), key]
        result = subprocess.run(command, text=True, capture_output=True, timeout=1800)
        if result.returncode != 0:
            raise RuntimeError(
                f"{self.kind} upload failed for {key}: "
                f"{result.stderr.strip() or result.stdout.strip()}"
            )
        log(f"  COS uploaded {key}")


def clone(repo: str, destination: Path) -> None:
    if destination.is_dir():
        return
    destination.parent.mkdir(parents=True, exist_ok=True)
    result = subprocess.run(
        ["git", "clone", "--depth", "1", repo, str(destination)],
        text=True, capture_output=True, timeout=300
    )
    if result.returncode != 0:
        raise RuntimeError(f"git clone failed for {repo}: {result.stderr.strip()}")


def mirror_entry(entry: dict, kind: str, cache: Path, upload: bool, uploader: Uploader) -> bool:
    """Download the first usable package and rewrite its catalog URLs.

    Returns True when at least one package was mirrored.  A failed community
    package is logged and left unchanged rather than failing the whole sync.
    """
    urls = [entry.get("downloadUrl"), entry.get("fallbackUrl")]
    urls = [url for url in urls if isinstance(url, str) and url.startswith(("http://", "https://"))]
    original = urls[0] if urls else ""
    for url in urls:
        name = basename(url)
        if not name:
            continue
        target = cache / kind / name
        try:
            if not target.is_file():
                log(f"  downloading {name}")
                download(
                    url,
                    target,
                    MAX_APP_BYTES if kind == "apps" else MAX_MODULE_BYTES,
                    entry.get("sha256") if isinstance(entry.get("sha256"), str) else None,
                    entry.get("sizeBytes") if isinstance(entry.get("sizeBytes"), int) else None,
                )
            elif entry.get("sha256"):
                expected = entry["sha256"]
                actual = sha256(target)
                if actual.lower() != expected.lower():
                    target.unlink()
                    log(f"  stale cache {name}, retrying")
                    continue
            if upload:
                uploader.upload(target, f"store/{kind}/{name}")
            entry["downloadUrl"] = f"{COS_BASE}/{kind}/{name}"
            entry["fallbackUrl"] = original if original and original != entry["downloadUrl"] else None
            return True
        except Exception as error:  # noqa: BLE001 - keep syncing other packages
            log(f"  WARN {entry.get('id')}: {error}")
    return False


def mirror_catalog(path: Path, kind: str, cache: Path, upload: bool, uploader: Uploader) -> tuple[dict, int]:
    data = json.loads(path.read_text(encoding="utf-8"))
    entries = data.get("modules") if kind == "modules" else data.get("apps")
    if not isinstance(entries, list):
        raise RuntimeError(f"{path.name}: expected a list of entries")
    mirrored = 0
    for entry in entries:
        if not isinstance(entry, dict):
            continue
        if mirror_entry(entry, kind, cache, upload, uploader):
            mirrored += 1
    data["updatedAt"] = int(time.time())
    return data, mirrored


def write_json(path: Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--modules-dir", help="local shizukux-modules checkout")
    parser.add_argument("--apps-dir", help="local shizukux-apps checkout")
    parser.add_argument("--work-dir", default=".store-sync-work")
    parser.add_argument("--uploader", choices=("coscmd", "rclone"), default="coscmd")
    parser.add_argument("--coscmd", default="coscmd")
    parser.add_argument("--rclone", default="rclone")
    parser.add_argument("--rclone-config", default="")
    parser.add_argument("--rclone-remote", default="")
    parser.add_argument("--no-upload", action="store_true")
    parser.add_argument("--upload", action="store_true", help=argparse.SUPPRESS)
    parser.add_argument("--refresh-repos", action="store_true",
                        help="clone the two store repositories when the dirs are omitted")
    args = parser.parse_args()

    work = Path(args.work_dir).resolve()
    cache = work / "cache"
    output = work / "catalogs"
    cache.mkdir(parents=True, exist_ok=True)
    output.mkdir(parents=True, exist_ok=True)

    if args.modules_dir:
        modules_dir = Path(args.modules_dir).resolve()
    else:
        modules_dir = work / "shizukux-modules"
        clone(MODULES_REPO, modules_dir)
    if args.apps_dir:
        apps_dir = Path(args.apps_dir).resolve()
    else:
        apps_dir = work / "shizukux-apps"
        clone(APPS_REPO, apps_dir)

    uploader = Uploader(args)

    modules, module_count = mirror_catalog(
        modules_dir / "modules.json", "modules", cache, not args.no_upload, uploader
    )
    community, community_count = mirror_catalog(
        modules_dir / "community.json", "modules", cache, not args.no_upload, uploader
    )
    apps, app_count = mirror_catalog(
        apps_dir / "apps.json", "apps", cache, not args.no_upload, uploader
    )

    write_json(output / "modules.json", modules)
    write_json(output / "community.json", community)
    write_json(output / "apps.json", apps)

    if not args.no_upload:
        for name in ("modules.json", "community.json", "apps.json"):
            uploader.upload(output / name, f"store/{name}")

    log(
        "sync complete: "
        f"modules={module_count}/{len(modules['modules'])}, "
        f"community={community_count}/{len(community['modules'])}, "
        f"apps={app_count}/{len(apps['apps'])}"
    )
    if module_count + community_count + app_count == 0:
        return 1
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as exc:  # noqa: BLE001
        print(f"store sync failed: {exc}", file=sys.stderr)
        sys.exit(1)
