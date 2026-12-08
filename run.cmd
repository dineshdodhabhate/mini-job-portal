@echo off
cd /d "%~dp0"
java --add-modules jdk.httpserver MiniJobPortal.java
if errorlevel 1 pause
