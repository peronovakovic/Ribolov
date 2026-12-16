[CmdletBinding()]
param([ValidateSet('all', 'backend', 'web')][string]$Service = 'all')

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $projectRoot
$runtimePath = Join-Path $projectRoot '.cache/local-runtime'
[IO.Directory]::CreateDirectory($runtimePath) | Out-Null

function Invoke-Checked([string]$Executable, [string[]]$Arguments) {
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Command failed: $Executable (exit $LASTEXITCODE)" }
}

if ($Service -eq 'web') {
    # npm records the installed tree in node_modules/.package-lock.json; a newer lock file means a pull brought new dependencies.
    $installed = 'frontend/node_modules/.package-lock.json'
    if (-not (Test-Path -LiteralPath 'frontend/node_modules/vite/bin/vite.js') -or -not (Test-Path -LiteralPath $installed) -or
        (Get-Item -LiteralPath 'frontend/package-lock.json').LastWriteTimeUtc -gt (Get-Item -LiteralPath $installed).LastWriteTimeUtc) {
        Invoke-Checked 'npm.cmd' @('--prefix', 'frontend', 'ci')
    }
    Set-Location -LiteralPath (Join-Path $projectRoot 'frontend')
    Invoke-Checked 'node.exe' @('--preserve-symlinks', '--preserve-symlinks-main', 'node_modules/vite/bin/vite.js', '--configLoader', 'native', '--host', '127.0.0.1')
    exit
}
if ($Service -eq 'backend') {
    $jar = Join-Path $projectRoot 'backend/target/ribolov-backend-0.1.0-SNAPSHOT.jar'
    $sourceFiles = @(Get-ChildItem -LiteralPath (Join-Path $projectRoot 'backend/src/main') -Recurse -File)
    $sourceFiles += Get-Item -LiteralPath 'pom.xml', 'backend/pom.xml'
    $newestSource = ($sourceFiles | Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1).LastWriteTimeUtc
    if (-not (Test-Path -LiteralPath $jar) -or (Get-Item -LiteralPath $jar).LastWriteTimeUtc -lt $newestSource) {
        Invoke-Checked 'mvn.cmd' @('-pl', 'backend', '-DskipTests', 'package')
    }
    Invoke-Checked 'java.exe' @('-jar', $jar)
    exit
}

if (-not (Test-Path -LiteralPath '.env')) {
    Copy-Item -LiteralPath '.env.example' -Destination '.env'
    $bytes = New-Object byte[] 32
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    $configuration = [IO.File]::ReadAllText((Join-Path $projectRoot '.env'))
    $configuration = $configuration -replace '(?m)^INVITATION_SIGNING_KEY=.*$', ('INVITATION_SIGNING_KEY=' + [Convert]::ToBase64String($bytes))
    [IO.File]::WriteAllText((Join-Path $projectRoot '.env'), $configuration, [Text.UTF8Encoding]::new($false))
}
$settings = @{}
foreach ($line in [IO.File]::ReadAllLines((Join-Path $projectRoot '.env'))) {
    if ($line -match '^\s*([A-Z_]+)=(.*)$') { $settings[$Matches[1]] = $Matches[2].Trim() }
}
$webUrl = 'http://localhost:5174'
$backendUrl = 'http://localhost:8081'
$idpUrl = 'http://localhost:8180'
if ($settings['WEB_URL'] -ne "$webUrl/" -or $settings['SERVER_PORT'] -ne '8081' -or
    $settings['POSTGRES_PORT'] -ne '5433' -or $settings['DATABASE_URL'] -ne 'jdbc:postgresql://localhost:5433/ribolov' -or
    $settings['OIDC_ISSUER'] -ne "$idpUrl/realms/ribolov") {
    throw 'Local .env ports differ from this launcher. Expected web 5174, backend 8081, database 5433 and Keycloak 8180; review .env.example without overwriting credentials.'
}

