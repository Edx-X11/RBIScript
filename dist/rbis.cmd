@echo off
rem RBIScript launcher (Windows). Runs rbis.jar from the same folder.
rem Put this file and rbis.jar in one folder on your PATH.
setlocal
set "JAR=%~dp0rbis.jar"
where java >nul 2>nul || (echo rbis needs Java 21 or newer: winget install EclipseAdoptium.Temurin.21.JDK 1>&2 & exit /b 1)
rem Switch the console to UTF-8 while rbis runs (so ticks, arrows and box lines show properly), then put it back.
for /f "tokens=2 delims=:." %%c in ('chcp') do set "RBIS_OLDCP=%%c"
chcp 65001 >nul
java -Xss64m --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Dstdin.encoding=UTF-8 -Dsun.stdout.encoding=UTF-8 -Dsun.stderr.encoding=UTF-8 %RBIS_JAVA_OPTS% -jar "%JAR%" %*
set "RBIS_CODE=%ERRORLEVEL%"
if defined RBIS_OLDCP chcp %RBIS_OLDCP% >nul
exit /b %RBIS_CODE%
