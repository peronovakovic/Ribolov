[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$settings = @{}
foreach ($line in [IO.File]::ReadAllLines((Join-Path $projectRoot '.env'))) {
    if ($line -match '^\s*([A-Z_]+)=(.*)$') { $settings[$Matches[1]] = $Matches[2].Trim() }
}
$idpUrl = 'http://localhost:8180'
if ($settings['OIDC_ISSUER'] -ne "$idpUrl/realms/ribolov") {
    throw 'This script only configures the local ribolov realm on port 8180.'
}
# A container can be running while its HTTP service is still starting.
Write-Host 'Waiting for local Keycloak...'
$deadline = [DateTime]::UtcNow.AddSeconds(600)
$ready = $false
while ([DateTime]::UtcNow -lt $deadline) {
    try {
        $ready = (Invoke-WebRequest -Uri "$idpUrl/realms/ribolov/.well-known/openid-configuration" -UseBasicParsing -TimeoutSec 3).StatusCode -eq 200
    } catch { $ready = $false }
    if ($ready) { break }
    Start-Sleep -Seconds 2
}
if (-not $ready) { throw 'Local Keycloak did not become ready; check its container logs.' }
$desired = Get-Content -LiteralPath (Join-Path $projectRoot 'infra/keycloak/realm.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$admin = Invoke-RestMethod -Method Post -Uri "$idpUrl/realms/master/protocol/openid-connect/token" -ContentType 'application/x-www-form-urlencoded' -Body @{ grant_type = 'password'; client_id = 'admin-cli'; username = 'admin'; password = $settings['KEYCLOAK_ADMIN_PASSWORD'] }
try {
    $headers = @{ Authorization = "Bearer $($admin.access_token)" }
    $server = Invoke-RestMethod -Uri "$idpUrl/admin/serverinfo" -Headers $headers
    if ($desired.loginTheme -notin @($server.themes.login | ForEach-Object name)) {
        throw 'Ribolov theme is not mounted. Run: docker compose --env-file .env -f infra/compose.yml up -d keycloak'
    }
    $clients = @(Invoke-RestMethod -Uri "$idpUrl/admin/realms/ribolov/clients?clientId=ribolov-web" -Headers $headers)
    if ($clients.Count -ne 1) { throw 'Expected exactly one ribolov-web client.' }
    $client = $clients[0]
    # This URL is rendered by the theme as the return-to-portal link.
    $client | Add-Member -MemberType NoteProperty -Name baseUrl -Value $settings['WEB_URL'] -Force
    Invoke-RestMethod -Method Put -Uri "$idpUrl/admin/realms/ribolov/clients/$($client.id)" -Headers $headers -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes(($client | ConvertTo-Json -Depth 30))) | Out-Null
    # Partial realm update: preserve users, authentication flows, roles and credentials.
    $theme = @{
        loginTheme = $desired.loginTheme
        internationalizationEnabled = $desired.internationalizationEnabled
        supportedLocales = $desired.supportedLocales
        defaultLocale = $desired.defaultLocale
    } | ConvertTo-Json -Depth 5
    Invoke-RestMethod -Method Put -Uri "$idpUrl/admin/realms/ribolov" -Headers $headers -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($theme)) | Out-Null
    Write-Host 'Ribolov login theme configured.'
} finally { $admin = $null; $headers = $null; $settings.Clear() }
