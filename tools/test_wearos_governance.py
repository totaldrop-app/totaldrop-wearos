#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
# SPDX-License-Identifier: GPL-3.0-or-later

"""Unit tests verifying totaldrop-wearos version, SDK, manifest, and subplatform invariants."""

from __future__ import annotations

import json
import subprocess
import sys
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent


class WearOsGovernanceTests(unittest.TestCase):
    def test_versions_script_passes(self) -> None:
        res = subprocess.run(
            [sys.executable, "tools/check-versions.py"],
            cwd=REPO_ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res.returncode, 0, msg=res.stderr)
        self.assertIn("Play versionCode=30000001", res.stdout)

    def test_subplatforms_script_verifies_4_isolated_units(self) -> None:
        res = subprocess.run(
            [sys.executable, "tools/verify-subplatforms.py"],
            cwd=REPO_ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(res.returncode, 0, msg=res.stderr)
        self.assertIn("4/4 isolated units verified", res.stdout)

    def test_versions_json_play_code_does_not_collide_with_phone(self) -> None:
        data = json.loads((REPO_ROOT / "versions.json").read_text(encoding="utf-8"))
        self.assertEqual(data["application_id"], "app.totaldrop")
        self.assertGreaterEqual(data["play_version_code"], 30_000_001)
        self.assertGreaterEqual(data["min_sdk"], 34)
        self.assertGreaterEqual(data["target_sdk"], 35)


if __name__ == "__main__":
    unittest.main()
