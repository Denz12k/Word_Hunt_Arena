@echo off
title Word Hunt Arena - Player Client Launcher
cd /d "%~dp0"

if exist "WordHuntArena-all.jar" (
    start "Word Hunt Arena - Client" javaw -jar "WordHuntArena-all.jar"
    exit /b 0
)

if exist "target\WordHuntArena-all.jar" (
    start "Word Hunt Arena - Client" javaw -jar "target\WordHuntArena-all.jar"
    exit /b 0
)

if not exist "target\classes\edu\ieu\se360\wordhunt\gui\MainClientApp.class" (
    echo [INFO] Compiled classes not found. Running Maven compile + copy-dependencies...
    call mvn compile dependency:copy-dependencies
    if errorlevel 1 (
        echo [ERROR] Maven build failed. Please ensure Java 17+ and Maven are installed.
        pause
        exit /b 1
    )
) else if not exist "target\dependency\*" (
    echo [INFO] Dependencies folder not found. Copying runtime dependencies...
    call mvn dependency:copy-dependencies
    if errorlevel 1 (
        echo [ERROR] Maven dependency copy failed.
        pause
        exit /b 1
    )
)

start "Word Hunt Arena - Client" javaw -cp "target\classes;target\dependency\*" edu.ieu.se360.wordhunt.gui.MainClientApp
