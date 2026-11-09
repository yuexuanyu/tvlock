@echo off
chcp 65001 >nul
cd /d "%~dp0"
title 电视看护服务端

echo ============================================
echo   电视看护服务端（不装 Docker 的跑法）
echo ============================================
echo.

where python >nul 2>nul
if errorlevel 1 (
    echo [x] 没找到 Python。
    echo     请先装 Python 3.10+：https://www.python.org/downloads/windows/
    echo     安装时务必勾选 "Add python.exe to PATH"。
    echo.
    echo     或者改用 Docker：docker compose up -d --build
    pause
    exit /b 1
)

for /f "tokens=2" %%v in ('python --version 2^>^&1') do set PYVER=%%v
echo [√] Python %PYVER%

if not exist data mkdir data
echo [√] 数据目录：%cd%\data
echo.
echo 服务地址： http://127.0.0.1:8099
echo 局域网：   http://本机IP:8099
echo 异地访问： 需要隧道，见 README-部署.md 第 4 节
echo.
echo 关掉这个窗口 = 停止服务。Ctrl+C 也可以。
echo --------------------------------------------
echo.

python remote_server.py --host 0.0.0.0 --port 8099 --db "data\tvlock.db"

echo.
echo 服务已停止。
pause
