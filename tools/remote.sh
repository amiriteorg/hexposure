#!/bin/sh
# Runs a command in the build container on a server, with this folder's files.
#   HOST=root@server tools/remote.sh tools/build-native.sh android
set -e
cd "$(dirname "$0")/.."
: "${HOST:?set HOST to the build server}"
DIR=/opt/hexposure
rsync -a --delete --exclude .git --exclude /build --exclude /out --exclude .gradle --exclude .ccache --exclude '*/build/' ./ "$HOST:$DIR/src/"
exec ssh "$HOST" docker run --rm --init --cpus 28 --memory 96g --oom-score-adj 800 \
  -e CCACHE_DIR=/cache/ccache -e GRADLE_USER_HOME=/cache/gradle \
  -v $DIR/src:/src -v $DIR/cache:/cache -v $DIR/models:/models -w /src hexposure-build:1 "$@"
