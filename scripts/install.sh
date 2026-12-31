#!/usr/bin/env bash
# Build the macOS DMG for Logseq OG and install the app into /Applications.
set -euo pipefail

cd "$(dirname "$0")/.."

if [[ "$(uname -s)" != "Darwin" ]]; then
  echo "Error: this script only supports macOS." >&2
  exit 1
fi

ARCH="$(uname -m)"
if [[ "$ARCH" == "x86_64" ]]; then
  ARCH="x64"
fi

SKIP_BUILD=false
OPEN_AFTER_INSTALL=false
APP_NAME="Logseq-OG"
INSTALL_DIR="/Applications"

usage() {
  cat <<EOF
Usage: $(basename "$0") [options]

Build a macOS DMG for ${APP_NAME} and install it into ${INSTALL_DIR}.

Options:
  --arch <arm64|x64>   Target architecture (default: ${ARCH})
  --skip-build         Skip building and install the existing DMG in static/out/make/
  --open               Launch ${APP_NAME} after installation
  -h, --help           Show this help message
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --arch)
      ARCH="${2:-}"
      if [[ "$ARCH" != "arm64" && "$ARCH" != "x64" ]]; then
        echo "Error: --arch must be 'arm64' or 'x64'." >&2
        exit 1
      fi
      shift 2
      ;;
    --skip-build)
      SKIP_BUILD=true
      shift
      ;;
    --open)
      OPEN_AFTER_INSTALL=true
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Error: unknown option '$1'" >&2
      usage >&2
      exit 1
      ;;
  esac
done

if [[ "$SKIP_BUILD" == "false" ]]; then
  if [[ ! -d node_modules ]]; then
    echo "==> Installing root dependencies..."
    pnpm install
  fi

  echo "==> Building static assets and CSS (gulp:build)..."
  pnpm gulp:build

  echo "==> Compiling release ClojureScript (cljs:release-electron)..."
  pnpm cljs:release-electron

  echo "==> Syncing version from src/main/frontend/version.cljs to static/package.json..."
  node -e '
    const fs = require("fs");
    const verSrc = fs.readFileSync("src/main/frontend/version.cljs", "utf8");
    const match = verSrc.match(/[0-9.]{3,}/);
    if (!match) {
      throw new Error("Could not parse version from src/main/frontend/version.cljs");
    }
    const pkgPath = "static/package.json";
    const pkg = JSON.parse(fs.readFileSync(pkgPath, "utf8"));
    pkg.version = match[0];
    fs.writeFileSync(pkgPath, JSON.stringify(pkg, null, 2) + "\n");
    console.log("Version:", pkg.version);
  '

  if [[ ! -d static/node_modules ]]; then
    echo "==> Installing static/ dependencies..."
    (cd static && pnpm install)
  fi

  echo "==> Packaging macOS DMG (arch=${ARCH})..."
  rm -rf static/out/make/*.dmg
  (cd static && pnpm exec electron-forge make --platform=darwin --arch="$ARCH" --targets=@electron-forge/maker-dmg)
fi

DMG_PATH="$(find static/out/make -maxdepth 1 -name '*.dmg' -print | head -n 1)"
if [[ -z "$DMG_PATH" || ! -f "$DMG_PATH" ]]; then
  echo "Error: no .dmg found in static/out/make/." >&2
  exit 1
fi
echo "==> Found DMG: ${DMG_PATH}"

MOUNT_DIR="$(mktemp -d /tmp/logseq-og-dmg.XXXXXX)"
cleanup() {
  if mount | grep -Fq "on ${MOUNT_DIR} "; then
    echo "==> Detaching DMG..."
    hdiutil detach "$MOUNT_DIR" -quiet || hdiutil detach "$MOUNT_DIR" -force -quiet || true
  fi
  rmdir "$MOUNT_DIR" 2>/dev/null || true
}
trap cleanup EXIT

echo "==> Mounting DMG..."
hdiutil attach "$DMG_PATH" -nobrowse -readonly -mountpoint "$MOUNT_DIR" -quiet

APP_SRC="$(find "$MOUNT_DIR" -maxdepth 1 -name '*.app' -print | head -n 1)"
if [[ -z "$APP_SRC" || ! -d "$APP_SRC" ]]; then
  echo "Error: no .app bundle found inside ${DMG_PATH}." >&2
  exit 1
fi

APP_BUNDLE_NAME="$(basename "$APP_SRC")"
APP_DST="${INSTALL_DIR}/${APP_BUNDLE_NAME}"

if pgrep -xq "$APP_NAME" || pgrep -f "${APP_DST}/Contents/MacOS/" >/dev/null 2>&1; then
  echo "==> Quitting running ${APP_NAME}..."
  osascript -e "tell application \"${APP_NAME}\" to quit" >/dev/null 2>&1 || true
  for _ in {1..20}; do
    if ! pgrep -f "${APP_DST}/Contents/MacOS/" >/dev/null 2>&1; then
      break
    fi
    sleep 0.25
  done
fi

echo "==> Installing ${APP_BUNDLE_NAME} to ${APP_DST}..."
if [[ -w "$INSTALL_DIR" ]] && [[ ! -e "$APP_DST" || -w "$APP_DST" ]]; then
  rm -rf "$APP_DST"
  ditto "$APP_SRC" "$APP_DST"
else
  echo "    (${INSTALL_DIR} requires elevated permissions; prompting for sudo)"
  sudo rm -rf "$APP_DST"
  sudo ditto "$APP_SRC" "$APP_DST"
fi

echo "==> Installed successfully: ${APP_DST}"

if [[ "$OPEN_AFTER_INSTALL" == "true" ]]; then
  echo "==> Launching ${APP_DST}..."
  open "$APP_DST"
fi
