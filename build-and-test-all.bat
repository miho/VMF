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
call ..\gradlew.bat -p ..\targets\java\protobuf clean test license publishToMavenLocal --no-daemon %*
if errorlevel 1 goto finish

rem Explicit local opt-in for the reference applications under advanced/.
if "%VMF_TEST_GRPC%"=="1" (
    call ..\gradlew.bat -p ..\advanced\grpc\java clean test --no-daemon %*
    if errorlevel 1 goto finish
    call ..\gradlew.bat -p .. :vmf:verifyGrpcPolyglot :vmf:verifyPackedGrpc --no-daemon %*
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
cd ..\targets\java\jackson
if errorlevel 1 goto finish
call gradlew.bat clean test verifyPackagedJackson verifyJacksonCompatibility publishToMavenLocal --no-daemon %*

:finish
set "buildStatus=%errorlevel%"
popd
exit /b %buildStatus%
