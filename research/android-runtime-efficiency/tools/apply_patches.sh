#!/usr/bin/env bash
# Apply the unapplied runtime-efficiency patch series to a scratch/integration worktree.
# Usage: bash apply_patches.sh <path-to-worktree-at-19bef46>
# Refuses to run on the research branch worktree or if any patch does not apply cleanly.
set -euo pipefail
if [ $# -lt 1 ]; then echo "usage: $0 <worktree-at-19bef46>"; exit 2; fi
WT="$1"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
if [ ! -d "$WT/.git" ] && [ ! -f "$WT/.git" ]; then echo "not a git worktree: $WT" >&2; exit 2; fi
BRANCH="$(git -C "$WT" rev-parse --abbrev-ref HEAD 2>/dev/null || true)"
if [ "$BRANCH" = "research/android-runtime-efficiency" ]; then echo "refusing to patch the research branch worktree" >&2; exit 2; fi
for p in "$HERE"/patches/0*.patch; do
  echo "checking $(basename "$p")"
  git -C "$WT" apply --check "$p"
done
for p in "$HERE"/patches/0*.patch; do
  echo "applying $(basename "$p")"
  git -C "$WT" apply "$p"
done
echo "Applied 01..05. Now run the project's Gradle tests/lint/APK build in the integration worktree."
