@echo off
chcp 65001 >nul
title Shoppi - ngrok (dia chi cong khai cho backend)
echo ============================================================
echo  Shoppi: mo duong ham ngrok toi web (cong 5173, web tu chuyen /api sang backend 8081)
echo  Dia chi cong khai: https://pencil-rewire-busboy.ngrok-free.dev
echo  Can chay truoc: backend (IntelliJ) va web (cd frontend, npm run dev).
echo  Web va app dien thoai deu dung dia chi nay. Dong cua so = tat duong ham.
echo ============================================================
ngrok http --domain=pencil-rewire-busboy.ngrok-free.dev 5173
echo.
echo ngrok da dung. Neu bao loi "authtoken" hay chay lai lenh "ngrok config add-authtoken ..." trong PowerShell.
pause
