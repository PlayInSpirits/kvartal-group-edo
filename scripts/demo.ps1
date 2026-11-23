param(
    [Parameter(Mandatory = $true)][string]$LanAddress,
    [string]$DataDir = 'data/lan',
    [int]$Port = 8792,
    [int]$StaffPort = 8793,
    [string]$OpenSsl = 'C:/Program Files/Git/usr/bin/openssl.exe'
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$ip = [ipaddress]::Parse($LanAddress)
if ($ip.IPAddressToString -ne $LanAddress -or $LanAddress -notmatch '^(127\.0\.0\.1|192\.168\.\d+\.\d+|10\.\d+\.\d+\.\d+|172\.(1[6-9]|2\d|3[01])\.\d+\.\d+)$') {
    throw 'Use a private IPv4 address assigned to this computer.'
}
$env:EDO_DATA_DIR = if ([IO.Path]::IsPathRooted($DataDir)) { $DataDir } else { Join-Path $root $DataDir }
New-Item -ItemType Directory -Force -Path $env:EDO_DATA_DIR | Out-Null
$settings = Join-Path $env:EDO_DATA_DIR 'staff-demo.json'
if (!(Test-Path -LiteralPath $settings)) { throw 'Place the demo staff configuration in the data directory first.' }
$account = Get-Content -Raw -LiteralPath $settings | ConvertFrom-Json
$env:EDO_ADMIN_PHONE = $account.phone
$env:EDO_ADMIN_PASSWORD = $account.password
$env:EDO_EVIDENCE_KEY = $account.evidence
if ($account.ednaApiKey) { $env:EDNA_API_KEY = $account.ednaApiKey }
if ($account.ednaTelegramChannel) { $env:EDNA_TELEGRAM_CHANNEL = $account.ednaTelegramChannel }
if ($account.ednaMaxChannel) { $env:EDNA_MAX_CHANNEL = $account.ednaMaxChannel }
$env:EDO_MODE = 'demo'
$env:EDO_BIND = $LanAddress
$env:EDO_PORT = "$Port"
$env:EDO_STAFF_PORT = "$StaffPort"
$env:EDO_PUBLIC_URL = "http://${LanAddress}:$Port"
$env:EDO_TLS_CERT = Join-Path $env:EDO_DATA_DIR "lan-$LanAddress.crt"
$env:EDO_TLS_KEY = Join-Path $env:EDO_DATA_DIR "lan-$LanAddress.key"
if (!(Test-Path -LiteralPath $env:EDO_TLS_CERT) -or !(Test-Path -LiteralPath $env:EDO_TLS_KEY)) {
    $arguments = @('req','-x509','-newkey','rsa:3072','-sha256','-nodes','-days','365','-subj',"/CN=$LanAddress",
        '-addext',"subjectAltName=IP:$LanAddress",'-addext','basicConstraints=critical,CA:TRUE',
        '-addext','extendedKeyUsage=serverAuth','-out',$env:EDO_TLS_CERT,'-keyout',$env:EDO_TLS_KEY)
    & $OpenSsl @arguments
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the LAN certificate.' }
}
& node "$root/server/index.mjs"
exit $LASTEXITCODE
