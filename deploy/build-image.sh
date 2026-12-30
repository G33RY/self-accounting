#!/usr/bin/env bash
# Builds the app image for the server (linux/amd64) from deploy/Dockerfile. deploy/ship.sh runs this;
# run it alone to test a build.
#   deploy/build-image.sh <image>       e.g. deploy/build-image.sh accounting-app:test
# Environment:
#   FRONTEND              build | none (default: build when frontend/package.json exists, otherwise none)
set -euo pipefail

image=${1:?usage: $0 <image, e.g. accounting-app:test>}

root=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
cd "$root"

if [[ -z ${FRONTEND:-} ]]; then
	FRONTEND=none
	[[ -f frontend/package.json ]] && FRONTEND=build
fi

echo "== building $image (linux/amd64, FRONTEND=$FRONTEND)"
docker buildx build --platform linux/amd64 --file deploy/Dockerfile \
	--build-arg "FRONTEND=$FRONTEND" --tag "$image" --load .
echo "== $image built"
