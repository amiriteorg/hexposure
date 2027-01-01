#!/bin/sh
# Builds the container image with the whole toolchain. About 15 GB, needed once.
set -e
cd "$(dirname "$0")"
docker build -t hexposure-build:1 .
