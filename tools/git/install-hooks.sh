#!/bin/sh
# One-time setup per clone: use the versioned hooks in Tools/git/hooks (shared by all worktrees).
set -e
git config core.hooksPath Tools/git/hooks
echo "core.hooksPath = $(git config --get core.hooksPath)"
