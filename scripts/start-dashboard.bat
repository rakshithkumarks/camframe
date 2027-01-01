@echo off
title Home Hub (go2rtc)
cd /d "%~dp0"
echo ================================================
echo   Home Hub (Generic Multi-Camera Dashboard)
echo   Local URL: http://localhost:1984/
echo   Scan cameras: python scripts\discover-cameras.py --write-config go2rtc.yaml
echo ================================================
:loop
go2rtc_windows_amd64.exe -config go2rtc.yaml
echo [%date% %time%] go2rtc exited, restarting in 5 seconds...
timeout /t 5 /nobreak >nul
goto loop
