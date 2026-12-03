# AGENTS.md — Engineering, Co-Maintainer & AI Contributor Guidelines

Welcome to **TotalDrop Wear OS** (`https://github.com/totaldrop-app/totaldrop-wearos`),
part of the **TotalDrop** multi-repository ecosystem (`https://github.com/totaldrop-app`).
Every human engineer and AI coding agent working in this repository MUST follow
these rules without exception:

1. **Co-Maintainers & Mandatory Mutual Review (`GOVERNANCE.md`):**
   - The two Core Maintainers of TotalDrop are **Ozan (`@ozdil`)** and **Sadık (`@sadikkuzu`)**.
   - **NEVER push directly to `main`.** Direct pushes, force-pushes, and self-merges
     are forbidden (`main` and `main review` repository rulesets enforce linear
     rebase merges with zero bypass actors).
   - Every change (code, CI workflows, packaging recipes, localization, security
     policy, or documentation) MUST start from an English GitHub Issue, run on a
     short-lived topic branch (`feat/...`, `fix/...`, `pkg/...`, `gov/...`, `docs/...`),
     open an English Pull Request requesting the co-maintainer (`--reviewer sadikkuzu`
     when authored under `@ozdil`, and `--reviewer ozdil` when authored under
     `@sadikkuzu`), pass the required `CI` status check (`100% GREEN`), and
     **obtain the other maintainer's explicit `APPROVED` review before rebase-merging**.

2. **100% English on GitHub (`ADR 0019`):**
   - Write all code, comments, docstrings, commit messages, branch names, pull
     requests, issues, review comments, CI workflows, and documentation in
     **English**.
   - Never introduce non-English filenames or governance documents inside this
     repository (user-facing 35-language translations under `l10n/` are the sole
     intentional localization files).

3. **Security & Architecture Invariants (`ADR 0027`):**
   - All cryptography, PAKE (`CPace`), post-quantum hybrid handshakes
     (`Noise XXpsk3` + `ML-KEM-768`), wire parsers, and path-confinement helpers
     live strictly in safe Rust (`crates/totaldrop-{crypto,proto,core,l10n}`) with
     `unsafe_code = "forbid"`.
   - `crates/totaldrop-wear-jni` is the sole audited JNI boundary (`unsafe_op_in_unsafe_fn = "deny"`,
     `undocumented_unsafe_blocks = "deny"`), using an opaque monotonic `u64` handle
     registry (never raw heap pointers across JNI) and `std::panic::catch_unwind`.
   - Kotlin UI (`ui-wear-os/`) NEVER implements cryptography, transfer-code parsing,
     or proprietary Google Play Services (GMS) dependencies (`play-services-wearable`
     and `AD_ID` are strictly forbidden).
   - Enforce `T19` explicit-intent validation, `FLAG_SECURE` on code/QR/SAS/text
     screens, Always-On Ambient Mode secret redaction, Decline-first incoming offers,
     and prohibition of one-handed gestures on offer acceptance.

4. **Google Play Single-Listing & Sub-Platform Isolation (`ADR 0020`, `ADR 0027`):**
   - `ui-wear-os/` shares `applicationId = "app.totaldrop"` on Google Play's Wear OS
     form-factor track (`android.hardware.type.watch` required, `standalone = true`),
     with non-overlapping `versionCode >= 30_000_000` (`versions.json` is the single
     source of truth).
   - Keep all 4 `subplatforms/<format>/<arch>/` units reproducible (`SOURCE_DATE_EPOCH`),
     16 KB ELF page-aligned on 64-bit ABIs (`arm64-v8a`, `x86_64`), and verified
     via Sigstore build provenance + `SHA256SUMS`.

5. **35-Language Parity (`ADR 0008`):**
   - All user-visible strings come from compiled-in Rust `totaldrop-l10n` across
     35 languages (including RTL `ar`, `fa`, `he`, `ur`), preserving `needs_english`
     safety fallbacks and LTR isolation on transfer codes and verification words.

6. **Quality Gates Before Every Commit:**
   - `cargo fmt --all -- --check`
   - `cargo clippy --workspace --all-targets --locked -- -D warnings`
   - `cargo test --workspace --locked`
   - `./tools/check-spdx.sh`
   - `python3 tools/verify-subplatforms.py`
   - `python3 tools/check-versions.py`
   - Never commit signing keys, `key.properties`, tokens, or `.gitleaksignore`, and
     never probe or load-test live production endpoints (`totaldrop.app`,
     `rendezvous.totaldrop.app`, `relay.totaldrop.app`).
