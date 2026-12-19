#!/bin/sh
set -eu

cd "$(dirname "$0")"

echo "Building the generator, runtime and Gradle plugin"
sh ./gradlew clean publishToMavenLocal --no-daemon "$@"

echo "Building Jackson"
sh ./gradlew -p targets/java/jackson clean publishToMavenLocal --no-daemon "$@"
