#!/usr/bin/env bash
# Update git remote branches and start the local Electron dev app.
set -euo pipefail

cd "$(dirname "$0")/.."

echo "==> Updating git remote branches..."
git fetch --all --prune

branch="$(git rev-parse --abbrev-ref HEAD)"
if [ "$branch" != "HEAD" ] && upstream="$(git rev-parse --abbrev-ref --symbolic-full-name '@{u}' 2>/dev/null)"; then
  echo "==> Pulling latest changes for '$branch' from '$upstream'..."
  if ! git pull --ff-only; then
    echo "Warning: could not fast-forward '$branch' from '$upstream'; continuing with current local state." >&2
  fi
else
  echo "==> No upstream configured for the current branch; skipping pull."
fi

if [ ! -d node_modules ]; then
  echo "==> Installing root dependencies..."
  pnpm install
fi

if [ ! -d static/node_modules ]; then
  echo "==> Installing static/ dependencies..."
  (cd static && pnpm install)
fi

echo "==> Starting local Electron dev app..."
exec bb dev:electron-start
