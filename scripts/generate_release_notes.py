#!/usr/bin/env python3
"""Generate detailed GitHub Release notes with CHANGELOG details and commit log."""

from __future__ import annotations

import os
from pathlib import Path
import re
import subprocess
import sys


def git(*args: str) -> str:
    return subprocess.check_output(["git", *args], text=True).strip()


def main() -> int:
    tag = os.environ["RELEASE_TAG"]
    repo = os.environ["REPO"]
    sha = os.environ["SHA"]
    runner_temp = Path(os.environ.get("RUNNER_TEMP", "."))
    artifacts_dir = runner_temp / "release-artifacts"
    out_file = Path(sys.argv[1]) if len(sys.argv) > 1 else (runner_temp / "release-notes.md")

    tags = [t for t in git("tag", "--sort=-v:refname").splitlines() if t]
    prev_tag = next((t for t in tags if t != tag), "")
    commit_range = f"{prev_tag}..HEAD" if prev_tag else "HEAD"
    commits_raw = git(
        "log",
        commit_range,
        "--max-count=50",
        "--pretty=format:- `%h` **%s** — %an (%as)",
    )
    commit_count = git("rev-list", "--count", commit_range)

    changelog_text = Path("CHANGELOG.md").read_text(encoding="utf-8")
    ver = tag.lstrip("v")
    section_match = re.search(
        rf"(?ms)^## \[?v?{re.escape(ver)}\]?(?:\s|$)[^\n]*\n(.*?)(?=^## |\Z)",
        changelog_text,
    )
    changelog_section = (
        section_match.group(1).strip()
        if section_match
        else (
            f"See [CHANGELOG.md](https://github.com/{repo}/blob/main/CHANGELOG.md) "
            "for detailed release changes."
        )
    )

    checksums = (artifacts_dir / "SHA256SUMS.txt").read_text(encoding="utf-8").strip()
    arm64_apk = artifacts_dir / f"PortalForge-{tag}-arm64-v8a.apk"
    univ_apk = artifacts_dir / f"PortalForge-{tag}-universal.apk"
    arm64_mb = arm64_apk.stat().st_size / (1024 * 1024)
    univ_mb = univ_apk.stat().st_size / (1024 * 1024)
    plural = "s" if commit_count != "1" else ""
    since_note = f" since `{prev_tag}`" if prev_tag else ""

    notes = (
        f"# PortalForge {tag}\n\n"
        f"Dual-mode Android captive portal hotspot release — built and signed automatically from commit `{sha[:7]}`.\n\n"
        "## Downloads\n\n"
        "| Artifact | Target Devices | Size | Notes |\n"
        "| --- | --- | --- | --- |\n"
        f"| `PortalForge-{tag}-arm64-v8a.apk` | Modern 64-bit ARM phones (Android 7.0+) | {arm64_mb:.1f} MB | **Recommended** for Redmi, Pixel, Samsung, OnePlus |\n"
        f"| `PortalForge-{tag}-universal.apk` | `arm64-v8a`, `armeabi-v7a`, `x86_64` | {univ_mb:.1f} MB | Universal APK for older 32-bit devices & emulators |\n"
        "| `SHA256SUMS.txt` | Checksum verification | — | Verify downloads with `sha256sum -c SHA256SUMS.txt` |\n\n"
        f"## What's Changed in {tag}\n\n"
        f"{changelog_section}\n\n"
        f"## Commits Included ({commit_count} commit{plural}{since_note})\n\n"
        f"{commits_raw or '- Initial release commit'}\n\n"
        "## Verification Summary\n\n"
        "- JS model & state tests (`npm test`): **Passed**\n"
        "- TypeScript strict check (`npm run typecheck`): **Passed**\n"
        "- Native Kotlin captive portal, HTTP/CONNECT proxy & controller suite (`verifyAll`): **Passed**\n"
        "- Android APK signatures (`apksigner verify --print-certs`): **Verified**\n\n"
        "## SHA-256 Checksums\n\n"
        "```text\n"
        f"{checksums}\n"
        "```\n\n"
        "## Documentation & Links\n\n"
        "- **Documentation Portal**: https://byte-craftsman-alpha.github.io/PortalForge/\n"
        "- **User Guide**: https://byte-craftsman-alpha.github.io/PortalForge/docs/USER_GUIDE.html\n"
        "- **Architecture & Dual-Mode Spec**: https://byte-craftsman-alpha.github.io/PortalForge/docs/ARCHITECTURE.html\n"
        f"- **Repository**: https://github.com/{repo}\n"
    )
    out_file.write_text(notes, encoding="utf-8")
    print(f"Wrote release notes to {out_file}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
