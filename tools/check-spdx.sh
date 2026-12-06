#!/bin/sh
# SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
# SPDX-License-Identifier: GPL-3.0-or-later

# Every hand-written source file states its copyright and license in its top 5 lines.
set -eu
cd "$(dirname "$0")/.."
files=$(
  if git rev-parse --is-inside-work-tree >/dev/null 2>&1 && [ -n "$(git ls-files)" ]; then
    git ls-files '*.rs' '*.kt' '*.kts' '*.gradle' '*.sh' '*.py' '*.css'
  else
    find . -path './target' -prune -o -path './.git' -prune -o -path './ui-wear-os/build' -prune -o \
      -type f \( -name '*.rs' -o -name '*.kt' -o -name '*.kts' -o -name '*.gradle' -o -name '*.sh' -o -name '*.py' -o -name '*.css' \) -print
  fi
)
# REUSE-IgnoreStart
missing=$(printf '%s\n' "$files" | while IFS= read -r f; do
  [ -n "$f" ] || continue
  head -n 5 "$f" | grep -q 'SPDX-FileCopyrightText:' &&
    head -n 5 "$f" | grep -q 'SPDX-License-Identifier:' ||
    echo "$f"
done)
# REUSE-IgnoreEnd
if [ -n "$missing" ]; then
  echo "These files have no SPDX lines at the top:" >&2
  printf '%s\n' "$missing" >&2
  exit 1
fi
echo "SPDX lines ok"
