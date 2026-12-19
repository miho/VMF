@echo off
setlocal
pushd "%~dp0"
if errorlevel 1 exit /b %errorlevel%

echo Building the generator, runtime and Gradle plugin
call gradlew.bat clean publishToMavenLocal --no-daemon %*
if errorlevel 1 goto finish

echo Building Jackson
call gradlew.bat -p targets\java\jackson clean publishToMavenLocal --no-daemon %*

:finish
set "buildStatus=%errorlevel%"
popd
exit /b %buildStatus%
