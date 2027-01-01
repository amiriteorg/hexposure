#!/bin/sh
# Our changes to the engine, as patches on top of the commits that the submodules point to.
#   tools/patches.sh save    write native/patches from the working trees
#   tools/patches.sh apply   put them into fresh checkouts
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); P=$ROOT/native/patches; mkdir -p "$P"
case "$1" in
save)
  for d in sdcpp sdcpp/ggml; do
    cd "$ROOT/native/$d"; git add -N . ; git diff --no-color --ignore-submodules HEAD > "$P/$(basename "$d").patch"; git reset -q
    printf '%s %s\n' "$(basename "$d")" "$(git rev-parse HEAD)"
  done | tee "$P/base.txt"; wc -l "$P"/*.patch ;;
apply)
  for d in sdcpp sdcpp/ggml; do cd "$ROOT/native/$d"; git apply --index "$P/$(basename "$d").patch"; done ;;
*) sed -n 2,5p "$0"; exit 2 ;;
esac
