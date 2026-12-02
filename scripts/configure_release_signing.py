#!/usr/bin/env python3
"""Configure release keystore signing in the Expo-generated Android build.gradle."""

from __future__ import annotations

from pathlib import Path
import sys


def main() -> int:
    build_gradle = Path(sys.argv[1] if len(sys.argv) > 1 else "android/app/build.gradle")
    content = build_gradle.read_text(encoding="utf-8")

    release_signing_block = """        release {
            if (System.getenv("PORTALFORGE_KEYSTORE")) {
                storeFile file(System.getenv("PORTALFORGE_KEYSTORE"))
                storePassword System.getenv("PORTALFORGE_STORE_PASSWORD")
                keyAlias System.getenv("PORTALFORGE_KEY_ALIAS")
                keyPassword System.getenv("PORTALFORGE_KEY_PASSWORD")
            }
        }
"""
    target_debug = "    signingConfigs {\n        debug {"
    if target_debug not in content:
        raise RuntimeError(f"Expected signingConfigs.debug in {build_gradle}")

    content = content.replace(
        "    signingConfigs {\n",
        f"    signingConfigs {{\n{release_signing_block}",
        1,
    )

    debug_comment_target = (
        "            // Caution! In production, you need to generate your own keystore file.\n"
        "            // see https://reactnative.dev/docs/signed-apk-android.\n"
        "            signingConfig signingConfigs.debug"
    )
    replacement = (
        "            signingConfig System.getenv('PORTALFORGE_KEYSTORE') "
        "? signingConfigs.release : signingConfigs.debug"
    )
    if debug_comment_target in content:
        content = content.replace(debug_comment_target, replacement, 1)
    else:
        content = content.replace("            signingConfig signingConfigs.debug", replacement)

    build_gradle.write_text(content, encoding="utf-8")
    print(f"Configured release signingConfig in {build_gradle}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
