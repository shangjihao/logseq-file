# Build-Desktop-Release Single-Platform (`macos-arm64`) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Enable `Build-Desktop-Release` to build and release `macos-arm64` (and other single-OS presets) independently, with optional E2E skipping, while keeping full multi-platform releases backward-compatible.

**Architecture:** Extend `.github/workflows/build-desktop-release.yml` with `platforms` and `run-e2e` inputs, gate platform and E2E jobs via `if:` expressions, export `version` from `compile-cljs`, and make `nightly-release` and `release` jobs tolerate skipped build/E2E jobs with safe artifact downloads, conditional `RELEASES` handling, and `nullglob`-based `SHA256SUMS.txt` generation.

**Tech Stack:** GitHub Actions YAML, Bash, Ruby (`yaml` stdlib for verification).

**Spec:** `docs/superpowers/specs/2026-12-24-macos-arm64-release-workflow-design.md`

## Global Constraints

- `workflow_dispatch` must have at most 10 inputs (9 after adding `platforms` and `run-e2e`).
- Default behavior (`platforms: "all"`, `run-e2e: true`) must preserve existing full multi-platform release behavior.
- Release jobs must never run if `compile-cljs` did not succeed, if any non-skipped upstream job failed/cancelled, or if zero platform jobs succeeded.
- `VERSION` in `release` must not depend on Linux build jobs.
- `RELEASES` processing and `sha256sum` generation must not fail when Windows/Linux/macOS/Android artifacts are absent.

## Review Focus

- `workflow_dispatch` input count & defaults: `platforms` (`choice`: `all`, `macos-arm64`, `macos`, `linux`, `windows`, default `all`) and `run-e2e` (`boolean`, default `true`), total inputs `<= 10`.
- Release gating logic under failure/cancellation: `nightly-release` and `release` must block on any `failure` or `cancelled` dependency and block when all platform jobs are `skipped`.
- `VERSION` resolution without Linux: `compile-cljs` exports `outputs.version` and `release` writes `./VERSION` from `needs.compile-cljs.outputs.version`.
- `RELEASES` guard without Windows: `release` runs `sed` and checksum on `RELEASES` only when `[ -f RELEASES ]`.
- `SHA256SUMS.txt` with subset of platforms: shell script uses `shopt -s nullglob` and succeeds cleanly when only `Logseq-OG-darwin-arm64-*.dmg`/`.zip` exist (and fails cleanly if zero checksumable artifacts exist).

---

### Task 1: Add platform/E2E selection and partial-platform release support to `build-desktop-release.yml`

**Files:**
- Modify: `.github/workflows/build-desktop-release.yml`

**Interfaces:**
- Consumes: existing `compile-cljs`, `e2e-test`, `build-linux-x64`, `build-linux-arm64`, `build-windows`, `build-macos-x64`, `build-macos-arm64`, `build-android`, `nightly-release`, `release` jobs in `.github/workflows/build-desktop-release.yml`.
- Produces:
  - `workflow_dispatch.inputs.platforms` (`choice`: `all`, `macos-arm64`, `macos`, `linux`, `windows`; default `"all"`).
  - `workflow_dispatch.inputs.run-e2e` (`boolean`; default `true`).
  - `jobs.compile-cljs.outputs.version` (`${{ steps.ref.outputs.version }}`).

- [ ] **Step 1: Add `platforms` and `run-e2e` inputs and update `concurrency.group`**

In `.github/workflows/build-desktop-release.yml`:
- Add `platforms` (`choice`, required `true`, options `all`, `macos-arm64`, `macos`, `linux`, `windows`, default `"all"`) and `run-e2e` (`boolean`, required `true`, default `true`) under `on.workflow_dispatch.inputs`.
- Update `concurrency.group` to `${{ github.workflow }}-${{ github.event.inputs.build-target || 'schedule' }}-${{ github.event.inputs.platforms || 'all' }}-${{ github.event.inputs.git-ref || github.ref }}`.

