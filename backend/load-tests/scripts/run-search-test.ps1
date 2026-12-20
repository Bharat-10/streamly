# Runs the Elasticsearch search test, then the same 200 typo searches as a plain SQL LIKE query for comparison.
# Usage (from backend\load-tests):  powershell -ExecutionPolicy Bypass -File .\scripts\run-search-test.ps1
Set-Location $PSScriptRoot
k6 run search-test.js

Write-Host ""
Write-Host "Baseline: the same 200 typo searches with SQL LIKE '%query%':" -ForegroundColor Cyan
Get-Content -Raw ..\data\like-baseline.sql | docker exec -i streamly-mysql-1 mysql -uroot -proot streamly 2>$null
