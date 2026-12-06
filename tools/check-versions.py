#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
# SPDX-License-Identifier: GPL-3.0-or-later

"""Enforce single-source version, SDK, and Google Play versionCode parity across totaldrop-wearos (ADR 0026 & ADR 0029)."""

from __future__ import annotations

import json
import re
import sys
import tomllib
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent


def main() -> int:
    versions = json.loads((REPO_ROOT / "versions.json").read_text(encoding="utf-8"))
    version = versions["version"]
    build = int(versions["build"])
    play_base = int(versions["play_version_code_base"])
    play_code = int(versions["play_version_code"])
    app_id = versions["application_id"]
    min_sdk = int(versions["min_sdk"])
    compile_sdk = int(versions["compile_sdk"])
    target_sdk = int(versions["target_sdk"])

    assert app_id == "app.totaldrop", f"Expected shared Play applicationId 'app.totaldrop', got {app_id!r}"
    assert play_base == 30_000_000, f"Wear OS Play versionCode base must be 30_000_000, got {play_base}"
    assert play_code == play_base + build, f"play_version_code ({play_code}) != base + build ({play_base + build})"
    assert min_sdk >= 34, f"Wear OS minSdk must be >= 34 (ADR 0010 / ADR 0029), got {min_sdk}"
    assert target_sdk >= 35, f"Wear OS targetSdk must be >= 35 for Google Play, got {target_sdk}"
    assert compile_sdk >= target_sdk, f"compileSdk ({compile_sdk}) < targetSdk ({target_sdk})"

    jni_toml = tomllib.loads(
        (REPO_ROOT / "crates" / "totaldrop-wear-jni" / "Cargo.toml").read_text(encoding="utf-8")
    )
    jni_ver = jni_toml["package"]["version"]
    assert jni_ver == version, f"totaldrop-wear-jni version {jni_ver!r} != versions.json {version!r}"

    gradle_path = REPO_ROOT / "ui-wear-os" / "build.gradle.kts"
    if gradle_path.is_file():
        gradle = gradle_path.read_text(encoding="utf-8")
        checks = [
            (rf'applicationId\s*=\s*"{re.escape(app_id)}"', f"applicationId = {app_id}"),
            (rf'versionName\s*=\s*"{re.escape(version)}"', f"versionName = {version}"),
            (rf"versionCode\s*=\s*{play_code}\b", f"versionCode = {play_code}"),
            (rf"wearBuildNumber\s*=\s*{build}\b", f"wearBuildNumber = {build}"),
            (
                rf"wearVersionCodeBase\s*=\s*(?:{play_base}|30_000_000)\b",
                f"wearVersionCodeBase = {play_base}",
            ),
            (rf"minSdk\s*=\s*{min_sdk}\b", f"minSdk = {min_sdk}"),
            (rf"compileSdk\s*=\s*{compile_sdk}\b", f"compileSdk = {compile_sdk}"),
            (rf"targetSdk\s*=\s*{target_sdk}\b", f"targetSdk = {target_sdk}"),
        ]
        for pattern, desc in checks:
            assert re.search(pattern, gradle), f"ui-wear-os/build.gradle.kts missing {desc}"

    manifest_path = REPO_ROOT / "ui-wear-os" / "src" / "main" / "AndroidManifest.xml"
    if manifest_path.is_file():
        manifest = manifest_path.read_text(encoding="utf-8")
        assert 'android:name="android.hardware.type.watch"' in manifest, (
            "AndroidManifest.xml must declare android.hardware.type.watch"
        )
        assert not re.search(
            r'android\.hardware\.type\.watch[^>]*required\s*=\s*"false"', manifest
        ), "android.hardware.type.watch must NEVER set android:required=\"false\""
        assert 'android:name="com.google.android.wearable.standalone"' in manifest, (
            "AndroidManifest.xml must declare com.google.android.wearable.standalone"
        )
        assert "play-services-wearable" not in manifest, "GMS play-services-wearable is forbidden"

    for recipe_path in sorted((REPO_ROOT / "subplatforms").glob("*/*/RECIPE.toml")):
        recipe = tomllib.loads(recipe_path.read_text(encoding="utf-8"))
        assert recipe["version"] == version, f"{recipe_path} version {recipe['version']!r} != {version!r}"
        assert version in recipe["artifact_name"], f"{recipe_path} artifact_name missing {version}"
        wf = REPO_ROOT / recipe["workflow"]
        wf_text = wf.read_text(encoding="utf-8")
        assert recipe["artifact_name"] in wf_text, f"{wf} missing artifact_name {recipe['artifact_name']}"

    print(
        f"versions OK (totaldrop-wearos): {version} (build +{build}, Play versionCode={play_code}, "
        f"SDK {min_sdk}/{compile_sdk}/{target_sdk})"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
