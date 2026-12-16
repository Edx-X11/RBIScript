@echo off
rem RBIScript launcher (Windows). Runs rbis.jar from the same folder.
rem Put this file and rbis.jar in one folder on your PATH.
setlocal
set "JAR=%~dp0rbis.jar"
where java >nul 2>nul || (echo rbis needs Java 21 or newer: winget install EclipseAdoptium.Temurin.21.JDK 1>&2 & exit /b 1)
java -Xss64m %RBIS_JAVA_OPTS% -jar "%JAR%" %*
exit /b %ERRORLEVEL%
