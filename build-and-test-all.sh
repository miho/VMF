#!/bin/sh
set -eu

cd "$(dirname "$0")"

echo "Building and testing the generator, runtime and Gradle plugin"
sh ./gradlew clean test compilePerformanceBenchmarks publishToMavenLocal --no-daemon "$@"

echo "Building and testing the Maven plugin"
(cd maven-plugin && sh ./maven.sh clean install "$@")

echo "Building and testing the Protobuf codec"
sh ./gradlew -p protobuf clean test publishToMavenLocal --no-daemon "$@"
echo "Building and testing the gRPC adapter"
sh ./gradlew -p grpc clean test publishToMavenLocal --no-daemon "$@"

# CI runs this separately after installing the non-Java toolchains.
if [ "${VMF_TEST_GRPC:-0}" = 1 ]; then
    echo "Checking Protobuf schemas and gRPC interoperability from sources and packages"
    sh ./gradlew :vmf:verifyGrpcPolyglot :vmf:verifyPackedGrpc :vmf:verifySyncGrpc --no-daemon "$@"
fi

echo "Testing generated models"
(cd test-suite && sh ./gradlew clean test --no-daemon "$@")

echo "Testing generated models in a Maven build"
(cd test-suite && sh ./maven.sh clean verify "$@")

echo "Building and testing Jackson integration"
(cd jackson && sh ./gradlew clean test verifyPackagedJackson verifyJacksonCompatibility publishToMavenLocal --no-daemon "$@")
