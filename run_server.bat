@echo off
title Word Hunt Arena - Game Server (TCP 5555 / RMI 1099)
cd /d "%~dp0"
echo ==============================================================
echo   WORD HUNT ARENA - STARTING SERVER (TCP: 5555, RMI: 1099)
echo ==============================================================

if exist "WordHuntArena-all.jar" (
    java -cp "WordHuntArena-all.jar" edu.ieu.se360.wordhunt.network.GameServer %*
    pause
    exit /b %errorlevel%
)

if exist "target\WordHuntArena-all.jar" (
    java -cp "target\WordHuntArena-all.jar" edu.ieu.se360.wordhunt.network.GameServer %*
    pause
    exit /b %errorlevel%
)

if not exist "target\classes\edu\ieu\se360\wordhunt\network\GameServer.class" (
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

java -cp "target\classes;target\dependency\*" edu.ieu.se360.wordhunt.network.GameServer %*
pause