- [ ] **Step 2: Export `version` from `compile-cljs` and gate E2E and desktop platform jobs**

In `.github/workflows/build-desktop-release.yml`:
- Add `outputs: version: ${{ steps.ref.outputs.version }}` to `jobs.compile-cljs`.
- Add `if:` conditions to:
  - `e2e-test`: `github.event_name == 'schedule' || github.event.inputs.run-e2e == 'true'`
  - `build-linux-x64`: `github.event_name == 'schedule' || github.event.inputs.platforms == 'all' || github.event.inputs.platforms == 'linux'`
  - `build-linux-arm64`: `github.event_name == 'schedule' || github.event.inputs.platforms == 'all' || github.event.inputs.platforms == 'linux'`
  - `build-windows`: `github.event_name == 'schedule' || github.event.inputs.platforms == 'all' || github.event.inputs.platforms == 'windows'`
  - `build-macos-x64`: `github.event_name == 'schedule' || github.event.inputs.platforms == 'all' || github.event.inputs.platforms == 'macos'`
  - `build-macos-arm64`: `github.event_name == 'schedule' || github.event.inputs.platforms == 'all' || github.event.inputs.platforms == 'macos' || github.event.inputs.platforms == 'macos-arm64'`

- [ ] **Step 3: Update `nightly-release` and `release` jobs for partial-platform releases**

In `.github/workflows/build-desktop-release.yml`:
- Add `compile-cljs` to `needs:` on both `nightly-release` and `release`.
- Update `if:` on both jobs so that:
  - `needs.compile-cljs.result == 'success'`
  - Every build/test job (`build-macos-x64`, `build-macos-arm64`, `build-linux-x64`, `build-linux-arm64`, `build-windows`, `build-android`, `e2e-test`) is `== 'success' || == 'skipped'`
  - At least one of `build-macos-x64`, `build-macos-arm64`, `build-linux-x64`, `build-linux-arm64`, `build-windows`, `build-android` is `== 'success'`
- Gate every `actions/download-artifact@v8` step in both jobs with `if: needs.<job>.result == 'success'`.
- In `release`:
  - Replace `Retrieve tag version` (`cat VERSION`) with setting `version=${{ needs.compile-cljs.outputs.version }}` and writing `./VERSION`.
  - Guard `Fix .nupkg name in RELEASES file` with `if [ -f RELEASES ]; then ... fi`.
- In both `nightly-release` and `release`:
  - Replace the `Generate SHA256 checksums` script with a `shopt -s nullglob` loop over existing patterns (`*-darwin-*`, `*-win-*`, `*-linux-*`, `*.apk`, plus `RELEASES` in `release`) that errors if no artifact files were found and writes `SHA256SUMS.txt` cleanly for any subset of platforms.

- [ ] **Step 4: Verify YAML structure, expression guards, and shell script behavior**

Run a Ruby + Bash verification command checking:
1. Valid YAML syntax and `workflow_dispatch.inputs.size <= 10` with exact `platforms` options and defaults.
2. `compile-cljs` defines `outputs.version`.
3. All desktop/E2E jobs have expected `if:` guards.
4. Both `nightly-release` and `release` include `compile-cljs` in `needs`, guard all `download-artifact` steps, require at least one succeeded build job, and block on `failure`/`cancelled`.
5. `bash -n` passes on the checksum and `RELEASES` scripts, and executing the checksum script in a temp dir containing only `Logseq-OG-darwin-arm64-1.0.1.dmg` and `.zip` produces a valid `SHA256SUMS.txt` with exit code 0.
6. Run `git diff --check` to ensure no trailing whitespace or formatting issues.

Expected: All assertions pass with exit code 0.

- [ ] **Step 5: Commit**

```bash
git add .github/workflows/build-desktop-release.yml docs/superpowers/plans/2026-12-24-macos-arm64-release-workflow.md
git commit -m "ci: support single-platform macos-arm64 and optional E2E in desktop release workflow"
```
