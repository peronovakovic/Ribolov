[CmdletBinding()]
param([string]$OutputPath)

# Packs the built JAR and web into a release archive for the VPS (see infra/vps/README.md).
# Build first: mvn -pl backend -DskipTests package, and npm run build in frontend.
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
if (-not $OutputPath) { $OutputPath = Join-Path $projectRoot '.cache/ribolov-vps' }
$jar = Join-Path $projectRoot 'backend/target/ribolov-backend-0.1.0-SNAPSHOT.jar'
$web = Join-Path $projectRoot 'frontend/dist'
foreach ($required in @($jar, (Join-Path $web 'index.html'))) {
    if (-not (Test-Path -LiteralPath $required)) { throw "Missing build output: $required" }
}

$label = Get-Date -Format 'yyyyMMdd-HHmmss'
$stage = Join-Path $OutputPath $label
New-Item -ItemType Directory -Path (Join-Path $stage 'postgres'), (Join-Path $stage 'keycloak') -Force | Out-Null
foreach ($file in 'compose.yaml', 'nginx.conf.template', 'install.sh') {
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot $file) -Destination $stage
}
foreach ($file in 'init.sh', 'bootstrap-admin.sql') {
    Copy-Item -LiteralPath (Join-Path $projectRoot "infra/postgres/$file") -Destination (Join-Path $stage 'postgres')
}
Copy-Item -LiteralPath (Join-Path $projectRoot 'infra/keycloak/themes') -Destination (Join-Path $stage 'keycloak') -Recurse
Copy-Item -LiteralPath (Join-Path $projectRoot 'infra/demo') -Destination (Join-Path $stage 'demo') -Recurse
Copy-Item -LiteralPath $jar -Destination (Join-Path $stage 'ribolov.jar')
Copy-Item -LiteralPath $web -Destination (Join-Path $stage 'web') -Recurse

# The local realm points at localhost; on the server Keycloak fills these placeholders from its environment.
$realm = Get-Content -LiteralPath (Join-Path $projectRoot 'infra/keycloak/realm.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$client = $realm.clients | Where-Object clientId -eq 'ribolov-web'
$client.redirectUris = @('${RIBOLOV_WEB_URL}login/oauth2/code/keycloak')
$client.webOrigins = @('${RIBOLOV_WEB_ORIGIN}')
$client.baseUrl = '${RIBOLOV_WEB_URL}'
$client.attributes | Add-Member -MemberType NoteProperty -Name 'post.logout.redirect.uris' -Value '${RIBOLOV_WEB_URL}' -Force
$realmJson = $realm | ConvertTo-Json -Depth 30
if ($realmJson -match 'localhost:(5174|8081)') { throw 'The server realm still points at a local address.' }
[IO.File]::WriteAllText((Join-Path $stage 'keycloak/realm.json'), $realmJson.Replace("`r`n", "`n"), [Text.UTF8Encoding]::new($false))

# Text files keep LF endings for the Linux server. Filter by extension explicitly: Windows PowerShell ignores
# -Include together with -LiteralPath, and rewriting the JAR as text corrupts it.
Get-ChildItem -LiteralPath $stage -Recurse -File | Where-Object { $_.Extension -in '.sh', '.yaml', '.template', '.sql' } | ForEach-Object {
    $text = [IO.File]::ReadAllText($_.FullName)
    if ($text.Contains("`r")) { [IO.File]::WriteAllText($_.FullName, $text.Replace("`r`n", "`n"), [Text.UTF8Encoding]::new($false)) }
}

$archive = Join-Path $OutputPath "ribolov-$label.tar.gz"
& tar.exe -czf $archive -C $stage .
if ($LASTEXITCODE -ne 0) { throw "tar failed with exit code $LASTEXITCODE" }
[pscustomobject]@{
    Label = $label
    Archive = $archive
    Sha256 = (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLower()
    WebBundle = (Get-ChildItem -LiteralPath (Join-Path $web 'assets') -Filter 'index-*.js').Name
}
