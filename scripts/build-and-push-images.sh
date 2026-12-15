#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

apps=(api-app ingest-app store-app ui-app)

container_cli="${CONTAINER_CLI:-}"
if [[ -z "$container_cli" ]]; then
  if command -v docker >/dev/null 2>&1; then
    container_cli=docker
  elif command -v podman >/dev/null 2>&1; then
    container_cli=podman
  else
    echo "docker or podman is required to build the native builder image" >&2
    exit 1
  fi
fi

echo "Building and pushing native builder image"
"$container_cli" build -f docker/native-builder/Dockerfile -t ghcr.io/howruck/gtfsynq-native-builder:25 .
"$container_cli" push ghcr.io/howruck/gtfsynq-native-builder:25

for app in "${apps[@]}"; do
  echo "Building and pushing JVM image for ${app}"
  ./gradlew ":${app}:imageBuild" \
    -Dquarkus.container-image.push=true

  echo "Building and pushing native image for ${app}"
  ./gradlew ":${app}:imageBuild" \
    -Dquarkus.container-image.push=true \
    -Dquarkus.container-image.name="gtfsynq-${app}-native" \
    -Dquarkus.native.enabled=true \
    -Dquarkus.native.container-build=true \
    -Dquarkus.package.jar.enabled=false
done