function Test-Endpoint([string]$Url) {
    try { return (Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 3).StatusCode -eq 200 }
    catch { return $false }
}
function Wait-Endpoint([string]$Url, [int]$Seconds = 180) {
    Write-Host "Waiting for $Url (up to $Seconds seconds)..."
    $deadline = [DateTime]::UtcNow.AddSeconds($Seconds)
    while ([DateTime]::UtcNow -lt $deadline) {
        if (Test-Endpoint $Url) { return }
        Start-Sleep -Seconds 2
    }
    throw "Service not ready: $Url. Check Docker logs and .cache/local-runtime."
}
function Assert-FreePort([int]$Port) {
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, $Port)
    try { $listener.Start() } catch { throw "Port $Port is already occupied by another process." }
    finally { $listener.Stop() }
}
function Start-LocalService([string]$Name, [int]$Port) {
    $statePath = Join-Path $runtimePath "$Name.json"
    if (Test-Path -LiteralPath $statePath) {
        $state = Get-Content -Raw -LiteralPath $statePath | ConvertFrom-Json
        $existing = Get-Process -Id $state.ProcessId -ErrorAction SilentlyContinue
        if ($existing -and $existing.StartTime.ToUniversalTime().ToString('o') -eq $state.StartedAt) {
            Write-Host "$Name is already running (PID $($existing.Id))."
            return
        }
    }
    Assert-FreePort $Port
    $child = Start-Process -FilePath (Get-Command powershell.exe).Source -ArgumentList @('-NoProfile', '-File', ('"' + $PSCommandPath + '"'), '-Service', $Name) -WorkingDirectory $projectRoot -WindowStyle Hidden -RedirectStandardOutput (Join-Path $runtimePath "$Name.log") -RedirectStandardError (Join-Path $runtimePath "$Name-error.log") -PassThru
    @{ ProcessId = $child.Id; StartedAt = $child.StartTime.ToUniversalTime().ToString('o'); Service = $Name } | ConvertTo-Json | Set-Content -LiteralPath $statePath -Encoding UTF8
    Write-Host "Started $Name (PID $($child.Id))."
}

Invoke-Checked 'docker.exe' @('info', '--format', '{{.ServerVersion}}')
Invoke-Checked 'docker.exe' @('compose', '--env-file', '.env', '-f', 'infra/compose.yml', 'up', '-d')
# Compose reports container startup, not application readiness. Start the JVM
# while Keycloak performs its initial import, then check each HTTP service.
Start-LocalService 'backend' 8081
Start-LocalService 'web' 5174
Wait-Endpoint "$backendUrl/actuator/health/readiness" 300
Wait-Endpoint "$idpUrl/realms/ribolov/.well-known/openid-configuration" 600
Wait-Endpoint 'http://localhost:8025/'

# A realm import does not update an existing client. Change only this project's
# redirect/origin settings and basic scope, preserving users and existing flows.
$admin = Invoke-RestMethod -Method Post -Uri "$idpUrl/realms/master/protocol/openid-connect/token" -ContentType 'application/x-www-form-urlencoded' -Body @{ grant_type = 'password'; client_id = 'admin-cli'; username = 'admin'; password = $settings['KEYCLOAK_ADMIN_PASSWORD'] }
try {
    $headers = @{ Authorization = "Bearer $($admin.access_token)" }
    $clients = Invoke-RestMethod -Uri "$idpUrl/admin/realms/ribolov/clients?clientId=ribolov-web" -Headers $headers
    if (@($clients).Count -ne 1) { throw 'Expected exactly one ribolov-web client.' }
    $client = @($clients)[0]
    $desiredRealm = Get-Content -LiteralPath 'infra/keycloak/realm.json' -Raw -Encoding UTF8 | ConvertFrom-Json
    $desiredClient = $desiredRealm.clients | Where-Object clientId -eq 'ribolov-web'
    $client.redirectUris = $desiredClient.redirectUris
    $client.webOrigins = $desiredClient.webOrigins
    $client.attributes | Add-Member -MemberType NoteProperty -Name 'post.logout.redirect.uris' -Value "$webUrl/" -Force
    Invoke-RestMethod -Method Put -Uri "$idpUrl/admin/realms/ribolov/clients/$($client.id)" -Headers $headers -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes(($client | ConvertTo-Json -Depth 30))) | Out-Null
    $scopes = Invoke-RestMethod -Uri "$idpUrl/admin/realms/ribolov/client-scopes" -Headers $headers
    $basic = $scopes | Where-Object name -eq 'basic'
    if (-not $basic) { throw 'The realm is missing its basic scope; review Keycloak configuration.' }
    Invoke-RestMethod -Method Put -Uri "$idpUrl/admin/realms/ribolov/clients/$($client.id)/default-client-scopes/$($basic.id)" -Headers $headers | Out-Null
} finally { $admin = $null; $headers = $null }

& (Join-Path $PSScriptRoot 'Set-LocalLoginTheme.ps1')

Wait-Endpoint $webUrl
Write-Host "Application: $webUrl"
Write-Host "Keycloak: $idpUrl"
Write-Host 'Development email: http://localhost:8025'
Write-Host 'Logs: .cache/local-runtime. First application administrator: docs/Razvoj.md.'