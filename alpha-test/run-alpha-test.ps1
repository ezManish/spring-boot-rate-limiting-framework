# Standalone Alpha-Test Runner for TrafficControl 0.1.0-beta.4 (from Maven Central)
# Usage: .\run-alpha-test.ps1

$ErrorActionPreference = "Stop"
$baseUrl = "http://localhost:8090"

Write-Host "`n=== 1. Building & Starting Standalone Alpha-Test App (port 8090) ===" -ForegroundColor Cyan
mvn -f "$PSScriptRoot\pom.xml" -q compile
if ($LASTEXITCODE -ne 0) { throw "Maven compile failed." }

$proc = Start-Process -FilePath "mvn" -ArgumentList "-f `"$PSScriptRoot\pom.xml`" -q spring-boot:run" -PassThru -NoNewWindow

try {
    $ready = $false
    for ($i = 1; $i -le 45; $i++) {
        try {
            $h = Invoke-WebRequest -Uri "$baseUrl/actuator/health" -UseBasicParsing -TimeoutSec 2
            if ($h.StatusCode -eq 200) { $ready = $true; break }
        } catch {
            Start-Sleep -Seconds 1
        }
    }
    if (-not $ready) { throw "Alpha-test app did not start within 45 seconds." }
    Write-Host "Server UP at $baseUrl`n" -ForegroundColor Green

    Write-Host "=== 2. Testing @RateLimit(TOKEN_BUCKET, 5/min) on GET /api/orders ===" -ForegroundColor Cyan
    for ($r = 1; $r -le 6; $r++) {
        try {
            $resp = Invoke-WebRequest -Uri "$baseUrl/api/orders" -UseBasicParsing
            Write-Host ("  Req #{0}: HTTP {1} | Limit={2}, Remaining={3}" -f $r, $resp.StatusCode, $resp.Headers["X-RateLimit-Limit"], $resp.Headers["X-RateLimit-Remaining"]) -ForegroundColor Green
        } catch {
            $er = $_.Exception.Response
            $body = (New-Object System.IO.StreamReader($er.GetResponseStream())).ReadToEnd()
            Write-Host ("  Req #{0}: HTTP {1} | Retry-After={2}s | Body={3}" -f $r, [int]$er.StatusCode, $er.Headers["Retry-After"], $body) -ForegroundColor Yellow
        }
    }

    Write-Host "`n=== 3. Testing @RateLimit(GCRA, 4/min) on GET /api/search ===" -ForegroundColor Cyan
    for ($r = 1; $r -le 5; $r++) {
        try {
            $resp = Invoke-WebRequest -Uri "$baseUrl/api/search" -UseBasicParsing
            Write-Host ("  Req #{0}: HTTP {1} | Limit={2}, Remaining={3}" -f $r, $resp.StatusCode, $resp.Headers["X-RateLimit-Limit"], $resp.Headers["X-RateLimit-Remaining"]) -ForegroundColor Green
        } catch {
            $er = $_.Exception.Response
            Write-Host ("  Req #{0}: HTTP {1} | Retry-After={2}s" -f $r, [int]$er.StatusCode, $er.Headers["Retry-After"]) -ForegroundColor Yellow
        }
    }

    Write-Host "`n=== 4. Testing @RateLimitPolicy('login', 3/min) on POST /api/login ===" -ForegroundColor Cyan
    for ($r = 1; $r -le 4; $r++) {
        try {
            $resp = Invoke-WebRequest -Method Post -Uri "$baseUrl/api/login" -UseBasicParsing
            Write-Host ("  Req #{0}: HTTP {1} | Limit={2}, Remaining={3}" -f $r, $resp.StatusCode, $resp.Headers["X-RateLimit-Limit"], $resp.Headers["X-RateLimit-Remaining"]) -ForegroundColor Green
        } catch {
            $er = $_.Exception.Response
            Write-Host ("  Req #{0}: HTTP {1} | Retry-After={2}s" -f $r, [int]$er.StatusCode, $er.Headers["Retry-After"]) -ForegroundColor Yellow
        }
    }

    Write-Host "`n=== 5. Testing @RateLimitPolicy('public-api', 5/min) on GET /api/public ===" -ForegroundColor Cyan
    for ($r = 1; $r -le 6; $r++) {
        try {
            $resp = Invoke-WebRequest -Uri "$baseUrl/api/public" -UseBasicParsing
            Write-Host ("  Req #{0}: HTTP {1} | Limit={2}, Remaining={3}" -f $r, $resp.StatusCode, $resp.Headers["X-RateLimit-Limit"], $resp.Headers["X-RateLimit-Remaining"]) -ForegroundColor Green
        } catch {
            $er = $_.Exception.Response
            Write-Host ("  Req #{0}: HTTP {1} | Retry-After={2}s" -f $r, [int]$er.StatusCode, $er.Headers["Retry-After"]) -ForegroundColor Yellow
        }
    }

    Write-Host "`n=== 6. Actuator Health ===" -ForegroundColor Cyan
    $health = Invoke-RestMethod -Uri "$baseUrl/actuator/health"
    Write-Host ("  Status: {0}" -f $health.status) -ForegroundColor Green
}
finally {
    if ($proc -and -not $proc.HasExited) {
        $ErrorActionPreference = "Continue"
        try {
            & taskkill /F /T /PID $proc.Id 2>&1 | Out-Null
        } catch {
            Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
        }
    }
}
