# Run on the development computer (Windows, PowerShell), from the project folder:
#   powershell -ExecutionPolicy Bypass -File deploy\xuat-du-lieu.ps1
# Produces deploy\du-lieu\marketplace.sql (the whole database) and deploy\du-lieu\uploads.tar.gz (product images),
# to be copied to the server with scp (see docs/HUONG-DAN-DEPLOY.md). The folder is git-ignored.
param(
    [string]$PgBin = "C:\Program Files\PostgreSQL\18\bin",
    [string]$PgHost = "127.0.0.1",
    [int]$PgPort = 5433,
    [string]$PgUser = "postgres",
    [string]$Database = "marketplace"
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$out = Join-Path $PSScriptRoot "du-lieu"
New-Item -ItemType Directory -Force $out | Out-Null

if (-not $env:PGPASSWORD) { $env:PGPASSWORD = Read-Host "Mật khẩu PostgreSQL của $PgUser" }

Write-Host "== Xuất database $Database"
# plain SQL, without owners/privileges: restores into the server's database as is
& (Join-Path $PgBin "pg_dump.exe") -h $PgHost -p $PgPort -U $PgUser -d $Database `
    --no-owner --no-privileges --encoding=UTF8 -f (Join-Path $out "marketplace.sql")
if ($LASTEXITCODE -ne 0) { throw "pg_dump lỗi" }

Write-Host "== Nén ảnh trong uploads\"
tar -czf (Join-Path $out "uploads.tar.gz") -C (Join-Path $root "uploads") .
if ($LASTEXITCODE -ne 0) { throw "tar lỗi" }

Get-ChildItem $out | Format-Table Name, @{ n = "MB"; e = { [math]::Round($_.Length / 1MB, 1) } }
Write-Host "Chép lên máy chủ:  scp -i <khoa.key> deploy\du-lieu\* ubuntu@<IP>:~/B2C-Market/deploy/du-lieu/"
