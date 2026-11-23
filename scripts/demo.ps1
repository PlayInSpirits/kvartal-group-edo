param([switch]$Emulator, [int]$Port = 8787, [string]$DataDir = 'data/demo')
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$env:EDO_MODE = 'demo'
$env:EDO_BIND = '127.0.0.1'
$env:EDO_PORT = "$Port"
$env:EDO_PUBLIC_URL = if ($Emulator) { "http://10.0.2.2:$Port" } else { "http://127.0.0.1:$Port" }
$env:EDO_DATA_DIR = if ([IO.Path]::IsPathRooted($DataDir)) { $DataDir } else { Join-Path $root $DataDir }
New-Item -ItemType Directory -Force -Path $env:EDO_DATA_DIR | Out-Null
$settings = Join-Path $env:EDO_DATA_DIR 'demo-settings.json'
if (!(Test-Path -LiteralPath $settings)) {
    $keys = & node -e "const c=require('node:crypto'); console.log(JSON.stringify({admin:c.randomBytes(32).toString('hex'),evidence:c.randomBytes(32).toString('hex')}))"
    if ($LASTEXITCODE -ne 0) { throw 'Unable to generate demo keys.' }
    $keys | Set-Content -LiteralPath $settings -Encoding ASCII
}
$keys = Get-Content -Raw -LiteralPath $settings | ConvertFrom-Json
$env:EDO_ADMIN_TOKEN = $keys.admin
$env:EDO_EVIDENCE_KEY = $keys.evidence
Write-Host "Android server: $env:EDO_PUBLIC_URL"
Write-Host "Demo administrator key: $env:EDO_ADMIN_TOKEN"
Write-Host "Demo SMS outbox: $(Join-Path $env:EDO_DATA_DIR 'demo-sms.jsonl')"
& node "$root/server/index.mjs"
exit $LASTEXITCODE
