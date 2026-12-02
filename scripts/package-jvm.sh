#!/usr/bin/env bash
set -euo pipefail

repository=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
base_image=docker.io/library/eclipse-temurin:25-jre-noble
engine=${CONTAINER_ENGINE:-docker}

fail() {
    printf '%s\n' "$1" >&2
    exit 1
}

[[ $# -eq 4 ]] || fail 'Usage: bash scripts/package-jvm.sh VERSION BOOT_JAR FRONTEND_DIST OUTPUT_DIRECTORY'
version=$1
jar=$2
frontend=$3
destination=${4%/}

[[ $version =~ ^[0-9A-Za-z][0-9A-Za-z_.-]{0,63}$ ]] || fail 'VERSION must be a valid image tag of up to 64 characters.'
[[ -f $jar && -s $jar ]] || fail 'The packaged Spring Boot JAR is missing or empty.'
[[ -s $frontend/index.html && -d $frontend/assets ]] || fail 'Build the Vue frontend before packaging.'
[[ -n $destination && ! -e $destination && ! -L $destination ]] || fail 'Choose a new output directory.'

[[ $engine == docker || $engine == podman ]] || fail 'CONTAINER_ENGINE must be docker or podman.'
command -v "$engine" >/dev/null || fail "Container engine is unavailable: $engine"
base_options=(--pull=false)
if [[ $engine == podman ]]; then
    # Podman 3 can try a registry lookup for a qualified tag before resolving its local cache.
    help=$("$engine" build --help)
    if [[ $help == *--pull-never* ]]; then
        base_options=(--pull-never --from "containers-storage:$base_image")
    else
        base_options=(--pull=never)
    fi
fi
architecture=$("$engine" image inspect --format '{{.Os}}/{{.Architecture}}' "$base_image") || \
    fail "Preload $base_image for linux/amd64 before assembling artifacts."
[[ $architecture == linux/amd64 ]] || fail 'The local Java base image must target linux/amd64.'

parent=$(dirname -- "$destination")
mkdir -p -- "$parent"
scratch=$(mktemp -d -- "$parent/.jauth-package.XXXXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
mkdir -- "$scratch/context" "$scratch/artifacts"
install -m 0644 -- "$jar" "$scratch/context/jauth-hub.jar"

name=jauth-hub-$version
tag=localhost/jauth-hub:$version
"$engine" build --platform linux/amd64 "${base_options[@]}" --network none \
    -f "$repository/deploy/jvm/Dockerfile" -t "$tag" "$scratch/context"

artifacts=$scratch/artifacts
install -m 0644 -- "$scratch/context/jauth-hub.jar" "$artifacts/$name.jar"
tar -C "$frontend" -czf "$artifacts/$name-frontend.tar.gz" .
if [[ $engine == podman ]]; then
    "$engine" save --format docker-archive "$tag" | gzip -n > "$artifacts/$name-linux-amd64-image.tar.gz"
else
    "$engine" image save "$tag" | gzip -n > "$artifacts/$name-linux-amd64-image.tar.gz"
fi
(
    cd -- "$artifacts"
    sha256sum -- "$name.jar" "$name-frontend.tar.gz" "$name-linux-amd64-image.tar.gz" > SHA256SUMS
)

mv -T -n -- "$artifacts" "$destination"
[[ ! -e $artifacts ]] || fail 'The output directory appeared during packaging.'
printf 'Artifacts: %s\nImage: %s\n' "$destination" "$tag"
