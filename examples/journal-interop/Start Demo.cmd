@echo off
cd /d "%~dp0"
if not exist "version.txt" (
    if not exist "build\demo\version.txt" (
        echo Build the demo first with gradlew.bat :vmf:verifyJournalDemo from the VMF repository.
        pause
        exit /b 1
    )
    cd /d "build\demo"
)
python -B server.py
if errorlevel 1 pause
