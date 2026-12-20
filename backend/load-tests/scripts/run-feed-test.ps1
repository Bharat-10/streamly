# Runs the feed load test and reports how many SQL SELECTs each feed request cost.
# Usage (from backend\load-tests):  powershell -ExecutionPolicy Bypass -File .\scripts\run-feed-test.ps1
Set-Location $PSScriptRoot
function Get-Selects {
    $line = docker exec streamly-mysql-1 mysql -uroot -proot -N -e "SHOW GLOBAL STATUS LIKE 'Com_select';" 2>$null
    return [int64](($line -split "\s+")[-1])
}

Write-Host "Warming up the JVM for 10 seconds (not measured)..." -ForegroundColor DarkGray
k6 run --quiet --duration 10s feed-test.js | Out-Null

$before = Get-Selects
k6 run feed-test.js
$after = Get-Selects

$summary = Get-Content -Raw .\last-feed-summary.json | ConvertFrom-Json
$queries = $after - $before
Write-Host ""
Write-Host ("MySQL SELECT queries during the test: {0}" -f $queries) -ForegroundColor Cyan
Write-Host ("SELECT queries per feed request: {0:N1}" -f ($queries / $summary.requests)) -ForegroundColor Cyan
