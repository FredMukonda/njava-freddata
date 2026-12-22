@echo off
rem Builds jar\freddata.jar from src\. Finds NJava next to this folder or one level up (JavEcon\NJava), or set NJAVA to it.
setlocal enabledelayedexpansion
if "%NJAVA%"=="" set "NJAVA=%~dp0..\NJava"
if not exist "%NJAVA%\lib\njava.jar" set "NJAVA=%~dp0..\..\NJava"
set "CP="
for %%f in ("%NJAVA%\lib\*.jar") do set "CP=!CP!;%%f"
java -cp "!CP:~1!" -Dnjava.home="%NJAVA%" njava.Pkg build "%~dp0."
