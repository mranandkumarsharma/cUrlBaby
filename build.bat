@echo off
setlocal
cd /d "%~dp0"
where javac >nul 2>&1 || (echo Error: a JDK 17 or newer is required. & exit /b 1)
if exist bin rd /s /q bin
mkdir bin
set "SOURCES=%TEMP%\curlbaby-sources-%RANDOM%.txt"
(for %%f in (src\com\curlbaby\*.java) do @echo src/com/curlbaby/%%~nxf) > "%SOURCES%"
javac --release 17 -encoding UTF-8 -cp "lib/*" -d bin @"%SOURCES%"
set "RESULT=%ERRORLEVEL%"
del "%SOURCES%"
exit /b %RESULT%
