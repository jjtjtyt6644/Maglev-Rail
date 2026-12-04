@echo off
rem Maglev Rail: build the mod, fetch the mods it works with, and open a dev Minecraft client to test it.
rem Logs go to run-client\test-log.txt (run-client is git-ignored).
cd /d "%~dp0.."
if not exist run-client\mods mkdir run-client\mods
set LOG=run-client\test-log.txt
echo === Maglev Rail test %date% %time% === > %LOG%
where java >> %LOG% 2>&1
java -version >> %LOG% 2>&1
echo JAVA_HOME=%JAVA_HOME% >> %LOG%
call :get create-1.21.1-6.0.10.jar https://cdn.modrinth.com/data/LNytGWDc/versions/UjX6dr61/create-1.21.1-6.0.10.jar
call :get alexscaves-2.0.10.jar https://cdn.modrinth.com/data/kSsLSjEt/versions/pC1MYhqR/alexscaves-2.0.10.jar
call :get citadel-1.21.1-2.7.6.jar https://cdn.modrinth.com/data/XjY0RcQj/versions/mIylVpkN/citadel-1.21.1-2.7.6.jar
echo --- gradle build --- >> %LOG%
call gradlew.bat build --console=plain >> %LOG% 2>&1
if errorlevel 1 (
  echo BUILD FAILED >> %LOG%
  exit /b 1
)
echo BUILD OK >> %LOG%
echo --- runClient --- >> %LOG%
call gradlew.bat runClient --console=plain > run-client\client-log.txt 2>&1
echo CLIENT CLOSED >> %LOG%
exit /b 0

:get
if exist run-client\mods\%1 exit /b 0
echo downloading %1 >> %LOG%
curl.exe -sSL -o run-client\mods\%1 %2 >> %LOG% 2>&1
exit /b 0
