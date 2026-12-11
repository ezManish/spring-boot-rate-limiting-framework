param([int]$Port=8080)
$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
try {
    if (Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue) {
        throw "Port $Port is already in use"
    }
    mvn -q -pl demo -am package -DskipTests
    if ($LASTEXITCODE -ne 0) { throw "Maven build failed" }
    $jars = @(Get-ChildItem demo/target/trafficcontrol-demo-*.jar)
    if ($jars.Count -ne 1) { throw "Expected exactly one packaged demo JAR" }
    $server = Start-Process java -ArgumentList ('-jar "{0}" --server.port={1} --server.address=127.0.0.1' -f $jars[0].FullName,$Port) -WindowStyle Hidden -PassThru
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
