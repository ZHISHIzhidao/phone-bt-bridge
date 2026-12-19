@echo off
chcp 65001 >nul
title 手机蓝牙桥 - 电脑端一键连接
cd /d "%~dp0"

set "ADB="
where adb >nul 2>nul && set "ADB=adb"
if not defined ADB if exist "%~dp0adb.exe" set "ADB=%~dp0adb.exe"
if not defined ADB (
  echo [错误] 没有找到 adb。
  echo 请先安装 Android Platform-Tools，或者把 adb.exe 放到本文件旁边。
  echo 下载地址：https://developer.android.com/tools/releases/platform-tools
  pause
  exit /b 1
)

echo ============================================
echo   手机蓝牙桥 · 电脑端一键连接
echo ============================================
echo.
echo [1/3] 正在检查手机连接...
%ADB% devices
echo.
echo [2/3] 正在建立 USB 端口转发 8765...
%ADB% reverse tcp:8765 tcp:8765
if errorlevel 1 (
  echo.
  echo [失败] 端口转发失败：请确认已用 USB 连接手机、已打开 USB 调试，并在手机上点了允许。
  pause
  exit /b 1
)
echo [3/3] 转发成功，正在打开控制台 http://127.0.0.1:8765 ...
start "" "http://127.0.0.1:8765/"
echo.
echo 提示：如果浏览器打不开，请确认手机上「手机蓝牙桥」已经点了「开启电脑蓝牙」。
timeout /t 8 >nul
