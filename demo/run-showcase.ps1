# Windows PowerShell or PowerShell on Windows, with Java 21 and Maven on PATH.
# From the repository root: .\demo\run-showcase.ps1 -Port 8080
param([ValidateRange(1,65535)][int]$Port=8080)
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Net.Http
Push-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
try {
    if (Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue) {
        throw "Port $Port is already in use"
    }
    mvn -q -pl demo -am package -DskipTests
    if ($LASTEXITCODE -ne 0) { throw "Maven build failed" }
    # Select the current artifact even when older versions or classifier JARs exist.
    [xml]$pom = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'pom.xml') -Raw
    $jar = Join-Path $PSScriptRoot ("target/{0}-{1}.jar" -f $pom.project.artifactId, $pom.project.parent.version)
    if (!(Test-Path -LiteralPath $jar -PathType Leaf)) { throw "Missing demo JAR: $jar" }
    $server = Start-Process java -ArgumentList ('-jar "{0}" --server.port={1} --server.address=127.0.0.1' -f $jar,$Port) -WindowStyle Hidden -PassThru
    $base = "http://127.0.0.1:$Port"
    $client = [System.Net.Http.HttpClient]::new()
    $client.Timeout = [TimeSpan]::FromSeconds(3)
    try {
        $ready=$false
        for ($i=0; $i -lt 45; $i++) {
            if ($server.HasExited) { throw "Demo exited during startup" }
            $owner=Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue
            if ($owner.OwningProcess -contains $server.Id) {
                try {
                    $health=$client.GetStringAsync("$base/actuator/health").GetAwaiter().GetResult() | ConvertFrom-Json
                    if ($health.status -eq "UP") { $ready=$true; break }
                } catch [System.Net.Http.HttpRequestException] { }
            }
            Start-Sleep -Seconds 1
        }
        if (!$ready) { throw "Demo failed readiness on port $Port" }
        foreach ($i in 1..7) {
            $response=$client.GetAsync("$base/api/public").GetAwaiter().GetResult()
            try {
                $expected=if ($i -le 5) {200} else {429}
                if ([int]$response.StatusCode -ne $expected) {throw "Request $i expected $expected, received $([int]$response.StatusCode)"}
                if ($expected -eq 429 -and (!$response.Headers.RetryAfter -or $response.Content.Headers.ContentType.MediaType -ne 'application/problem+json')) {
                    throw "Quota rejection omitted Retry-After or problem details"
                }
                Write-Host "Request $i returned $expected"
            } finally { $response.Dispose() }
        }
        $response=$client.GetAsync("$base/api/search").GetAwaiter().GetResult()
        try { $null=$response.EnsureSuccessStatusCode() } finally { $response.Dispose() }
        Write-Host "Verified health, public quota and search."
    } finally {
        $client.Dispose()
        if (!$server.HasExited) { $server.Kill(); $server.WaitForExit() }
        $server.Dispose()
    }
} finally { Pop-Location }
