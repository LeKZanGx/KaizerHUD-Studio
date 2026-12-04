@echo off
setlocal EnableExtensions
set "ROOT=%~dp0"
set "PROJ=%ROOT%plugins\KaizerExtension"
set "TOOLS=%ROOT%plugins\.tools"
set "LOG=%ROOT%build_kaizerextension_log.txt"
set "MVN_VER=3.9.9"

echo START %DATE% %TIME% > "%LOG%"

set "JDK="
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\javac.exe" set "JDK=%JAVA_HOME%"
if not defined JDK for /d %%D in ("C:\Program Files\Java\jdk-2*") do if exist "%%~D\bin\javac.exe" set "JDK=%%~D"
if not defined JDK for /d %%D in ("C:\Program Files\Eclipse Adoptium\jdk-2*") do if exist "%%~D\bin\javac.exe" set "JDK=%%~D"
if not defined JDK for /d %%D in ("C:\Program Files\Microsoft\jdk-2*") do if exist "%%~D\bin\javac.exe" set "JDK=%%~D"
if not defined JDK if exist "C:\Program Files\Java\latest\bin\javac.exe" set "JDK=C:\Program Files\Java\latest"
if not defined JDK (
  echo [X] No JDK 21 or newer found.
  goto :end
)
set "JAVA_HOME=%JDK%"
set "PATH=%JDK%\bin;%PATH%"

set "MVN="
for /f "delims=" %%M in ('where mvn.cmd 2^>nul') do if not defined MVN set "MVN=%%M"
if not defined MVN if exist "%TOOLS%\apache-maven-%MVN_VER%\bin\mvn.cmd" set "MVN=%TOOLS%\apache-maven-%MVN_VER%\bin\mvn.cmd"
if not defined MVN (
  echo [X] Maven not found. Run build_kaizercore.bat once to download portable Maven.
  goto :end
)

echo Building KaizerExtension...
cd /d "%PROJ%"
call "%MVN%" -B clean package >> "%LOG%" 2>&1
echo EXIT %ERRORLEVEL% %DATE% %TIME% >> "%LOG%"

:end
if exist "%PROJ%\target\KaizerExtension-*.jar" (
  echo [OK] plugins\KaizerExtension\target\KaizerExtension-*.jar
) else (
  echo [X] Build failed - see build_kaizerextension_log.txt
)
echo.
pause
