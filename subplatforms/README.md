<!-- SPDX-FileCopyrightText: 2026 The TotalDrop Contributors -->
<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `totaldrop-wearos` — Isolated Targets & Sub-Platform Units

Every packaging or verification target in **`totaldrop-app/totaldrop-wearos`** follows
[ADR 0020](https://github.com/totaldrop-app/totaldrop-core/blob/main/docs/decisions/0020-modular-subplatform-matrix.md)
and [ADR 0027](https://github.com/totaldrop-app/totaldrop-core/blob/main/docs/decisions/0027-google-wear-os.md):

- Deterministic builds pinned with `SOURCE_DATE_EPOCH`.
- Isolated per-format × per-CPU/ABI recipe directories so failures or dependencies never bleed across sibling architectures.
- Verified checksums (`SHA256SUMS`), 16 KB ELF alignment on 64-bit ABIs, and keyless Sigstore build provenance (`*.sigstore.json`) generated strictly in GitHub Actions.

| Target / Unit | Status | Verification Contract |
| :--- | :--- | :--- |
| `subplatforms/wear-play-aab/universal` | Active (`0.1.0-beta.1`, `versionCode 30000001`) | Play Wear OS track AAB (`applicationId = app.totaldrop`), 16 KB ELF, `SHA256SUMS`, Sigstore provenance |
| `subplatforms/wear-apk/arm64-v8a` | Active (`0.1.0-beta.1`, `versionCode 30200001`) | 64-bit 16 KB ELF Wear APK, `SHA256SUMS`, Sigstore provenance |
| `subplatforms/wear-apk/armeabi-v7a` | Active (`0.1.0-beta.1`, `versionCode 30100001`) | 32-bit ARMv7+NEON Wear APK, `SHA256SUMS`, Sigstore provenance |
| `subplatforms/wear-apk/x86_64` | Active (`0.1.0-beta.1`, `versionCode 30400001`) | 64-bit 16 KB ELF Wear Emulator APK, `SHA256SUMS`, Sigstore provenance |
