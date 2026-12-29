<!-- SPDX-FileCopyrightText: 2026 The TotalDrop Contributors -->
<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/totaldrop-app/totaldrop/main/docs/assets/lockup-dark.svg">
  <img src="https://raw.githubusercontent.com/totaldrop-app/totaldrop/main/docs/assets/lockup-light.svg" alt="TotalDrop" width="220">
</picture>

# TotalDrop for Google Wear OS (`totaldrop-wearos`)

[![CI](https://img.shields.io/github/actions/workflow/status/totaldrop-app/totaldrop-wearos/ci.yml?branch=main&style=flat-square&label=CI&labelColor=09090B&color=27272E)](https://github.com/totaldrop-app/totaldrop-wearos/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/license-GPL--3.0--or--later-27272E?style=flat-square&labelColor=09090B)](REUSE.toml)
[![Kanban](https://img.shields.io/badge/Kanban-Project%20%231-27272E?style=flat-square&labelColor=09090B)](https://github.com/orgs/totaldrop-app/projects/1)

[totaldrop.app](https://totaldrop.app) · [Organization Profile](https://github.com/totaldrop-app) · [Core Protocol & ADRs](https://github.com/totaldrop-app/totaldrop-core) · [Governance](https://github.com/totaldrop-app/.github/blob/main/GOVERNANCE.md)

</div>

---

Standalone, 100% native **Kotlin + Jetpack Compose for Wear OS Material 3** client for **TotalDrop** ([ADR 0029](https://github.com/totaldrop-app/totaldrop-core/blob/main/docs/decisions/0029-google-wear-os.md)), backed by the shared safe Rust post-quantum transfer core (`CPace` + `Noise XXpsk3` + `ML-KEM-768` + `STREAM`) via an audited JNI boundary (`crates/totaldrop-wear-jni`).

## Highlights

- **Single Google Play Listing (`applicationId = "app.totaldrop"`):** Ships on Google Play's Wear OS form-factor track (`android.hardware.type.watch` required, `com.google.android.wearable.standalone = true`) with a non-overlapping `versionCode` space (`30_000_000 + wearBuild`) and automatic App Links verification against `https://totaldrop.app/.well-known/assetlinks.json`.
- **Zero Google Play Services (GMS) & Zero Telemetry:** No `play-services-wearable`, Firebase, or `AD_ID`. Connects directly over Watch Wi-Fi, LTE, or Bluetooth-proxied IP using TotalDrop's end-to-end encrypted protocol, requesting temporary high-bandwidth Wi-Fi during active transfers and releasing it immediately afterward.
- **Wear OS Material 3 Expressive (`minSdk 34` / `targetSdk 36`):** True black OLED `#000000` canvas, Wear OS dynamic color + Aurora dark fallback (`#A68BFF`), rotary crown/bezel input, round-screen safe insets (inscribed-square wrist QR framing), Material 3 Quick Transfer Tile (`Material3TileService`), and Watch Face shortcut complication.
- **Audited Rust JNI Boundary (`crates/totaldrop-wear-jni`):** Core protocol/crypto/l10n crates forbid `unsafe` code (`unsafe_code = "forbid"`). The JNI boundary manages lifetimes through a monotonic `u64` handle registry (never passing raw pointers to Kotlin), wraps every export in `std::panic::catch_unwind`, and ships 16 KB ELF page-aligned `.so` binaries for `arm64-v8a` and `x86_64` alongside 32-bit `armeabi-v7a`.
- **Wrist Privacy Hardening (`T19` + Ambient Redaction):** Enforces `T19` explicit-intent link validation, `FLAG_SECURE` on sensitive code/QR/SAS/text screens, Always-On Ambient Mode redaction (static Beam Drop mark + floor-rounded regional percentage only), and Decline-first offers with one-handed gestures prohibited on acceptance.
- **35-Language Parity (`ADR 0008`):** Compiled-in `totaldrop-l10n` catalogs with ICU plurals, `needs_english` safety fallback, BiDi control unveiling (`reveal_controls` / `shown_text`), and LTR isolation on transfer codes and verification words in RTL locales (`ar`, `fa`, `he`, `ur`).

## Repository Layout

```text
totaldrop-wearos/
├── .github/workflows/       # Hardened CI, 4 isolated pkg-wear-* workflows, wear-release.yml, Kanban dispatch
├── crates/
│   ├── totaldrop-crypto/    # Safe Rust (unsafe_code = "forbid") — Suite TD0
│   ├── totaldrop-proto/     # Safe Rust — Transfer codes, strict link parser, CBOR, path confinement
│   ├── totaldrop-l10n/      # Safe Rust — 35-language compiled ARB catalog & BiDi helpers
│   ├── totaldrop-core/      # Safe Rust — QUIC/UDP direct + zero-knowledge relay transfer engine
│   └── totaldrop-wear-jni/  # Audited JNI boundary (u64 handle registry, catch_unwind, libtotaldrop_wear_jni.so)
├── l10n/                    # Synced 35-language single source of truth & status.json
├── ui-wear-os/              # 100% native Kotlin + Jetpack Compose for Wear OS M3 app, Tile & Complication
├── target-arm64-v8a/        # Isolated 16 KB ELF NDK Rust build (Wear OS 5/6 64-bit watches)
├── target-armeabi-v7a/      # Isolated ARMv7+NEON NDK Rust build (32-bit Wear OS 5 watches)
├── target-x86_64/           # Isolated 16 KB ELF NDK Rust build (Wear OS CI emulators)
├── subplatforms/            # 4 isolated ADR 0020 packaging units (wear-play-aab + 3 wear-apk ABIs)
└── tools/                   # SPDX, subplatform matrix, version parity, and 16 KB ELF verifiers
```

## Verification

```bash
cargo fmt --all -- --check
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo test --workspace --locked
./tools/check-spdx.sh
python3 tools/verify-subplatforms.py
python3 tools/check-versions.py
```

## License

- Core protocol, cryptographic, and localization crates (`crates/totaldrop-{crypto,proto,core,l10n}`, `l10n/`): `MIT OR Apache-2.0`
- Wear OS JNI bridge (`crates/totaldrop-wear-jni`), Wear OS Kotlin/Compose app (`ui-wear-os/`), packaging units, and scripts: `GPL-3.0-or-later`
