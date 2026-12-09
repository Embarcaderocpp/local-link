@echo off
setlocal
java -jar "%~dp0dist\locallink.jar" %*
exit /b %errorlevel%
