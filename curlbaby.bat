@echo off
setlocal
call "%~dp0build.bat" 1>&2 || exit /b 1
java --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 -cp "%~dp0bin;%~dp0lib/*" com.curlbaby.CurlBabyApp %*
