@echo off
rem HomelabInv CLI launcher (SPEC-UPDATE 5.1): runs lib\<jar in current.txt>. Needs Java 21.
setlocal
set "BASE=%~dp0"
if exist "%BASE%current.txt" (
  if /I "%~1"=="agent" if exist "%BASE%update-status.json" call "%BASE%update-guard.cmd" "%BASE%"
  set /p JARNAME=<"%BASE%current.txt"
) else (
  set "JARNAME="
)
if defined JARNAME (set "JAR=%BASE%lib\%JARNAME%") else (set "JAR=%BASE%homelabinv-cli.jar")
if defined JAVA_HOME (set "JAVA=%JAVA_HOME%\bin\java") else (set "JAVA=java")
"%JAVA%" -Xmx256m -Dfile.encoding=UTF-8 %HLINV_JAVA_OPTS% -jar "%JAR%" %*
exit /b %ERRORLEVEL%
