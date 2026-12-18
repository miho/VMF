@echo off
setlocal
pushd "%~dp0"
if errorlevel 1 exit /b %errorlevel%

echo Building and testing the generator, runtime and Gradle plugin
call gradlew.bat clean test compilePerformanceBenchmarks publishToMavenLocal --no-daemon %*
if errorlevel 1 goto finish

echo Building and testing the Maven plugin
cd maven-plugin
if errorlevel 1 goto finish
call maven.bat clean install %*
if errorlevel 1 goto finish

echo Building and testing the Protobuf codec
call ..\gradlew.bat -p ..\protobuf clean test publishToMavenLocal --no-daemon %*
if errorlevel 1 goto finish

echo Building and testing the gRPC adapter
call ..\gradlew.bat -p ..\grpc clean test publishToMavenLocal --no-daemon %*
if errorlevel 1 goto finish

rem CI runs this separately after installing the non-Java toolchains.
if "%VMF_TEST_GRPC%"=="1" (
    echo Checking Protobuf schemas and gRPC interoperability from sources and packages
    call ..\gradlew.bat -p .. :vmf:verifyGrpcPolyglot :vmf:verifyPackedGrpc :vmf:verifySyncGrpc --no-daemon %*
    if errorlevel 1 goto finish
)

echo Testing generated models
cd ..\test-suite
if errorlevel 1 goto finish
call gradlew.bat clean test --no-daemon %*
if errorlevel 1 goto finish

echo Testing generated models in a Maven build
call maven.bat clean verify %*
if errorlevel 1 goto finish

echo Building and testing Jackson integration
cd ..\jackson
if errorlevel 1 goto finish
call gradlew.bat clean test verifyPackagedJackson verifyJacksonCompatibility publishToMavenLocal --no-daemon %*

:finish
set "buildStatus=%errorlevel%"
popd
exit /b %buildStatus%
