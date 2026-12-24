# Build-Desktop-Release Single-Platform (`macos-arm64`) Support Design

## Intent & Why

Enable building and releasing only the Apple Silicon (`macos-arm64`) desktop app from [`build-desktop-release.yml`](../../../.github/workflows/build-desktop-release.yml) without running Linux, Windows, Android, or (optionally) E2E jobs. Currently, a failure on Linux or Windows blocks `nightly-release` and `release` even when only the macOS ARM64 build is needed.

## Goals, Non-Goals & Anti-Goals

- **Goals**:
  - Allow selecting `macos-arm64` (and other single-OS presets or `all`) when manually triggering `Build-Desktop-Release`.
  - Allow optionally skipping `e2e-test` for fast single-platform builds.
  - Keep `all` + `run-e2e: true` as the default so full multi-platform releases remain completely backward-compatible.
  - Ensure `nightly-release`, `release`, and `non-release` all succeed cleanly when non-selected platform jobs are skipped.
- **Non-Goals**:
  - Fixing existing Linux/Windows build failures in this change.
  - Modifying `build-android.yml`, `build-ios-release.yml`, or `build-docker.yml`.
- **Anti-Goals**:
  - Exceeding GitHub Actions' `workflow_dispatch` 10-input limit.
  - Allowing a release job to publish when a selected platform job failed/cancelled or when zero artifacts were built.

## Constraints

- GitHub Actions `workflow_dispatch` supports at most 10 inputs; the workflow currently has 7, leaving room for 2 new inputs (total 9).
- `VERSION` is currently only copied into Linux build artifacts; skipping Linux breaks `release` unless `VERSION` comes from `compile-cljs`.
- `RELEASES` (Squirrel.Windows metadata) only exists when `build-windows` runs.
- `sha256sum` fails on unmatched shell globs if missing platform patterns aren't guarded.

## Approaches

1. **Approach A (Selected): Extend `.github/workflows/build-desktop-release.yml`**
   - Add `platforms` (`choice`) and `run-e2e` (`boolean`) inputs, gate platform and E2E jobs, and make `nightly-release`/`release` tolerate skipped jobs.
   - *Trade-off*: Reuses a single release pipeline for `nightly`/`beta`/`release`/`non-release` with no duplicated macOS build steps; minor merge-conflict surface if syncing upstream workflow edits.
2. **Approach B (Rejected): Add a separate `build-macos-arm64.yml` workflow**
   - *Trade-off*: Zero conflict with upstream `build-desktop-release.yml`, but duplicates CLJS compilation, macOS Electron packaging, signing, and release publishing logic.

## Design Summary

- **Inputs** (9 total):
  - `platforms` (`choice`, default `"all"`): `all`, `macos-arm64`, `macos`, `linux`, `windows`.
  - `run-e2e` (`boolean`, default `true`): controls whether `e2e-test` runs.
- **Concurrency**: Include `${{ github.event.inputs.platforms || 'all' }}` in `concurrency.group`.
- **Job Gating**:
  - `e2e-test`: runs when `schedule` or `run-e2e == 'true'`.
  - `build-linux-x64` / `build-linux-arm64`: run when `schedule` or `platforms` is `all` or `linux`.
  - `build-windows`: runs when `schedule` or `platforms` is `all` or `windows`.
  - `build-macos-x64`: runs when `schedule` or `platforms` is `all` or `macos`.
  - `build-macos-arm64`: runs when `schedule` or `platforms` is `all`, `macos`, or `macos-arm64`.
- **`compile-cljs` Output**:
  - Export `outputs.version: ${{ steps.ref.outputs.version }}`.
- **`nightly-release` & `release` Jobs**:
  - Add `compile-cljs` to `needs`.
  - Require `needs.compile-cljs.result == 'success'`, every desktop/android/e2e job to be `'success' || 'skipped'`, and at least one platform build job to be `'success'`.
  - Gate every `actions/download-artifact@v8` step on `needs.<job>.result == 'success'`.
  - In `release`: read version from `needs.compile-cljs.outputs.version` and write `./VERSION` directly; guard the `RELEASES` `sed` step with `if [ -f RELEASES ]`.
  - In both jobs: generate `SHA256SUMS.txt` using `shopt -s nullglob` so only present artifacts are hashed.

## Left to the Builder

- Exact YAML formatting, expression syntax verification, and post-edit YAML/lint checks (`python3 -c 'import yaml...'` and `typos`).
