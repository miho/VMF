#!/bin/sh
set -eu

cd "$(dirname "$0")"

echo "Building and testing the generator, runtime and Gradle plugin"
sh ./gradlew clean test compilePerformanceBenchmarks publishToMavenLocal --no-daemon "$@"

echo "Building and testing the Maven plugin"
(cd maven-plugin && sh ./maven.sh clean install "$@")

echo "Building and testing the Protobuf codec"
sh ./gradlew -p targets/java/protobuf clean test license publishToMavenLocal --no-daemon "$@"

# Explicit local opt-in for the reference applications under advanced/.
if [ "${VMF_TEST_GRPC:-0}" = 1 ]; then
    sh ./gradlew -p advanced/grpc/java clean test --no-daemon "$@"
    sh ./gradlew :vmf:verifyGrpcPolyglot :vmf:verifyPackedGrpc --no-daemon "$@"
fi

echo "Testing generated models"
(cd test-suite && sh ./gradlew clean test --no-daemon "$@")

echo "Testing generated models in a Maven build"
(cd test-suite && sh ./maven.sh clean verify "$@")

echo "Building and testing Jackson integration"
(cd targets/java/jackson && sh ./gradlew clean test verifyPackagedJackson verifyJacksonCompatibility publishToMavenLocal --no-daemon "$@")
